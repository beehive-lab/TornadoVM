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
import uk.ac.manchester.tornado.api.enums.MMAShape;
import uk.ac.manchester.tornado.api.annotations.Reduce;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.matrix.Matrix2DFloat;
import uk.ac.manchester.tornado.api.types.vectors.Float4;

/** Kernels that once compiled wrong or were refused, kept as regression tests. */
public final class RegressionKernels {
    // Reductions are IR trees (sum, and max with Java NaN semantics)
    public static void sum(FloatArray in, @Reduce FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            out.set(0, out.get(0) + in.get(i));
        }
    }

    public static void maxOf(FloatArray in, @Reduce FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            out.set(0, Math.max(out.get(0), in.get(i)));
        }
    }

    // StrictMath called directly: its FdLibm body must round each multiply and add separately
    public static void strictMathSin(FloatArray in, FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            out.set(i, (float) StrictMath.sin(in.get(i)));
        }
    }

    // A reduction into out[1], not out[0]
    public static void reduceAtOne(FloatArray in, @Reduce FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            out.set(1, out.get(1) + in.get(i));
        }
    }
    // Two sibling parallel loops
    public static void siblings(IntArray a, IntArray b) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, a.get(i) + 1);
        }
        for (@Parallel int j = 0; j < b.getSize(); j++) {
            b.set(j, b.get(j) + 1);
        }
    }
    // A vector setter in a device helper
    static void bump(Float4 v) {
        v.setX(v.getX() + 1f);
    }
    public static void helperSetter(FloatArray out) {
        Float4 v = new Float4(1f, 2f, 3f, 4f);
        bump(v);
        out.set(0, v.getX());
    }
    // A matrix the kernel only writes is never observed: dropped with its writes.
    public static void writeOnlyMatrix(FloatArray out) {
        Matrix2DFloat f = new Matrix2DFloat(4, 4);
        for (@Parallel int i = 0; i < 4; i++) {
            f.set(i, i, 10);
            out.set(i, i);
        }
    }
    // ... but one it reads is refused.
    public static void readMatrix(FloatArray out) {
        Matrix2DFloat f = new Matrix2DFloat(4, 4);
        f.set(0, 0, 10);
        out.set(0, f.get(0, 0));
    }
    // A length read through a ternary
    public static void lengthThroughMerge(FloatArray a, FloatArray b, IntArray out, int pick) {
        FloatArray x = pick > 0 ? a : b;
        out.set(0, x.getSize());
    }
    // A scalar parameter used early in the entry block
    public static void scalarEarly(IntArray out, int n) {
        out.set(0, n * 2);
    }
    // An index expression that is also a value, in a batch
    public static void batchShared(IntArray out) {
        for (@Parallel int i = 0; i < out.getSize(); i++) {
            int k = i + 1;
            out.set(k - 1, k);
        }
    }
    // A vector setter after a branch that defined another reference slot
    public static void setterAfterBranch(FloatArray out, int c) {
        if (c > 0) {
            FloatArray x = out;
            x.set(0, 1f);
        }
        Float4 v = new Float4(1f, 2f, 3f, 4f);
        v.setX(5f);
        out.set(1, v.getX());
    }
    // TC-12: an MMA accumulator fragment passed to a helper that reads it as float[] (jitLLM's addTile)
    private static void addFragment(FloatArray x, float[] acc, int base) {
        x.set(base, x.get(base) + acc[0]);
        x.set(base + 1, x.get(base + 1) + acc[1]);
        x.set(base + 2, x.get(base + 2) + acc[2]);
        x.set(base + 3, x.get(base + 3) + acc[3]);
    }
    public static void fragmentThroughHelper(KernelContext ctx, FloatArray x) {
        float[] frag = ctx.mmaFragment(1.5f);
        addFragment(x, frag, ctx.globalIdx * 4);
    }
    // A helper writing a fragment it was passed: refused with a diagnostic, not an internal error
    private static void clearFragment(float[] acc) {
        acc[0] = 0f;
    }
    public static void fragmentWrittenInHelper(KernelContext ctx, FloatArray x) {
        float[] frag = ctx.mmaFragment(1.5f);
        clearFragment(frag);
        addFragment(x, frag, ctx.globalIdx * 4);
    }

    /** loadLocalFloat4 on a KernelContext local array: one 16-byte load. */
    public static void localFloat4(KernelContext ctx, FloatArray in, FloatArray out) {
        int id = ctx.localIdx;
        float[] tile = ctx.allocateFloatLocalArray(256);
        if (id < 64) {
            tile[id] = in.get(id);
        }
        ctx.localBarrier();
        if (id < 64) {
            out.setFloat4(id * 4, ctx.loadLocalFloat4(tile, (id / 4) * 4));
        }
    }

    /** loadLocalFloat4 on a private array: refused (TC-E1015). */
    public static void privateFloat4(KernelContext ctx, FloatArray in, FloatArray out) {
        int id = ctx.globalIdx;
        float[] regs = new float[8];
        for (int i = 0; i < 8; i++) {
            regs[i] = in.get(id * 8 + i);
        }
        if (id < 64) {
            out.setFloat4(id * 4, ctx.loadLocalFloat4(regs, (id & 1) * 4));
        }
    }

    /** mmaTF32 with its own shape compiles; with another shape it is refused (TC-E1016). */
    public static void tf32Shape(KernelContext ctx, FloatArray c, float x) {
        float[] acc = ctx.mmaFragment(0.0f);
        acc = ctx.mmaTF32(ctx.mmaFragmentATF32(x, x, x, x), ctx.mmaFragmentBTF32(x, x), acc, MMAShape.M16N8K8);
        ctx.mmaStore(acc, c, 0, 0, 8);
    }

    /** A TF32 tile multiply as the GPU tests write it: local tiles, ldmatrix loads, mmaTF32 and mmaStore. */
    public static void tf32LocalTiles(KernelContext ctx, FloatArray a, FloatArray b, FloatArray c) {
        float[] aTile = ctx.allocateFloatLocalArray(16 * 8);
        float[] bTile = ctx.allocateFloatLocalArray(8 * 8);
        int lane = ctx.localIdx;
        if (lane < 32) {
            for (int i = lane; i < 16 * 8; i += 32) {
                aTile[i] = a.get(i);
            }
            for (int i = lane; i < 8 * 8; i += 32) {
                bTile[i] = b.get(i);
            }
        }
        ctx.localBarrier();
        float[] acc = ctx.mmaFragment(0.0f);
        acc = ctx.mmaTF32(ctx.mmaLoadATF32(aTile, 8, 0), ctx.mmaLoadBTF32(bTile, 8, 0), acc, MMAShape.M16N8K8);
        ctx.mmaStore(acc, c, 0, 0, 8);
    }

    /** mmaLoadBPairSwizzled with a valid row length (64 halves) compiles; with 96 it is refused (TC-E1017). */
    public static void swizzledPairRow64(KernelContext ctx, FloatArray c) {
        int[] bTile = ctx.allocateIntLocalArray(16 * 32);
        float[] acc = ctx.mmaFragment(0.0f);
        HalfFloat[] pair = ctx.mmaLoadBPairSwizzled(bTile, 64, 0);
        acc = ctx.mma(ctx.mmaLoadA(bTile, 16), ctx.mmaPairLow(pair), acc, MMAShape.M16N8K16);
        ctx.mmaStore(acc, c, 0, 0, 8);
    }

    public static void swizzledPairRow96(KernelContext ctx, FloatArray c) {
        int[] bTile = ctx.allocateIntLocalArray(16 * 48);
        float[] acc = ctx.mmaFragment(0.0f);
        HalfFloat[] pair = ctx.mmaLoadBPairSwizzled(bTile, 96, 0);
        acc = ctx.mma(ctx.mmaLoadA(bTile, 16), ctx.mmaPairLow(pair), acc, MMAShape.M16N8K16);
        ctx.mmaStore(acc, c, 0, 0, 8);
    }

    public static void tf32WrongShape(KernelContext ctx, FloatArray c, float x) {
        float[] acc = ctx.mmaFragment(0.0f);
        acc = ctx.mmaTF32(ctx.mmaFragmentATF32(x, x, x, x), ctx.mmaFragmentBTF32(x, x), acc, MMAShape.M16N8K16);
        ctx.mmaStore(acc, c, 0, 0, 8);
    }
}
