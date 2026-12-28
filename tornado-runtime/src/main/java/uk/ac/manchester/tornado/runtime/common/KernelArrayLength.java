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
import uk.ac.manchester.tornado.api.types.common.PrimitiveStorage;

/**
 * The element count a kernel sees for an array argument, whether folded by the compiler or passed as a
 * hidden argument ({@link TornadoInstalledCode#getLengthArguments()}).
 */
public final class KernelArrayLength {

    private KernelArrayLength() {
    }

    /**
     * The length of {@code argument} as a kernel sees it.
     *
     * @param argument
     *     a TornadoVM native array, a Java primitive array, or an object that wraps one (a vector, a vector collection, an image or a matrix)
     * @param batchThreads
     *     elements per chunk when the task runs in batches, 0 otherwise
     */
    public static long of(Object argument, long batchThreads) {
        return switch (argument) {
            // A view of foreign memory: the length its owner set for this launch.
            case TornadoNativeArray array when array.isDeviceView() -> array.deviceViewBinding().logicalLength();
            case TornadoNativeArray array -> batchThreads > 0 ? batchThreads : array.getSizeLong();
            case Object array when array.getClass().isArray() -> batchThreads > 0 ? batchThreads : Array.getLength(array);
            case PrimitiveStorage<?> object -> of(WrappedArray.of(object), batchThreads);
            case null -> throw new TornadoRuntimeException("[ERROR] A kernel takes the length of a null array argument");
            default -> throw new TornadoRuntimeException("[ERROR] A kernel takes the length of an argument that is not an array: " + argument.getClass().getName());
        };
    }
}
