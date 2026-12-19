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

/**
 * Barriers and warp operations under branches. The {@code divergent*} kernels reach one with only some
 * threads (TC-W4020); the others are correct and must not be reported.
 */
public final class DivergenceKernels {

    private DivergenceKernels() {
    }

    /** Threads 16 and up never reach the barrier: on a GPU the first 16 wait for them forever. */
    public static void divergentBarrier(KernelContext context, FloatArray data) {
        float[] tile = context.allocateFloatLocalArray(256);
        tile[context.localIdx] = data.get(context.globalIdx);
        if (context.localIdx < 16) {
            context.localBarrier();
            data.set(context.globalIdx, tile[context.localIdx + 16]);
        }
    }

    /** A barrier in a loop whose trip count is the thread's index. */
    public static void divergentLoopBarrier(KernelContext context, FloatArray data) {
        float[] tile = context.allocateFloatLocalArray(256);
        float sum = 0;
        for (int i = 0; i < context.localIdx; i++) {
            tile[context.localIdx] = data.get(context.globalIdx) + i;
            context.localBarrier();
            sum += tile[(context.localIdx + 1) % 256];
        }
        data.set(context.globalIdx, sum);
    }

    /** A warp sum that only the odd lanes of a warp take part in. */
    public static void divergentWarpSum(KernelContext context, FloatArray data) {
        if ((context.localIdx & 1) == 1) {
            data.set(context.globalIdx, context.simdSum(data.get(context.globalIdx)));
        }
    }

    /** The classic tree reduction: the branch is thread-dependent, the barrier after it is not. */
    public static void treeReduction(KernelContext context, FloatArray data, FloatArray out) {
        float[] tile = context.allocateFloatLocalArray(256);
        tile[context.localIdx] = data.get(context.globalIdx);
        context.localBarrier();
        for (int stride = context.localGroupSizeX / 2; stride > 0; stride /= 2) {
            if (context.localIdx < stride) {
                tile[context.localIdx] += tile[context.localIdx + stride];
            }
            context.localBarrier();
        }
        if (context.localIdx == 0) {
            out.set(context.groupIdx, tile[0]);
        }
    }

    /** A branch on the work-group index is the same for all its threads. */
    public static void groupBarrier(KernelContext context, FloatArray data) {
        float[] tile = context.allocateFloatLocalArray(256);
        if (context.groupIdx % 2 == 0) {
            tile[context.localIdx] = data.get(context.globalIdx);
            context.localBarrier();
            data.set(context.globalIdx, tile[255 - context.localIdx]);
        }
    }

    /** Whole warps take the branch: a warp sum inside it is fine. */
    public static void warpLeaderSum(KernelContext context, FloatArray data, FloatArray out) {
        int warp = context.localIdx / 32;
        if (warp == 0) {
            float s = context.simdSum(data.get(context.globalIdx));
            if (context.localIdx == 0) {
                out.set(context.groupIdx, s);
            }
        }
    }
}
