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
package uk.ac.manchester.tornado.runtime.common;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Kernels compiled with Java's array bounds checks ({@code -Dtornado.tc.bounds.check=true}), by compiled
 * method. Such a kernel records its first out-of-bounds access in four slots of the atomics region,
 * from {@code slot}: failures, the access (1-based index into {@code sites}), the index and the length.
 * After the launch the interpreter reads the region back and throws {@link ArrayIndexOutOfBoundsException}.
 */
public final class KernelBoundsChecks {

    /** The first slot, and the source location of each checked access. */
    public record Sites(int slot, List<String> sites) {
    }

    private static final Map<Object, Sites> CHECKED = new ConcurrentHashMap<>();

    private KernelBoundsChecks() {
    }

    public static void register(Object method, Sites sites) {
        CHECKED.put(method, sites);
    }

    public static void unregister(Object method) {
        CHECKED.remove(method);
    }

    public static Sites of(Object method) {
        return method == null ? null : CHECKED.get(method);
    }

    /**
     * Java's exception for the failure recorded in {@code atomics}, or null when no access was out of
     * bounds. The message is the JVM's, followed by where the access is.
     */
    public static ArrayIndexOutOfBoundsException failure(Sites sites, int[] atomics, String task) {
        if (atomics == null || atomics.length < sites.slot() + 4 || atomics[sites.slot()] == 0) {
            return null;
        }
        int site = atomics[sites.slot() + 1];
        int index = atomics[sites.slot() + 2];
        int length = atomics[sites.slot() + 3];
        String at = site >= 1 && site <= sites.sites().size() ? sites.sites().get(site - 1) : "?";
        int failures = atomics[sites.slot()];
        return new ArrayIndexOutOfBoundsException("Index %d out of bounds for length %d (task %s, at %s%s)".formatted(index, length, task, at,
                failures > 1 ? "; " + failures + " out-of-bounds accesses in this launch" : ""));
    }
}
