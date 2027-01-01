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

import java.util.Map;
import java.util.WeakHashMap;

import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;

/**
 * The arrays that {@code TornadoExecutionPlan.mapOnDeviceMemoryRegion} has connected. Two of them can
 * occupy the same device memory although their host memory is apart, so a kernel may not assume that
 * they do not overlap. Kernels compiled before the mapping may have assumed it: an interpreter
 * compiles them again when {@link #version} has changed.
 */
public final class MappedDeviceMemory {

    /**
     * The mapped arrays and the version in which each was first mapped. By identity (arrays do not
     * override {@code equals}), and without keeping the arrays alive.
     */
    private static final Map<Object, Integer> MAPPED = new WeakHashMap<>();

    private static volatile int version;

    private MappedDeviceMemory() {
    }

    public static void add(Object array) {
        synchronized (MAPPED) {
            if (array instanceof TornadoNativeArray && !MAPPED.containsKey(array)) {
                MAPPED.put(array, version + 1);
                version++;
            }
        }
    }

    public static boolean contains(Object array) {
        return mappedSince(array, 0);
    }

    /** Whether {@code array} was first mapped after {@code seen}, an earlier {@link #version}. */
    public static boolean mappedSince(Object array, int seen) {
        if (version == seen) {
            return false;
        }
        synchronized (MAPPED) {
            return MAPPED.getOrDefault(array, 0) > seen;
        }
    }

    /** Changes whenever an array is mapped for the first time. */
    public static int version() {
        return version;
    }
}
