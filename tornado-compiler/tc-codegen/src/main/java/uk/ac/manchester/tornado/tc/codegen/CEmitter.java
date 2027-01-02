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
package uk.ac.manchester.tornado.tc.codegen;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import uk.ac.manchester.tornado.tc.ir.AddressSpace;
import uk.ac.manchester.tornado.tc.ir.ApiTypes;
import uk.ac.manchester.tornado.tc.ir.Attribute;
import uk.ac.manchester.tornado.tc.ir.BlockArg;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.Loc;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Opcode.BinaryOp;
import uk.ac.manchester.tornado.tc.ir.Opcode.FloatPredicate;
import uk.ac.manchester.tornado.tc.ir.Opcode.IntPredicate;
import uk.ac.manchester.tornado.tc.ir.TileLibrary;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;
import uk.ac.manchester.tornado.tc.ir.Type.FloatType;
import uk.ac.manchester.tornado.tc.ir.Type.IntType;
import uk.ac.manchester.tornado.tc.ir.target.DynamicSharedMemory;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;
import uk.ac.manchester.tornado.tc.lower.S;
import uk.ac.manchester.tornado.tc.lower.Structurizer;

/**
 * Prints TC-S (post-ABI) as C-family source for a target dialect (path A of the architecture).
 *
 * <p>Readability rules: expressions use C precedence instead of full parenthesisation; a jump that C
 * can express structurally becomes {@code break;} or {@code continue;}, otherwise {@code goto}; a
 * loop whose body is a single test-and-exit becomes {@code while}. All locals are declared at the top
 * of the function, so a {@code goto} never skips an initialisation (required by CUDA C++).</p>
 *
 * <p>A dialect without {@code goto} (MSL) gets the same jumps through a flag: the jump sets
 * a flag ({@code tc_jump_}) to its number and breaks out of the innermost loop or switch, and after that
 * statement {@code if (tc_jump_ == k)} repeats the jump from there, until it is a plain {@code break}
 * or {@code continue} (which clears the flag). A labelled block that must be left from inside it
 * becomes {@code do { ... } while (false)}; the kernel is then emitted again with that block
 * wrapped.</p>
 *
 * <p>Java semantics: shift counts are masked, {@code >>>} shifts an unsigned value, float-to-integer
 * conversions saturate (the dialect names the conversion), and {@code Math.min/max} on floating
 * point use preamble helpers. Integer {@code + - *} wrap as in Java: they are computed in the unsigned
 * type and converted back ({@link #wrapsLikeJava}), except arithmetic TC marked {@code nsw} and, under
 * {@code tornado.tc.signed.overflow.undefined}, all of it, which print as plain C operators.</p>
 *
 * <p>Error codes: {@code TC-E4001} construct not supported by the target, {@code TC-E4002} unknown
 * intrinsic.</p>
 */
public final class CEmitter {

    /** Thrown when TC-S contains something the dialect cannot express. */
    public static final class EmitException extends RuntimeException {
        private final String code;

        EmitException(String code, String message) {
            super(code + ": " + message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /** Emitted source plus what the runtime needs to install it. */
    /**
     * An emitted function: the whole translation unit ({@code source}), and its parts for
     * {@link #link}: the {@code #include} lines, the helpers it uses (dependencies first), its
     * definition and its forward declaration.
     */
    /**
     * {@code bodyOrigins}: for each line of {@code definition} after its header, the structured
     * statement that printed it (null for declarations and closing braces), so tools can map the
     * emitted source back to IR instructions.
     */
    public record Result(String source, String entryName, List<String> includes, List<String> helpers, String definition, String declaration, List<S.Stmt> bodyOrigins) {

        /** The structured statement that printed line {@code line} (0-based) of {@code source}, if any. */
        public java.util.Optional<S.Stmt> origin(int line) {
            int start = (int) source.substring(0, source.length() - definition.length()).lines().count();
            int body = start + (int) definition.substring(0, definition.indexOf("{\n") + 2).lines().count();
            int k = line - body;
            return k >= 0 && k < bodyOrigins.size() ? java.util.Optional.ofNullable(bodyOrigins.get(k)) : java.util.Optional.empty();
        }
    }

    /** Prefix of a device-side kernel launch ({@code KernelContext.launch}): {@code <prefix><mode>.<Owner>.<method>}. */
    /** A kernel launch from the device ({@code KernelContext.launch}); immediates {@code callee} and {@code mode}. */
    public static final String DEVICE_LAUNCH = "tornado.device_launch";

    /** The TC function name of a kernel launched from the device ({@code Owner.method}): {@code Owner.method_dp}. */
    public static String deviceKernelName(String ownerDotMethod) {
        return ownerDotMethod + "_dp";
    }

    /** The attribute marking a kernel launched from the device, set where it is renamed ({@link #markDeviceLaunched}). */
    public static final String DEVICE_LAUNCHED = "device_launched";

    /** Marks {@code kernel} as launched from the device: renamed with {@link #deviceKernelName} and tagged. */
    public static void markDeviceLaunched(Function kernel, String ownerDotMethod) {
        kernel.rename(deviceKernelName(ownerDotMethod));
        kernel.addAttribute(Attribute.of(DEVICE_LAUNCHED));
    }

    /** True for a kernel {@link #markDeviceLaunched} tagged, whatever its name (a host task may end in {@code _dp}). */
    public static boolean isDeviceLaunched(Function f) {
        return f.attributes().stream().anyMatch(a -> a.name().equals(DEVICE_LAUNCHED));
    }

    /** Its entry point, as {@link #entryName} spells that function name: {@code Owner_method_dp}. */
    public static String deviceKernelEntry(String ownerDotMethod) {
        return symbol(deviceKernelName(ownerDotMethod));
    }

    /**
     * One translation unit holding {@code main} and the kernels it launches from the device: shared
     * includes and helpers once, then forward declarations (launches may form cycles), then the
     * device-launched kernels and finally {@code main}.
     */
    public static String link(Result main, List<Result> launched, TargetCaps target) {
        if (launched.isEmpty()) {
            return main.source();
        }
        var all = new ArrayList<Result>(launched);
        all.add(main);
        var includes = new LinkedHashSet<String>();
        var helperNames = new LinkedHashSet<String>();
        for (var r : all) {
            includes.addAll(r.includes());
            helperNames.addAll(r.helpers());
        }
        var source = new StringBuilder();
        includes.forEach(i -> source.append(i).append('\n'));
        if (!includes.isEmpty()) {
            source.append('\n');
        }
        helperNames.forEach(h -> source.append(Helpers.source(h, target.dialect())).append('\n'));
        for (var r : launched) {
            source.append(r.declaration());
        }
        source.append('\n');
        for (var r : all) {
            source.append(r.definition()).append(r == main ? "" : "\n");
        }
        return source.toString();
    }

    // C precedence levels (higher binds tighter).
    private static final int ATOM = 16, UNARY = 15, MUL = 13, ADD = 12, SHIFT = 11, REL = 10, EQ = 9, BAND = 8, BXOR = 7, BOR = 6, LAND = 5, LOR = 4, COND = 3;

    private record R(String text, int prec) {
    }

    private sealed interface Frame {
    }

    /**
     * {@code continueTargets}: labelled blocks that end just before the loop's latch, so leaving them is {@code continue}.
     * {@code flagged}: jumps (without goto) that leave the loop through the jump flag.
     */
    private record LoopFrame(String label, Set<String> breakTargets, Set<String> continueTargets, List<FlagJump> flagged) implements Frame {
    }

    private record SwitchFrame(Set<String> breakTargets, List<FlagJump> flagged) implements Frame {
    }

    /** A labelled block printed as {@code do { ... } while (false)} so that a jump can leave it (no goto). */
    private record BlockFrame(Set<String> breakTargets, List<FlagJump> flagged) implements Frame {
    }

    /** A labelled block without a C statement of its own; the place a jump to {@code label} lands. */
    private record LabelFrame(String label) implements Frame {
    }

    /** A jump on its way out through the jump flag, numbered {@code id}. */
    private record FlagJump(int id, String label, boolean isBreak) {
    }

    private final TargetCaps target;
    private final boolean lineComments;
    /**
     * Print int and long arithmetic as plain C (as Graal did): faster where the driver compiler exploits it, wrong
     * where Java code relies on wrapping.
     */
    private final boolean signedOverflowUndefined;
    private final StringBuilder out = new StringBuilder();
    /** The statement each line of {@code out} belongs to (see {@link Result#bodyOrigins}). */
    private final List<S.Stmt> origins = new ArrayList<>();
    private S.Stmt current;
    private final Deque<Frame> frames = new ArrayDeque<>();
    private final Set<String> neededLabels = new HashSet<>();
    private final Set<String> helpers = new LinkedHashSet<>();
    private final Map<S.Var, String> names = new IdentityHashMap<>();
    private final Map<S.Alloca, String> allocaNames = new IdentityHashMap<>();
    /** Read-only tables of constants ({@code tc.table}), each declared once at the top of the function. */
    private final Map<Inst, String> tableNames = new IdentityHashMap<>();
    private Map<S.Var, Type> elementTypes = Map.of();
    /** Kernel parameters declared with their element type in the signature ({@code float *a}): no alias. */
    private final Set<S.Var> typedParameters = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    private final CDialect dialect;
    private final Set<CDialect.Feature> features = java.util.EnumSet.noneOf(CDialect.Feature.class);
    private final String task;

    /**
     * In the label of every device launch, after the task id: the only place the task id reaches the
     * source (a compilation without it can serve any task).
     */
    public static final String DEVICE_LAUNCH_LABEL = " (device launch, ";
    /** Labelled blocks to print as {@code do { ... } while (false)} (dialects without goto). */
    private final Set<String> wrapped;
    /** Labelled blocks found to need wrapping; non-empty means emit again. */
    private final Set<String> toWrap = new HashSet<>();
    private String jumpFlag;
    /** Device-function output (null for a kernel): see {@link DeviceFunction}. */
    private final DeviceFunction deviceFunction;

    /** The C type of a device function's string-row ({@code byte[]}) parameter. */
    static final String STRING_VIEW = "cudf::string_view";

    /** DeviceFunctionCheck's intrinsic for a string row's byte length. */
    private static final String STRING_LENGTH = "tornado.devfn.string_length";

    /** A device function's string rows: each {@code byte[]} parameter, to the name of its length. */
    private final Map<S.Var, String> stringRows = new HashMap<>();

    /** The declarations that open a device function with string rows: each row's bytes and length. */
    private final List<String> stringRowLines = new ArrayList<>();
    /** The device function's last statement when it is its return (printed without {@code return;}). */
    private S.Stmt finalReturn;
    /** The device function's result pointer parameter. */
    private static final String OUT = "out";
    /** Intrinsics that read a local array 16 bytes at a time: the array must be 16-byte aligned. */
    private static final Set<String> WIDE_LOCAL_ACCESS = Set.of("tornado.local.load_float4");

    /** The local allocations a 16-byte access reads, following pointer SSA values to their roots. */
    private static Set<Inst> wideLocalAccesses(Function f) {
        Set<Inst> wide = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        boolean[] unresolved = { false };
        for (var block : f.blocks()) {
            for (var inst : block.insts()) {
                if (inst.opcode() instanceof Opcode.Intrinsic(var name) && WIDE_LOCAL_ACCESS.contains(name) && inst.operandCount() > 0) {
                    collectWideLocalRoots(f, inst.operand(0), wide, unresolved);
                }
            }
        }
        // Unknown pointer-producing operations must not silently drop alignment. Aligning the
        // remaining local arrays is safe and preserves the pre-optimization behavior.
        if (unresolved[0]) {
            for (var block : f.blocks()) {
                for (var inst : block.insts()) {
                    if (inst.opcode() instanceof Opcode.Alloca(var space, _, _) && space == AddressSpace.SHARED) {
                        wide.add(inst);
                    }
                }
            }
        }
        return wide;
    }

    private static void collectWideLocalRoots(Function f, Value pointer, Set<Inst> wide, boolean[] unresolved) {
        Deque<Value> pending = new ArrayDeque<>();
        Set<Value> visited = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        pending.add(pointer);
        while (!pending.isEmpty()) {
            Value value = pending.removeFirst();
            if (!visited.add(value)) {
                continue;
            }
            if (value instanceof BlockArg arg) {
                boolean hasIncoming = false;
                int index = arg.index();
                for (var source : f.blocks()) {
                    var terminator = source.terminator().orElse(null);
                    if (terminator == null) {
                        continue;
                    }
                    for (var successor : terminator.successors()) {
                        if (successor.target() == arg.block() && index < successor.args().size()) {
                            pending.addLast(successor.args().get(index));
                            hasIncoming = true;
                        }
                    }
                }
                if (!hasIncoming) {
                    unresolved[0] = true;
                }
            } else if (value instanceof Inst inst) {
                if (inst.opcode() instanceof Opcode.Alloca(var space, _, _) && space == AddressSpace.SHARED) {
                    wide.add(inst);
                } else if (inst.opcode() instanceof Opcode.PointerOffset || inst.opcode() instanceof Opcode.PointerIndex) {
                    pending.addLast(inst.operand(0));
                } else if (inst.opcode() instanceof Opcode.Select) {
                    pending.addLast(inst.operand(1));
                    pending.addLast(inst.operand(2));
                } else {
                    unresolved[0] = true;
                }
            } else {
                unresolved[0] = true;
            }
        }
    }

    /** The index of the loops that zero private arrays allocated inside the kernel's control flow. */
    private String zeroIndex;
    private int flagJumps;

    private CEmitter(TargetCaps target, boolean lineComments, String task, Set<String> wrapped, boolean signedOverflowUndefined, DeviceFunction deviceFunction) {
        this.dialect = CDialect.of(target.dialect());
        this.target = target;
        this.lineComments = lineComments;
        this.task = task;
        this.wrapped = wrapped;
        this.signedOverflowUndefined = signedOverflowUndefined;
        this.deviceFunction = deviceFunction;
    }

    /**
     * Emit a CUDA {@code __device__} function for a host library to call once per row, instead of a
     * kernel: {@code __device__ void f(R *out, A0 in0, ...)}, the shape {@code cudf::transform} calls
     * (output pointers first, then the row's input values; its JIT renames the first function of the
     * source). {@code descriptor} is the Java method's JVM descriptor, whose parameter and return types
     * are all primitive: they name the C types of the signature, as narrow as the Java types
     * ({@code byte} is {@code signed char}, {@code char} {@code unsigned short}), so that the out
     * pointer matches the output column's element type.
     *
     * <p>
     * Everything is in the one function, because the library takes the first {@code (} of the source
     * to be its parameter list: helpers become lambdas at the top of the body, and includes may only
     * be lines without a parenthesis. On a strict-floating-point compilation, float and double
     * multiplications are {@code __fmul_rn} and {@code __dmul_rn}, which the CUDA compiler never
     * contracts into an fma, since the library compiles the function with flags of its own.
     */
    public record DeviceFunction(String descriptor, boolean nullAware, boolean errors) {
        /** Neither null-aware nor reporting errors. */
        public DeviceFunction(String descriptor) {
            this(descriptor, false, false);
        }

        /**
         * Whether the function returns an error code: {@code int}, 0 for success, else a cudf::errc
         * (1 OVERFLOW, 2 DIVISION_BY_ZERO; 3, a null unboxed, past its last, which cudf reports as
         * UNKNOWN_ERROR). cudf's kernel takes either a void or an int result.
         */
        public boolean returnsError() {
            return nullAware || errors;
        }
    }

    public static Result emit(S.Kernel kernel, TargetCaps target) {
        return emit(kernel, target, true);
    }

    public static Result emit(S.Kernel kernel, TargetCaps target, boolean lineComments) {
        return emit(kernel, target, lineComments, "?");
    }

    /** {@code task}: the runtime's task id, printed by device-launch reports. */
    public static Result emit(S.Kernel kernel, TargetCaps target, boolean lineComments, String task) {
        return emit(kernel, target, lineComments, task, true);
    }

    /**
     * As above; {@code contract} false for a strict-floating-point plan: Java does not fuse a * b + c,
     * and OpenCL C lets the compiler contract unless the kernel says otherwise.
     */
    public static Result emit(S.Kernel kernel, TargetCaps target, boolean lineComments, String task, boolean contract) {
        return emit(kernel, target, lineComments, task, contract, false, null);
    }

    /**
     * As above; {@code signedOverflowUndefined} prints int and long arithmetic as plain C instead of wrapping as
     * Java does.
     */
    public static Result emit(S.Kernel kernel, TargetCaps target, boolean lineComments, String task, boolean contract, boolean signedOverflowUndefined) {
        return emit(kernel, target, lineComments, task, contract, signedOverflowUndefined, null);
    }

    /** As above; a non-null {@code deviceFunction} emits a device function instead of a kernel ({@link DeviceFunction}). */
    public static Result emit(S.Kernel kernel, TargetCaps target, boolean lineComments, String task, boolean contract, DeviceFunction deviceFunction) {
        return emit(kernel, target, lineComments, task, contract, false, deviceFunction);
    }

    /** As above, with both choices. */
    public static Result emit(S.Kernel kernel, TargetCaps target, boolean lineComments, String task, boolean contract, boolean signedOverflowUndefined,
            DeviceFunction deviceFunction) {
        var wrapped = new HashSet<String>();
        while (true) {
            var emitter = new CEmitter(target, lineComments, task, Set.copyOf(wrapped), signedOverflowUndefined, deviceFunction);
            if (!contract) {
                emitter.features.add(CDialect.Feature.NO_CONTRACT);
            }
            var result = emitter.kernel(kernel);
            if (emitter.toWrap.isEmpty() || !wrapped.addAll(emitter.toWrap)) {
                return result;
            }
        }
    }

    /** The entry-point name for a TC function name ({@link #symbol}). */
    public static String entryName(Function function) {
        return symbol(function.name());
    }

    /**
     * A C identifier for a TC function name ({@code Class.method}): the dot becomes {@code _}; any other
     * character outside {@code [A-Za-z0-9_]} ({@code $} of a nested class, a non-ASCII letter) becomes
     * {@code _} and adds a suffix from the name's hash, so names that differ only there stay apart
     * ({@code A$B.m} and {@code A_B.m}). Plain names are unchanged.
     */
    public static String symbol(String name) {
        var sb = new StringBuilder(name.length() + 9);
        boolean mangled = false;
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch == '.') {
                sb.append('_');
            } else if (ch < 128 && (Character.isLetterOrDigit(ch) || ch == '_')) {
                sb.append(ch);
            } else {
                sb.append('_');
                mangled = true;
            }
        }
        if (mangled) {
            sb.append('_').append(String.format("%08x", name.hashCode()));
        }
        return sb.length() > 0 && Character.isDigit(sb.charAt(0)) ? "k" + sb : sb.toString();
    }

