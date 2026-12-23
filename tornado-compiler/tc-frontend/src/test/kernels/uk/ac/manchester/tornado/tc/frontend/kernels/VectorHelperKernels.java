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
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.vectors.Float4;

/** Vectors passed to and returned from helper methods, as Java passes them: by reference. */
public final class VectorHelperKernels {

    private VectorHelperKernels() {
    }

    private static Float4 bump(Float4 v) {
        v.setX(v.getX() + 9f);
        return v;
    }

    private static Float4 bumpTwice(Float4 v) {
        return bump(bump(v));
    }

    private static Float4 pick(Float4 a, Float4 b, int i) {
        return i > 3 ? a : b;
    }

    private static Float4 larger(Float4 a, Float4 b) {
        if (a.getX() > b.getX()) {
            return a;
        }
        return b;
    }

    /** A helper that changes its vector and returns it: the caller's vector changed too. */
    public static void returnsChanged(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 w = bump(a);
            out.set(id, a.getX() * 10f + w.getX());
        }
    }

    /** The same through a second helper, which calls the first twice. */
    public static void returnsChangedNested(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(id, 2f, 3f, 4f);
            a = bumpTwice(a);
            bump(a);
            out.set(id, a.getX() + a.getY());
        }
    }

    /** A helper returns one of two vectors, which are not read after it changes. */
    public static void picked(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 b = new Float4(5f, 6f, 7f, 8f);
            Float4 w = pick(a, b, id);
            w.setX(9f);
            out.set(id, w.getX() * 10f + w.getY());
        }
    }

    /** A helper keeps one of two vectors; the next iteration makes and changes a new one. */
    public static void largest(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 best = new Float4(-1f, 0f, 0f, 0f);
            for (int i = 0; i < 8; i++) {
                Float4 current = new Float4(0f, i, 0f, 0f);
                current.setX((i * 5 + id) % 8);
                best = larger(best, current);
            }
            out.set(id, best.getX() * 10f + best.getY());
        }
    }

    /** {@code Float4.add} makes a new vector: a setter on an operand leaves it alone. */
    public static void libraryCall(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 b = new Float4(5f, 6f, 7f, 8f);
            Float4 c = Float4.add(a, b);
            a.setX(9f);
            out.set(id, c.getX() * 10f + a.getX());
        }
    }

    private static float bumpAndRead(Float4 v) {
        v.setX(9f);
        return v.getY();
    }

    private static Float4 bumpSometimes(Float4 v, int i) {
        if (i > 3) {
            v.setX(9f);
            return v;
        }
        return new Float4(0f, 0f, 0f, 0f);
    }

    /** Refused (TC-E1018): whether {@code a} changes depends on the vector the helper returned. */
    public static void pickedRead(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 b = new Float4(5f, 6f, 7f, 8f);
            Float4 w = pick(a, b, id);
            w.setX(9f);
            out.set(id, a.getX());
        }
    }

    /** Refused (TC-E1012): the caller cannot see the helper's change. */
    public static void changeNotReturned(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            float y = bumpAndRead(a);
            out.set(id, a.getX() + y);
        }
    }

    /** Refused (TC-E1012): the helper returns the vector it changes on one path only. */
    public static void changeSometimesReturned(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 w = bumpSometimes(a, id);
            out.set(id, a.getX() + w.getX());
        }
    }
}
