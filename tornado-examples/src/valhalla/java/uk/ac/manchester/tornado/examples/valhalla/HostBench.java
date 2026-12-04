/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.examples.valhalla;

import java.lang.management.ManagementFactory;
import java.util.function.ToDoubleFunction;

import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.arrays.ShortArray;
import uk.ac.manchester.tornado.api.types.collections.VectorFloat4;
import uk.ac.manchester.tornado.api.types.vectors.Float4;

/**
 * Host-side cost of TornadoVM's small types, and what value classes (JEP 401) change. Runs on the JVM
 * only (no device). For each workload: time per element (best of several runs) and bytes allocated
 * per element, for
 * <ul>
 * <li>the TornadoVM API today ({@code VectorFloat4.get} returns a new {@code Float4} over a new
 * {@code float[4]}; {@code HalfFloatArray.get} returns a new {@code HalfFloat}),</li>
 * <li>an identity record with the same fields, and</li>
 * <li>a value record with the same fields.</li>
 * </ul>
 * Run it twice: as is (the JIT inlines everything, so escape analysis can remove identity objects
 * too), and with the helpers kept out of line ({@code -XX:CompileCommand=dontinline,...}), where only
 * value objects are still passed as their fields (the scalarized calling convention).
 */
public final class HostBench {

    public record IFloat4(float x, float y, float z, float w) {
        static IFloat4 load(FloatArray a, int i) {
            int b = 4 * i;
            return new IFloat4(a.get(b), a.get(b + 1), a.get(b + 2), a.get(b + 3));
        }

        IFloat4 add(IFloat4 o) {
            return new IFloat4(x + o.x, y + o.y, z + o.z, w + o.w);
        }

        float dot(IFloat4 o) {
            return x * o.x + y * o.y + z * o.z + w * o.w;
        }
    }

    public value record VFloat4(float x, float y, float z, float w) {
        static VFloat4 load(FloatArray a, int i) {
            int b = 4 * i;
            return new VFloat4(a.get(b), a.get(b + 1), a.get(b + 2), a.get(b + 3));
        }

        VFloat4 add(VFloat4 o) {
            return new VFloat4(x + o.x, y + o.y, z + o.z, w + o.w);
        }

        float dot(VFloat4 o) {
            return x * o.x + y * o.y + z * o.z + w * o.w;
        }
    }

    public value record VFloat2(float x, float y) {
    }

    public record IHalf(short bits) {
        static IHalf load(ShortArray a, int i) {
            return new IHalf(a.get(i));
        }

        float value() {
            return Float.float16ToFloat(bits);
        }
    }

    public value record VHalf(short bits) {
        static VHalf load(ShortArray a, int i) {
            return new VHalf(a.get(i));
        }

        float value() {
            return Float.float16ToFloat(bits);
        }
    }

    private static final int N = 1 << 22;

    public static void main(String[] args) throws Exception {
        var mode = System.getProperty("valhalla.mode", "inlined");
        var floats = new FloatArray(4 * N);
        var vectors = new VectorFloat4(N);
        var halves = new HalfFloatArray(N);
        var bits = new ShortArray(N);
        var random = new java.util.Random(1);
        for (int i = 0; i < N; i++) {
            var v = new Float4(random.nextFloat(), random.nextFloat(), random.nextFloat(), random.nextFloat());
            vectors.set(i, v);
            for (int k = 0; k < 4; k++) {
                floats.set(4 * i + k, v.get(k));
            }
            float h = random.nextFloat();
            halves.set(i, new HalfFloat(h));
            bits.set(i, Float.floatToFloat16(h));
        }
        var w4 = new Float4(0.5f, 0.25f, 0.125f, 1f);
        var iw4 = new IFloat4(0.5f, 0.25f, 0.125f, 1f);
        var vw4 = new VFloat4(0.5f, 0.25f, 0.125f, 1f);

        System.out.printf("HostBench (%s), %d elements, %s%n", mode, N, Runtime.version());
        System.out.printf("  %-36s %10s %14s%n", "workload", "ns/elem", "bytes/elem");
        run("Float4: VectorFloat4.get + add + dot", N, x -> {
            float sum = 0;
            for (int i = 0; i < N; i++) {
                sum += Float4.dot(Float4.add(vectors.get(i), w4), w4);
            }
            return sum;
        });
        run("Float4: identity record IFloat4", N, x -> {
            float sum = 0;
            for (int i = 0; i < N; i++) {
                sum += IFloat4.load(floats, i).add(iw4).dot(iw4);
            }
            return sum;
        });
        run("Float4: value record VFloat4", N, x -> {
            float sum = 0;
            for (int i = 0; i < N; i++) {
                sum += VFloat4.load(floats, i).add(vw4).dot(vw4);
            }
            return sum;
        });
        run("Half: HalfFloatArray.get", N, x -> {
            float sum = 0;
            for (int i = 0; i < N; i++) {
                sum += halves.get(i).getFloat32();
            }
            return sum;
        });
        run("Half: identity record IHalf", N, x -> {
            float sum = 0;
            for (int i = 0; i < N; i++) {
                sum += IHalf.load(bits, i).value();
            }
            return sum;
        });
        run("Half: value record VHalf", N, x -> {
            float sum = 0;
            for (int i = 0; i < N; i++) {
                sum += VHalf.load(bits, i).value();
            }
            return sum;
        });
        if (mode.equals("inlined")) {
            arrays();
        }
    }

