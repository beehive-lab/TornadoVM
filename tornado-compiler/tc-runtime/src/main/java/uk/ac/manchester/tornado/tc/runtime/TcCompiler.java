/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */
package uk.ac.manchester.tornado.tc.runtime;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.Supplier;

import uk.ac.manchester.tornado.tc.codegen.CEmitter;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloArguments;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloEmitter;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloKernel;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloTarget;
import uk.ac.manchester.tornado.tc.frontend.Frontend;
import uk.ac.manchester.tornado.tc.ir.Diagnostic;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.IrModule;
import uk.ac.manchester.tornado.tc.ir.IrPrinter;
import uk.ac.manchester.tornado.tc.ir.Loc;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Verifier;
import uk.ac.manchester.tornado.tc.ir.analysis.DivergenceCheck;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;
import uk.ac.manchester.tornado.tc.opt.Canonicalizer;
import uk.ac.manchester.tornado.tc.opt.CfgSimplify;
import uk.ac.manchester.tornado.tc.opt.DeadCodeElimination;
import uk.ac.manchester.tornado.tc.opt.Inliner;
import uk.ac.manchester.tornado.tc.opt.FmaRematerialization;
import uk.ac.manchester.tornado.tc.opt.NativeHalfArithmetic;
import uk.ac.manchester.tornado.tc.opt.FloatNarrowing;
import uk.ac.manchester.tornado.tc.opt.MathPeepholes;
import uk.ac.manchester.tornado.tc.opt.NoWrapInference;
import uk.ac.manchester.tornado.tc.opt.PassManager;
import uk.ac.manchester.tornado.tc.lower.S;
import uk.ac.manchester.tornado.tc.lower.SPrinter;
import uk.ac.manchester.tornado.tc.lower.Structurizer;
import uk.ac.manchester.tornado.tc.tornado.AbiLowering;
import uk.ac.manchester.tornado.tc.tornado.ArrayParameters;
import uk.ac.manchester.tornado.tc.tornado.AtomicSlots;
import uk.ac.manchester.tornado.tc.tornado.BoundsChecks;
import uk.ac.manchester.tornado.tc.tornado.BatchOffset;
import uk.ac.manchester.tornado.tc.tornado.DeviceFunctionCheck;
import uk.ac.manchester.tornado.tc.tornado.Legality;
import uk.ac.manchester.tornado.tc.tornado.ObjectLayout;
import uk.ac.manchester.tornado.tc.frontend.LocalArrays;
import uk.ac.manchester.tornado.tc.frontend.LocalCollections;
import uk.ac.manchester.tornado.tc.tornado.ParallelLoopLowering;
import uk.ac.manchester.tornado.tc.tornado.TileTyping;
import uk.ac.manchester.tornado.tc.tornado.ReductionLowering;
import uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation;

/**
 * Drives one TC compilation from TC-SSA to target source and records every stage: its text form,
 * time and IR size. Stages are dumped on request ({@link TcOptions}), verified after every IR change
 * by default, and reported as JFR events ({@code tc.Compilation}, {@code tc.Stage}). A failure never
 * escapes as an exception: it becomes a {@link Compilation} with diagnostics.
 */
public final class TcCompiler {

    /** Kind of text a stage produced, which decides how it is displayed. */
    public enum Kind {
        BYTECODE, IR, STRUCTURED, SOURCE, NONE
    }

    /** One pipeline stage: its output text (empty unless dumped or reported), duration and size. */
    public record Stage(String name, Kind kind, String text, long nanos, int size) {
    }

    /**
     * The result of compiling one function. {@code readsLengths} is false when the function (its
     * callees inlined) reads no array length and launches no kernel, so its code does not depend on the lengths of its
     * array arguments; true when it does or when that was not checked (no argument facts).
     * {@code lengthArguments}: see {@link AbiLowering.Result#lengthArguments()}.
     */
    public record Compilation(String function, TargetCaps target, boolean succeeded, String source, String entryName, List<Stage> stages, List<Diagnostic> diagnostics, long nanos,
            List<ParallelLoopLowering.Domain> domain, AtomicSlots.Info atomics, boolean readsLengths, List<Integer> lengthArguments) {

        public Compilation(String function, TargetCaps target, boolean succeeded, String source, String entryName, List<Stage> stages, List<Diagnostic> diagnostics, long nanos,
                List<ParallelLoopLowering.Domain> domain, AtomicSlots.Info atomics, boolean readsLengths) {
            this(function, target, succeeded, source, entryName, stages, diagnostics, nanos, domain, atomics, readsLengths, List.of());
        }

        public Compilation(String function, TargetCaps target, boolean succeeded, String source, String entryName, List<Stage> stages, List<Diagnostic> diagnostics, long nanos,
                List<ParallelLoopLowering.Domain> domain, AtomicSlots.Info atomics) {
            this(function, target, succeeded, source, entryName, stages, diagnostics, nanos, domain, atomics, true);
        }
    }

    private static final class Failed extends RuntimeException {
        private final transient List<Diagnostic> diagnostics;

        Failed(List<Diagnostic> diagnostics) {
            super(null, null, false, false);
            this.diagnostics = diagnostics;
        }
    }

    /**
     * Compilations of each entry that dumped into each directory in this process. A kernel recompiled
     * for other argument values (a new specialisation) dumps under {@code <entry>~<n>} so it does not
     * overwrite the dumps of the earlier ones.
     */
    private static final ConcurrentHashMap<String, AtomicInteger> DUMPED = new ConcurrentHashMap<>();

    private final Function function;
    private final TargetCaps target;
    private final TcOptions options;
    private List<ValueSpecialisation.Fact> facts = List.of();
    /** Whether the function reads an array length, found when it is specialised (see {@link Compilation#readsLengths}). */
    private boolean readsLengths = true;
    /** See {@link AbiLowering.Result#lengthArguments()}. */
    private List<Integer> lengthArguments = List.of();
    /** Whether this function is a kernel launched from the device, which takes every array length as a hidden parameter. */
    private boolean deviceLaunched;
    /** The kernel's module with its callees, from Java; null when compiling one function of IR text. */
    private IrModule module;
    /** Whether the kernel is given the fields of its object arguments, and finishes reductions itself ({@link #compileTensorKernel}). */
    private boolean keepsObjects;
    private final List<Stage> stages = new ArrayList<>();
    /** Findings that do not fail the compilation ({@code TC-W} codes), reported with its result. */
    private final List<Diagnostic> warnings = new ArrayList<>();
    private CEmitter.Result emitted;
    /** File-name stem of this compilation's dumps, chosen at its first dump. */
    private String dumpStem;
    /** The JVM descriptor of the method compiled as a device function ({@link TcOptions#deviceFunction}). */
    private String deviceFunctionDescriptor;

