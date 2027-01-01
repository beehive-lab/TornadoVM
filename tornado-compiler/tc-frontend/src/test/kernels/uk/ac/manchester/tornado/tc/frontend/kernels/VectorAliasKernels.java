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

/** Setters on vectors that several variables may refer to. */
public final class VectorAliasKernels {

    private VectorAliasKernels() {
    }

    /** {@code set} copies: later setters on either vector leave the other alone. */
    public static void copyThenSet(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 b = new Float4();
            b.set(a);
            a.setX(9f);
            b.setY(20f);
            out.set(id, a.getX() * 1000f + a.getY() * 100f + b.getX() * 10f + b.getY());
        }
    }

    /** {@code duplicate} makes a new vector: later setters on either one leave the other alone. */
    public static void duplicateThenSet(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 b = a.duplicate();
            a.setX(9f);
            b.setY(20f);
            out.set(id, a.getX() * 1000f + a.getY() * 100f + b.getX() * 10f + b.getY());
        }
    }

    /** Lanes set by a loop index, which is a constant only after unrolling. */
    public static void lanesByIndex(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 v = new Float4();
            for (int lane = 0; lane < 4; lane++) {
                v.set(lane, id + lane * 2f);
            }
            out.set(id, v.getX() * 1000f + v.getY() * 100f + v.getZ() * 10f + v.getW());
        }
    }

    /** A second reference made before a loop sees the setters the loop runs on the first. */
    public static void aliasInLoop(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 w = a;
            for (int i = 0; i < id; i++) {
                w.setX(w.getX() + 1f);
            }
            out.set(id, a.getX());
        }
    }

    /** The vector of the previous iteration is not the one made in this iteration. */
    public static void previousInLoop(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 previous = new Float4(0f, 0f, 0f, 0f);
            float sum = 0f;
            for (int i = 0; i < id; i++) {
                Float4 current = new Float4(i, 1f, 2f, 3f);
                current.setX(i * 2f);
                sum += previous.getX();
                previous = current;
            }
            out.set(id, sum + previous.getX());
        }
    }

    /** A reference to one of two vectors, which are not read after it changes one. */
    public static void mergedReference(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 b = new Float4(5f, 6f, 7f, 8f);
            Float4 w = id > 3 ? a : b;
            w.setX(9f);
            out.set(id, w.getX() + w.getY());
        }
    }

    /** Refused (TC-E1018): whether {@code a} changes depends on the path. */
    public static void mergedReferenceRead(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 b = new Float4(5f, 6f, 7f, 8f);
            Float4 w = id > 3 ? a : b;
            w.setX(9f);
            out.set(id, a.getX());
        }
    }

    /** Refused (TC-E1018): the merged reference is read after one of its vectors changes. */
    public static void mergedReferenceStale(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 b = new Float4(5f, 6f, 7f, 8f);
            Float4 w = id > 3 ? a : b;
            a.setX(9f);
            out.set(id, w.getX());
        }
    }

    /** Refused (TC-E1018): a kernel parameter that may have changed is written back. */
    public static void mergedParameter(KernelContext context, FloatArray out, Float4 p) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 w = id > 3 ? a : p;
            w.setX(9f);
            out.set(id, w.getX());
        }
    }
}