    private static void run(String name, int elements, ToDoubleFunction<Void> body) {
        var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        double sink = 0;
        for (int i = 0; i < 8; i++) {
            sink += body.applyAsDouble(null); // warm up: compiled before measuring
        }
        long best = Long.MAX_VALUE;
        long bytes = Long.MAX_VALUE;
        for (int i = 0; i < 8; i++) {
            long allocated = threads.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            sink += body.applyAsDouble(null);
            best = Math.min(best, System.nanoTime() - start);
            bytes = Math.min(bytes, threads.getCurrentThreadAllocatedBytes() - allocated);
        }
        System.out.printf("  %-36s %10.2f %14.2f%s%n", name, (double) best / elements, (double) bytes / elements, sink == 42 ? " " : "");
    }

    /** Heap bytes per element of an array of a million distinct objects, and whether the JVM flattened it. */
    private static void arrays() throws Exception {
        int n = 1_000_000;
        System.out.printf("%n  %-36s %10s %14s%n", "array of 1M distinct objects", "flat?", "bytes/elem");
        measure("IFloat4[] (identity record)", n, () -> {
            var a = new IFloat4[n];
            for (int i = 0; i < n; i++) {
                a[i] = new IFloat4(i, i, i, i);
            }
            return a;
        });
        measure("VFloat4[] (value record, 128 bits)", n, () -> {
            var a = new VFloat4[n];
            for (int i = 0; i < n; i++) {
                a[i] = new VFloat4(i, i, i, i);
            }
            return a;
        });
        measure("VFloat2[] (value record, 64 bits)", n, () -> {
            var a = new VFloat2[n];
            for (int i = 0; i < n; i++) {
                a[i] = new VFloat2(i, i);
            }
            return a;
        });
        measure("HalfFloat[] (API class today)", n, () -> {
            var a = new HalfFloat[n];
            for (int i = 0; i < n; i++) {
                a[i] = new HalfFloat((short) i);
            }
            return a;
        });
        measure("VHalf[] (value record, 16 bits)", n, () -> {
            var a = new VHalf[n];
            for (int i = 0; i < n; i++) {
                a[i] = new VHalf((short) i);
            }
            return a;
        });
    }

    private static void measure(String name, int n, java.util.function.Supplier<Object[]> make) throws Exception {
        var runtime = Runtime.getRuntime();
        System.gc();
        long before = runtime.totalMemory() - runtime.freeMemory();
        var array = make.get();
        System.gc();
        long after = runtime.totalMemory() - runtime.freeMemory();
        System.out.printf("  %-36s %10s %14.1f%n", name, isFlat(array), (double) (after - before) / n);
        java.lang.ref.Reference.reachabilityFence(array);
    }

    /** jdk.internal.value.ValueClass.isFlatArray (needs --add-exports java.base/jdk.internal.value=ALL-UNNAMED). */
    private static String isFlat(Object[] array) {
        try {
            var valueClass = Class.forName("jdk.internal.value.ValueClass");
            return String.valueOf(valueClass.getMethod("isFlatArray", Object[].class).invoke(null, (Object) array));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "? (" + (e.getCause() != null ? e.getCause() : e) + ")";
        }
    }
}