    private TcCompiler(Function function, TargetCaps target, TcOptions options) {
        this.function = function;
        this.target = target;
        this.options = options;
    }

    /**
     * Compiles {@code function} (pre-ABI TC-SSA); the function is lowered in place. For
     * {@link TargetCaps.Dialect#HLO} the pipeline stops before ABI lowering and the source of the result
     * is the IR's text: HLO shapes are static, so it is emitted at launch, by
     * {@link uk.ac.manchester.tornado.tc.codegen.hlo.HloEmitter}, for the grid and the array lengths.
     */
    public static Compilation compile(Function function, TargetCaps target, TcOptions options) {
        return new TcCompiler(function, target, options).run();
    }

    /**
     * Compiles a Java kernel method from its class bytes: the frontend (shown as the stages
     * {@code bytecode} and {@code frontend}) followed by the pipeline of {@link #compile}.
     */
    public static Compilation compileJava(Frontend.BytecodeSource source, String className, String methodName, TargetCaps target, TcOptions options) {
        return compileJava(source, className, methodName, target, options, List.of());
    }

    /**
     * As {@link #compileJava(Frontend.BytecodeSource, String, String, TargetCaps, TcOptions)}, specialised
     * for the given facts about the actual task arguments (one per Java parameter; see
     * {@link ValueSpecialisation}). The result is only valid for those facts.
     */
    public static Compilation compileJava(Frontend.BytecodeSource source, String className, String methodName, TargetCaps target, TcOptions options, List<ValueSpecialisation.Fact> facts) {
        return compileJava(source, className, methodName, null, target, options, facts);
    }

    /**
     * Compiles a static method with primitive parameters and a primitive result as a CUDA device
     * function in the shape {@code cudf::transform} calls, {@code __device__ void f(R *out, A0 in0, ...)}
     * (see {@link TcOptions#withDeviceFunction}): source a library compiles into its own kernel, with
     * no launch parameters and nothing before the function but includes.
     * {@code descriptor} is the JVM method descriptor, {@code null} for the first method of that name.
     * It is strict floating point unless {@code options} is already a device-function compilation with
     * fused multiply-adds turned back on ({@link TcOptions#withDeviceFunction}).
     */
    public static Compilation compileDeviceFunction(Frontend.BytecodeSource source, String className, String methodName, String descriptor, TargetCaps target, TcOptions options) {
        return compileDeviceFunction(source, className, methodName, descriptor, target, options, List.of());
    }

    /**
     * As above, with facts about the parameters as for a kernel ({@code facts.get(i)} for parameter
     * {@code i}), such as a value known when the function is compiled. A {@code byte[]} parameter is a
     * string row and takes no fact of its own.
     */
    public static Compilation compileDeviceFunction(Frontend.BytecodeSource source, String className, String methodName, String descriptor, TargetCaps target, TcOptions options,
            List<ValueSpecialisation.Fact> facts) {
        return compileJava(source, className, methodName, descriptor, target, options.deviceFunction() ? options : options.withDeviceFunction(true), facts);
    }

    /**
     * How the kernel uses each parameter ({@link uk.ac.manchester.tornado.tc.tornado.AccessAnalysis}
     * bit sets, Java parameter order), from its bytecode alone: frontend and inlining, no target and
     * no argument facts. Empty when the frontend cannot translate the method.
     */
    public static java.util.Optional<int[]> access(Frontend.BytecodeSource source, String className, String methodName, String descriptor) {
        return javaLevel(source, className, methodName, descriptor).map(uk.ac.manchester.tornado.tc.tornado.AccessAnalysis::run);
    }

    /** Whether the kernel writes a loop index as data (batched execution offsets it per batch). */
    public static java.util.Optional<Boolean> writesLoopIndex(Frontend.BytecodeSource source, String className, String methodName, String descriptor) {
        return javaLevel(source, className, methodName, descriptor).map(uk.ac.manchester.tornado.tc.tornado.AccessAnalysis::writesLoopIndex);
    }

    /** The reductions of a task with {@code @Reduce} parameters {@code reduceIndices}, for the runtime's task-graph rewrite. */
    public static java.util.Optional<uk.ac.manchester.tornado.tc.tornado.ReductionLowering.Info> reductions(Frontend.BytecodeSource source, String className, String methodName, String descriptor,
            List<Integer> reduceIndices) {
        return javaLevel(source, className, methodName, descriptor).map(f -> {
            // An instance method's receiver is parameter 0 of the function, not of the Java signature.
            int receiver = f.params().size() - parameterCount(descriptor);
            var info = uk.ac.manchester.tornado.tc.tornado.ReductionLowering.info(f, reduceIndices.stream().map(i -> i + receiver).toList());
            return new uk.ac.manchester.tornado.tc.tornado.ReductionLowering.Info(info.operations(), info.boundParameter() < 0 ? -1 : info.boundParameter() - receiver, info.boundConstant(),
                    info.start());
        });
    }

    private static int parameterCount(String descriptor) {
        int count = 0;
        for (int i = 1; descriptor.charAt(i) != ')'; i++) {
            char c = descriptor.charAt(i);
            while (c == '[') {
                c = descriptor.charAt(++i);
            }
            if (c == 'L') {
                i = descriptor.indexOf(';', i);
            }
            count++;
        }
        return count;
    }

    /** The kernel's IR after the frontend, inlining and local collections: the Java-level view the runtime asks about. */
    private static java.util.Optional<Function> javaLevel(Frontend.BytecodeSource source, String className, String methodName, String descriptor) {
        var translated = Frontend.translateWithCallees(source, className, methodName, descriptor);
        if (translated.module().isEmpty()) {
            return java.util.Optional.empty();
        }
        var module = translated.module().get();
        var function = module.functions().get(0);
        if (module.functions().size() > 1 && !Inliner.run(module, function).isEmpty()) {
            return java.util.Optional.empty();
        }
        if (!LocalCollections.run(function).isEmpty()) {
            return java.util.Optional.empty();
        }
        // Fold inlining's return blocks (a callee's result reaches its use through a block argument).
        new uk.ac.manchester.tornado.tc.opt.Canonicalizer().run(function);
        new uk.ac.manchester.tornado.tc.opt.CfgSimplify().run(function);
        return java.util.Optional.of(function);
    }

