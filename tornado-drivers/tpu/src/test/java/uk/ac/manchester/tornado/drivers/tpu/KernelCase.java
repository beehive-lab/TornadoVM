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
package uk.ac.manchester.tornado.drivers.tpu;

import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;

/**
 * A kernel of {@link TestKernels}, the grid it runs on and its arguments.
 *
 * @param tolerance the relative difference allowed between floating-point results; 0 compares bits
 */
record KernelCase(String kernel, long[] global, long[] local, double tolerance, Supplier<Object[]> arguments, Task task) {

    interface Task {
        void addTo(TaskGraph graph, KernelContext context, Object[] arguments);
    }

    @SuppressWarnings("unchecked")
    private static <T> T at(Object[] arguments, int i) {
        return (T) arguments[i];
    }

    private static long[] size(long... sizes) {
        return sizes;
    }

    static List<KernelCase> all() {
        return List.of( //
                new KernelCase("vectorAdd", size(1024), size(64), 0, () -> new Object[] { floats(1000, 1), floats(1000, 2), new FloatArray(1000), 1000 },
                        (g, c, a) -> g.task("t", TestKernels::vectorAdd, c, at(a, 0), at(a, 1), at(a, 2), at(a, 3))),
                new KernelCase("saxpyPositive", size(512), size(64), 1e-6, () -> new Object[] { floats(500, 1), floats(500, 2), 2.5f, 500 },
                        (g, c, a) -> g.task("t", TestKernels::saxpyPositive, c, at(a, 0), at(a, 1), at(a, 2), at(a, 3))),
                new KernelCase("matrixMultiply", size(48, 48), size(8, 8), 1e-4, () -> new Object[] { floats(48 * 48, 1), floats(48 * 48, 2), new FloatArray(48 * 48), 48 },
                        (g, c, a) -> g.task("t", TestKernels::matrixMultiply, c, at(a, 0), at(a, 1), at(a, 2), at(a, 3))),
                new KernelCase("matrixMultiply", size(48, 48), size(8, 8), 1e-4, () -> new Object[] { floats(45 * 45, 1), floats(45 * 45, 2), new FloatArray(45 * 45), 45 },
                        (g, c, a) -> g.task("t", TestKernels::matrixMultiply, c, at(a, 0), at(a, 1), at(a, 2), at(a, 3))),
                new KernelCase("stencil", size(64, 64), size(8, 8), 1e-6, () -> new Object[] { floats(64 * 64, 1), new FloatArray(64 * 64), 64 },
                        (g, c, a) -> g.task("t", TestKernels::stencil, c, at(a, 0), at(a, 1), at(a, 2))),
                new KernelCase("reverseInGroup", size(256), size(16), 0, () -> new Object[] { ints(256, 1), new IntArray(256), 256 },
                        (g, c, a) -> g.task("t", TestKernels::reverseInGroup, c, at(a, 0), at(a, 1), at(a, 2))),
                new KernelCase("groupSums", size(512), size(32), 1e-4, () -> new Object[] { floats(500, 1), new FloatArray(16), 500 },
                        (g, c, a) -> g.task("t", TestKernels::groupSums, c, at(a, 0), at(a, 1), at(a, 2))),
                // Points at the edge of the set leave it later or earlier as products and sums are rounded together or not: few enough iterations not to see that.
                new KernelCase("mandelbrot", size(64, 64), size(8, 8), 0, () -> new Object[] { new IntArray(64 * 64), 64, 70 },
                        (g, c, a) -> g.task("t", TestKernels::mandelbrot, c, at(a, 0), at(a, 1), at(a, 2))),
                new KernelCase("histogram", size(2048), size(64), 0, () -> new Object[] { ints(2000, 1), new IntArray(16), 2000 },
                        (g, c, a) -> g.task("t", TestKernels::histogram, c, at(a, 0), at(a, 1), at(a, 2))),
                new KernelCase("histogramOfBlocks", size(32), size(8), 0, () -> new Object[] { ints(30 * 100, 1), new IntArray(16), 30, 100 },
                        (g, c, a) -> g.task("t", TestKernels::histogramOfBlocks, c, at(a, 0), at(a, 1), at(a, 2), at(a, 3))),
                new KernelCase("nBody", size(128), size(32), 1e-3, () -> new Object[] { floats(4 * 128, 1), new FloatArray(3 * 128), 128 },
                        (g, c, a) -> g.task("t", TestKernels::nBody, c, at(a, 0), at(a, 1), at(a, 2))),
                new KernelCase("convolution", size(256), size(32), 1e-4, () -> new Object[] { floats(250, 1), floats(9, 2), new FloatArray(250), 250, 4 },
                        (g, c, a) -> g.task("t", TestKernels::convolution, c, at(a, 0), at(a, 1), at(a, 2), at(a, 3), at(a, 4))),
                new KernelCase("xorShift", size(64), size(16), 0, () -> new Object[] { longs(60, 1), new IntArray(60), 60, 1000 },
                        (g, c, a) -> g.task("t", TestKernels::xorShift, c, at(a, 0), at(a, 1), at(a, 2), at(a, 3))),
                new KernelCase("prefixSums", size(128), size(32), 0, () -> new Object[] { ints(120, 1), new IntArray(120), 120 },
                        (g, c, a) -> g.task("t", TestKernels::prefixSums, c, at(a, 0), at(a, 1), at(a, 2))),
                new KernelCase("diffuseInGroup", size(128), size(16), 1e-4, () -> new Object[] { floats(128, 1), 128, 200 },
                        (g, c, a) -> g.task("t", TestKernels::diffuseInGroup, c, at(a, 0), at(a, 1), at(a, 2))),
                new KernelCase("nextMatch", size(256), size(32), 0, () -> new Object[] { ints(250, 1), new IntArray(250), 250, 7 },
                        (g, c, a) -> g.task("t", TestKernels::nextMatch, c, at(a, 0), at(a, 1), at(a, 2), at(a, 3))),
                new KernelCase("countPrimes", size(16), size(4), 0, () -> new Object[] { new IntArray(16), 16, 100 },
                        (g, c, a) -> g.task("t", TestKernels::countPrimes, c, at(a, 0), at(a, 1), at(a, 2))),
                new KernelCase("rowMaxima", size(32), size(8), 0, () -> new Object[] { floats(30 * 70, 1), new FloatArray(30), 30, 70 },
                        (g, c, a) -> g.task("t", TestKernels::rowMaxima, c, at(a, 0), at(a, 1), at(a, 2), at(a, 3))),
                new KernelCase("transpose", size(32, 64), size(8, 8), 0, () -> new Object[] { floats(30 * 60, 1).toHeapArray(), new float[30 * 60], 30, 60 },
                        (g, c, a) -> g.task("t", TestKernels::transpose, c, at(a, 0), at(a, 1), at(a, 2), at(a, 3))),
                new KernelCase("smallTypes", size(128), size(32), 1e-12, KernelCase::smallTypes,
                        (g, c, a) -> g.task("t", TestKernels::smallTypes, c, at(a, 0), at(a, 1), at(a, 2), at(a, 3), at(a, 4))),
                new KernelCase("integerEdges", size(64), size(16), 0, KernelCase::integerEdges,
                        (g, c, a) -> g.task("t", TestKernels::integerEdges, c, at(a, 0), at(a, 1), at(a, 2), at(a, 3), at(a, 4))),
                new KernelCase("wordsInBytes", size(64), size(16), 0, () -> new Object[] { bytes(1000, 1), bytes(1000, 2), 60 },
                        (g, c, a) -> g.task("t", TestKernels::wordsInBytes, c, at(a, 0), at(a, 1), at(a, 2))),
                new KernelCase("deepLoops", size(64), size(16), 0, () -> new Object[] { ints(60, 1), 60 }, //
                        (g, c, a) -> g.task("t", TestKernels::deepLoops, c, at(a, 0), at(a, 1))),
                new KernelCase("permute", size(32), size(8), 0, () -> new Object[] { floats(30 * 20, 1), reversed(30), new FloatArray(30 * 20), 30, 20 },
                        (g, c, a) -> g.task("t", TestKernels::permute, c, at(a, 0), at(a, 1), at(a, 2), at(a, 3), at(a, 4))),
                new KernelCase("scale", size(64), null, 0, () -> new Object[] { floats(64, 1), new FloatArray(64), 3.0f, 64 },
                        (g, c, a) -> g.task("t", TestKernels::scale, c, at(a, 0), at(a, 1), at(a, 2), at(a, 3))));
    }