    // ---------------------------------------------------------------- kernel

    private Result kernel(S.Kernel k) {
        elementTypes = k.elementTypes();
        typedParameters.clear();
        if (deviceFunction != null && k.params().stream().anyMatch(elementTypes::containsKey)) {
            // A device function's parameters keep the types its descriptor gives them.
            elementTypes = new HashMap<>(elementTypes);
            k.params().forEach(elementTypes::remove);
        }
        var used = new HashSet<String>();
        if (deviceFunction != null) {
            used.add(OUT); // the result pointer's name, taken first so that no parameter gets it
        }
        k.params().forEach(v -> names.put(v, cIdentifier(v.name(), used)));
        k.locals().forEach(v -> names.put(v, cIdentifier(v.name(), used)));
        k.allocas().forEach(a -> allocaNames.put(a, cIdentifier(a.name(), used)));
        jumpFlag = cIdentifier("tc_jump", used);
        zeroIndex = cIdentifier("tc_z", used);

        var f = k.source();
        var entry = entryName(f);
        var header = new StringBuilder();
        var tiles = f.blocks().stream().flatMap(b -> b.insts().stream()).anyMatch(i -> i.opcode() instanceof Opcode.Intrinsic(var n) && n.startsWith("tile."));
        tileKernel = tiles;
        if (tiles) {
            tileFeatures(f);
        }
        if (deviceFunction != null) {
            if (tiles) {
                throw new EmitException("TC-E3503", "a device function cannot use tiles");
            }
            var java = deviceFunctionTypes(deviceFunction.descriptor());
            var tokens = deviceFunctionTokens(deviceFunction.descriptor());
            boolean nullAware = deviceFunction.nullAware();
            int irParams = tokens.stream().skip(1).mapToInt(t -> t.startsWith("L") ? 2 : 1).sum();
            if (irParams != k.params().size()) {
                throw new EmitException("TC-E3503", "the device function has " + k.params().size() + " parameters where " + deviceFunction.descriptor() + " has " + irParams);
            }
            // null-aware: a null primitive or string argument makes the result null (Spark's rule for a
            // primitive argument); the function has ended, so nothing else runs.
            var nullResult = "{ *" + OUT + " = cuda::std::nullopt; return 0; }";
            header.append("__device__ ").append(deviceFunction.returnsError() ? "int " : "void ").append(entry).append('(');
            header.append(nullAware ? optional(java.get(0)) : java.get(0)).append(" *").append(OUT);
            int p = 0;
            for (int i = 1; i < tokens.size(); i++) {
                var param = k.params().get(p++);
                var name = names.get(param);
                if (tokens.get(i).startsWith("L")) {
                    // A box: one optional argument, given to the body as its validity and value parameters.
                    var value = k.params().get(p++);
                    var argument = cIdentifier(names.get(value) + "_opt", used);
                    header.append(", ").append(optional(java.get(i))).append(' ').append(argument);
                    stringRowLines.add(declaration(param.type(), name) + " = " + argument + ".has_value() ? 1 : 0;");
                    stringRowLines.add(declaration(value.type(), names.get(value)) + " = " + argument + ".has_value() ? (" + typeName(value.type()) + ") *" + argument + " : 0;");
                } else if (java.get(i).equals(STRING_VIEW)) {
                    // A string row: the view is the parameter; its bytes and length are named for the body.
                    var view = cIdentifier(name + "_sv", used);
                    var length = cIdentifier(name + "_len", used);
                    stringRows.put(param, length);
                    if (nullAware) {
                        var argument = cIdentifier(name + "_opt", used);
                        header.append(", ").append(optional(STRING_VIEW)).append(' ').append(argument);
                        stringRowLines.add("if (!" + argument + ".has_value()) " + nullResult);
                        stringRowLines.add(STRING_VIEW + " " + view + " = *" + argument + ";");
                    } else {
                        header.append(", ").append(STRING_VIEW).append(' ').append(view);
                    }
                    // const: the row is the caller's strings column. DeviceFunctionCheck refuses a store into
                    // it; const makes the C++ compiler refuse one too, should the IR check ever miss it
                    // (stores through a device function's pointers are printed with reinterpret_cast, which
                    // cannot cast const away).
                    stringRowLines.add("const " + declaration(param.type(), name) + " = (const " + typeName(param.type()) + ") " + view + ".data();");
                    stringRowLines.add("const int " + length + " = (int) " + view + ".size_bytes();");
                } else if (nullAware) {
                    var argument = cIdentifier(name + "_opt", used);
                    header.append(", ").append(optional(java.get(i))).append(' ').append(argument);
                    stringRowLines.add("if (!" + argument + ".has_value()) " + nullResult);
                    stringRowLines.add(java.get(i) + " " + name + " = *" + argument + ";");
                } else {
                    header.append(", ").append(java.get(i)).append(' ').append(name);
                }
            }
        } else if (f.kind() == Function.Kind.KERNEL) {
            var prefix = dialect.kernelPrefix(tiles);
            if (tiles) {
                // Kernel-wide CUDA Tile hints go between the linkage and __tile_global__.
                var hints = TileSpellings.kernelHints(f);
                if (!hints.isEmpty()) {
                    prefix = prefix.replace("extern \"C\" ", "extern \"C\" " + hints + " ");
                }
            }
            header.append(prefix).append(entry).append('(').append(dialect.abiParameters());
            int index = dialect.abiParameterCount();
            var noAlias = dialect.restrictQualifier().isEmpty() ? java.util.Set.<String>of() : NoAliasParameters.of(f, tiles);
            // A kernel launched from the device keeps byte array parameters: its parent passes an array
            // as bytes, because a launch argument is not an element access and leaves the parent's
            // parameter untyped.
            boolean launchedFromDevice = isDeviceLaunched(f);
            // By position: names.get(p), and p's own name, can differ from the name in the function.
            var original = f.params();
            for (int i = 0; i < k.params().size(); i++) {
                var p = k.params().get(i);
                // An array read as elements of one type is declared with that type: `float *a`.
                var element = launchedFromDevice ? null : elementTypes.get(p);
                var declaration = element != null ? dataPointer(p, element) + names.get(p) : declaration(p.type(), names.get(p));
                if (element != null) {
                    typedParameters.add(p);
                }
                if (noAlias.contains(original.get(i).name()) && p.type() instanceof Type.PointerType) {
                    declaration = NoAliasParameters.restrict(declaration, names.get(p), dialect.restrictQualifier());
                }
                header.append(", ").append(dialect.kernelParameter(p.type(), declaration, names.get(p), index++));
            }
            header.append(dialect.trailingKernelParameters(index));
        } else {
            header.append(dialect.functionPrefix()).append(typeName(f.returnType())).append(' ').append(entry).append('(');
            header.append(k.params().stream().map(p -> declaration(p.type(), names.get(p))).collect(Collectors.joining(", ")));
        }
        header.append(")\n{\n");

        stringRowLines.forEach(l -> line(1, l));
        // Elsewhere an array parameter is declared as bytes; one read as elements of a single type is
        // typed once, as `float *a_data = (float *) a;`, and the body indexes that.
        for (var p : k.params()) {
            var element = elementTypes.get(p);
            if (element != null && !typedParameters.contains(p)) {
                var data = cIdentifier(names.get(p) + "_data", used);
                line(1, dataPointer(p, element) + data + " = (" + dataPointer(p, element) + ") " + names.get(p) + ";");
                names.put(p, data);
            }
        }
        var dynamicShared = f.kind() == Function.Kind.KERNEL && !isDeviceLaunched(f) ? dynamicSharedLayout(k) : null;
        if (dynamicShared != null) {
            line(1, dynamicShared.declaration());
            line(1, DynamicSharedMemory.annotation(entry, dynamicShared.bytes()));
        }
        var wideLocal = wideLocalAccesses(f);
        for (var alloca : k.allocas()) {
            var a = alloca.kind();
            if (dynamicShared != null && dynamicShared.offsets().containsKey(alloca)) {
                line(1, dialect.dynamicSharedArray(typeName(a.element()), allocaNames.get(alloca), DynamicSharedMemory.BUFFER_NAME, dynamicShared.offsets().get(alloca)));
                continue;
            }
            // Java zero-fills `new T[n]` (private arrays); KernelContext local arrays start undefined, as on Graal.
            // An allocation outside the entry block is zeroed where it runs (S.ZeroFill), every time: zeroing
            // its declaration too would only cost every thread the stores up front (FdLibm's 20-element
            // arrays for sin's rare huge arguments cost 3x the whole function that way).
            var init = a.space() == AddressSpace.PRIVATE && f.entry().insts().stream().anyMatch(i -> i == alloca.inst()) ? " = {}" : "";
            line(1, dialect.arrayQualifier(a.space()) + typeName(a.element()) + " " + allocaNames.get(alloca) + "[" + a.count() + "]" + dialect.arrayAlignment(a.space(), wideLocal.contains(alloca.inst())) + init + ";");
        }
        for (var block : f.blocks()) {
            for (var inst : block.insts()) {
                if (inst.opcode() instanceof Opcode.Intrinsic(var n) && n.equals(TABLE)) {
                    var qualifier = dialect.tableQualifier().orElseThrow(() -> unsupported(inst, "constant tables, which Java-exact math needs, are not supported on " + target.dialect() + " yet"));
                    var name = cIdentifier("tc_table", used);
                    tableNames.put(inst, name);
                    var element = tableElement(inst.immediates().requireString("elem"));
                    line(1, qualifier + typeName(element) + " " + name + "[" + inst.immediates().requireInt("count") + "] = { " + tableValues(element, inst.immediates().requireString("values"))
                            + " };");
                }
            }
        }
        // Locals of one type share a declaration (`float x, v;`, `float *a_data, *b_data;`), in first-use order.
        var groups = new java.util.LinkedHashMap<String, List<String>>();
        for (var v : k.locals()) {
            if (v.type() instanceof Type.TileType t && t.view() || v.type().equals(ApiTypes.TILE_RESULTS)) {
                continue; // a view's (or routine results') C++ type cannot be named: `auto` at its definition
            }
            var d = declarator(v);
            // Pointers and scalars of one base type get separate lines: `float x, v;` and `float *a_data, *b_data;`.
            groups.computeIfAbsent(d.base() + (d.pointer() ? " *" : ""), x -> new ArrayList<>()).add((d.pointer() ? "*" : "") + d.name());
        }
        groups.forEach((key, declarators) -> {
            var base = key.endsWith(" *") ? key.substring(0, key.length() - 2) : key;
            var current = new StringBuilder();
            for (var d : declarators) {
                if (current.length() > 0 && base.length() + current.length() + d.length() > 96) {
                    line(1, base + " " + current + ";");
                    current.setLength(0);
                }
                current.append(current.length() > 0 ? ", " : "").append(d);
            }
            line(1, base + " " + current + ";");
        });
        var body = k.body();
        if (f.returnType() instanceof Type.VoidType && !body.isEmpty() && body.get(body.size() - 1) instanceof S.Return(var value) && value.isEmpty()) {
            body = body.subList(0, body.size() - 1); // a void function ends anyway
        }
        if (deviceFunction != null && !body.isEmpty() && body.get(body.size() - 1) instanceof S.Return) {
            finalReturn = body.get(body.size() - 1); // stores the result and ends anyway: no `return;` after it
        }
        int declarations = out.length();
        int declarationLines = origins.size();
        statements(body, Set.of(), 1);
        if (flagJumps > 0) {
            out.insert(declarations, "  int " + jumpFlag + " = 0;\n");
            origins.add(declarationLines, null);
        }
        out.append("}\n");

        var emitted = out.toString();
        if (deviceFunction != null) {
            return deviceFunctionResult(header.toString(), emitted, entry);
        }
        var source = new StringBuilder();
        var includes = dialect.preamble(features);
        includes.forEach(i -> source.append(i).append('\n'));
        if (!includes.isEmpty()) {
            source.append('\n');
        }
        // Each helper once, in first-use order.
        for (var helper : helpers) {
            source.append(Helpers.source(helper, target.dialect())).append('\n');
        }
        var definition = header + emitted;
        source.append(definition);
        var declaration = header.substring(0, header.length() - "\n{\n".length()) + ";\n";
        return new Result(source.toString(), entry, List.copyOf(includes), List.copyOf(helpers), definition, declaration, java.util.Collections.unmodifiableList(new ArrayList<>(origins)));
    }