    /**
     * A kernel optimised and specialised but not lowered to an ABI: arrays are still arrays and loops
     * still loops. {@link #tensorProgram} finishes it once the launch grid is known.
     */
    public static final class TensorKernel {
        private final HloTarget target;
        private final Function function;
        private final String name;
        private final HloArguments arguments;
        private final boolean strict;
        private final List<Diagnostic> diagnostics;

        private TensorKernel(TargetCaps target, Function function, String name, HloArguments arguments, boolean strict, List<Diagnostic> diagnostics) {
            this.target = target == TargetCaps.TPU ? HloTarget.XLA : HloTarget.NEURON;
            this.function = function;
            this.name = name;
            this.arguments = arguments;
            this.strict = strict;
            this.diagnostics = List.copyOf(diagnostics);
        }

        /** Whether the kernel compiled; if not, {@link #diagnostics()} say why. */
        public boolean succeeded() {
            return function != null;
        }

        public List<Diagnostic> diagnostics() {
            return diagnostics;
        }

        public String entryName() {
            return name;
        }

        /** The kernel's intermediate representation. */
        public String ir() {
            return IrPrinter.print(function);
        }

        /** The arrays and objects the kernel was compiled for. */
        public HloArguments arguments() {
            return arguments;
        }

        /** The launch domain of the kernel's {@code @Parallel} loops; empty for a {@code KernelContext} kernel. */
        public List<ParallelLoopLowering.Domain> domain() {
            return ParallelLoopLowering.domain(function);
        }

        /**
         * The kernel as one HLO module for a launch of {@code global} work-items in groups of {@code local}, whose
         * global ids start at {@code offset} (null for 0).
         *
         * @throws HloEmitter.UnsupportedException if the kernel does something a tensor program cannot express
         */
        public HloKernel tensorProgram(long[] global, long[] local, long[] offset) {
            return HloEmitter.emit(function, name, global, local, offset, arguments, !strict, target);
        }
    }

    /**
     * Compiles a Java kernel for a tensor accelerator, up to the point where the launch grid is needed.
     *
     * @param fields  the fields of each object argument, by parameter index
     * @param aliases for an array argument given more than once, the first parameter it is given as
     * @param shared  the places of each array that a field of an object and something else both hold
     */
    public static TensorKernel compileTensorKernel(Frontend.BytecodeSource source, String className, String methodName, String descriptor, TargetCaps target, TcOptions options,
            List<ValueSpecialisation.Fact> facts, java.util.Map<Integer, List<HloArguments.Field>> fields, java.util.Map<Integer, Integer> aliases, java.util.Set<java.util.Set<HloArguments.Place>> shared) {
        var translated = Frontend.translateWithCallees(source, className, methodName, descriptor);
        if (translated.module().isEmpty()) {
            return new TensorKernel(target, null, methodName, null, false, translated.diagnostics());
        }
        var module = translated.module().get();
        var compiler = new TcCompiler(module.functions().get(0), target, options);
        compiler.facts = List.copyOf(facts);
        compiler.module = module;
        compiler.keepsObjects = true;
        try {
            compiler.check("verify.pre-abi", Verifier.Stage.PRE_ABI);
            for (var step : PIPELINE) {
                if (step.leaves() == Verifier.Stage.POST_ABI) {
                    break;
                }
                if (step.applies().test(compiler)) {
                    compiler.step(step);
                }
            }
            var lengths = ValueSpecialisation.knownLengths(facts);
            for (int i = 0; i < facts.size(); i++) {
                if (facts.get(i) instanceof ValueSpecialisation.Fact.Reduce(var elements)) {
                    lengths.put(i, elements);
                }
            }
            return new TensorKernel(target, compiler.function, CEmitter.entryName(compiler.function), new HloArguments(lengths, fields, aliases, shared), !options.fuseMultiplyAdd(), compiler.warnings);
        } catch (Failed f) {
            return new TensorKernel(target, null, methodName, null, false, f.diagnostics);
        }
    }

    private void step(Step step) {
        stage(step.name(), Kind.IR, () -> {
            var problems = step.run().apply(this);
            if (!problems.isEmpty()) {
                throw new Failed(problems);
            }
            if (options.verifyEach()) {
                verify(step.name(), step.leaves());
            }
        }, () -> IrPrinter.print(function));
    }

    /** As above for one overload: {@code descriptor} is the JVM method descriptor, {@code null} for the first match. */
    public static Compilation compileJava(Frontend.BytecodeSource source, String className, String methodName, String descriptor, TargetCaps target, TcOptions options,
            List<ValueSpecialisation.Fact> facts) {
        var parent = compileJava(source, className, methodName, descriptor, target, options, facts, null);
        return parent.function() == null || !parent.compilation().succeeded() ? parent.compilation() : withDeviceLaunches(source, parent, target, options);
    }

    /** A compilation, with the lowered function and the emitted parts when it succeeded (null otherwise). */
    private record Compiled(Compilation compilation, Function function, CEmitter.Result emitted) {
    }

    /** A kernel launched from the device: {@code Owner.method} and its JVM descriptor. */
    private record Launched(String callee, String descriptor) {
    }

