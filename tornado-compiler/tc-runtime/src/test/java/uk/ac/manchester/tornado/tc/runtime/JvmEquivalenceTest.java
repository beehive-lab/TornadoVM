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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.frontend.Frontend;
import uk.ac.manchester.tornado.tc.ir.AddressSpace;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IrModule;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Verifier;
import uk.ac.manchester.tornado.tc.ir.interp.Bits;
import uk.ac.manchester.tornado.tc.ir.interp.Interpreter;
import uk.ac.manchester.tornado.tc.ir.interp.Memory;
import uk.ac.manchester.tornado.tc.ir.interp.Values;
import uk.ac.manchester.tornado.tc.ir.interp.WorkGroup;
import uk.ac.manchester.tornado.tc.opt.Inliner;
import uk.ac.manchester.tornado.tc.opt.NoWrapInference;
import uk.ac.manchester.tornado.tc.opt.PassManager;

/**
 * TC computes what Java computes: every static test kernel with primitive, Java-array or TornadoVM
 * native-array parameters is run on the JVM and its TC-SSA is interpreted on the same inputs, straight
 * from the frontend and again after inlining and the standard pipeline. Results and arrays are compared
 * bit for bit (NaNs as a class). Inputs on which Java throws (an index out of bounds, a division by
 * zero) are skipped: TC leaves those undefined. Functions that call math other than the correctly
 * rounded ones are skipped too: TC uses the device's library there, not StrictMath. Kernels with a
 * KernelContext run as one work-group, in the order of {@link WorkGroup} on both sides, so that barriers,
 * shared arrays and atomics are covered. Needs no GPU.
 */
public class JvmEquivalenceTest {

    private static final Path CLASSES = Path.of("../tc-frontend/target/test-classes");
    private static final String PACKAGE = "uk.ac.manchester.tornado.tc.frontend.kernels.";
    private static final Set<String> EXACT_MATH = Set.of("abs", "min", "max", "sqrt", "fma", "floor", "ceil", "rint");
    /** Kernels that TC refuses after the frontend on purpose: this one writes to a fragment it was passed. */
    private static final Set<String> REFUSED = Set.of("RegressionKernels.fragmentWrittenInHelper");
    private static final int INPUTS = 24;
    private static final int LENGTH = 16;

    @Test
    public void testKernelsComputeWhatJavaComputes() throws Exception {
        var report = compareAll(CLASSES, PACKAGE);
        assertTrue(report.methods > 20, "kernels compared: " + report.methods);
        assertTrue(report.mismatches.isEmpty(), String.join("\n", report.mismatches.subList(0, Math.min(20, report.mismatches.size()))));
    }

    /**
     * The same over another tree of compiled kernels, when {@code -Dtc.jvm.classes=<dir>} names one (for
     * example tornado-unittests/target/classes); reports mismatches without failing.
     */
    @Test
    public void moreKernelsWhenAsked() throws Exception {
        var dir = System.getProperty("tc.jvm.classes");
        if (dir == null) {
            return;
        }
        var report = compareAll(Path.of(dir), System.getProperty("tc.jvm.package", ""));
        report.mismatches.forEach(m -> System.out.println("[JvmEquivalenceTest] MISMATCH " + m));
    }

    private record Report(int methods, List<String> mismatches) {
    }