    /** The arguments after the kernel ran on the JVM. */
    Object[] runOnJvm() {
        var arguments = arguments().get();
        var method = Arrays.stream(TestKernels.class.getDeclaredMethods()).filter(m -> m.getName().equals(kernel)).findFirst().orElseThrow();
        var ones = new long[global.length];
        Arrays.fill(ones, 1);
        JvmGrid.run(global, local == null ? ones : local, context -> {
            var all = new Object[arguments.length + 1];
            all[0] = context;
            System.arraycopy(arguments, 0, all, 1, arguments.length);
            try {
                method.invoke(null, all);
            } catch (IllegalAccessException e) {
                throw new AssertionError(e);
            } catch (InvocationTargetException e) {
                throw new AssertionError(e.getCause());
            }
        });
        return arguments;
    }

    /** What differs between the arrays of {@code expected} and {@code actual}; null when nothing does. */
    String compare(Object[] expected, Object[] actual) {
        for (int i = 0; i < expected.length; i++) {
            var e = values(expected[i]);
            var a = values(actual[i]);
            for (int j = 0; j < e.length; j++) {
                boolean same = e[j].equals(a[j]);
                if (!same && (e[j] instanceof Float || e[j] instanceof Double)) {
                    double x = e[j].doubleValue();
                    double y = a[j].doubleValue();
                    same = x == y || Math.abs(x - y) <= tolerance * Math.max(1, Math.abs(x));
                }
                if (!same) {
                    return kernel + ": argument " + i + " element " + j + " is " + a[j] + ", on the JVM " + e[j];
                }
            }
        }
        return null;
    }