    /**
     * Kernels launched from the device ({@code KernelContext.launch}) are compiled as {@code __global__}
     * functions of the same CUDA module, with no facts (they get their arguments from the device).
     * Each child is compiled once, so launch cycles (ping launches pong launches ping) terminate.
     */
    private static Compilation withDeviceLaunches(Frontend.BytecodeSource source, Compiled parent, TargetCaps target, TcOptions options) {
        var work = new java.util.ArrayDeque<>(launchedKernels(parent.function()));
        if (work.isEmpty()) {
            return parent.compilation();
        }
        var seen = new java.util.HashMap<String, String>();
        var children = new ArrayList<CEmitter.Result>();
        long nanos = 0;
        while (!work.isEmpty()) {
            var launch = work.poll();
            var child = launch.callee();
            var known = seen.putIfAbsent(child, launch.descriptor());
            if (known != null) {
                if (!known.equals(launch.descriptor())) {
                    // Each launched kernel is one entry point named after its method (CEmitter.deviceKernelName).
                    var p = parent.compilation();
                    var problem = new Diagnostic("TC-E3208", "two overloads of " + child + " are launched from the device", "", Loc.UNKNOWN);
                    return new Compilation(p.function(), p.target(), false, "", "", p.stages(), List.of(problem), p.nanos() + nanos, p.domain(), p.atomics());
                }
                continue;
            }
            int dot = child.lastIndexOf('.');
            var compiled = compileJava(source, child.substring(0, dot), child.substring(dot + 1), launch.descriptor(), target, options, List.of(), child);
            var c = compiled.compilation();
            nanos += c.nanos();
            if (!c.succeeded() || compiled.function() == null) {
                var problems = c.diagnostics().stream()
                        .map(d -> new Diagnostic(d.code(), "in " + child + ", launched from the device: " + d.message(), d.where(), d.loc(), d.line())).toList();
                var p = parent.compilation();
                return new Compilation(p.function(), p.target(), false, "", "", p.stages(), problems, p.nanos() + nanos, p.domain(), p.atomics());
            }
            if (!c.atomics().initial().isEmpty()) {
                // A child numbers its atomic slots from 0 like its parent and shares the parent's
                // atomics region: refused until children get their own slot range.
                var p = parent.compilation();
                var problem = new Diagnostic("TC-E3207", "kernel " + child + ", launched from the device, uses atomic counters", "", Loc.UNKNOWN);
                return new Compilation(p.function(), p.target(), false, "", "", p.stages(), List.of(problem), p.nanos() + nanos, p.domain(), p.atomics());
            }
            children.add(compiled.emitted());
            work.addAll(launchedKernels(compiled.function()));
        }
        var p = parent.compilation();
        var source1 = CEmitter.link(parent.emitted(), children, target);
        return new Compilation(p.function(), p.target(), true, source1, p.entryName(), p.stages(), p.diagnostics(), p.nanos() + nanos, p.domain(), p.atomics(), p.readsLengths(),
                p.lengthArguments());
    }

    /** The kernels {@code function} launches from the device. */
    private static List<Launched> launchedKernels(Function function) {
        var names = new ArrayList<Launched>();
        for (var block : function.blocks()) {
            for (var inst : block.insts()) {
                if (inst.opcode() instanceof Opcode.Intrinsic(var name) && name.equals(CEmitter.DEVICE_LAUNCH)) {
                    names.add(new Launched(inst.immediates().requireString("callee"), inst.immediates().requireString("descriptor")));
                }
            }
        }
        return names;
    }

    /** Whether the module holds a function translated from {@code StrictMath} or its FdLibm bodies. */
    static boolean callsStrictMath(IrModule module) {
        return module.functions().stream().anyMatch(f -> f.name().startsWith("java.lang.StrictMath.") || f.name().startsWith("java.lang.FdLibm"));
    }

    /** {@code launchedAs}: {@code Owner.method} of a kernel launched from the device ({@link CEmitter#markDeviceLaunched}), {@code null} for any other. */
    private static Compiled compileJava(Frontend.BytecodeSource source, String className, String methodName, String descriptor, TargetCaps target, TcOptions options,
            List<ValueSpecialisation.Fact> facts, String launchedAs) {
        long start = System.nanoTime();
        // With Java-exact math, StrictMath's functions are inlined from FdLibm rather than bound
        // (TcOptions.withJavaMath). A new final local, not a reassigned parameter: the translation
        // below runs inside a lambda, which can only capture what does not change.
        var bytecodeSource = options.javaMath() ? Frontend.BytecodeSource.withJavaMath(source) : source;
        String deviceDescriptor = null;
        List<ValueSpecialisation.Fact> deviceFacts = null;
        if (options.deviceFunction()) {
            var signature = deviceFunctionSignature(bytecodeSource, className, methodName, descriptor, options.deviceFunctionModes().nullAware());
            if (signature instanceof Signature.Accepted(var accepted)) {
                deviceDescriptor = accepted;
                var merged = deviceFunctionFacts(accepted, facts, className, methodName);
                if (merged instanceof Signature.Refused(var problem)) {
                    signature = merged;
                } else {
                    deviceFacts = ((FactsFor) merged).facts();
                }
            }
            if (signature instanceof Signature.Refused(var problem)) {
                var name = className.substring(className.lastIndexOf('.') + 1) + "." + methodName;
                return new Compiled(new Compilation(name, target, false, "", "", List.of(), List.of(problem), System.nanoTime() - start, List.of(), new AtomicSlots.Info(List.of(), Map.of())), null, null);
            }
        }
        var modes = options.deviceFunction() ? options.deviceFunctionModes() : Frontend.DeviceFunctionModes.NONE;
        var translated = Frontend.withDeviceFunctionModes(modes, () -> Frontend.translateWithCallees(bytecodeSource, className, methodName, descriptor));
        java.util.Optional<Function> kernel = translated.module().map(m -> m.functions().get(0));
        if (launchedAs != null) {
            kernel.ifPresent(k -> CEmitter.markDeviceLaunched(k, launchedAs));
        }
        List<Diagnostic> frontendDiagnostics = new ArrayList<>(translated.diagnostics());
        long frontendNanos = System.nanoTime() - start;
        var bytecode = new Stage("bytecode", Kind.BYTECODE, options.htmlReport() || options.dumps("bytecode") ? translated.bytecode() : "", 0, 0);
        if (kernel.isEmpty()) {
            var name = className.substring(className.lastIndexOf('.') + 1) + "." + methodName;
            return new Compiled(new Compilation(name, target, false, "", "", List.of(bytecode), frontendDiagnostics, frontendNanos, List.of(), new AtomicSlots.Info(List.of(), java.util.Map.of())), null, null);
        }
        // A StrictMath function is specified bit for bit: its body (FdLibm's, inlined from the JDK) is
        // exact only when every multiply and add rounds separately, as withJavaMath makes it. Calling
        // StrictMath directly asks for the same, whatever the plan's floating-point mode.
        var effective = !options.javaMath() && callsStrictMath(translated.module().get()) ? options.withStrictFloatingPoint(true) : options;
        var compiler = new TcCompiler(kernel.get(), target, effective);
        compiler.deviceFunctionDescriptor = deviceDescriptor;
        compiler.deviceLaunched = launchedAs != null;
        compiler.facts = deviceDescriptor == null ? List.copyOf(facts) : deviceFacts;
        compiler.module = translated.module().get();
        compiler.stages.add(bytecode);
        var c = compiler.run();
        var stages = new ArrayList<>(c.stages());
        var size = stages.size() > 1 ? stages.get(1).size() : 0;
        stages.add(1, new Stage("frontend", Kind.NONE, "", frontendNanos, size));
        return new Compiled(new Compilation(c.function(), c.target(), c.succeeded(), c.source(), c.entryName(), List.copyOf(stages), c.diagnostics(), c.nanos() + frontendNanos, c.domain(), c.atomics(), c.readsLengths(),
                c.lengthArguments()),
                c.succeeded() ? compiler.function : null, c.succeeded() ? compiler.emitted : null);
    }