    private static Report compareAll(Path classes, String pkg) throws Exception {
        var urls = new URL[] { classes.toUri().toURL(), Path.of("../../tornado-api/target/classes").toUri().toURL(), CLASSES.toUri().toURL() };
        var mismatches = new ArrayList<String>();
        var skipped = new TreeMap<String, Integer>();
        var divergent = new TreeSet<String>();
        int methods = 0;
        int runs = 0;
        int synchronising = 0;
        int synchronisingRuns = 0;
        var noRun = new TreeSet<String>();
        try (var loader = new URLClassLoader(urls, JvmEquivalenceTest.class.getClassLoader()); var files = Files.walk(classes.resolve(pkg.replace('.', '/')))) {
            var source = Frontend.BytecodeSource.classLoader(loader);
            for (var f : files.filter(p -> p.toString().endsWith(".class") && !p.toString().contains("$") && !p.toString().endsWith("module-info.class")).sorted().toList()) {
                Class<?> cls;
                try {
                    cls = Class.forName(classes.relativize(f).toString().replace(".class", "").replace(File.separatorChar, '.'), false, loader);
                } catch (Throwable e) {
                    continue;
                }
                Method[] declared;
                try {
                    declared = cls.getDeclaredMethods();
                } catch (Throwable e) {
                    continue;
                }
                for (var m : declared) {
                    if (!Modifier.isStatic(m.getModifiers()) || !Modifier.isPublic(m.getModifiers()) || m.getName().equals("main")) {
                        continue;
                    }
                    var why = unsupported(m);
                    if (why != null) {
                        skipped.merge(why, 1, Integer::sum);
                        continue;
                    }
                    Frontend.ModuleResult translated;
                    try {
                        translated = Frontend.translateWithCallees(source, cls.getName(), m.getName(), descriptor(m));
                    } catch (RuntimeException e) {
                        skipped.merge("frontend exception", 1, Integer::sum);
                        continue;
                    }
                    if (translated.module().isEmpty()) {
                        skipped.merge("not compiled by TC", 1, Integer::sum);
                        continue;
                    }
                    var module = translated.module().get();
                    var kernel = module.functions().get(0);
                    var math = inexactMath(module);
                    if (math != null) {
                        skipped.merge("device math (" + math + ")", 1, Integer::sum);
                        continue;
                    }
                    methods++;
                    var optimised = optimised(module, cls.getSimpleName() + "." + m.getName(), mismatches);
                    int threads = usesContext(m) ? THREADS : 1;
                    if (threads > 1 && collective(module)) {
                        skipped.merge("KernelContext with warp, tensor-core or AtomicInteger operations", 1, Integer::sum);
                        methods--;
                        continue;
                    }
                    int runsBefore = runs;
                    for (int input = 0; input < INPUTS; input++) {
                        var random = new Random(31L * input + m.getName().hashCode());
                        var javaArgs = javaArguments(m, random, input);
                        var irArgsFrontend = irArguments(m, javaArgs, kernel);
                        var irArgsOptimised = irArguments(m, javaArgs, kernel);
                        // The interpreter first: its fuel bounds a loop that runs ~2^31 times on an edge value.
                        var frontendOutcome = runAll(module, kernel, irArgsFrontend, threads);
                        if (frontendOutcome instanceof Interpreter.Outcome.OutOfFuel || frontendOutcome instanceof Interpreter.Outcome.Unsupported) {
                            continue;
                        }
                        Object expected = null;
                        try {
                            expected = threads == 1 ? within(() -> m.invoke(null, javaArgs.toArray())) : within(() -> invokeGroup(m, javaArgs, threads, loader));
                        } catch (InvocationTargetException e) {
                            if (e.getCause() instanceof WorkGroup.DivergentBarrierException) {
                                divergent.add(cls.getSimpleName() + "." + m.getName());
                            }
                            continue; // Java throws: TC leaves this input undefined
                        } catch (java.util.concurrent.TimeoutException e) {
                            continue;
                        }
                        runs++;
                        var where = cls.getSimpleName() + "." + m.getName() + " (input " + input + (threads > 1 ? ", " + threads + " threads" : "") + ")";
                        compare("frontend", where, m, kernel, frontendOutcome, expected, javaArgs, irArgsFrontend, mismatches);
                        if (optimised != null) {
                            compare("optimised", where, m, optimised, runAll(null, optimised, irArgsOptimised, threads), expected, javaArgs, irArgsOptimised, mismatches);
                        }
                    }
                    if (threads > 1 && synchronises(module)) {
                        synchronising++;
                        synchronisingRuns += runs - runsBefore;
                        if (runs == runsBefore) {
                            noRun.add(cls.getSimpleName() + "." + m.getName());
                        }
                    }
                }
            }
        }
        System.out.println("[JvmEquivalenceTest] " + classes + ": " + methods + " kernels, " + runs + " runs compared with the JVM, " + mismatches.size() + " mismatches; " + synchronising + " of the kernels (" + synchronisingRuns + " runs) use barriers, shared arrays or atomics"
                + (noRun.isEmpty() ? "" : ", of which no input ends normally for " + noRun) + "; skipped " + skipped
                + (divergent.isEmpty() ? "" : "; with a barrier that some threads miss " + divergent));
        return new Report(methods, mismatches);
    }

    private static final int THREADS = 16;

    /** One thread, or one work-group of {@code n} threads. */
    private static Interpreter.Outcome runAll(IrModule module, Function fn, List<Object> args, int n) {
        return n == 1 ? new Interpreter(module).run(fn, args, Interpreter.Thread.single(), FUEL) : Interpreter.runGroup(module, fn, args, new long[] { n, 1, 1 }, FUEL);
    }

    private static final long FUEL = 5_000_000;

