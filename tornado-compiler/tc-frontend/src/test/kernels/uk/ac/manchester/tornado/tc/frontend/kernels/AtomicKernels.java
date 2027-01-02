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
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;

/** KernelContext.atomicAdd for each element type. */
public final class AtomicKernels {

    private AtomicKernels() {
    }

    public static void addIntArray(KernelContext context, IntArray array) {
        context.atomicAdd(array, 0, 1);
    }

    public static void addLongArray(KernelContext context, LongArray array) {
        context.atomicAdd(array, 0, 1);
    }

    public static void addFloatArray(KernelContext context, FloatArray array) {
        context.atomicAdd(array, 0, 1.0f);
    }

    public static void addDoubleArray(KernelContext context, DoubleArray array) {
        context.atomicAdd(array, 0, 1.0);
    }
}