    // ---------------------------------------------------------------- device function

    /** The C types of a device function's signature: the result first, then each parameter. */
    static List<String> deviceFunctionTypes(String descriptor) {
        return deviceFunctionTokens(descriptor).stream().map(t -> t.equals("[B") ? STRING_VIEW : t.startsWith("L") ? BOX_TYPES.get(t) : deviceFunctionType(t.charAt(0), descriptor)).toList();
    }

    /** The descriptor's types, the result first: a primitive's letter, {@code [B} or a box's {@code Ljava/lang/Integer;}. */
    static List<String> deviceFunctionTokens(String descriptor) {
        var tokens = new ArrayList<String>();
        int close = descriptor.indexOf(')');
        tokens.add(token(descriptor, close + 1));
        for (int i = 1; i < close;) {
            var t = token(descriptor, i);
            tokens.add(t);
            i += t.length();
        }
        return tokens;
    }

    private static String token(String descriptor, int i) {
        char c = descriptor.charAt(i);
        if (c == '[' && i + 1 < descriptor.length() && descriptor.charAt(i + 1) == 'B') {
            return "[B"; // one row of a strings column, its UTF-8 bytes
        }
        if (c == 'L') {
            var box = descriptor.substring(i, descriptor.indexOf(';', i) + 1);
            if (!BOX_TYPES.containsKey(box)) {
                throw new EmitException("TC-E3501", "a device function takes and returns primitives, byte[] strings and, when null-aware, boxes: not " + box);
            }
            return box;
        }
        return String.valueOf(c);
    }

    /** The C type of each box a null-aware device function takes or returns (its column's element type). */
    private static final java.util.Map<String, String> BOX_TYPES = java.util.Map.of("Ljava/lang/Integer;", "int", "Ljava/lang/Long;", "long long", "Ljava/lang/Short;", "short",
            "Ljava/lang/Byte;", "signed char", "Ljava/lang/Character;", "unsigned short", "Ljava/lang/Boolean;", "bool", "Ljava/lang/Float;", "float", "Ljava/lang/Double;", "double");

    private static String optional(String type) {
        return "cuda::std::optional<" + type + ">";
    }

    private static String deviceFunctionType(char c, String descriptor) {
        return switch (c) {
            case 'Z' -> "bool";
            case 'B' -> "signed char";
            case 'C' -> "unsigned short";
            case 'S' -> "short";
            case 'I' -> "int";
            case 'J' -> "long long";
            case 'F' -> "float";
            case 'D' -> "double";
            default -> throw new EmitException("TC-E3501", "a device function takes and returns primitives only, not " + descriptor);
        };
    }

    /** A C helper, {@code __device__ static inline T name(params) { body }}: its result type, name, parameters and body. */
    private static final Pattern HELPER = Pattern
            .compile("\\s*__device__\\s+static\\s+inline\\s+([A-Za-z_][A-Za-z0-9_ ]*?)\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\(([^)]*)\\)\\s*\\{(.*)\\}\\s*", Pattern.DOTALL);

    /**
     * The device function as one translation unit (see {@link DeviceFunction}): the includes the
     * dialect needs (each a line without a parenthesis), then the function, with the helpers it uses
     * as lambdas at the top of its body, dependencies first.
     */
    private Result deviceFunctionResult(String header, String body, String entry) {
        var includes = new ArrayList<>(dialect.preamble(features));
        if (deviceFunction.nullAware()) {
            includes.add("#include <cuda/std/optional>");
        }
        for (var include : includes) {
            if (include.indexOf('(') >= 0) {
                throw new EmitException("TC-E3503", "a device function cannot have a preamble with declarations: " + include.lines().findFirst().orElse(include));
            }
        }
        var lambdas = new StringBuilder();
        for (var m : helperLambdas()) {
            lambdas.append("  auto ").append(m.group(2)).append(" = [&](").append(m.group(3).strip()).append(") -> ").append(m.group(1).strip()).append(" {\n");
            m.group(4).strip().lines().forEach(l -> lambdas.append("    ").append(l.strip()).append('\n'));
            lambdas.append("  };\n");
        }
        var definition = header + lambdas + body;
        var source = new StringBuilder();
        includes.forEach(i -> source.append(i).append('\n'));
        source.append(definition);
        var declaration = header.substring(0, header.length() - "\n{\n".length()) + ";\n";
        // bodyOrigins: one entry per line after the header; the lambdas print no statement.
        var lineOrigins = new ArrayList<S.Stmt>();
        lambdas.toString().lines().forEach(l -> lineOrigins.add(null));
        lineOrigins.addAll(origins);
        return new Result(source.toString(), entry, List.copyOf(includes), List.of(), definition, declaration, java.util.Collections.unmodifiableList(lineOrigins));
    }

    /**
     * The helpers the function uses, parsed, in an order in which each comes after every helper its body
     * calls. A C++ lambda can only name what is declared above it, unlike a function at file scope, so
     * insertion order is not enough once a helper calls another one.
     */
    private List<java.util.regex.MatchResult> helperLambdas() {
        var parsed = new java.util.LinkedHashMap<String, java.util.regex.MatchResult>();
        for (var helper : helpers) {
            var m = HELPER.matcher(Helpers.source(helper, target.dialect()));
            if (!m.matches()) {
                throw new EmitException("TC-E3503", "helper " + helper + " cannot be written as a lambda in a device function");
            }
            parsed.put(m.group(2), m.toMatchResult());
        }
        var ordered = new ArrayList<java.util.regex.MatchResult>();
        var placed = new HashSet<String>();
        while (ordered.size() < parsed.size()) {
            boolean progress = false;
            for (var entry : parsed.entrySet()) {
                if (placed.contains(entry.getKey())) {
                    continue;
                }
                var body = entry.getValue().group(4);
                boolean ready = parsed.keySet().stream().allMatch(other -> other.equals(entry.getKey()) || placed.contains(other) || !calls(body, other));
                if (ready) {
                    ordered.add(entry.getValue());
                    placed.add(entry.getKey());
                    progress = true;
                }
            }
            if (!progress) {
                throw new EmitException("TC-E3503", "helpers " + parsed.keySet() + " call each other in a cycle: they cannot be lambdas in a device function");
            }
        }
        return ordered;
    }

    /** Whether C source {@code body} calls {@code name}: the identifier followed by {@code (}. */
    private static boolean calls(String body, String name) {
        return Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(name) + "\\s*\\(").matcher(body).find();
    }

    // ---------------------------------------------------------------- statements

    /** {@code fallthrough}: labels whose position is reached by falling off the end of {@code body}. */
    private void statements(List<S.Stmt> body, Set<String> fallthrough, int depth) {
        for (int i = 0; i < body.size(); i++) {
            statement(body.get(i), i == body.size() - 1 ? fallthrough : Set.of(), depth);
            if (failsAlways(body.get(i))) {
                return; // the device function has returned its error code: what follows never runs
            }
        }
    }