    /**
     * The facts of a device function: each {@code byte[]} parameter is one row of a strings column,
     * which the library passes as a {@code cudf::string_view}. Its bytes are addressed from
     * {@code data()} itself, like a device view; its length is {@code size_bytes()}, which
     * {@link DeviceFunctionCheck} substitutes for {@code .length} before ABI lowering, which cannot
     * add a length parameter to a device function's fixed signature.
     */
    private static List<ValueSpecialisation.Fact> stringRowFacts(String descriptor) {
        var facts = new ArrayList<ValueSpecialisation.Fact>();
        int close = descriptor.indexOf(')');
        for (int i = 1; i < close; i++) {
            if (descriptor.charAt(i) == '[') {
                facts.add(new ValueSpecialisation.Fact.DeviceView(-1));
                i++;
            } else if (descriptor.charAt(i) == 'L') {
                // A box of a null-aware device function: two parameters, its validity and its value.
                facts.add(new ValueSpecialisation.Fact.Unknown());
                facts.add(new ValueSpecialisation.Fact.Unknown());
                i = descriptor.indexOf(';', i);
            } else {
                facts.add(new ValueSpecialisation.Fact.Unknown());
            }
        }
        return facts.stream().anyMatch(f -> f instanceof ValueSpecialisation.Fact.DeviceView) ? List.copyOf(facts) : List.of();
    }

    /** A device function's facts, once merged with the caller's. */
    private record FactsFor(List<ValueSpecialisation.Fact> facts) implements Signature {
    }

    /**
     * The caller's facts merged with the string rows' ({@link #stringRowFacts}): a caller's fact about a
     * scalar parameter is kept, so a device function can be specialised on a value known when it is
     * compiled. A caller's fact about a string row would contradict what the row is, and is refused
     * rather than dropped.
     */
    private static Signature deviceFunctionFacts(String descriptor, List<ValueSpecialisation.Fact> given, String className, String methodName) {
        var rows = stringRowFacts(descriptor);
        if (given.isEmpty()) {
            return new FactsFor(rows);
        }
        if (rows.isEmpty()) {
            return new FactsFor(List.copyOf(given));
        }
        var merged = new ArrayList<ValueSpecialisation.Fact>();
        for (int i = 0; i < rows.size(); i++) {
            var fact = i < given.size() ? given.get(i) : new ValueSpecialisation.Fact.Unknown();
            if (rows.get(i) instanceof ValueSpecialisation.Fact.DeviceView) {
                if (!(fact instanceof ValueSpecialisation.Fact.Unknown)) {
                    return new Signature.Refused(new Diagnostic("TC-E3501", "parameter " + i + " of " + methodName + " is a string row (byte[]), which takes no fact: " + fact,
                            "@" + className.substring(className.lastIndexOf('.') + 1) + "." + methodName, Loc.UNKNOWN));
                }
                merged.add(rows.get(i));
            } else {
                merged.add(fact);
            }
        }
        merged.addAll(given.subList(Math.min(rows.size(), given.size()), given.size())); // facts that are not about an argument
        return new FactsFor(List.copyOf(merged));
    }

    /** Whether a method can be a device function: its descriptor, or the diagnostic that refuses it. */
    private sealed interface Signature permits Signature.Accepted, Signature.Refused, FactsFor {
        record Accepted(String descriptor) implements Signature {
        }

        record Refused(Diagnostic problem) implements Signature {
        }
    }

    /**
     * The descriptor of the method to compile as a device function, or the diagnostic (TC-E3501) that
     * refuses it: it must be static, with primitive parameters and a primitive result. A method that is
     * not found is left to the frontend, which reports it as for a kernel.
     */
    /** The boxed classes a null-aware device function may take and return. */
    private static final Set<String> BOXES = Set.of("java/lang/Integer", "java/lang/Long", "java/lang/Short", "java/lang/Byte", "java/lang/Character",
            "java/lang/Boolean", "java/lang/Float", "java/lang/Double");

    private static Signature deviceFunctionSignature(Frontend.BytecodeSource source, String className, String methodName, String descriptor, boolean nullAware) {
        Optional<uk.ac.manchester.tornado.tc.frontend.classfile.ClassFile.Method> method;
        try {
            method = source.classFile(className.replace('.', '/')).flatMap(c -> c.method(methodName, descriptor));
        } catch (RuntimeException e) {
            return new Signature.Accepted(descriptor == null ? "()V" : descriptor); // unreadable: the frontend reports it
        }
        if (method.isEmpty()) {
            return new Signature.Accepted(descriptor == null ? "()V" : descriptor);
        }
        var m = method.get();
        var where = "@" + className.substring(className.lastIndexOf('.') + 1) + "." + methodName;
        if (!m.isStatic()) {
            return new Signature.Refused(new Diagnostic("TC-E3501", methodName + " is an instance method: a device function is a static method", where, Loc.UNKNOWN));
        }
        var d = m.descriptor();
        int close = d.indexOf(')');
        for (int i = 1; i < d.length(); i++) {
            char c = d.charAt(i);
            if (c == '[' && i < close && i + 1 < close && d.charAt(i + 1) == 'B') {
                i++; // a byte[] parameter: one string row, its UTF-8 bytes (a cudf::string_view)
                continue;
            }
            if (c == 'L' && nullAware && BOXES.contains(d.substring(i + 1, Math.max(i + 1, d.indexOf(';', i))))) {
                i = d.indexOf(';', i); // a boxed parameter or result of a null-aware device function: an SQL value that may be null
                continue;
            }
            if (c != ')' && "ZBCSIJFD".indexOf(c) < 0) {
                return new Signature.Refused(new Diagnostic("TC-E3501", methodName + d + " takes or returns an array, an object or void: a device function maps primitives (and byte[] strings)"
                        + (nullAware ? ", and boxes," : " (and, with --null-aware, boxes)") + " to a primitive", where, Loc.UNKNOWN));
            }
        }
        return new Signature.Accepted(d);
    }

