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
package uk.ac.manchester.tornado.api.types.arrays;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.management.ManagementFactory;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Large zero-filled segments whose pages cost nothing until they are touched.
 *
 * <p>
 * {@link Arena#allocate(long, long)} writes the zeros itself, so an array that only lives on the device costs the time and the memory of a
 * host copy that nobody reads. For large blocks the C library's {@code calloc} takes fresh pages from the operating system instead, which
 * are zero when they are first read or written.
 *
 * <p>
 * The JDK counts the segments of an arena against {@code -XX:MaxDirectMemorySize}, and runs the garbage collector when they reach it: that is
 * what frees the arrays a program has dropped. It does not see memory from {@code calloc}. {@link #allocate} therefore counts that memory,
 * and refuses to go past the same limit; the caller then uses an arena, whose accounting brings the collector in.
 */
final class LazyZeroedMemory {

    /** Smaller blocks are cheap to fill, and {@code calloc} may have to clear them itself. */
    static final long MIN_BYTES = 1L << 20;

    private static final AtomicLong OUTSTANDING = new AtomicLong();

    private LazyZeroedMemory() {
    }

    /** Resolved with the first large segment, so that programs without one do not pay for it. */
    private static final class Library {
        private static final MethodHandle CALLOC;
        private static final MethodHandle FREE;
        private static final long LIMIT = limit();

        static {
            MethodHandle calloc = null;
            MethodHandle free = null;
            // Without native access for this module, the calls below would print a warning or throw.
            if (LazyZeroedMemory.class.getModule().isNativeAccessEnabled()) {
                try {
                    Linker linker = Linker.nativeLinker();
                    calloc = linker.downcallHandle(linker.defaultLookup().find("calloc").orElseThrow(), FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_LONG));
                    free = linker.downcallHandle(linker.defaultLookup().find("free").orElseThrow(), FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
                } catch (RuntimeException | LinkageError e) {
                    // No such function, or a native image that was built without these downcalls.
                    calloc = null;
                }
            }
            CALLOC = calloc;
            FREE = free;
        }
    }

    /**
     * Allocates {@code bytes} zeros, aligned to 16 bytes, that are freed once the segment is unreachable.
     *
     * @return {@code null} if the caller has to use an arena: the block is small, native access is not enabled for this module, or the memory
     *     handed out here and not yet freed would exceed the limit for direct memory.
     */
    static MemorySegment allocate(long bytes) {
        if (bytes < MIN_BYTES || Library.CALLOC == null || !reserve(bytes)) {
            return null;
        }
        MemorySegment block;
        try {
            block = (MemorySegment) Library.CALLOC.invokeExact(1L, bytes);
        } catch (Throwable e) {
            OUTSTANDING.addAndGet(-bytes);
            throw new IllegalStateException("calloc failed", e);
        }
        if (block.address() == 0) {
            OUTSTANDING.addAndGet(-bytes);
            return null;
        }
        // The clean-up must not hold the segment or its arena, or they would never become unreachable.
        return block.reinterpret(bytes, Arena.ofAuto(), freed -> free(freed, bytes));
    }

    private static void free(MemorySegment block, long bytes) {
        try {
            Library.FREE.invokeExact(block);
        } catch (Throwable e) {
            throw new IllegalStateException("free failed", e);
        }
        OUTSTANDING.addAndGet(-bytes);
    }

    private static boolean reserve(long bytes) {
        long now = OUTSTANDING.get();
        while (bytes <= Library.LIMIT - now) {
            long seen = OUTSTANDING.compareAndExchange(now, now + bytes);
            if (seen == now) {
                return true;
            }
            now = seen;
        }
        return false;
    }

    /** What the JDK uses for direct memory: {@code -XX:MaxDirectMemorySize}, else the maximum heap size. */
    private static long limit() {
        long limit = 0;
        try {
            for (String argument : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
                if (argument.startsWith("-XX:MaxDirectMemorySize=")) {
                    limit = parseSize(argument.substring(argument.indexOf('=') + 1));
                }
            }
        } catch (RuntimeException | LinkageError e) {
            // The arguments are not available, or not a size: keep the default.
        }
        return limit > 0 ? limit : Runtime.getRuntime().maxMemory();
    }

    /** A size as the JVM reads it: a number with an optional k, m, g or t. */
    static long parseSize(String size) {
        int shift = switch (Character.toLowerCase(size.charAt(size.length() - 1))) {
            case 'k' -> 10;
            case 'm' -> 20;
            case 'g' -> 30;
            case 't' -> 40;
            default -> 0;
        };
        return Long.parseLong(shift == 0 ? size : size.substring(0, size.length() - 1)) << shift;
    }

    /** Bytes handed out by {@link #allocate} and not yet freed. */
    static long outstanding() {
        return OUTSTANDING.get();
    }

    static boolean isAvailable() {
        return Library.CALLOC != null;
    }
}
