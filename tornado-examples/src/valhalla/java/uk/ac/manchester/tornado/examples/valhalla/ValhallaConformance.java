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
package uk.ac.manchester.tornado.examples.valhalla;

import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.common.TornadoFunctions;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.vectors.Float4;

/**
 * Runs each value-class rule TC compiles (the kernels of {@code ValhallaKernelsTest}) on a device and
 * compares the result with the same method run by the JVM. Plans run with strict floating point (no
 * fused multiply-adds, which TornadoVM allows by default), so every result must be bit-exact; the
 * primitive twin of the KernelContext kernel shows that a value class compiles to the same code as
 * hand-split fields. Exits with status 1 if any case differs.
 */
public class ValhallaConformance {

    public value record Complex(float re, float im) {
    }

    public static value class Vec3 {
        final float x, y, z;

        Vec3(float x, float y, float z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        Vec3() {
            this(1f, 2f, 3f);
        }

        Vec3 add(Vec3 o) {
            return new Vec3(x + o.x, y + o.y, z + o.z);
        }

        Vec3 scale(float s) {
            return new Vec3(x * s, y * s, z * s);
        }
    }

    public value record Ray(Vec3 origin, Vec3 dir) {
        Vec3 at(float t) {
            return origin.add(dir.scale(t));
        }
    }

    public static value class Clamped {
        final float v;

        Clamped(float x) {
            this.v = x < 0f ? 0f : x;
        }
    }

    public static value class Chained {
        final int a;
        final int b;

        Chained(int x) {
            this.a = this.b = x;
        }
    }

    /** A constructor with an explicit early-construction prologue: fields written, then super(). */
    public static value class Scaled {
        final float v;
        final float twice;

        Scaled(float x) {
            float t = x * 2f;
            this.v = x;
            this.twice = t;
            super();
        }
    }

    public value record Small(short s, byte b, char c, boolean z) {
    }

    public value record Particle(Float4 pos, HalfFloat mass) {
        float weighted() {
            return pos.getX() * mass.getFloat32();
        }
    }

    public value record Holder(Float4 v, float s) {
    }

    // ----- kernels -----

    /** == compares field bits: NaN == the same NaN, 0.0 is not -0.0. */
    public static void equality(FloatArray a, FloatArray b, IntArray out) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            Complex p = new Complex(a.get(i), 1f);
            Complex q = new Complex(b.get(i), 1f);
            out.set(i, (p == q ? 1 : 0) + (p != q ? 10 : 0));
        }
    }

    /** Nested value objects carried around a loop, then == on the outer one (recursive). */
    public static void rays(FloatArray t, FloatArray out, int steps) {
        for (@Parallel int i = 0; i < t.getSize(); i++) {
            Ray r = new Ray(new Vec3(i, 0f, 0f), new Vec3(0f, 1f, 2f));
            for (int k = 0; k < steps; k++) {
                r = new Ray(r.at(t.get(i)), r.dir());
            }
            Ray same = new Ray(r.origin(), r.dir());
            out.set(i, r.origin().x + r.origin().y + r.origin().z + (r == same ? 1f : 0f));
        }
    }

    public static void ternaryValue(FloatArray in, FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            Complex z = in.get(i) > 0f ? new Complex(in.get(i), 2f) : new Complex(3f, in.get(i));
            out.set(i, z.re() + z.im());
        }
    }

    public static void ternaryField(FloatArray in, FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            out.set(i, new Clamped(in.get(i)).v);
        }
    }

    public static void small(IntArray in, IntArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            int x = in.get(i);
            Small s = new Small((short) x, (byte) x, (char) x, (x & 1) == 1);
            out.set(i, s.s() + s.b() + s.c() + (s.z() ? 1 : 0));
        }
    }

    public static void chainedAndDelegation(IntArray in, IntArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            Chained c = new Chained(in.get(i));
            Vec3 v = new Vec3();
            out.set(i, c.a + c.b + (int) (v.x + v.y + v.z));
        }
    }

    public static void prologue(FloatArray in, FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            Scaled s = new Scaled(in.get(i));
            out.set(i, s.v + s.twice);
        }
    }

    public static void vectorAndHalfFields(FloatArray in, FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            Particle p = new Particle(new Float4(in.get(i), 1f, 2f, 3f), new HalfFloat(2f));
            out.set(i, p.weighted());
        }
    }

    public static void vectorBesideValueObject(FloatArray in, FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            Holder h = new Holder(new Float4(in.get(i), 0f, 0f, 0f), 1f);
            Float4 g = new Float4(0f, 0f, 0f, 0f);
            for (int k = 0; k < 4; k++) {
                g.setX(g.getX() + h.s());
            }
            out.set(i, g.getX() + h.s() + h.v().getX());
        }
    }

    /** Escape count of pixel {@code idx}: also the JVM reference for the KernelContext kernel. */
    static int escape(int idx, int size, int maxIter) {
        int i = idx / size;
        int j = idx % size;
        Complex c = new Complex(-2f + 3f * j / size, -1.5f + 3f * i / size);
        Complex z = new Complex(0f, 0f);
        int n = 0;
        while (n < maxIter && z.re() * z.re() + z.im() * z.im() <= 4f) {
            z = new Complex(z.re() * z.re() - z.im() * z.im() + c.re(), 2f * z.re() * z.im() + c.im());
            n++;
        }
        return n;
    }

    public static void contextMandelbrot(KernelContext ctx, IntArray out, int size, int maxIter) {
        int idx = ctx.globalIdx;
        if (idx < size * size) {
            out.set(idx, escape(idx, size, maxIter));
        }
    }

    /** {@link #escape} with two floats in place of each Complex: what the value class must compile to. */
    static int escapePrimitive(int idx, int size, int maxIter) {
        int i = idx / size;
        int j = idx % size;
        float cre = -2f + 3f * j / size;
        float cim = -1.5f + 3f * i / size;
        float zre = 0f;
        float zim = 0f;
        int n = 0;
        while (n < maxIter && zre * zre + zim * zim <= 4f) {
            float nre = zre * zre - zim * zim + cre;
            float nim = 2f * zre * zim + cim;
            zre = nre;
            zim = nim;
            n++;
        }
        return n;
    }

    public static void contextMandelbrotPrimitive(KernelContext ctx, IntArray out, int size, int maxIter) {
        int idx = ctx.globalIdx;
        if (idx < size * size) {
            out.set(idx, escapePrimitive(idx, size, maxIter));
        }
    }

    // ----- driver -----

    private static final int N = 4096;
    private static final List<String> failures = new ArrayList<>();
    private static int graphs;

    private static FloatArray floats(java.util.function.IntToDoubleFunction f) {
        var a = new FloatArray(N);
        for (int i = 0; i < N; i++) {
            a.set(i, (float) f.applyAsDouble(i));
        }
        return a;
    }

    private static void run(TaskGraph graph, GridScheduler grid) {
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withDevice(Common.device()).withStrictFloatingPoint();
            if (grid != null) {
                plan.withGridScheduler(grid);
            }
            plan.execute();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void check(String name, IntArray expected, IntArray actual) {
        int differ = 0;
        for (int i = 0; i < expected.getSize(); i++) {
            differ += expected.get(i) != actual.get(i) ? 1 : 0;
        }
        report(name, differ, expected.getSize(), "bit-exact");
    }

    private static void check(String name, FloatArray expected, FloatArray actual) {
        int differ = 0;
        for (int i = 0; i < expected.getSize(); i++) {
            differ += Float.floatToRawIntBits(expected.get(i)) != Float.floatToRawIntBits(actual.get(i)) ? 1 : 0;
        }
        report(name, differ, expected.getSize(), "bit-exact");
    }

    private static void report(String name, int differ, int size, String tolerance) {
        System.out.printf("  %-26s %s (%d of %d differ, %s)%n", name, differ == 0 ? "PASS" : "FAIL", differ, size, tolerance);
        if (differ != 0) {
            failures.add(name);
        }
    }

    public static void main(String[] args) {
        System.out.printf("Value-class conformance on %s%n", Common.describe(Common.device()));
        var signed = floats(i -> (i % 7) - 3.5);

        // == : include NaN, the same NaN, 0.0 against -0.0, and equal/unequal pairs.
        var a = floats(i -> i % 4 == 0 ? Float.NaN : i % 4 == 1 ? 0.0 : i);
        var b = floats(i -> i % 4 == 0 ? Float.NaN : i % 4 == 1 ? -0.0 : i % 8 == 2 ? i : i + 1);
        {
            var seq = new IntArray(N);
            var dev = new IntArray(N);
            equality(a, b, seq);
            run(new TaskGraph("eq").transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b).task("t", ValhallaConformance::equality, a, b, dev).transferToHost(DataTransferMode.EVERY_EXECUTION,
                    dev), null);
            check("== (field bits)", seq, dev);
        }
        {
            var t = floats(i -> 0.5);
            var seq = new FloatArray(N);
            var dev = new FloatArray(N);
            rays(t, seq, 8);
            run(new TaskGraph("rays").transferToDevice(DataTransferMode.FIRST_EXECUTION, t).task("t", ValhallaConformance::rays, t, dev, 8).transferToHost(DataTransferMode.EVERY_EXECUTION, dev),
                    null);
            check("nested + == (recursive)", seq, dev);
        }
        floatCase("merge at ?:", signed, ValhallaConformance::ternaryValue);
        floatCase("field set across ?:", signed, ValhallaConformance::ternaryField);
        floatCase("strict-init prologue", signed, ValhallaConformance::prologue);
        floatCase("Float4 + HalfFloat fields", signed, ValhallaConformance::vectorAndHalfFields);
        floatCase("own vector beside value", signed, ValhallaConformance::vectorBesideValueObject);
        {
            var in = new IntArray(N);
            for (int i = 0; i < N; i++) {
                in.set(i, i * 37 - 70000);
            }
            intCase("sub-int fields", in, ValhallaConformance::small);
            intCase("this(..) and a = b = x", in, ValhallaConformance::chainedAndDelegation);
        }
        {
            int size = 256, maxIter = 256;
            var seq = new IntArray(size * size);
            var dev = new IntArray(size * size);
            var worker = new WorkerGrid1D(size * size);
            worker.setLocalWork(128, 1, 1);
            var grid = new GridScheduler("mb.t", worker);
            for (int idx = 0; idx < size * size; idx++) {
                seq.set(idx, escape(idx, size, maxIter));
            }
            run(new TaskGraph("mb").task("t", ValhallaConformance::contextMandelbrot, new KernelContext(), dev, size, maxIter).transferToHost(DataTransferMode.EVERY_EXECUTION, dev), grid);
            var prim = new IntArray(size * size);
            var primGrid = new GridScheduler("mbp.t", worker);
            run(new TaskGraph("mbp").task("t", ValhallaConformance::contextMandelbrotPrimitive, new KernelContext(), prim, size, maxIter).transferToHost(DataTransferMode.EVERY_EXECUTION, prim),
                    primGrid);
            check("KernelContext kernel", seq, dev);
            check("value class = split fields", prim, dev);
        }

        if (!failures.isEmpty()) {
            System.out.println("FAILED: " + failures);
            System.exit(1);
        }
        System.out.println("All cases match the JVM.");
    }

    private static void floatCase(String name, FloatArray in, TornadoFunctions.Task2<FloatArray, FloatArray> kernel) {
        var seq = new FloatArray(N);
        var dev = new FloatArray(N);
        kernel.apply(in, seq);
        run(new TaskGraph("f" + graphs++).transferToDevice(DataTransferMode.FIRST_EXECUTION, in).task("t", kernel, in, dev).transferToHost(DataTransferMode.EVERY_EXECUTION, dev), null);
        check(name, seq, dev);
    }

    private static void intCase(String name, IntArray in, TornadoFunctions.Task2<IntArray, IntArray> kernel) {
        var seq = new IntArray(N);
        var dev = new IntArray(N);
        kernel.apply(in, seq);
        run(new TaskGraph("i" + graphs++).transferToDevice(DataTransferMode.FIRST_EXECUTION, in).task("t", kernel, in, dev).transferToHost(DataTransferMode.EVERY_EXECUTION, dev), null);
        check(name, seq, dev);
    }
}