    private static boolean usesContext(Method m) {
        for (var p : m.getParameterTypes()) {
            if (p.getName().equals(KERNEL_CONTEXT)) {
                return true;
            }
        }
        return false;
    }

    /** The threads of the kernel communicate: through barriers, shared memory or atomic operations. */
    private static boolean synchronises(IrModule module) {
        for (var fn : module.functions()) {
            for (var b : fn.blocks()) {
                for (Inst inst : b.insts()) {
                    if (inst.opcode() instanceof Opcode.Alloca(var space, var elem, var count) && space == AddressSpace.SHARED || inst.opcode() instanceof Opcode.Intrinsic(var name)
                            && (name.startsWith("tornado.barrier") || name.startsWith("tornado.atomic.") || name.equals("tornado.local_array"))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Warp and tensor-core operations have no definition in Java, and AtomicInteger counters are not interpreted. */
    private static boolean collective(IrModule module) {
        for (var fn : module.functions()) {
            for (var b : fn.blocks()) {
                for (Inst inst : b.insts()) {
                    if (inst.opcode() instanceof Opcode.Intrinsic(var name) && (name.startsWith("tornado.atomic_int") || name.startsWith("tornado.simd") || name.startsWith("tornado.mma")
                            || name.startsWith("tornado.fragment"))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Calls the kernel once per thread of one work-group of {@code n}, each with a context of its own. */
    private static Object invokeGroup(Method m, List<Object> args, int n, ClassLoader loader) throws Exception {
        var context = Class.forName(GROUP_CONTEXT, true, loader).getConstructor(Runnable.class, BiFunction.class);
        var group = new WorkGroup(n);
        BiFunction<Object, Supplier<Object>, Object> shared = group::shared;
        var result = new Object[1];
        group.run(t -> {
            var own = new ArrayList<>(args);
            for (int i = 0; i < own.size(); i++) {
                if (m.getParameterTypes()[i].getName().equals(KERNEL_CONTEXT)) {
                    own.set(i, context.newInstance((Runnable) group::barrier, shared));
                }
            }
            setThread(own, t, n);
            result[0] = m.invoke(null, own.toArray());
        });
        return result[0];
    }

    private static final String GROUP_CONTEXT = PACKAGE + "GroupContext";

    /** Sets a KernelContext argument's indices to thread {@code t} of one work-group of {@code n} (x only). */
    private static void setThread(List<Object> javaArgs, int t, int n) throws Exception {
        for (var a : javaArgs) {
            if (a != null && a.getClass().getName().equals(GROUP_CONTEXT)) {
                set(a, "globalIdx", t);
                set(a, "localIdx", t);
                set(a, "groupIdx", 0);
                set(a, "globalGroupSizeX", n);
                set(a, "localGroupSizeX", n);
                for (var f : new String[] { "globalIdy", "globalIdz", "localIdy", "localIdz", "groupIdy", "groupIdz" }) {
                    set(a, f, 0);
                }
                for (var f : new String[] { "globalGroupSizeY", "globalGroupSizeZ", "localGroupSizeY", "localGroupSizeZ" }) {
                    set(a, f, 1);
                }
            }
        }
    }

    private static void set(Object o, String field, int value) throws Exception {
        java.lang.reflect.Field f;
        try {
            f = o.getClass().getField(field);
        } catch (NoSuchFieldException e) {
            return;
        }
        f.setAccessible(true);
        f.set(o, value);
    }

    private static final String KERNEL_CONTEXT = "uk.ac.manchester.tornado.api.KernelContext";

    /** Runs the kernel on the JVM, giving up after a few seconds (the thread is a daemon and is abandoned). */
    private static Object within(Callable<Object> kernel) throws Exception {
        var result = new java.util.concurrent.CompletableFuture<Object>();
        var thread = new Thread(() -> {
            try {
                result.complete(kernel.call());
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        });
        thread.setDaemon(true);
        thread.start();
        try {
            return result.get(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof InvocationTargetException ite) {
                throw ite;
            }
            throw new InvocationTargetException(e.getCause());
        }
    }

    /** Inlined and optimised as TcCompiler does before ABI lowering; null when a pass throws or the verifier rejects the result, which is a mismatch. */
    private static Function optimised(IrModule module, String where, List<String> mismatches) {
        try {
            var copy = new IrModule();
            for (var fn : module.functions()) {
                copy.add(fn.copy());
            }
            var kernel = copy.functions().get(0);
            if (copy.functions().size() > 1) {
                Inliner.run(copy, kernel);
            }
            PassManager.standard(Verifier.Stage.PRE_ABI).run(kernel);
            // The interpreter traps if arithmetic marked nsw overflows.
            new NoWrapInference().run(kernel);
            return kernel;
        } catch (RuntimeException e) {
            if (!REFUSED.contains(where)) {
                mismatches.add(where + " optimised: " + String.valueOf(e.getMessage()).lines().limit(2).collect(Collectors.joining(" ")));
            }
            return null;
        }
    }

    private static void compare(String stage, String where, Method m, Function fn, Interpreter.Outcome outcome, Object expected, List<Object> javaArgs, List<Object> irArgs,
            List<String> mismatches) throws Exception {
        switch (outcome) {
            case Interpreter.Outcome.Unsupported u -> {
                return;
            }
            case Interpreter.Outcome.Trapped(var why, var at) -> mismatches.add(stage + " " + where + ": traps (" + why + " at " + at + ") where Java returns");
            case Interpreter.Outcome.OutOfFuel o -> mismatches.add(stage + " " + where + ": runs out of fuel where Java returns");
            case Interpreter.Outcome.Returned(var value) -> {
                if (m.getReturnType() != void.class) {
                    var ir = fromJava(expected, m.getReturnType(), fn.returnType());
                    if (!Values.same(ir, value, fn.returnType())) {
                        mismatches.add(stage + " " + where + ": returns " + Values.format(value, fn.returnType()) + ", Java " + Values.format(ir, fn.returnType()));
                        return;
                    }
                }
                for (int i = 0; i < javaArgs.size(); i++) {
                    if (irArgs.get(i) instanceof Memory.Ref ref) {
                        var javaBlock = toBlock(javaArgs.get(i), ref.block().element(), "java");
                        var diff = Values.difference(javaBlock, ref.block());
                        if (diff.isPresent()) {
                            mismatches.add(stage + " " + where + ": argument " + i + " differs: " + diff.get() + " (Java first)");
                            return;
                        }
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- arguments

    private static String unsupported(Method m) {
        for (var p : m.getParameterTypes()) {
            if (!(p.isPrimitive() || p.isArray() && p.getComponentType().isPrimitive() || nativeArray(p) != null || p.getName().equals(KERNEL_CONTEXT))) {
                return "parameter " + p.getSimpleName();
            }
        }
        var r = m.getReturnType();
        return r.isPrimitive() ? null : "returns " + r.getSimpleName();
    }

    /** The element type of a TornadoVM native array class, or null. */
    private static Type nativeArray(Class<?> c) {
        return switch (c.getName()) {
            case "uk.ac.manchester.tornado.api.types.arrays.FloatArray" -> Type.F32;
            case "uk.ac.manchester.tornado.api.types.arrays.DoubleArray" -> Type.F64;
            case "uk.ac.manchester.tornado.api.types.arrays.IntArray" -> Type.I32;
            case "uk.ac.manchester.tornado.api.types.arrays.LongArray" -> Type.I64;
            case "uk.ac.manchester.tornado.api.types.arrays.ShortArray" -> Type.I16;
            case "uk.ac.manchester.tornado.api.types.arrays.ByteArray" -> Type.I8;
            default -> null;
        };
    }

    private static List<Object> javaArguments(Method m, Random random, int input) throws Exception {
        var out = new ArrayList<Object>();
        for (var p : m.getParameterTypes()) {
            out.add(javaValue(p, random, input));
        }
        return out;
    }

    private static Object javaValue(Class<?> p, Random random, int input) throws Exception {
        boolean small = input % 2 == 0;
        if (p == int.class) {
            return small ? random.nextInt(LENGTH) : edgeInt(random);
        }
        if (p == long.class) {
            return small ? (long) random.nextInt(LENGTH) : (long) edgeInt(random) * (random.nextBoolean() ? 1 : 0x1_0000_0001L);
        }
        if (p == short.class) {
            return (short) (small ? random.nextInt(LENGTH) : edgeInt(random));
        }
        if (p == byte.class) {
            return (byte) (small ? random.nextInt(LENGTH) : edgeInt(random));
        }
        if (p == char.class) {
            return (char) (small ? random.nextInt(LENGTH) : edgeInt(random));
        }
        if (p == boolean.class) {
            return random.nextBoolean();
        }
        if (p == float.class) {
            return (float) edgeDouble(random);
        }
        if (p == double.class) {
            return edgeDouble(random);
        }
        if (p.getName().equals(KERNEL_CONTEXT)) {
            return p.getConstructor().newInstance();
        }
        if (p.isArray()) {
            var c = p.getComponentType();
            var array = java.lang.reflect.Array.newInstance(c, LENGTH);
            for (int i = 0; i < LENGTH; i++) {
                java.lang.reflect.Array.set(array, i, javaValue(c, random, 0));
            }
            return array;
        }
        var element = nativeArray(p);
        var array = p.getConstructor(int.class).newInstance(LENGTH);
        var setter = p.getMethod("set", int.class, primitive(element));
        for (int i = 0; i < LENGTH; i++) {
            setter.invoke(array, i, javaValue(primitive(element), random, 0));
        }
        return array;
    }

    private static Class<?> primitive(Type t) {
        return switch (t.text()) {
            case "f32" -> float.class;
            case "f64" -> double.class;
            case "i64" -> long.class;
            case "i16" -> short.class;
            case "i8" -> byte.class;
            default -> int.class;
        };
    }

    private static int edgeInt(Random random) {
        int[] edges = { 0, 1, -1, 2, 7, 31, 32, 33, Integer.MAX_VALUE, Integer.MIN_VALUE, 255, -128, 65535 };
        return random.nextInt(3) == 0 ? random.nextInt() : edges[random.nextInt(edges.length)];
    }

    private static double edgeDouble(Random random) {
        double[] edges = { 0.0, -0.0, 1.0, -1.0, 0.5, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1e30, Float.MIN_VALUE, 3.0e9 };
        return random.nextInt(3) == 0 ? edges[random.nextInt(edges.length)] : (random.nextDouble() - 0.5) * 200;
    }

    /** The interpreter's arguments for {@code javaArgs}: copies, so the JVM run does not share them. */
    private static List<Object> irArguments(Method m, List<Object> javaArgs, Function kernel) throws Exception {
        var out = new ArrayList<Object>();
        var params = kernel.params();
        for (int i = 0; i < javaArgs.size(); i++) {
            var type = params.get(i).type();
            if (type instanceof Type.ObjectType) {
                out.add(null); // the KernelContext: its fields become intrinsics
            } else if (type instanceof Type.ArrayType(var element)) {
                out.add(new Memory.Ref(toBlock(javaArgs.get(i), element, "%" + params.get(i).name()), 0));
            } else {
                out.add(fromJava(javaArgs.get(i), m.getParameterTypes()[i], type));
            }
        }
        return out;
    }

    /** A Java scalar as the interpreter holds it for {@code type}. */
    private static Object fromJava(Object v, Class<?> javaType, Type type) {
        return switch (v) {
            case Float f -> Bits.fromFloat(f, (Type.FloatType) type);
            case Double d -> Double.doubleToRawLongBits(d);
            case Boolean b -> b ? 1L : 0L;
            case Character c -> Bits.wrap(c, type);
            case Number n -> Bits.wrap(n.longValue(), type);
            default -> throw new IllegalArgumentException(String.valueOf(v));
        };
    }

    /** The current contents of a Java or native array as a memory block of {@code element}s. */
    private static Memory.Block toBlock(Object array, Type element, String name) throws Exception {
        int size = Memory.size(element);
        int length = array.getClass().isArray() ? java.lang.reflect.Array.getLength(array) : (int) array.getClass().getMethod("getSize").invoke(array);
        var block = new Memory.Block(name, AddressSpace.GLOBAL, element, length * size);
        var getter = array.getClass().isArray() ? null : array.getClass().getMethod("get", int.class);
        for (int i = 0; i < length; i++) {
            Object v = getter == null ? java.lang.reflect.Array.get(array, i) : getter.invoke(array, i);
            long raw = switch (v) {
                case Float f -> Float.floatToRawIntBits(f) & 0xffff_ffffL;
                case Double d -> Double.doubleToRawLongBits(d);
                case Boolean b -> b ? 1 : 0;
                case Character c -> c;
                case Number n -> n.longValue();
                default -> throw new IllegalArgumentException(String.valueOf(v));
            };
            block.write((long) i * size, size, raw);
        }
        return block;
    }

    private static String inexactMath(IrModule module) {
        for (var fn : module.functions()) {
            for (var b : fn.blocks()) {
                for (Inst inst : b.insts()) {
                    if (inst.opcode() instanceof Opcode.Intrinsic(var name) && name.startsWith("math.") && !EXACT_MATH.contains(name.substring(5))) {
                        return name;
                    }
                }
            }
        }
        return null;
    }

    private static String descriptor(Method m) {
        var sb = new StringBuilder("(");
        for (var p : m.getParameterTypes()) {
            sb.append(p.descriptorString());
        }
        return sb.append(')').append(m.getReturnType().descriptorString()).toString();
    }
}
