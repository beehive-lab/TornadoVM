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

/** A kernel that loads the next step's value, fences the device scheduler, then adds the current one. */
public final class SchedulingKernels {

    private static final int STEPS = 4;

    private SchedulingKernels() {
    }

    public static void prefetchedSum(KernelContext context, FloatArray in, FloatArray out, int n) {
        int i = context.globalIdx;
        if (i < n) {
            float next = in.get(i);
            float sum = 0.0f;
            for (int s = 0; s < STEPS; s++) {
                float current = next;
                next = in.get((s + 1 < STEPS ? s + 1 : STEPS - 1) * n + i);
                context.schedulingBarrier();
                sum += current;
            }
            out.set(i, sum);
        }
    }
}