    /**
     * One step of the IR pipeline: when it applies, what it does (diagnostics fail the compilation)
     * and the IR level it leaves, which the verifier checks after it ({@code verify=each}).
     */
    private record Step(String name, Predicate<TcCompiler> applies, java.util.function.Function<TcCompiler, List<Diagnostic>> run, Verifier.Stage leaves) {
    }

    /**
     * The IR pipeline, in order. Ordering rules: inlining first (later steps see one function);
     * specialisation before anything that needs constant bounds (tiles, reductions, the launch
     * domain); atomics, reductions and batch offsets before parallel-loop lowering, which consumes the
     * {@code parallel} loops they look at; local arrays after optimisation folds their lengths; ABI
     * legality once types and local-array sizes are final; ABI lowering last, after which the IR is
     * post-ABI.
     */
    private static final List<Step> PIPELINE = List.of(
            new Step("inline", c -> c.module != null && c.module.functions().size() > 1, c -> Inliner.run(c.module, c.function), Verifier.Stage.PRE_ABI),
            new Step("local-collections", c -> c.module != null, c -> LocalCollections.run(c.function), Verifier.Stage.PRE_ABI),
            // Before anything lowers what a device function may not use, so the refusal names it.
            new Step("device-function", c -> c.options.deviceFunction(), c -> c.deviceFunctionDescriptor == null
                    ? List.of(new Diagnostic("TC-E3501", "device-function output compiles a Java method, not IR text", "@" + c.function.name(), Loc.UNKNOWN))
                    : DeviceFunctionCheck.run(c.function, c.target), Verifier.Stage.PRE_ABI),
            new Step("specialise", c -> !c.facts.isEmpty(), TcCompiler::specialise, Verifier.Stage.PRE_ABI),
            // A vector collection, an image or a vector argument becomes the array it wraps, unless the driver passes the fields of objects.
            new Step("array-parameters", c -> c.target.dialect() == TargetCaps.Dialect.HLO && !c.keepsObjects, c -> {
                ArrayParameters.run(c.function);
                return List.of();
            }, Verifier.Stage.PRE_ABI),
            new Step("tiles", c -> TileTyping.usesTiles(c.function), TcCompiler::tiles, Verifier.Stage.PRE_ABI),
            new Step("atomics", c -> c.usesIntrinsic("tornado.atomic_int."), c -> AtomicSlots.run(c.function), Verifier.Stage.PRE_ABI),
            new Step("reduce", c -> c.facts.stream().anyMatch(f -> f instanceof ValueSpecialisation.Fact.Reduce),
                    TcCompiler::reduce, Verifier.Stage.PRE_ABI),
            new Step("batch", c -> c.batchOffset().isPresent(), c -> {
                BatchOffset.run(c.function, c.batchOffset().getAsLong());
                return List.of();
            }, Verifier.Stage.PRE_ABI),
            new Step("parallel", c -> true, TcCompiler::parallel, Verifier.Stage.PRE_ABI),
            new Step("optimize", c -> true, TcCompiler::optimize, Verifier.Stage.PRE_ABI),
            // Java's array bounds checks (-Dtornado.tc.bounds.check=true): after optimisation, which folds
            // lengths and leaves the loop bounds that prove most indices in range, and before local arrays
            // become pointers. Not for batches, whose indices the runtime offsets.
            new Step("bounds", c -> BoundsChecks.enabled() && !c.options.deviceFunction() && c.batchOffset().isEmpty() && !c.deviceLaunched
                    && !c.usesIntrinsic("tornado.device_launch") && BoundsChecks.appliesTo(c.function), c -> {
                BoundsChecks.run(c.function, ValueSpecialisation.knownLengths(c.facts), offsetParameters(c.facts));
                return List.of();
            }, Verifier.Stage.PRE_ABI),
            new Step("local-arrays", c -> LocalArrays.hasPending(c.function), c -> LocalArrays.run(c.function), Verifier.Stage.PRE_ABI),
            // Barriers and warp operations every thread must reach together: once @Parallel loops,
            // reductions and local arrays are lowered (their barriers included), before ABI lowering
            // drops the Java locations. Warnings only; the runtime decides whether they refuse the kernel.
            new Step("divergence", c -> DivergenceCheck.enabled() && DivergenceCheck.appliesTo(c.function), c -> {
                c.warnings.addAll(DivergenceCheck.run(c.function));
                return List.of();
            }, Verifier.Stage.PRE_ABI),
            new Step("legality", c -> true, c -> Legality.run(c.function, c.target), Verifier.Stage.PRE_ABI),
            new Step("abi", c -> true, TcCompiler::abi, Verifier.Stage.POST_ABI),
            new Step("optimize.post-abi", c -> true, c -> {
                PassManager.standard(Verifier.Stage.POST_ABI).verifyEach(c.options.verifyEach())
                        .observe((run, fn) -> TcTrace.current().ir("optimize.post-abi", run.pass(), run.changed(), run.nanos(), fn)).run(c.function);
                // After the passes, which rebuild instructions: loop increments that cannot overflow.
                new NoWrapInference().run(c.function);
                return List.of();
            }, Verifier.Stage.POST_ABI),
            // Last: GVN would merge the copies again. Only where FMA is allowed (tornado.enable.fma, and
            // not a strict-floating-point plan): on CUDA and HIP, whose compilers contract a*b+c by default, and on
            // OpenCL, built with -cl-mad-enable by default, where Intel's compiler fuses fewer than Graal's
            // explicit fma() did (juliaset on the UHD 770: 1.37x Graal's time without it).
            new Step("fma-remat", c -> c.options.fuseMultiplyAdd() && (cudaLike(c.target) || c.target.dialect() == TargetCaps.Dialect.OPENCL)
                    && FmaRematerialization.applies(c.function), c -> {
                new FmaRematerialization().run(c.function);
                return List.of();
            }, Verifier.Stage.POST_ABI),
            // Half sums, differences and products in half on targets with half arithmetic (CUDA sm_53+, HIP,
            // OpenCL with cl_khr_fp16): the same bits as Java's widen-compute-round, without the
            // conversions. -Dtornado.tc.native.half=false keeps the float path.
            new Step("native-half", c -> c.options.nativeHalf() && c.target.fp16() && (cudaLike(c.target) || c.target.dialect() == TargetCaps.Dialect.OPENCL)
                    && NativeHalfArithmetic.applies(c.function), c -> {
                new NativeHalfArithmetic().run(c.function);
                return List.of();
            }, Verifier.Stage.POST_ABI));