    static Number[] values(Object argument) {
        return switch (argument) {
            case FloatArray f -> values(f.toHeapArray());
            case DoubleArray d -> values(d.toHeapArray());
            case IntArray n -> values(n.toHeapArray());
            case LongArray n -> values(n.toHeapArray());
            case ByteArray b -> values(b.toHeapArray());
            case Object o when o.getClass().isArray() -> {
                var all = new Number[java.lang.reflect.Array.getLength(o)];
                for (int i = 0; i < all.length; i++) {
                    var value = java.lang.reflect.Array.get(o, i);
                    all[i] = value instanceof Character c ? (Number) (int) c : (Number) value;
                }
                yield all;
            }
            case Number n -> new Number[] { n };
            default -> throw new IllegalArgumentException(argument.getClass().getName());
        };
    }

    private static FloatArray floats(int n, int seed) {
        var random = new Random(seed);
        var array = new FloatArray(n);
        for (int i = 0; i < n; i++) {
            array.set(i, random.nextFloat() * 2 - 1);
        }
        return array;
    }

    private static ByteArray bytes(int n, int seed) {
        var values = new byte[n];
        new Random(seed).nextBytes(values);
        return ByteArray.fromArray(values);
    }

    private static IntArray ints(int n, int seed) {
        var random = new Random(seed);
        var array = new IntArray(n);
        for (int i = 0; i < n; i++) {
            array.set(i, random.nextInt(1000));
        }
        return array;
    }

    private static LongArray longs(int n, int seed) {
        var random = new Random(seed);
        var array = new LongArray(n);
        for (int i = 0; i < n; i++) {
            array.set(i, random.nextLong());
        }
        return array;
    }

    private static IntArray reversed(int n) {
        var array = new IntArray(n);
        for (int i = 0; i < n; i++) {
            array.set(i, n - 1 - i);
        }
        return array;
    }

    private static Object[] smallTypes() {
        var random = new Random(5);
        int n = 120;
        var bytes = new ByteArray(n);
        var shorts = new short[n];
        var chars = new char[n];
        var doubles = new DoubleArray(n);
        for (int i = 0; i < n; i++) {
            bytes.set(i, (byte) random.nextInt());
            shorts[i] = (short) random.nextInt();
            chars[i] = (char) random.nextInt();
            doubles.set(i, random.nextDouble() * 100);
        }
        return new Object[] { bytes, shorts, chars, doubles, n };
    }

    private static Object[] integerEdges() {
        int[] edges = { 0, 1, -1, 2, -7, 31, 32, 33, Integer.MIN_VALUE, Integer.MAX_VALUE };
        float[] conversions = { 0.9f, -0.9f, 1e10f, -1e10f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -0.0f };
        int n = 64;
        var a = new IntArray(n);
        var b = new IntArray(n);
        var f = new FloatArray(n);
        for (int i = 0; i < n; i++) {
            a.set(i, edges[i % edges.length]);
            b.set(i, edges[i * 7 / 3 % edges.length]);
            f.set(i, conversions[i % conversions.length]);
        }
        return new Object[] { a, b, new IntArray(8 * n), f, n };
    }
}
