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
package uk.ac.manchester.tornado.runtime.common;

import java.lang.reflect.Array;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;

/**
 * The element count a kernel sees for an array argument: what the compiler folds in when it can, and
 * what the runtime passes as a hidden {@code long} argument when it cannot (see
 * {@link TornadoInstalledCode#getLengthArguments()}). Device buffers hold elements only, so the
 * length never comes from device memory.
 */
public final class KernelArrayLength {

    private KernelArrayLength() {
    }

    /**
     * The length of {@code argument} as a kernel sees it.
     *
     * @param argument
     *     a TornadoVM native array or a Java primitive array
     * @param batchThreads
     *     the elements of the chunk this launch processes when the task runs in batches, 0 otherwise:
     *     each device buffer then holds one chunk
     */
    public static long of(Object argument, long batchThreads) {
        return switch (argument) {
            // A view of foreign memory: the length its owner set for this launch.
            case TornadoNativeArray array when array.isDeviceView() -> array.deviceViewBinding().logicalLength();
            case TornadoNativeArray array -> batchThreads > 0 ? batchThreads : array.getSizeLong();
            case Object array when array.getClass().isArray() -> batchThreads > 0 ? batchThreads : Array.getLength(array);
            case null -> throw new TornadoRuntimeException("[ERROR] A kernel takes the length of a null array argument");
            default -> throw new TornadoRuntimeException("[ERROR] A kernel takes the length of an argument that is not an array: " + argument.getClass().getName());
        };
    }
}