    /** Array parameters whose index the runtime offsets (device views, index offsets): not bounds-checked. */
    private static java.util.Set<Integer> offsetParameters(List<ValueSpecialisation.Fact> facts) {
        var offset = new java.util.HashSet<Integer>();
        for (int i = 0; i < facts.size(); i++) {
            if (facts.get(i) instanceof ValueSpecialisation.Fact.IndexOffset || facts.get(i) instanceof ValueSpecialisation.Fact.DeviceView) {
                offset.add(i);
            }
        }
        return offset;
    }

    /**
     * CUDA, or HIP: C++ compiled by a clang-like device compiler that contracts a * b + c by default
     * and rounds float division and square root correctly.
     */
    private static boolean cudaLike(TargetCaps target) {
        return target.dialect() == TargetCaps.Dialect.CUDA || target.dialect() == TargetCaps.Dialect.HIP;
    }

    /** Folds what the argument values made constant (loop bounds such as n + 1), so later steps see constants. */
    private List<Diagnostic> specialise() {
        // A device launch passes the child the lengths of the arrays it launches with (AbiLowering).
        readsLengths = function.blocks().stream().anyMatch(b -> b.insts().stream().anyMatch(i -> i.opcode() instanceof uk.ac.manchester.tornado.tc.ir.Opcode.ArrayLength
                || i.opcode() instanceof uk.ac.manchester.tornado.tc.ir.Opcode.Intrinsic(var name) && name.equals("tornado.device_launch")));
        ValueSpecialisation.run(function, facts);
        // Through inlined getters too: merging blocks removes the call's return argument.
        for (int round = 0; round < 4 && (new Canonicalizer().run(function) | new CfgSimplify().run(function)); round++) {
        }
        new DeadCodeElimination().run(function);
        return List.of();
    }

    private List<Diagnostic> abi() {
        var mode = options.deviceFunction() ? AbiLowering.Mode.DEVICE_FUNCTION : deviceLaunched ? AbiLowering.Mode.DEVICE_LAUNCHED : AbiLowering.Mode.KERNEL;
        var result = AbiLowering.lower(function, target, layouts(), ValueSpecialisation.knownLengths(facts), mode);
        lengthArguments = result.lengthArguments();
        return result.diagnostics();
    }

    private List<Diagnostic> tiles() {
        // Tile kernels declare non-aliasing arrays __restrict__ (the tile compiler then pipelines their
        // loads as it does for Babylon HAT's kernels, whose parameters are always __restrict__).
        // The fact counts the task's arguments; the attribute names the parameters, which survive the
        // removal of host-only ones (TileContext) before emission.
        facts.stream().filter(f -> f instanceof ValueSpecialisation.Fact.NoAlias).findFirst().ifPresent(f -> {
            var params = function.params();
            var names = ((ValueSpecialisation.Fact.NoAlias) f).parameters().stream().filter(i -> i < params.size()).map(i -> params.get(i).name()).filter(n -> n != null && !n.isEmpty())
                    .toList();
            if (names.size() >= 2) {
                function.addAttribute(new uk.ac.manchester.tornado.tc.ir.Attribute("noalias", uk.ac.manchester.tornado.tc.ir.Immediates.of("params", String.join(",", names))));
            }
        });
        return TileTyping.run(function);
    }

    private List<Diagnostic> parallel() {
        boolean hasParallelLoops = function.blocks().stream().anyMatch(b -> b.attributes().stream().anyMatch(a -> a.name().equals("parallel")));
        var problems = ParallelLoopLowering.run(function);
        if (!problems.isEmpty()) {
            return problems;
        }
        // With the task's arguments known, every @Parallel loop must give a launch domain: without
        // one the kernel would run on a single thread. A worker grid of the user's is the exception.
        boolean workerGrid = facts.stream().anyMatch(f -> f instanceof ValueSpecialisation.Fact.WorkerGrid);
        if (!facts.isEmpty() && !workerGrid && hasParallelLoops && ParallelLoopLowering.domain(function).isEmpty()) {
            return List.of(new Diagnostic("TC-E3103", "the bounds of the @Parallel loops are not compile-time constants after specialisation, so no launch domain can be derived", "", Loc.UNKNOWN));
        }
        return List.of();
    }

    private List<Diagnostic> reduce() {
        var reduced = facts.stream().map(f -> f instanceof ValueSpecialisation.Fact.Reduce).toList();
        return keepsObjects ? ReductionLowering.runAsLoop(function, reduced) : ReductionLowering.run(function, reduced, target.maxWorkGroupSize());
    }

    private List<Diagnostic> optimize() {
        var passes = (target.dialect() == TargetCaps.Dialect.HLO ? PassManager.withoutUnrolling(Verifier.Stage.PRE_ABI) : PassManager.standard(Verifier.Stage.PRE_ABI)).verifyEach(options.verifyEach());
        // Float Math written in double, in float where that is exact for this target (see FloatNarrowing).
        passes.add(new FloatNarrowing(cudaLike(target) || target.dialect() == TargetCaps.Dialect.HLO || !target.fp64())).add(new DeadCodeElimination());
        if (options.mathOptimizations()) {
            passes.add(new MathPeepholes()).add(new DeadCodeElimination());
        }
        passes.observe((run, fn) -> TcTrace.current().ir("optimize", run.pass(), run.changed(), run.nanos(), fn)).run(function);
        return List.of();
    }

    private boolean usesIntrinsic(String prefix) {
        return function.blocks().stream().flatMap(b -> b.insts().stream()).anyMatch(i -> i.opcode() instanceof uk.ac.manchester.tornado.tc.ir.Opcode.Intrinsic(var n) && n.startsWith(prefix));
    }

    private java.util.OptionalLong batchOffset() {
        return facts.stream().filter(f -> f instanceof ValueSpecialisation.Fact.IndexOffset).mapToLong(f -> ((ValueSpecialisation.Fact.IndexOffset) f).offset()).findFirst();
    }

    private List<ObjectLayout> layouts() {
        return facts.stream().filter(f -> f instanceof ValueSpecialisation.Fact.Instance).flatMap(f -> ((ValueSpecialisation.Fact.Instance) f).layouts().stream()).toList();
    }

