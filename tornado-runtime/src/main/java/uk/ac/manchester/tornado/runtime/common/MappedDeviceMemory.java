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
package uk.ac.manchester.tornado.runtime.common;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;

/**
 * The arrays that {@code TornadoExecutionPlan.mapOnDeviceMemoryRegion} has connected. Two of them can
 * occupy the same device memory although their host memory is apart, so a kernel may not assume that
 * they do not overlap.
 */
public final class MappedDeviceMemory {

    /** Host addresses. One that is reused by a later array only costs that array an optimisation. */
    private static final Set<Long> MAPPED = ConcurrentHashMap.newKeySet();

    private MappedDeviceMemory() {
    }

    public static void add(Object array) {
        if (array instanceof TornadoNativeArray nativeArray) {
            MAPPED.add(nativeArray.getSegment().address());
        }
    }

    public static boolean contains(TornadoNativeArray array) {
        return !MAPPED.isEmpty() && MAPPED.contains(array.getSegment().address());
    }
}
