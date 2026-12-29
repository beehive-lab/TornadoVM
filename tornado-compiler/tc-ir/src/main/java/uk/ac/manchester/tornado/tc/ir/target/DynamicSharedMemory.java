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
package uk.ac.manchester.tornado.tc.ir.target;

import java.nio.charset.StandardCharsets;

/**
 * How a generated kernel tells the runtime that its local arrays live in dynamic shared memory, and how
 * many bytes each launch must request. The code generator writes one {@link #annotation} line into the
 * kernel source; the driver reads it back with {@link #requestedBytes} after loading the module. Both
 * sides use this class, so the format is defined once.
 */
public final class DynamicSharedMemory {

    /** Shared memory a CUDA block may declare statically; above this, local arrays move to the dynamic buffer. */
    public static final int STATIC_LIMIT_BYTES = 48 * 1024;

    /** Alignment of the dynamic buffer and of every array placed in it. */
    public static final int ALIGNMENT_BYTES = 128;

    /** Name of the dynamic buffer in the generated source. */
    public static final String BUFFER_NAME = "tornado_dynamic_smem";

    private static final String PREFIX = "// tornado-dynamic-shared-memory ";

    private DynamicSharedMemory() {
    }

    /** The source line that records that kernel {@code entry} needs {@code bytes} of dynamic shared memory. */
    public static String annotation(String entry, long bytes) {
        return PREFIX + entry + " " + bytes;
    }

    /** The bytes the {@link #annotation} for kernel {@code entry} records in {@code source}; zero when there is none. */
    public static int requestedBytes(byte[] source, String entry) {
        String text = new String(source, StandardCharsets.UTF_8);
        String key = PREFIX + entry + " ";
        int at = text.indexOf(key);
        if (at < 0) {
            return 0;
        }
        int start = at + key.length();
        int end = start;
        while (end < text.length() && Character.isDigit(text.charAt(end))) {
            end++;
        }
        return end > start ? Integer.parseInt(text.substring(start, end)) : 0;
    }

    /** {@code bytes} rounded up to {@link #ALIGNMENT_BYTES}. */
    public static long align(long bytes) {
        return (bytes + ALIGNMENT_BYTES - 1) / ALIGNMENT_BYTES * ALIGNMENT_BYTES;
    }
}