    /** The verifier after step {@code name}; a failure names the step that broke the IR. */
    private void verify(String name, Verifier.Stage level) {
        var problems = Verifier.verify(function, level);
        if (!problems.isEmpty()) {
            throw new Failed(problems.stream().map(d -> new Diagnostic(d.code(), "after " + name + ": " + d.message(), d.where(), d.loc(), d.line())).toList());
        }
    }

    private Compilation run() {
        var event = new TcEvents.Compilation();
        event.begin();
        long start = System.nanoTime();
        String source = "";
        String entry = "";
        List<Diagnostic> diagnostics = List.of();
        boolean ok = true;
        try {
            stage("input", Kind.IR, () -> {
            }, () -> IrPrinter.print(function));
            check("verify.pre-abi", Verifier.Stage.PRE_ABI);
            boolean hlo = target.dialect() == TargetCaps.Dialect.HLO;
            for (var step : PIPELINE) {
                if (hlo && step.leaves() == Verifier.Stage.POST_ABI) {
                    // HLO has no pointers and no launch: HloEmitter reads the Java-level IR, once per grid.
                    break;
                }
                if (step.applies().test(this)) {
                    step(step);
                }
            }
            if (!options.verifyEach()) {
                check("verify.end", hlo ? Verifier.Stage.PRE_ABI : Verifier.Stage.POST_ABI);
            }
            if (hlo) {
                return finish(event, start, IrPrinter.print(function), CEmitter.entryName(function), List.copyOf(warnings), true);
            }
            var structured = new S.Kernel[1];
            stage("structure", Kind.STRUCTURED, () -> {
                try {
                    structured[0] = Structurizer.structure(function);
                } catch (Structurizer.StructuringException e) {
                    throw new Failed(List.of(new Diagnostic(e.code(), e.getMessage().substring(e.code().length() + 2), "@" + function.name(), Loc.UNKNOWN)));
                }
            }, () -> SPrinter.print(structured[0]));
            TcTrace.current().structured(function, structured[0]);
            var emitted = new CEmitter.Result[1];
            stage("emit", Kind.SOURCE, () -> {
                try {
                    emitted[0] = CEmitter.emit(structured[0], target, true, options.task(), options.fuseMultiplyAdd(), options.signedOverflowUndefined(),
                            deviceFunctionDescriptor == null ? null
                                    : new CEmitter.DeviceFunction(deviceFunctionDescriptor, options.deviceFunctionModes().nullAware(), options.deviceFunctionModes().errors()));
                } catch (CEmitter.EmitException e) {
                    throw new Failed(List.of(new Diagnostic(e.code(), e.getMessage().substring(e.code().length() + 2), "@" + function.name(), Loc.UNKNOWN)));
                }
            }, () -> emitted[0].source());
            TcTrace.current().emitted(function, emitted[0]);
            source = emitted[0].source();
            entry = emitted[0].entryName();
            this.emitted = emitted[0];
            diagnostics = List.copyOf(warnings);
        } catch (Failed f) {
            ok = false;
            var all = new ArrayList<>(f.diagnostics);
            all.addAll(warnings);
            diagnostics = List.copyOf(all);
        }
        return finish(event, start, source, entry, diagnostics, ok);
    }

    private Compilation finish(TcEvents.Compilation event, long start, String source, String entry, List<Diagnostic> diagnostics, boolean ok) {
        long nanos = System.nanoTime() - start;
        event.end();
        if (event.shouldCommit()) {
            event.function = function.name();
            event.target = target.dialect() + "/sm_" + target.computeCapability();
            event.succeeded = ok;
            event.sourceLines = (int) source.lines().count();
            event.diagnostic = diagnostics.isEmpty() ? "" : diagnostics.get(0).code() + ": " + diagnostics.get(0).message();
            event.commit();
        }
        return new Compilation(function.name(), target, ok, source, entry, List.copyOf(stages), diagnostics, nanos, ParallelLoopLowering.domain(function), AtomicSlots.info(function), readsLengths, ok ? lengthArguments : List.of());
    }

    private void check(String name, Verifier.Stage stage) {
        stage(name, Kind.NONE, () -> {
            var problems = Verifier.verify(function, stage);
            if (!problems.isEmpty()) {
                throw new Failed(problems);
            }
        }, () -> "");
    }

    /**
     * Runs one stage. Its text form is rendered only when a dump or report needs it: profiling showed
     * that printing the IR costs as much as a lowering.
     */
    private void stage(String name, Kind kind, Runnable work, Supplier<String> render) {
        var event = new TcEvents.Stage();
        event.begin();
        long start = System.nanoTime();
        try {
            work.run();
        } finally {
            event.end();
        }
        long nanos = System.nanoTime() - start;
        var wanted = kind != Kind.NONE && (options.htmlReport() || options.dumps(name)) && options.selects(function.name());
        var text = wanted ? render.get() : "";
        int size = function.blocks().stream().mapToInt(b -> b.insts().size()).sum();
        stages.add(new Stage(name, kind, text, nanos, size));
        if (kind == Kind.IR) {
            TcTrace.current().ir(name, null, true, nanos, function);
        }
        if (event.shouldCommit()) {
            event.function = function.name();
            event.stage = name;
            event.sizeAfter = size;
            event.commit();
        }
        if (wanted && options.dumps(name)) {
            dump(name, kind, text);
        }
    }

    private void dump(String name, Kind kind, String text) {
        var extension = switch (kind) {
            case IR -> "tcir";
            case STRUCTURED -> "tcs";
            case SOURCE -> target.dialect() == TargetCaps.Dialect.CUDA ? "cu" : target.dialect() == TargetCaps.Dialect.HIP ? "hip" : target.dialect() == TargetCaps.Dialect.HLO ? "tcir" : "c";
            case BYTECODE, NONE -> "txt";
        };
        try {
            var dir = Files.createDirectories(options.dumpDir());
            if (dumpStem == null) {
                var entry = CEmitter.entryName(function);
                int n = DUMPED.computeIfAbsent(dir.toAbsolutePath() + "/" + entry, k -> new AtomicInteger()).incrementAndGet();
                dumpStem = n == 1 ? entry : entry + "~" + n;
            }
            Files.writeString(dir.resolve(String.format("%s.%02d-%s.%s", dumpStem, stages.size(), name, extension)), text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
