/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester.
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

import java.util.concurrent.atomic.AtomicInteger;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.collections.VectorFloat4;
import uk.ac.manchester.tornado.api.types.matrix.Matrix2DFloat;
import uk.ac.manchester.tornado.api.types.vectors.Float4;

/**
 * Constructors and setters with a conditional expression as an argument: the object is on the operand
 * stack while control flow merges. Also setters next to locals that not every path assigns.
 */
public final class ConstructorKernels {

    private ConstructorKernels() {
    }

    public static void half(KernelContext context, HalfFloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            out.set(id, new HalfFloat(id == 3 ? 1f : 0f));
        }
    }

    public static void vector(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 v = new Float4(id, id == 3 ? 1f : 0f, id > 5 && id < 9 ? 2f : 3f, 4f);
            out.set(id, v.getX() + v.getY() + v.getZ() + v.getW());
        }
    }

    public static void nested(KernelContext context, HalfFloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            out.set(id, HalfFloat.add(new HalfFloat(id > 7 ? new HalfFloat(id == 9 ? 1f : 2f).getFloat32() : 3f), new HalfFloat(id == 3 ? 4f : 5f)));
        }
    }

    public static void switched(KernelContext context, HalfFloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            out.set(id, new HalfFloat(switch (id) {
                case 1 -> 10f;
                case 2 -> 20f;
                default -> {
                    float s = 0;
                    for (int i = 0; i < id; i++) {
                        s += i;
                    }
                    yield s;
                }
            }));
        }
    }

    public static void collection(KernelContext context, FloatArray out, int n) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            VectorFloat4 v = new VectorFloat4(n > 3 ? 4 : 4);
            v.set(0, new Float4(1f, 2f, 3f, id));
            out.set(id, v.get(0).getW());
        }
    }

    public static void atomic(KernelContext context, IntArray out) {
        AtomicInteger counter = new AtomicInteger(out.getSize() > 3 ? 1 : 0);
        out.set(context.globalIdx, counter.incrementAndGet());
    }

    public static void matrix(KernelContext context, IntArray out) {
        Matrix2DFloat m = new Matrix2DFloat(out.getSize() > 3 ? 4 : 2, 4);
        m.set(0, 0, 1f);
        out.set(context.globalIdx, 1);
    }

    /** The setter's receiver is on the operand stack across the merge too, and is still the local. */
    public static void setter(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 v = new Float4(1f, 2f, 3f, 4f);
            v.setX(id == 3 ? 10f : 20f);
            out.set(id, v.getX());
        }
    }

    /** A setter's argument that itself changes the vector on one path. */
    public static void setterInArgument(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 v = new Float4(1f, 2f, 3f, 4f);
            v.setX(switch (id % 3) {
                case 0 -> {
                    v.setY(50f);
                    yield 10f;
                }
                default -> 20f;
            });
            out.set(id, v.getX() + v.getY());
        }
    }

    /** The setter runs in a loop: the vector's value is a loop-carried block argument. */
    public static void setterInLoop(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 v = new Float4(1f, 2f, 3f, 4f);
            for (int i = 0; i < id; i++) {
                v.setX(v.getX() + (i % 2 == 0 ? 10f : 20f));
            }
            out.set(id, v.getX());
        }
    }

    /** A setter in a kernel with another vector that only one path assigns. */
    public static void assignedOnOnePath(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 t;
            float x = 0f;
            if (id > 3) {
                t = new Float4(1f, 2f, 3f, 4f);
                x = t.getY();
            }
            Float4 v = new Float4(5f, 6f, 7f, 8f);
            v.setX(9f);
            out.set(id, v.getX() + x);
        }
    }

    /** A setter after two branches that left different types in the local slots. */
    public static void reusedSlot(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            if (id > 3) {
                FloatArray o = out;
                o.set(id, 1f);
            } else {
                Float4 t = new Float4(id, 2f, 3f, 4f);
                out.set(id, t.getX());
            }
            Float4 v = new Float4(5f, 6f, 7f, 8f);
            v.setX(9f);
            out.set(id, out.get(id) + v.getX());
        }
    }
}
