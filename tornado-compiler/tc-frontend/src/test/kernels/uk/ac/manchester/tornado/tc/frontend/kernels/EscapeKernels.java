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
package uk.ac.manchester.tornado.tc.frontend.kernels;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/** Kernels that allocate objects: escape analysis reduces the ones that stay in the kernel to their fields. */
public final class EscapeKernels {

    private EscapeKernels() {
    }

    public record Complex(float re, float im) {
        Complex add(Complex o) {
            return new Complex(re + o.re, im + o.im);
        }

        Complex square() {
            return new Complex(re * re - im * im, 2f * re * im);
        }

        float abs2() {
            return re * re + im * im;
        }
    }

    /** A record carried around a loop: merged allocations, each only read after its constructor. */
    public static void mandelbrot(IntArray out, int size, int maxIter) {
        for (@Parallel int i = 0; i < size; i++) {
            for (@Parallel int j = 0; j < size; j++) {
                Complex c = new Complex(-2f + 3f * j / size, -1.5f + 3f * i / size);
                Complex z = new Complex(0f, 0f);
                int n = 0;
                while (n < maxIter && z.abs2() <= 4f) {
                    z = z.square().add(c);
                    n++;
                }
                out.set(i * size + j, n);
            }
        }
    }

    public static final class Accumulator {
        float sum;
        int count;

        void add(float x) {
            sum += x;
            count++;
        }

        float mean() {
            return count == 0 ? 0f : sum / count;
        }
    }

    /** A mutable object changed in a loop: one object, its state an SSA variable. */
    public static void rowMeans(FloatArray in, FloatArray out, int n) {
        for (@Parallel int i = 0; i < out.getSize(); i++) {
            Accumulator a = new Accumulator();
            for (int j = 0; j < n; j++) {
                a.add(in.get(i * n + j));
            }
            out.set(i, a.mean());
        }
    }

    public static final class Point {
        float x;
        float y;
    }

    /** Fields written on different branches of one object. */
    public static void branches(FloatArray in, FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            Point p = new Point();
            if (in.get(i) > 0f) {
                p.x = in.get(i);
            } else {
                p.y = -in.get(i);
            }
            out.set(i, p.x - p.y);
        }
    }

    public static class Base {
        int a;
    }

    public static final class Derived extends Base {
        short b;

        Derived(int a, short b) {
            this.a = a;
            this.b = b;
        }
    }

    /** Inherited and sub-int fields. */
    public static void inherited(IntArray in, IntArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            Derived d = new Derived(in.get(i), (short) in.get(i));
            out.set(i, d.a + d.b);
        }
    }

    /** An alias of the same object (same allocation through a branch). */
    public static void alias(FloatArray in, FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            Point p = new Point();
            Point q = in.get(i) > 0f ? p : p;
            q.x = in.get(i);
            out.set(i, p.x);
        }
    }

    // ---- refused

    public static final class Holder {
        float[] data;
    }

    public static void referenceField(FloatArray out) {
        Holder h = new Holder();
        out.set(0, h.data == null ? 0f : 1f);
    }

    public static void mergedThenChanged(FloatArray in, FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            Point p = in.get(i) > 0f ? new Point() : new Point();
            p.x = in.get(i);
            out.set(i, p.x);
        }
    }

    public static final class Box {
        public Point inner;
    }

    public static void storedIntoArgument(Box box, FloatArray out) {
        box.inner = new Point();
        out.set(0, 1f);
    }

    public static void jdkObject(FloatArray out) {
        StringBuilder s = new StringBuilder();
        out.set(0, s.length());
    }

    // Overrides: calls are resolved against the static type (and `this` in an inherited method), so a
    // class that overrides anything it inherits is refused rather than miscompiled.
    public static class Plain {
        int a;

        int get() {
            return a;
        }

        int twice() {
            return 2 * get();
        }
    }

    public static final class Over extends Plain {
        Over(int a) {
            this.a = a;
        }

        @Override
        int get() {
            return a + 1000;
        }
    }

    public interface Scaled {
        default int scale() {
            return 1;
        }
    }

    public static final class Twice implements Scaled {
        int pad;

        @Override
        public int scale() {
            return 2;
        }
    }

    public static final class Once implements Scaled {
        int pad;
    }

    public static void viaBase(KernelContext ctx, IntArray in, IntArray out) {
        int i = ctx.globalIdx;
        if (i < in.getSize()) {
            Plain b = new Over(in.get(i));
            out.set(i, b.get());
        }
    }

    public static void viaThis(KernelContext ctx, IntArray in, IntArray out) {
        int i = ctx.globalIdx;
        if (i < in.getSize()) {
            out.set(i, new Over(in.get(i)).twice());
        }
    }

    public static void viaDefault(KernelContext ctx, IntArray in, IntArray out) {
        int i = ctx.globalIdx;
        if (i < in.getSize()) {
            Scaled s = new Twice();
            out.set(i, in.get(i) * s.scale());
        }
    }

    /** A default method nobody overrides is compiled. */
    public static void inheritedDefault(KernelContext ctx, IntArray in, IntArray out) {
        int i = ctx.globalIdx;
        if (i < in.getSize()) {
            Scaled s = new Once();
            out.set(i, in.get(i) * s.scale());
        }
    }

    /** rowMeans as a KernelContext kernel. */
    public static void contextRowMeans(KernelContext ctx, FloatArray in, FloatArray out, int n) {
        int row = ctx.globalIdx;
        Accumulator acc = new Accumulator();
        for (int k = 0; k < n; k++) {
            acc.add(in.get(row * n + k));
        }
        out.set(row, acc.mean());
    }

    // Merged allocations whose constructor reads a field or writes one on a branch: refused, with the reason.
    public static final class Norm {
        float x, y, len;

        Norm(float x, float y) {
            this.x = x;
            this.y = y;
            this.len = this.x * this.x + this.y * this.y;
        }
    }

    public static final class Abs {
        float v;

        Abs(float x) {
            if (x > 0f) {
                v = x;
            } else {
                v = -x;
            }
        }
    }

    public static void mergedNorm(FloatArray in, FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            Norm n = in.get(i) > 0f ? new Norm(in.get(i), 1f) : new Norm(1f, in.get(i));
            out.set(i, n.len);
        }
    }

    public static void mergedAbs(FloatArray in, FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            Abs a = in.get(i) > 0f ? new Abs(in.get(i)) : new Abs(2f * in.get(i));
            out.set(i, a.v);
        }
    }
}