    /** The two lanes of {@code make_T2(a, b)} as printed, or empty for any other expression. */
    private static java.util.Optional<List<String>> madeLanes(String text) {
        int open = text.indexOf('(');
        if (!text.startsWith("make_") || open < 0 || !text.endsWith(")") || !text.substring(5, open).matches("[a-z]+2")) {
            return java.util.Optional.empty();
        }
        var lanes = new ArrayList<String>();
        int depth = 0;
        int start = open + 1;
        for (int i = open + 1; i < text.length() - 1; i++) {
            char c = text.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                if (--depth < 0) {
                    return java.util.Optional.empty(); // the first ( does not close at the end
                }
            } else if (c == ',' && depth == 0) {
                lanes.add(text.substring(start, i).strip());
                start = i + 1;
            }
        }
        lanes.add(text.substring(start, text.length() - 1).strip());
        return lanes.size() == 2 && depth == 0 ? java.util.Optional.of(lanes) : java.util.Optional.empty();
    }

    /** A device function's unconditional failure ({@code throw}): {@code return code;}. */
    private boolean failsAlways(S.Stmt stmt) {
        return deviceFunction != null && stmt instanceof S.Effect(var op, var loc) && op.inst().opcode() instanceof Opcode.Intrinsic(var name) && name.equals("tc.udf.fail")
                && op.operands().get(0) instanceof S.Const c && c.inst().opcode() instanceof Opcode.ConstInt(var v) && v != 0;
    }

    private void statement(S.Stmt stmt, Set<String> fallthrough, int depth) {
        var enclosing = current;
        current = stmt;
        try {
            statementLines(stmt, fallthrough, depth);
        } finally {
            current = enclosing;
        }
    }

    private void statementLines(S.Stmt stmt, Set<String> fallthrough, int depth) {
        switch (stmt) {
            case S.Assign(var target, var value, var loc) -> {
                var element = elementTypes.get(target);
                var text = element != null ? "(" + dataPointer(target, element) + ") (" + expr(value).text + ")" : expr(value).text;
                var declare = target.type() instanceof Type.TileType t && t.view() || target.type().equals(ApiTypes.TILE_RESULTS) ? "auto " : "";
                line(depth, declare + names.get(target) + " = " + text + ";" + comment(loc));
            }
            case S.Effect(var op, var loc) when op.inst().opcode() instanceof Opcode.Intrinsic(var name) && name.equals(DEVICE_LAUNCH) -> deviceLaunch(op.inst(), op.operands(), loc, depth);
            case S.Effect(var op, var loc) when op.inst().opcode() instanceof Opcode.Intrinsic(var name) && name.equals("tornado.printf") && !dialect.printf() ->
                // As on the Graal path: the target has no printf, so the call is left out.
                line(depth, "// Debug.printf(\"" + cEscape(op.inst().immediates().requireString("format")) + "\"): not supported on this target" + comment(loc));
            case S.Effect(var op, var loc) when op.inst().opcode() instanceof Opcode.Intrinsic(var name) && name.equals("tornado.printf") -> {
                // Debug.printf: every thread prints, prefixed with its global id (as on the Graal path).
                var format = cEscape(op.inst().immediates().requireString("format"));
                var args = new StringBuilder();
                var globalId = Intrinsics.lookup("tornado.thread_id.global", target.dialect(), Type.I32).orElseThrow().template();
                for (int d = 0; d < 3; d++) {
                    args.append(", ").append(Intrinsics.fillImmediates(globalId, uk.ac.manchester.tornado.tc.ir.Immediates.of("dim", d)));
                }
                op.operands().forEach(o -> args.append(", ").append(expr(o).text));
                line(depth, "printf(\"tornado[%3d,%3d,%3d]> " + format + "\"" + args + ");" + comment(loc));
            }
            case S.Effect(var op, var loc) when deviceFunction != null && op.inst().opcode() instanceof Opcode.Intrinsic(var name) && name.equals("tc.udf.fail") -> {
                // The row fails: the function returns cudf's error code (cudf::errc), and transform throws.
                var code = op.inst().immediates().requireInt("code");
                var condition = expr(op.operands().get(0)).text;
                boolean always = condition.equals("true") || condition.equals("1");
                line(depth, (always ? "" : "if (" + condition + ") ") + "return " + code + ";" + comment(loc));
            }
            case S.Effect(var op, var loc) when op.inst().opcode() instanceof Opcode.Intrinsic(var name) && name.equals("tile.hint") -> {
                // Emitted on the kernel itself (TileSpellings.kernelHints), not as a statement.
            }
            case S.Effect(var op, var loc) -> line(depth, effect(op) + ";" + comment(loc));
            case S.ZeroFill(var alloca, var loc) -> {
                var a = alloca.kind();
                var name = allocaNames.get(alloca);
                line(depth, "for (int " + zeroIndex + " = 0; " + zeroIndex + " < " + a.count() + "; " + zeroIndex + "++) " + name + "[" + zeroIndex + "] = " + zero(a.element()) + ";" + comment(loc));
            }
            case S.If(var c, var t, var e) -> ifStatement(c, t, e, fallthrough, depth);
            case S.Labelled(var label, var b) when wrapped.contains(label) -> {
                var inner = new HashSet<>(fallthrough);
                inner.add(label);
                var frame = new BlockFrame(inner, new ArrayList<>());
                frames.push(frame);
                line(depth, "do {");
                statements(b, inner, depth + 1);
                line(depth, "} while (false);");
                frames.pop();
                repeatFlagged(frame.flagged(), depth);
            }
            case S.Labelled(var label, var b) -> {
                var inner = new HashSet<>(fallthrough);
                inner.add(label);
                frames.push(new LabelFrame(label));
                statements(b, inner, depth);
                frames.pop();
                if (neededLabels.contains(label)) {
                    line(depth, label + ": ;");
                }
            }
            case S.Loop(var label, var b, var unroll) -> loop(label, b, unroll, fallthrough, depth);
            case S.Break(var label) -> line(depth, jump(label, true));
            case S.Continue(var label) -> line(depth, jump(label, false));
            case S.Switch(var sel, var cases, var d) -> {
                var frame = new SwitchFrame(fallthrough, new ArrayList<>());
                frames.push(frame);
                line(depth, "switch (" + expr(sel).text + ") {");
                for (var c : cases) {
                    line(depth, "case " + c.key() + ":");
                    caseBody(c.body(), depth + 1);
                }
                line(depth, "default:");
                caseBody(d, depth + 1);
                line(depth, "}");
                frames.pop();
                repeatFlagged(frame.flagged(), depth);
            }
            case S.Return(var value) when deviceFunction != null && value.isPresent() -> {
                var result = expr(value.get()).text;
                var type = deviceFunctionTypes(deviceFunction.descriptor()).get(0);
                if (deviceFunctionTokens(deviceFunction.descriptor()).get(0).startsWith("L")) {
                    // A box: present, or null (lane 0, the validity, is zero).
                    var lanes = madeLanes(result);
                    if (lanes.isPresent() && lanes.get().get(0).matches("0+(\\.0+)?(LL)?f?")) {
                        line(depth, "*" + OUT + " = cuda::std::nullopt;");
                    } else if (lanes.isPresent() && lanes.get().get(0).matches("1(\\.0+)?(LL)?f?")) {
                        line(depth, "*" + OUT + " = (" + type + ") (" + lanes.get().get(1) + ");");
                    } else {
                        line(depth, "if ((" + result + ").x != 0) *" + OUT + " = (" + type + ") (" + result + ").y; else *" + OUT + " = cuda::std::nullopt;");
                    }
                } else {
                    // A narrow Java result (boolean, byte, char, short) is an int in TC: store it as the column's type.
                    var narrow = !type.equals("int") && !type.equals("long long") && !type.equals("float") && !type.equals("double");
                    line(depth, "*" + OUT + " = " + (narrow ? "(" + type + ") (" + result + ")" : result) + ";");
                }
                if (deviceFunction.returnsError()) {
                    line(depth, "return 0;");
                } else if (current != finalReturn) {
                    line(depth, "return;");
                }
            }
            case S.Return(var value) -> line(depth, value.map(v -> "return " + expr(v).text + ";").orElse("return;"));
            case S.Unreachable _u -> line(depth, dialect.unreachable());
        }
    }

    private void ifStatement(S.Expr c, List<S.Stmt> t, List<S.Stmt> e, Set<String> fallthrough, int depth) {
        ifStatement(c, t, e, fallthrough, depth, false);
    }

    /** {@code swapped}: the arms were already exchanged once (the rules below must not undo each other). */
    private void ifStatement(S.Expr c, List<S.Stmt> t, List<S.Stmt> e, Set<String> fallthrough, int depth, boolean swapped) {
        if (t.isEmpty() && e.isEmpty()) {
            return;
        }
        if (!swapped && !e.isEmpty() && prefersComplement(c)) {
            // javac branches on the inverse test; print the direct comparison with the arms swapped.
            ifStatement(complement(c).orElseThrow(), e, t, fallthrough, depth, true);
            return;
        }
        if (t.isEmpty()) {
            line(depth, "if (" + negate(c) + ") {");
            statements(e, fallthrough, depth + 1);
            line(depth, "}");
            return;
        }
        if (!e.isEmpty() && endsInJump(t)) {
            // No `else` after a branch that always leaves: the other arm follows at the same level.
            line(depth, "if (" + expr(c).text + ") {");
            statements(t, fallthrough, depth + 1);
            line(depth, "}");
            statements(e, fallthrough, depth);
            return;
        }
        if (!swapped && !e.isEmpty() && endsInJump(e) && !endsInJump(t) && complement(c).isPresent()) {
            ifStatement(complement(c).orElseThrow(), e, t, fallthrough, depth, true);
            return;
        }
        line(depth, "if (" + expr(c).text + ") {");
        statements(t, fallthrough, depth + 1);
        if (!e.isEmpty()) {
            line(depth, "} else {");
            statements(e, fallthrough, depth + 1);
        }
        line(depth, "}");
    }

    /**
     * Whether {@code body}, outside nested loops (each is judged on its own), stores into private
     * memory at an address that depends on a variable.
     */
    private static boolean storesPrivateAtVariableAddress(List<S.Stmt> body) {
        for (var statement : body) {
            boolean found = switch (statement) {
                case S.Effect(var op, var loc) when op.inst().opcode() instanceof Opcode.Store -> op.operands().get(0).type() instanceof Type.PointerType(var space)
                        && space == AddressSpace.PRIVATE && dependsOnVariable(op.operands().get(0));
                case S.If(var c, var t, var e) -> storesPrivateAtVariableAddress(t) || storesPrivateAtVariableAddress(e);
                case S.Labelled(var l, var b) -> storesPrivateAtVariableAddress(b);
                case S.Switch(var selector, var cases, var otherwise) -> cases.stream().anyMatch(c -> storesPrivateAtVariableAddress(c.body())) || storesPrivateAtVariableAddress(otherwise);
                default -> false;
            };
            if (found) {
                return true;
            }
        }
        return false;
    }

    private static boolean dependsOnVariable(S.Expr expr) {
        return switch (expr) {
            case S.VarRef ref -> true;
            case S.Op(var inst, var operands) -> operands.stream().anyMatch(CEmitter::dependsOnVariable);
            case S.ElementAddress(var address, var base, var index, var element) -> dependsOnVariable(address);
            default -> false;
        };
    }

    private void loop(String label, List<S.Stmt> body, boolean unroll, Set<String> fallthrough, int depth) {
        // A jump to the loop's label (a continue of an outer loop) can only come from its body: the
        // label is written at the loop's start once the body shows it is needed.
        int start = out.length();
        String condition = null;
        var inner = body;
        if (body.size() == 1 && body.get(0) instanceof S.If(var c, var t, var e) && isPlainBreakOf(e, fallthrough)) {
            condition = expr(c).text;
            inner = t;
        } else if (body.size() == 1 && body.get(0) instanceof S.If(var c, var t, var e) && isPlainBreakOf(t, fallthrough)) {
            condition = negate(c);
            inner = e;
        }
        if (tileKernel && condition != null && countedTileLoop(body, inner, depth, fallthrough, label, start)) {
            return;
        }
        var latch = latch(label, inner);
        if ((unroll && dialect.unrollHints()) || (dialect.unrollPrivateStoreLoops() && storesPrivateAtVariableAddress(inner))) {
            line(depth, "#pragma unroll");
        }
        LoopFrame frame;
        if (latch != null) {
            // `{ block L { ... break L; ... } i = i + step; }` is `for (; c; i = i + step) { ... continue; ... }`.
            var block = (S.Labelled) inner.get(inner.size() - latch.size() - 1);
            frame = new LoopFrame(label, fallthrough, Set.of(block.label()), new ArrayList<>());
            frames.push(frame);
            var text = new ArrayList<String>();
            for (var a : latch) {
                text.add(assignment((S.Assign) a));
            }
            line(depth, "for (; " + (condition == null ? "" : condition) + "; " + String.join(", ", text) + ") {");
            statements(inner.subList(0, inner.size() - latch.size()), Set.of(), depth + 1);
        } else {
            frame = new LoopFrame(label, fallthrough, Set.of(), new ArrayList<>());
            frames.push(frame);
            line(depth, condition == null ? "for (;;) {" : "while (" + condition + ") {");
            statements(inner, Set.of(), depth + 1);
        }
        line(depth, "}");
        frames.pop();
        if (neededLabels.contains(label)) {
            out.insert(start, "  ".repeat(depth) + label + ":\n");
        }
        repeatFlagged(frame.flagged(), depth);
    }

    /** Whether the kernel being emitted is a CUDA Tile kernel (its counted loops become ct::irange). */
    private boolean tileKernel;

    /**
     * A counted loop of a tile kernel, {@code while (i < hi) { ...; i = i + 1; }} with {@code i} assigned
     * nowhere else and {@code hi} unchanged by the body, as {@code for (auto i_it : ct::irange(i, hi)) { i = i_it; ... }}
     * when {@link TileSpellings#rangeLoop} says so for its multiplies. The tile compiler pipelines the two forms
     * differently. {@code i} keeps the value the while loop leaves (hi, or its start when the loop does not run).
     * False when the loop has another shape or stays a while loop; nothing is emitted then.
     */
    private boolean countedTileLoop(List<S.Stmt> body, List<S.Stmt> inner, int depth, Set<String> fallthrough, String label, int start) {
        // while (i < hi) { body }: either if (i < hi) { body } else break, or if (i >= hi) break else { body }.
        if (!(body.get(0) instanceof S.If(var c, var t, var e)) || !(c instanceof S.Op(var cmp, var cmpOps)) || !(cmp.opcode() instanceof Opcode.ICmp(var p))
                || !(cmpOps.get(0) instanceof S.VarRef(var index)) || inner.isEmpty()
                || !((p == Opcode.IntPredicate.SLT && t == inner) || (p == Opcode.IntPredicate.SGE && e == inner))) {
            return false;
        }
        var hi = cmpOps.get(1);
        if (!(inner.get(inner.size() - 1) instanceof S.Assign(var target, var value, var loc)) || !target.equals(index) || !(value instanceof S.Op(var add, var addOps))
                || !(add.opcode() instanceof Opcode.Binary(var op)) || op != Opcode.BinaryOp.ADD || !(addOps.get(0) instanceof S.VarRef(var self)) || !self.equals(index)
                || !(addOps.get(1) instanceof S.Const(var one)) || !(one.opcode() instanceof Opcode.ConstInt(var step)) || step != 1) {
            return false;
        }
        var rest = inner.subList(0, inner.size() - 1);
        if (!TileSpellings.rangeLoop(narrowMultiply(rest))) {
            return false;
        }
        if (assigns(rest, index) || (hi instanceof S.VarRef(var bound) && assigns(rest, bound)) || leaves(rest, Set.of())
                || !(hi instanceof S.VarRef || hi instanceof S.Const)) {
            // A break out of the loop would leave i at the iteration it broke on, which the fix-up after
            // the range loop would overwrite with hi.
            return false;
        }
        var name = expr(new S.VarRef(index)).text;
        var bound = expr(hi).text;
        var frame = new LoopFrame(label, fallthrough, Set.of(), new ArrayList<>());
        frames.push(frame);
        line(depth, TileSpellings.rangeLoop(name + "_it", name, bound) + " {");
        line(depth + 1, name + " = " + name + "_it;");
        statements(rest, Set.of(), depth + 1);
        line(depth, "}");
        frames.pop();
        line(depth, "if (" + name + " < " + bound + ") " + name + " = " + bound + ";");
        if (neededLabels.contains(label)) {
            out.insert(start, "  ".repeat(depth) + label + ":\n");
        }
        repeatFlagged(frame.flagged(), depth);
        return true;
    }

    /** Whether {@code stmts} multiply tiles of 16-bit or narrower elements ({@code tile.mma} on F16/BF16/FP8). */
    private static boolean narrowMultiply(List<S.Stmt> stmts) {
        for (var stmt : stmts) {
            boolean found = switch (stmt) {
                case S.Assign(var target, var value, var loc) -> narrowMultiply(value);
                case S.If(var c, var t, var e) -> narrowMultiply(t) || narrowMultiply(e);
                case S.Labelled(var l, var b) -> narrowMultiply(b);
                default -> false;
            };
            if (found) {
                return true;
            }
        }
        return false;
    }

    private static boolean narrowMultiply(S.Expr expr) {
        if (expr instanceof S.Op(var inst, var operands)) {
            if (inst.opcode() instanceof Opcode.Intrinsic(var name) && name.equals("tile.mma") && inst.operandCount() > 0
                    && inst.operand(0).type() instanceof Type.TileType t && TileSpellings.narrow(t.dtype())) {
                return true;
            }
            return operands.stream().anyMatch(CEmitter::narrowMultiply);
        }
        return false;
    }

    /** Whether {@code stmts} assign {@code v} anywhere (nested bodies included). */
    private static boolean assigns(List<S.Stmt> stmts, S.Var v) {
        for (var stmt : stmts) {
            boolean found = switch (stmt) {
                case S.Assign(var target, var value, var loc) -> target.equals(v);
                case S.If(var c, var t, var e) -> assigns(t, v) || assigns(e, v);
                case S.Loop(var l, var b, var u) -> assigns(b, v);
                case S.Labelled(var l, var b) -> assigns(b, v);
                case S.Switch(var sel, var cases, var d) -> assigns(d, v) || cases.stream().anyMatch(cs -> assigns(cs.body(), v));
                default -> false;
            };
            if (found) {
                return true;
            }
        }
        return false;
    }

    /**
     * The trailing assignments of a loop body that follow a labelled block, when they can be the
     * latch of a {@code for}: plain assignments only, and no {@code continue} of this loop in the body
     * (a C {@code continue} would now run them). Null when the body has no such shape.
     */
    private List<S.Stmt> latch(String loop, List<S.Stmt> body) {
        int k = body.size();
        while (k > 0 && body.get(k - 1) instanceof S.Assign(var target, var value, var loc) && !(target.type() instanceof Type.TileType)) {
            k--;
        }
        if (k == body.size() || k == 0 || !(body.get(k - 1) instanceof S.Labelled) || continues(loop, body)) {
            return null;
        }
        return body.subList(k, body.size());
    }

    /**
     * Whether {@code body} breaks to, or continues, a label it does not itself define ({@code local} are the labels of the
     * blocks and loops that enclose the statement within the body), so control leaves the enclosing loop.
     */
    private static boolean leaves(List<S.Stmt> body, Set<String> local) {
        for (var stmt : body) {
            boolean found = switch (stmt) {
                case S.Break(var label) -> !local.contains(label);
                case S.Continue(var label) -> !local.contains(label);
                case S.If(var c, var t, var e) -> leaves(t, local) || leaves(e, local);
                case S.Loop(var label, var b, var unroll) -> leaves(b, with(local, label));
                case S.Labelled(var label, var b) -> leaves(b, with(local, label));
                case S.Switch(var sel, var cases, var d) -> leaves(d, local) || cases.stream().anyMatch(c -> leaves(c.body(), local));
                default -> false;
            };
            if (found) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> with(Set<String> labels, String label) {
        var result = new HashSet<>(labels);
        result.add(label);
        return result;
    }

    private static boolean continues(String loop, List<S.Stmt> body) {
        for (var stmt : body) {
            boolean found = switch (stmt) {
                case S.Continue(var label) -> label.equals(loop);
                case S.If(var c, var t, var e) -> continues(loop, t) || continues(loop, e);
                case S.Loop(var label, var b, var unroll) -> continues(loop, b);
                case S.Labelled(var label, var b) -> continues(loop, b);
                case S.Switch(var sel, var cases, var d) -> continues(loop, d) || cases.stream().anyMatch(c -> continues(loop, c.body()));
                default -> false;
            };
            if (found) {
                return true;
            }
        }
        return false;
    }

    private String assignment(S.Assign a) {
        var element = elementTypes.get(a.target());
        var text = element != null ? "(" + dataPointer(a.target(), element) + ") (" + expr(a.value()).text + ")" : expr(a.value()).text;
        return names.get(a.target()) + " = " + text;
    }

    /** A body that only leaves the loop being entered (its break targets are {@code fallthrough}). */
    private static boolean isPlainBreakOf(List<S.Stmt> body, Set<String> fallthrough) {
        return body.size() == 1 && body.get(0) instanceof S.Break(var label) && fallthrough.contains(label);
    }

    private static boolean endsInJump(List<S.Stmt> body) {
        return !body.isEmpty() && switch (body.get(body.size() - 1)) {
            case S.Break b -> true;
            case S.Continue c -> true;
            case S.Return r -> true;
            case S.Unreachable u -> true;
            default -> false;
        };
    }

    private void caseBody(List<S.Stmt> body, int depth) {
        statements(body, Set.of(), depth);
        var last = body.isEmpty() ? null : body.get(body.size() - 1);
        if (!(last instanceof S.Break || last instanceof S.Continue || last instanceof S.Return || last instanceof S.Unreachable)) {
            line(depth, "break;");
        }
    }

    private String jump(String label, boolean isBreak) {
        var structured = structuredJump(label, isBreak);
        if (structured != null) {
            return structured;
        }
        if (dialect.gotos()) {
            neededLabels.add(label);
            return "goto " + label + ";";
        }
        var flagged = new FlagJump(++flagJumps, label, isBreak);
        return flagBreak(flagged) ? jumpFlag + " = " + flagged.id() + "; break;" : "/* wrapped on the next emission */";
    }

    /** The jump as a plain {@code break;} or {@code continue;}, or null. */
    private String structuredJump(String label, boolean isBreak) {
        if (isBreak) {
            for (var frame : frames) {
                switch (frame) {
                    case LoopFrame(var l, var targets, var latch, var f) -> {
                        if (targets.contains(label)) {
                            return "break;";
                        }
                    }
                    case SwitchFrame(var targets, var f) -> {
                        if (targets.contains(label)) {
                            return "break;";
                        }
                    }
                    case BlockFrame(var targets, var f) -> {
                        if (targets.contains(label)) {
                            return "break;";
                        }
                    }
                    case LabelFrame l -> {
                        continue;
                    }
                }
                break; // only the innermost loop or switch can be left with a plain break
            }
            // Leaving a block that ends just before the latch of a `for` is `continue` (a switch does not catch it).
            for (var frame : frames) {
                if (frame instanceof LoopFrame(var l, var targets, var latch, var f)) {
                    if (latch.contains(label)) {
                        return "continue;";
                    }
                    break;
                }
                if (frame instanceof BlockFrame) {
                    break;
                }
            }
        } else {
            for (var frame : frames) {
                if (frame instanceof LoopFrame(var l, var targets, var latch, var f)) {
                    if (l.equals(label) && latch.isEmpty()) {
                        return "continue;";
                    }
                    break;
                }
                if (frame instanceof BlockFrame) {
                    break;
                }
            }
        }
        return null;
    }

    /**
     * Registers {@code jump} with the innermost loop, switch or wrapped block, which it leaves with
     * {@code break}. False when the jump's target lies inside that statement (or there is none): the
     * labelled block is then wrapped on the next emission.
     */
    private boolean flagBreak(FlagJump jump) {
        for (var frame : frames) {
            switch (frame) {
                case LabelFrame(var l) -> {
                    if (l.equals(jump.label())) {
                        toWrap.add(l);
                        return false;
                    }
                }
                case LoopFrame(var l, var t, var c, var flagged) -> {
                    flagged.add(jump);
                    return true;
                }
                case SwitchFrame(var t, var flagged) -> {
                    flagged.add(jump);
                    return true;
                }
                case BlockFrame(var t, var flagged) -> {
                    flagged.add(jump);
                    return true;
                }
            }
        }
        toWrap.add(jump.label());
        return false;
    }

    /** After a statement that flagged jumps left: each one continues from here. */
    private void repeatFlagged(List<FlagJump> flagged, int depth) {
        for (var jump : flagged) {
            var test = "if (" + jumpFlag + " == " + jump.id() + ") {";
            var structured = structuredJump(jump.label(), jump.isBreak());
            if (structured != null) {
                line(depth, test);
                line(depth + 1, jumpFlag + " = 0;");
                line(depth + 1, structured);
                line(depth, "}");
            } else if (flagBreak(jump)) {
                line(depth, test);
                line(depth + 1, "break;");
                line(depth, "}");
            }
        }
    }

    /** Places a label before each loop that a goto restarts; removes the other markers. */
    /** A launch from the device ({@code KernelContext.launch}): the dialect prints it, in a block of its own. */
    private void deviceLaunch(Inst launch, List<S.Expr> operands, Loc loc, int depth) {
        var mode = launch.immediates().requireString("mode");
        var child = launch.immediates().requireString("callee");
        var e = operands.stream().map(o -> expr(o).text).toList();
        var unsigned = operands.subList(0, 3).stream().map(o -> "(unsigned) " + wrap(expr(o), UNARY)).toList();
        var shortName = child.substring(child.lastIndexOf('.', child.lastIndexOf('.') - 1) + 1);
        // --threadInfo reports the child in the host's "Task info" format, named by the task.
        var label = cEscape(task + " -> " + shortName + DEVICE_LAUNCH_LABEL + mode.toUpperCase(java.util.Locale.ROOT) + ")");
        var site = new CDialect.Launch(child, mode, e.subList(0, 3), unsigned, e.subList(3, 6), e.subList(6, e.size()), label, shortName);
        line(depth, "{" + comment(loc));
        dialect.deviceLaunch(site, helpers).forEach(l -> line(depth + 1, l));
        line(depth, "}");
    }

    /** A Java string as the body of a C string literal (octal escapes: at most three digits, unlike greedy hex). */
    private static String cEscape(String text) {
        var sb = new StringBuilder();
        for (char c : text.toCharArray()) {
            switch (c) {
                case '\n' -> sb.append("\\n");
                case '\t' -> sb.append("\\t");
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\042"); // octal: at most three digits, unlike greedy \\x escapes
                default -> {
                    if (c < 0x20 || c > 0x7e) {
                        sb.append(String.format("\\%03o", (int) c & 0xff));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    private String comment(Loc loc) {
        return lineComments && loc.isKnown() && loc.line() >= 0 ? "  // " + loc.file() + ":" + loc.line() : "";
    }

    private void line(int depth, String text) {
        out.append("  ".repeat(depth)).append(text).append('\n');
        origins.add(current);
    }

    // ---------------------------------------------------------------- expressions

    private String effect(S.Op op) {
        var inst = op.inst();
        var ops = op.operands();
        return switch (inst.opcode()) {
            case Opcode.Store _s when deviceFunction != null -> storeTarget(ops.get(0), ops.get(1).type()) + " = " + expr(ops.get(1)).text;
            case Opcode.Store _s -> deref(ops.get(0), ops.get(1).type()).text + " = " + expr(ops.get(1)).text;
            case Opcode.Intrinsic(var name) -> intrinsic(name, inst, ops).text;
            default -> expr(op).text;
        };
    }

    private R expr(S.Expr e) {
        return switch (e) {
            case S.VarRef(var v) -> new R(names.get(v), ATOM);
            case S.Const(var inst) -> constant(inst);
            case S.AllocaRef(var alloca) -> new R("(" + pointer(alloca.kind().space(), "unsigned char") + ") " + allocaNames.get(alloca), UNARY);
            case S.ElementAddress address -> expr(address.address());
            case S.Op(var inst, var ops) -> op(inst, ops);
        };
    }

    private R op(Inst inst, List<S.Expr> ops) {
        return switch (inst.opcode()) {
            case Opcode.Binary(var op) -> wrapsLikeJava(op, inst) ? wrapping(op, inst.type(), ops.get(0), ops.get(1)) : binary(op, inst.type(), ops.get(0), ops.get(1));
            case Opcode.Unary(var op) -> switch (op) {
                // -MIN_VALUE wraps to MIN_VALUE in Java; negate in the unsigned type (see wrapsLikeJava).
                case NEG -> !signedOverflowUndefined && (inst.type().equals(Type.I32) || inst.type().equals(Type.I64))
                        ? new R("(" + typeName(inst.type()) + ") ((" + unsignedName(inst.type()) + ") 0 - (" + unsignedName(inst.type()) + ") " + wrap(expr(ops.get(0)), UNARY) + ")", UNARY)
                        : new R("-" + prefixOperand(expr(ops.get(0))), UNARY);
                case FNEG -> new R("-" + prefixOperand(expr(ops.get(0))), UNARY);
                case NOT -> new R((inst.type().equals(Type.I1) ? "!" : "~") + prefixOperand(expr(ops.get(0))), UNARY);
            };
            case Opcode.ICmp(var p) -> icmp(p, ops.get(0), ops.get(1));
            case Opcode.FCmp(var p) -> fcmp(p, ops.get(0), ops.get(1));
            case Opcode.Select _s -> new R(wrap(expr(ops.get(0)), LOR) + " ? " + wrap(expr(ops.get(1)), COND) + " : " + wrap(expr(ops.get(2)), COND), COND);
            case Opcode.Convert(var op) -> convert(op, ops.get(0), inst.type());
            case Opcode.PointerOffset _p -> {
                // Offsets are in bytes: a typed data pointer or element address is converted back before adding.
                var typed = ops.get(0) instanceof S.VarRef(var v) && elementTypes.containsKey(v) || isElementPointer(ops.get(0));
                var base = typed ? "(" + typeName(inst.type()) + ") " + wrap(address(ops.get(0)), UNARY) : wrap(expr(ops.get(0)), ADD);
                yield new R(base + " + " + wrap(expr(ops.get(1)), ADD + 1), ADD);
            }
            // An element address used as a value (a variable, a select arm, a call argument) has the IR's
            // byte pointer type, so it is converted back: `(unsigned char *) (a_data + i)`. Accesses and
            // byte offsets take the typed form directly (address).
            case Opcode.PointerIndex _p -> new R("(" + pointer(space(inst.type()), "unsigned char") + ") " + wrap(elementAddress(inst, ops), UNARY), UNARY);
            case Opcode.Load _l -> deref(ops.get(0), inst.type());
            case Opcode.Intrinsic(var name) -> intrinsic(name, inst, ops);
            case Opcode.ArrayLoad _a -> throw unsupported(inst, "Java-level arrays must be lowered by TornadoVM ABI lowering first");
            case Opcode.ArrayStore _a -> throw unsupported(inst, "Java-level arrays must be lowered by TornadoVM ABI lowering first");
            case Opcode.ArrayLength _a -> throw unsupported(inst, "Java-level arrays must be lowered by TornadoVM ABI lowering first");
            case Opcode.FieldLoad _f -> throw unsupported(inst, "Java-level fields must be lowered by TornadoVM ABI lowering first");
            case Opcode.FieldStore _f -> throw unsupported(inst, "Java-level fields must be lowered by TornadoVM ABI lowering first");
            case Opcode.Call(var callee) -> throw unsupported(inst, "calls must be inlined (device functions come after parity)");
            default -> throw unsupported(inst, "unexpected in an expression");
        };
    }

    /** The operand of a prefix operator: parenthesised when it starts with a sign, so `-(-x)` never prints as `--x`. */
    private static String prefixOperand(R operand) {
        var text = wrap(operand, UNARY);
        return text.startsWith("-") || text.startsWith("+") ? "(" + text + ")" : text;
    }

    private R binary(BinaryOp op, Type type, S.Expr a, S.Expr b) {
        if (type.equals(Type.F16) && (op == BinaryOp.FADD || op == BinaryOp.FSUB || op == BinaryOp.FMUL)) {
            // From NativeHalfArithmetic: one correctly rounded half operation, never contracted.
            var symbol = op == BinaryOp.FADD ? "+" : op == BinaryOp.FSUB ? "-" : "*";
            var function = dialect.halfArithmetic(symbol, features);
            if (function.isPresent()) {
                return new R(function.get() + "(" + expr(a).text + ", " + expr(b).text + ")", ATOM);
            }
        }
        if (op == BinaryOp.FMUL && features.contains(CDialect.Feature.NO_CONTRACT) && (type.equals(Type.F32) || type.equals(Type.F64))) {
            // A strict plan: Java rounds the product before any add, so it may not become an fma.
            var function = dialect.strictMultiply(type.equals(Type.F64));
            if (function.isPresent()) {
                return new R(function.get() + "(" + expr(a).text + ", " + expr(b).text + ")", ATOM);
            }
        }
        return switch (op) {
            case ADD, FADD -> infix(a, "+", b, ADD);
            case SUB, FSUB -> infix(a, "-", b, ADD);
            // A strict product on CUDA was already printed as __fmul_rn / __dmul_rn above (strictMultiply).
            case MUL, FMUL -> infix(a, "*", b, MUL);
            case DIV -> javaDivision(type, a, "/", b, type.equals(Type.I64) ? "java_ldiv" : "java_idiv");
            case REM -> javaDivision(type, a, "%", b, type.equals(Type.I64) ? "java_lrem" : "java_irem");
            case FDIV -> infix(a, "/", b, MUL);
            // fmodf is CUDA's float spelling; OpenCL C and MSL overload fmod for float.
            case FREM -> new R((type.equals(Type.F32) && (target.dialect() == TargetCaps.Dialect.CUDA || target.dialect() == TargetCaps.Dialect.HIP) ? "fmodf(" : "fmod(") + expr(a).text + ", " + expr(b).text + ")", ATOM);
            case AND -> infix(a, "&", b, BAND);
            case OR -> infix(a, "|", b, BOR);
            case XOR -> infix(a, "^", b, BXOR);
            // Java shifts the bits of a negative value; C++ leaves that undefined, so shift it unsigned.
            case SHL -> {
                var unsigned = unsignedName(type);
                yield new R("(" + typeName(type) + ") ((" + unsigned + ") " + wrap(expr(a), UNARY) + " << " + shiftCount(b, type) + ")", UNARY);
            }
            case SHR -> new R(wrap(expr(a), SHIFT) + " >> " + shiftCount(b, type), SHIFT);
            case USHR -> {
                var unsigned = unsignedName(type);
                yield new R("(" + typeName(type) + ") ((" + unsigned + ") " + wrap(expr(a), UNARY) + " >> " + shiftCount(b, type) + ")", UNARY);
            }
        };
    }

    /**
     * {@code /} or {@code %} with Java's result for {@code MIN_VALUE} and {@code -1}, which C leaves
     * undefined: plain when the divisor is a constant other than -1, else through a helper. Narrower
     * types are promoted to {@code int} in C, where their minimum divided by -1 is defined.
     */
    private R javaDivision(Type type, S.Expr a, String op, S.Expr b, String helper) {
        boolean wide = type.equals(Type.I32) || type.equals(Type.I64);
        if (!wide || b instanceof S.Const(var c) && c.opcode() instanceof Opcode.ConstInt(var v) && v != -1) {
            return infix(a, op, b, MUL);
        }
        if (features.contains(CDialect.Feature.TILES)) {
            // A CUDA Tile kernel cannot call __device__ functions: the same expression, inline
            // (operands are side-effect free, so repeating them is safe).
            var x = wrap(expr(a), UNARY);
            var y = wrap(expr(b), UNARY);
            var zero = op.equals("%") ? "0" : "(" + typeName(type) + ") ((" + unsignedName(type) + ") 0 - (" + unsignedName(type) + ") " + x + ")";
            return new R("(" + y + " == -1 ? " + zero + " : " + x + " " + op + " " + y + ")", ATOM);
        }
        helpers.add(helper);
        return new R(helper + "(" + expr(a).text + ", " + expr(b).text + ")", ATOM);
    }

    /**
     * Java's int and long +, - and * wrap around; in C and OpenCL C signed overflow is undefined, and
     * the device compilers use that: {@code 0 < x + x} became {@code 0 < x} for x = Long.MIN_VALUE.
     * So they compute in the unsigned type, which wraps, and convert back (two's complement on every
     * target). Arithmetic TC generated and marked {@code nsw} (grid strides, address offsets) cannot
     * overflow and stays plain, which keeps the driver compilers' loop and address optimisations.
     */
    private boolean wrapsLikeJava(BinaryOp op, Inst inst) {
        return !signedOverflowUndefined && (op == BinaryOp.ADD || op == BinaryOp.SUB || op == BinaryOp.MUL) && (inst.type().equals(Type.I32) || inst.type().equals(Type.I64)) && !inst.hasAttribute("nsw");
    }

    private R wrapping(BinaryOp op, Type type, S.Expr a, S.Expr b) {
        var unsigned = "(" + unsignedName(type) + ") ";
        var symbol = switch (op) {
            case ADD -> " + ";
            case SUB -> " - ";
            default -> " * ";
        };
        return new R("(" + typeName(type) + ") (" + unsigned + wrap(expr(a), UNARY) + symbol + unsigned + wrap(expr(b), UNARY) + ")", UNARY);
    }

    /** Java masks the shift count to the operand width. */
    private String shiftCount(S.Expr count, Type type) {
        int mask = type.equals(Type.I64) ? 63 : 31;
        if (count instanceof S.Const(var c) && c.opcode() instanceof Opcode.ConstInt(var v)) {
            return Long.toString(v & mask);
        }
        return "(" + wrap(expr(count), BAND) + " & " + mask + ")";
    }

    private R infix(S.Expr a, String op, S.Expr b, int prec) {
        return new R(wrap(expr(a), prec) + " " + op + " " + wrap(expr(b), prec + 1), prec);
    }

    private R icmp(IntPredicate p, S.Expr a, S.Expr b) {
        var symbol = switch (p) {
            case EQ -> "==";
            case NE -> "!=";
            case SLT, ULT -> "<";
            case SLE, ULE -> "<=";
            case SGT, UGT -> ">";
            case SGE, UGE -> ">=";
        };
        var prec = p == IntPredicate.EQ || p == IntPredicate.NE ? EQ : REL;
        var unsigned = switch (p) {
            case ULT, ULE, UGT, UGE -> true;
            default -> false;
        };
        if (unsigned) {
            var u = "(" + unsignedName(a.type().equals(Type.I64) ? Type.I64 : Type.I32) + ") ";
            return new R(u + wrap(expr(a), UNARY) + " " + symbol + " " + u + wrap(expr(b), UNARY), prec);
        }
        return new R(wrap(expr(a), prec) + " " + symbol + " " + wrap(expr(b), prec + 1), prec);
    }

    private R fcmp(FloatPredicate p, S.Expr a, S.Expr b) {
        var x = wrap(expr(a), REL + 1);
        var y = wrap(expr(b), REL + 1);
        if (dialect.fastMath()) {
            var fast = fastMathFcmp(p, x, y, dialect.isNaN(expr(a).text, a.type()), dialect.isNaN(expr(b).text, b.type()), expr(a).text.equals(expr(b).text));
            if (fast != null) {
                return fast;
            }
        }
        return switch (p) {
            case OEQ -> new R(x + " == " + y, EQ);
            case UNE -> new R(x + " != " + y, EQ);
            case OLT -> new R(x + " < " + y, REL);
            case OLE -> new R(x + " <= " + y, REL);
            case OGT -> new R(x + " > " + y, REL);
            case OGE -> new R(x + " >= " + y, REL);
            case ONE -> new R(x + " < " + y + " || " + x + " > " + y, LOR);
            case UEQ -> new R("!(" + x + " < " + y + " || " + x + " > " + y + ")", UNARY);
            case ULT -> new R("!(" + x + " >= " + y + ")", UNARY);
            case ULE -> new R("!(" + x + " > " + y + ")", UNARY);
            case UGT -> new R("!(" + x + " <= " + y + ")", UNARY);
            case UGE -> new R("!(" + x + " < " + y + ")", UNARY);
            case ORD -> new R(x + " == " + x + " && " + y + " == " + y, LAND);
            case UNO -> new R(x + " != " + x + " || " + y + " != " + y, LOR);
        };
    }

    /**
     * The NaN-sensitive predicates under fast math, with the dialect's NaN test (which fast math keeps):
     * a value compared with itself, ordered/unordered tests, and the unordered forms. Null: print as usual.
     */
    private static R fastMathFcmp(FloatPredicate p, String x, String y, String nanA, String nanB, boolean same) {
        var nanX = nanA;
        var nanEither = same ? nanX : nanX + " || " + nanB;
        return switch (p) {
            case OEQ, OLE, OGE -> same ? new R("!" + nanX, UNARY) : null;
            case UNE, ULT, UGT -> same ? new R(nanX, ATOM) : new R(nanEither + " || " + x + (p == FloatPredicate.UNE ? " != " : p == FloatPredicate.ULT ? " < " : " > ") + y, LOR);
            case ORD -> new R("!(" + nanEither + ")", UNARY);
            case UNO -> new R(nanEither, same ? ATOM : LOR);
            case ULE -> new R(nanEither + " || " + x + " <= " + y, LOR);
            case UGE -> new R(nanEither + " || " + x + " >= " + y, LOR);
            case UEQ -> new R(nanEither + " || " + x + " == " + y, LOR);
            default -> null;
        };
    }

    private R convert(Opcode.ConvertOp op, S.Expr value, Type to) {
        var from = value.type();
        var v = expr(value);
        if (op == Opcode.ConvertOp.FTRUNC && to.equals(Type.F16)) {
            dialect.halfRounding(features);
        }
        return switch (op) {
            case SEXT, TRUNC, I2F, FEXT, FTRUNC -> cast(from, to, v);
            case ZEXT -> from.equals(Type.I1) ? cast(from, to, v) : cast(from, to, new R("(" + unsignedName(from) + ") " + wrap(v, UNARY), UNARY));
            case F2I_SAT -> {
                var converted = dialect.saturatingToInt(from, to, features) + "(" + v.text + ")";
                // Java converts NaN to 0. The CUDA and OpenCL saturating conversions give MIN_VALUE for
                // NaN except from float to int (measured: __float2ll_rz, __double2int_rz and NVIDIA's
                // convert_long_sat_rtz), so NaN is tested first; the Metal and HIP helpers already do.
                // On OpenCL float to int is tested too: the specification makes convert_int_sat_rtz(NaN)
                // 0, but not every implementation does (Oclgrind 21.10 gives MIN_VALUE).
                if (target.dialect() == TargetCaps.Dialect.METAL || target.dialect() == TargetCaps.Dialect.HIP
                        || from.equals(Type.F32) && to.equals(Type.I32) && target.dialect() != TargetCaps.Dialect.OPENCL) {
                    yield new R(converted, ATOM);
                }
                var x = wrap(v, UNARY);
                // On OpenCL the NaN test reads the bits: -cl-fast-relaxed-math (TornadoVM's default) folds x != x.
                var nan = target.dialect() == TargetCaps.Dialect.OPENCL
                        ? (from.equals(Type.F64) ? "(as_ulong(" + v.text + ") & 0x7fffffffffffffffUL) > 0x7ff0000000000000UL" : "(as_uint(" + v.text + ") & 0x7fffffffu) > 0x7f800000u")
                        : x + " != " + x;
                yield new R("(" + nan + " ? 0 : " + converted + ")", ATOM);
            }
            // A narrow constant prints as an int literal: give it its own width (Metal's as_type checks sizes).
            case BITCAST -> new R(dialect.bitcast(from, to, features) + "(" + (value instanceof S.Const && from instanceof Type.IntType(var bits) && bits < 32
                    ? "(" + typeName(from) + ") " + wrap(v, UNARY) : v.text) + ")", ATOM);
        };
    }

    private R cast(Type from, Type to, R value) {
        var special = dialect.convertTo(from, to, value.text, features);
        if (special.isPresent()) {
            return new R(special.get(), ATOM);
        }
        return new R("(" + typeName(to) + ") " + wrap(value, UNARY), UNARY);
    }

    private R constant(Inst inst) {
        var type = inst.type();
        return switch (inst.opcode()) {
            case Opcode.ConstInt(var value) -> {
                if (type.equals(Type.I1)) {
                    yield new R(value != 0 ? "true" : "false", ATOM);
                }
                if (type.equals(Type.I64)) {
                    var ll = dialect.longSuffix();
                    yield value == Long.MIN_VALUE ? new R("(-9223372036854775807" + ll + " - 1)", ATOM) : new R(value + ll, value < 0 ? UNARY : ATOM);
                }
                if (value == Integer.MIN_VALUE && type.equals(Type.I32)) {
                    yield new R("(-2147483647 - 1)", ATOM);
                }
                yield new R(Long.toString(value), value < 0 ? UNARY : ATOM);
            }
            case Opcode.ConstFloat(var value) -> floatConstant(value, type);
            default -> throw unsupported(inst, "not a constant");
        };
    }

    private R floatConstant(double value, Type type) {
        boolean single = !type.equals(Type.F64);
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            // NaN and infinities from their bits (C has no portable literal for them); a NaN keeps its
            // sign and payload (a constant reaches here as a double, so a float NaN is already quiet).
            var bits = single ? "0x" + Integer.toHexString(Float.floatToRawIntBits((float) value))
                    : "0x" + Long.toHexString(Double.doubleToRawLongBits(value)) + dialect.longSuffix();
            var fn = single ? dialect.bitcast(Type.I32, Type.F32, features) : dialect.bitcast(Type.I64, Type.F64, features);
            return new R(fn + "(" + bits + ")", ATOM);
        }
        var text = single ? Float.toString((float) value) + "f" : Double.toString(value);
        return dialect.convertTo(single ? Type.F32 : Type.F64, type, text, features).map(c -> new R(c, ATOM)).orElseGet(() -> new R(text, text.startsWith("-") ? UNARY : ATOM));
    }

    private R intrinsic(String name, Inst inst, List<S.Expr> ops) {
        if (name.equals(TABLE)) {
            return new R("(" + pointer(AddressSpace.CONSTANT, "unsigned char") + ") " + tableNames.get(inst), UNARY);
        }
        if (name.equals(STRING_LENGTH)) {
            var length = ops.get(0) instanceof S.VarRef(var row) ? stringRows.get(row) : null;
            if (length == null) {
                throw new EmitException("TC-E3503", "the length of a string row is read through something other than its parameter");
            }
            return new R(length, ATOM);
        }
        if (name.startsWith("tile.")) {
            // Tile values are always named variables; the result is a whole statement's expression.
            return new R(dialect.tileExpression(name, inst, ops.stream().map(o -> wrap(expr(o), UNARY)).toList()), COND);
        }
        if (name.equals("tornado.vector.make")) {
            // A vector value from its lanes (CUDA: make_float4(x, y, z, w)).
            return new R(dialect.vector(typeName(inst.type()), ops.stream().map(o -> expr(o).text).toList()), ATOM);
        }
        if (name.equals("tornado.vector.insert") && Intrinsics.lookup(name, target.dialect(), inst.type()).isEmpty()
                && inst.type() instanceof Type.VectorType(var element, var length)) {
            // No insert spelling (OpenCL C has no overloaded helper): the vector rebuilt from its lanes.
            int replaced = inst.immediates().requireInt("lane");
            var laneTemplate = Intrinsics.lookup("tornado.vector.lane", target.dialect(), element).orElseThrow().template();
            var base = wrap(expr(ops.get(0)), ATOM);
            var lanes = new ArrayList<String>();
            for (int i = 0; i < length; i++) {
                lanes.add(i == replaced ? expr(ops.get(1)).text : Intrinsics.fillImmediates(laneTemplate, uk.ac.manchester.tornado.tc.ir.Immediates.of("lane", i)).replace("$0", base));
            }
            return new R(dialect.vector(typeName(inst.type()), lanes), ATOM);
        }
        // A void intrinsic (an atomic update) is typed by its value operand, the last one.
        var type = inst.producesValue() ? inst.type() : (ops.isEmpty() ? Type.VOID : ops.get(ops.size() - 1).type());
        var spelling = Intrinsics.lookup(name, target.dialect(), type).orElseThrow(() -> new EmitException("TC-E4002", "no " + target.dialect() + " spelling for intrinsic " + name + " on " + type.text()));
        spelling.helper().map(h -> Intrinsics.fillImmediates(h, inst.immediates())).ifPresent(helpers::add);
        var template = Intrinsics.fillImmediates(spelling.template(), inst.immediates());
        if (template.contains("$&0")) {
            template = template.replace("$&0", addressOf(ops.get(0), type));
        }
        var operands = ops.stream().map(this::expr).toList();
        var text = Intrinsics.expand(template, operands.stream().map(R::text).toList(), i -> operands.get(i).prec >= UNARY);
        return new R(text, Intrinsics.isSingleCall(text) ? ATOM : COND);
    }

    /**
     * A memory access of {@code type} through {@code pointer}: an element address the structurizer
     * recognised prints as {@code a_data[i]} / {@code scratch[i]}, a typed data pointer itself as
     * {@code a_data[0]}; anything else as a cast and dereference.
     */
    private R deref(S.Expr pointer, Type type) {
        var element = element(pointer, type);
        return element != null ? new R(element, ATOM) : new R("*((" + pointerTo(pointer, type) + ") " + wrap(address(pointer), UNARY) + ")", UNARY);
    }

    /**
     * The target of a store in a device function: as {@link #deref}, but the cast is a
     * {@code reinterpret_cast}, which cannot drop {@code const}. So a store through a string row
     * (declared {@code const}) does not compile, whatever the IR check let through.
     */
    private String storeTarget(S.Expr pointer, Type type) {
        var element = element(pointer, type);
        return element != null ? element : "*reinterpret_cast<" + pointerTo(pointer, type) + ">(" + address(pointer).text + ")";
    }

    /** The address an atomic or helper takes: {@code &a_data[i]}, or a typed cast of the pointer. */
    private String addressOf(S.Expr pointer, Type type) {
        var element = element(pointer, type);
        return element != null ? "&" + element : "((" + pointerTo(pointer, type) + ") " + wrap(address(pointer), UNARY) + ")";
    }

    /**
     * A pointer an access or a byte offset consumes: an element address as typed pointer arithmetic
     * ({@code a_data + i}), which is only valid where the consumer casts it to the type it reads.
     */
    private R address(S.Expr pointer) {
        var op = pointer instanceof S.ElementAddress a ? a.address() : pointer;
        return op instanceof S.Op(var inst, var ops) && inst.opcode() instanceof Opcode.PointerIndex ? elementAddress(inst, ops) : expr(pointer);
    }

    /** {@code ptr.index T %p[%i]} as typed pointer arithmetic: {@code a_data + i}, or {@code ((float *) p) + i}. */
    private R elementAddress(Inst inst, List<S.Expr> ops) {
        var element = ((Opcode.PointerIndex) inst.opcode()).element();
        if (packedInBytes(ops.get(0), element)) {
            // Host memory packs the lanes (12 bytes for 3 floats); C pads the type: index in bytes.
            var bytes = "(" + pointer(space(inst.type()), "unsigned char") + ") " + wrap(expr(ops.get(0)), UNARY);
            return new R("(" + bytes + ") + (long) " + wrap(expr(ops.get(1)), UNARY) + " * " + elementBytes(element), ADD);
        }
        var base = arrayName(ops.get(0), element);
        var text = base != null ? base : "((" + pointerTo(ops.get(0), element) + ") " + wrap(expr(ops.get(0)), UNARY) + ")";
        return new R(text + " + " + wrap(expr(ops.get(1)), ADD + 1), ADD);
    }

    /** True when {@code pointer} prints as a typed pointer ({@code a_data + i}), not as bytes. */
    private static boolean isElementPointer(S.Expr pointer) {
        return pointer instanceof S.ElementAddress || pointer instanceof S.Op(var inst, var ops) && inst.opcode() instanceof Opcode.PointerIndex;
    }

    /**
     * {@code name[index]} when {@code pointer} addresses an element of {@code type}: of a named array,
     * or of any other pointer viewed as an array of {@code type} ({@code ((float *) p)[i]}); else null.
     */
    private String element(S.Expr pointer, Type type) {
        if (pointer instanceof S.ElementAddress(var address, var base, var index, var element) && element.equals(type) && !packedInBytes(base, element)) {
            var name = arrayName(base, type);
            if (name == null && deviceFunction != null) {
                // A device function's pointers may be const string rows: keep the checked cast.
                return null;
            }
            var array = name != null ? name : "((" + pointerTo(base, type) + ") " + wrap(expr(base), UNARY) + ")";
            return array + "[" + expr(index).text + "]";
        }
        var array = arrayName(pointer, type);
        return array != null ? array + "[0]" : null;
    }

    /**
     * True when element {@code element} of {@code base} lives in memory the host packed and C would
     * lay out with another stride (a 3-lane vector): such an element is addressed in bytes. A local
     * array is declared in C, so C's stride is the right one there.
     */
    private static boolean packedInBytes(S.Expr base, Type element) {
        return !(base instanceof S.AllocaRef) && !Structurizer.packedLikeC(element);
    }

    private record DynamicShared(String declaration, Map<S.Alloca, Long> offsets, long bytes) {
    }

    /**
     * Where each local array goes when the kernel's local arrays add up to more than
     * {@link DynamicSharedMemory#STATIC_LIMIT_BYTES}: aligned offsets into one dynamic shared buffer.
     * Null when they fit as static arrays, when the dialect has no dynamic shared memory, or when an
     * element size is unknown.
     */
    private DynamicShared dynamicSharedLayout(S.Kernel k) {
        var declaration = dialect.dynamicSharedBuffer(DynamicSharedMemory.BUFFER_NAME, DynamicSharedMemory.ALIGNMENT_BYTES);
        if (declaration.isEmpty()) {
            return null;
        }
        var offsets = new IdentityHashMap<S.Alloca, Long>();
        long bytes = 0;
        for (var alloca : k.allocas()) {
            var a = alloca.kind();
            if (a.space() != AddressSpace.SHARED) {
                continue;
            }
            long element = elementBytes(a.element());
            if (element <= 0) {
                return null;
            }
            bytes = DynamicSharedMemory.align(bytes);
            offsets.put(alloca, bytes);
            bytes += element * a.count();
        }
        return bytes > DynamicSharedMemory.STATIC_LIMIT_BYTES ? new DynamicShared(declaration.get(), offsets, bytes) : null;
    }

    private static long elementBytes(Type type) {
        return switch (type) {
            case Type.IntType i -> Math.max(1, i.bits() / 8);
            case Type.FloatType f -> f.bits() / 8;
            case Type.VectorType(var element, var length) -> length == 4 && element.equals(Type.F16) ? 8 : elementBytes(element) * length;
            default -> -1;
        };
    }

    /** The C name of a typed data pointer or local array whose elements have {@code type}, else null. */
    private String arrayName(S.Expr base, Type type) {
        if (base instanceof S.VarRef(var v) && type.equals(elementTypes.get(v))) {
            return names.get(v);
        }
        if (base instanceof S.AllocaRef(var alloca) && alloca.kind().element().equals(type)) {
            return allocaNames.get(alloca);
        }
        return null;
    }


    private static String wrap(R r, int min) {
        return r.prec >= min ? r.text : "(" + r.text + ")";
    }

    /** The negation of a condition: the complement predicate for comparisons, otherwise {@code !(…)}. */
    private String negate(S.Expr condition) {
        return complement(condition).map(c -> expr(c).text).orElseGet(() -> "!" + wrap(expr(condition), UNARY));
    }

    /**
     * The exact logical complement of a comparison: integer predicates invert directly; a floating-point
     * predicate's complement swaps ordered and unordered ({@code !(x OGT y) == x ULE y}), so NaN
     * behaviour is preserved.
     */
    private static java.util.Optional<S.Expr> complement(S.Expr condition) {
        if (!(condition instanceof S.Op(var inst, var ops))) {
            return java.util.Optional.empty();
        }
        Opcode complemented = switch (inst.opcode()) {
            case Opcode.ICmp(var p) -> new Opcode.ICmp(switch (p) {
                case EQ -> IntPredicate.NE;
                case NE -> IntPredicate.EQ;
                case SLT -> IntPredicate.SGE;
                case SGE -> IntPredicate.SLT;
                case SGT -> IntPredicate.SLE;
                case SLE -> IntPredicate.SGT;
                case ULT -> IntPredicate.UGE;
                case UGE -> IntPredicate.ULT;
                case UGT -> IntPredicate.ULE;
                case ULE -> IntPredicate.UGT;
            });
            case Opcode.FCmp(var p) -> new Opcode.FCmp(switch (p) {
                case OEQ -> FloatPredicate.UNE;
                case UNE -> FloatPredicate.OEQ;
                case OGT -> FloatPredicate.ULE;
                case ULE -> FloatPredicate.OGT;
                case OGE -> FloatPredicate.ULT;
                case ULT -> FloatPredicate.OGE;
                case OLT -> FloatPredicate.UGE;
                case UGE -> FloatPredicate.OLT;
                case OLE -> FloatPredicate.UGT;
                case UGT -> FloatPredicate.OLE;
                case ONE -> FloatPredicate.UEQ;
                case UEQ -> FloatPredicate.ONE;
                case ORD -> FloatPredicate.UNO;
                case UNO -> FloatPredicate.ORD;
            });
            default -> null;
        };
        return complemented == null ? java.util.Optional.empty() : java.util.Optional.of(new S.Op(new Inst(complemented, Type.I1), ops));
    }

    /** Unordered float tests print as {@code !(…)}; their ordered complement reads as plain C. */
    private static boolean prefersComplement(S.Expr condition) {
        return condition instanceof S.Op(var inst, var ops) && inst.opcode() instanceof Opcode.FCmp(var p)
                && (p == FloatPredicate.ULT || p == FloatPredicate.ULE || p == FloatPredicate.UGT || p == FloatPredicate.UGE || p == FloatPredicate.UEQ);
    }

    // ---------------------------------------------------------------- types and names

    private String declaration(Type type, String name) {
        return type instanceof Type.PointerType ? typeName(type) + name : typeName(type) + " " + name;
    }

    /** The C core's own types; the dialect spells the rest (pointers, half, bfloat16, vectors). */
    /** A zero of an array element type. */
    private String zero(Type type) {
        return switch (type) {
            case Type.FloatType f -> floatConstant(0.0, type).text;
            case Type.VectorType(var element, var length) -> dialect.vector(typeName(type), java.util.Collections.nCopies(length, zero(element)));
            default -> "0";
        };
    }

    private String typeName(Type type) {
        return switch (type) {
            case IntType(var bits) -> dialect.integerName(bits);
            case FloatType f when f.kind() == FloatType.Kind.F32 -> "float";
            case FloatType f when f.kind() == FloatType.Kind.F64 -> "double";
            case Type.PointerType(var space) -> pointer(space, "unsigned char");
            case Type.TileType t when !t.view() -> dialect.tileType(t);
            case Type.VoidType v -> "void";
            default -> dialect.typeName(type, features).orElseThrow(() -> new EmitException("TC-E4001", "type " + type.text() + " is not supported on " + target.dialect() + " yet"));
        };
    }

    /** The typed data pointer of {@code v}, whose elements are {@code element}: {@code float *}. */
    private String dataPointer(S.Var v, Type element) {
        return pointer(space(v.type()), typeName(element));
    }

    /** A pointer to {@code element} in the address space of {@code pointer}. */
    private String pointerTo(S.Expr pointer, Type element) {
        return pointer(space(pointer.type()), typeName(element));
    }

    /** A pointer type: the dialect's pointee and a star, {@code float *}. */
    private String pointer(AddressSpace space, String element) {
        return dialect.pointee(space, element) + " *";
    }

    /**
     * A local's declaration split into the part a group shares and its own declarator: {@code float}
     * and {@code *a_data} for a data pointer, {@code int} and {@code i} for a scalar.
     */
    private record Declarator(String base, boolean pointer, String name) {
    }

    private Declarator declarator(S.Var v) {
        var name = names.get(v);
        var element = elementTypes.get(v);
        if (element != null) {
            return new Declarator((deviceFunction != null ? "const " : "") + dialect.pointee(space(v.type()), typeName(element)), true, name);
        }
        if (v.type() instanceof Type.PointerType(var space)) {
            // In a device function a pointer local may hold a string row, which is const; the only stores
            // DeviceFunctionCheck lets through go directly into private arrays, never through a local.
            return new Declarator((deviceFunction != null ? "const " : "") + dialect.pointee(space, "unsigned char"), true, name);
        }
        return new Declarator(typeName(v.type()), false, name);
    }

    private static AddressSpace space(Type pointer) {
        return pointer instanceof Type.PointerType(var space) ? space : AddressSpace.GLOBAL;
    }

    /** The element types of a CUDA Tile kernel's values: their headers follow the tile prelude. */
    private void tileFeatures(Function f) {
        features.add(CDialect.Feature.TILES);
        f.blocks().stream().flatMap(b -> b.insts().stream()).forEach(i -> {
            if (i.opcode() instanceof Opcode.Intrinsic(var name)) {
                TileLibrary.routine(name).ifPresent(r -> features.add(MathDxSpellings.feature(r.library())));
            }
            if (i.type() instanceof Type.TileType t) {
                switch (t.dtype()) {
                    case "F16" -> features.add(CDialect.Feature.HALF);
                    case "BF16" -> features.add(CDialect.Feature.BFLOAT16);
                    case "FP8_E4M3", "FP8_E5M2" -> features.add(CDialect.Feature.FP8);
                    default -> {
                    }
                }
            }
        });
    }

    private String unsignedName(Type type) {
        return dialect.unsignedName(type instanceof IntType(var bits) ? bits : 32);
    }

    private String cIdentifier(String name, Set<String> used) {
        return Naming.of(target.dialect()).identifier(name, used);
    }

    /** The intrinsic of a read-only table of constants (the frontend's constant tables). */
    static final String TABLE = "tc.table";

    private static Type tableElement(String text) {
        return switch (text) {
            case "i8" -> Type.I8;
            case "i16" -> Type.I16;
            case "i32" -> Type.I32;
            case "i64" -> Type.I64;
            case "f32" -> Type.F32;
            case "f64" -> Type.F64;
            default -> throw new EmitException("TC-E4001", "constant table of " + text);
        };
    }

    /**
     * A table's initialiser, from the raw bits the frontend recorded: floating point as exact hex literals,
     * integers cast to the element type (so INT_MIN is not a narrowing conversion in a brace list).
     */
    private String tableValues(Type element, String bits) {
        var out = new ArrayList<String>();
        for (var word : bits.isEmpty() ? new String[0] : bits.split(",")) {
            long raw = Long.parseLong(word);
            if (element.equals(Type.F64)) {
                double d = Double.longBitsToDouble(raw);
                if (Double.isNaN(d) || Double.isInfinite(d)) {
                    throw new EmitException("TC-E4001", "constant table holding " + d);
                }
                out.add(Double.toHexString(d));
            } else if (element.equals(Type.F32)) {
                float f = Float.intBitsToFloat((int) raw);
                if (Float.isNaN(f) || Float.isInfinite(f)) {
                    throw new EmitException("TC-E4001", "constant table holding " + f);
                }
                out.add(Float.toHexString(f) + "f");
            } else if (element.equals(Type.I64)) {
                out.add("(" + typeName(element) + ") 0x" + Long.toHexString(raw) + "ULL");
            } else {
                out.add("(" + typeName(element) + ") " + raw);
            }
        }
        return String.join(", ", out);
    }

    private static EmitException unsupported(Inst inst, String why) {
        return new EmitException("TC-E4001", "'" + inst.opcode().mnemonic() + "': " + why);
    }
}
