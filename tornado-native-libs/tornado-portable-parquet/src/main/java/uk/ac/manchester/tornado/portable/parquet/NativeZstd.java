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
package uk.ac.manchester.tornado.portable.parquet;

import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_INT;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_LONG;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_POINTER;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * The system's native zstd ({@code libzstd.so.1}) through FFM, for page decompression on the host,
 * decompressing straight into the off-heap staging buffer. Decompression contexts and their source
 * buffers come from a bounded pool: a thread borrows one for a call and returns it, and contexts
 * beyond the pool's size are freed, so short-lived threads leave nothing behind.
 * Faster than the pure-Java decoder the host reader shades. FFM needs no Java classes of the
 * library, so nothing has to be relocated. Absent library: {@link #available()} is false.
 */
final class NativeZstd {

    private static final MethodHandle CREATE;
    private static final MethodHandle FREE;
    private static final MethodHandle DECOMPRESS;
    private static final MethodHandle IS_ERROR;

    static {
        SymbolLookup lib = null;
        try {
            lib = FFMSupport.loadLibrary("libzstd.so.1", "libzstd.so");
        } catch (RuntimeException | LinkageError e) {
            lib = null;
        }
        CREATE = lib == null ? null : FFMSupport.downcall(lib, FunctionDescriptor.of(C_POINTER), "ZSTD_createDCtx");
        FREE = lib == null ? null : FFMSupport.downcall(lib, FunctionDescriptor.of(C_LONG, C_POINTER), "ZSTD_freeDCtx");
        DECOMPRESS = lib == null ? null
                : FFMSupport.downcall(lib, FunctionDescriptor.of(C_LONG, C_POINTER, C_POINTER, C_LONG, C_POINTER, C_LONG), "ZSTD_decompressDCtx");
        IS_ERROR = lib == null ? null : FFMSupport.downcall(lib, FunctionDescriptor.of(C_INT, C_LONG), "ZSTD_isError");
    }

    /** A decompression context and the native source buffer it reads from, in an arena of its own. */
    private static final class State {
        private final MemorySegment ctx;
        private Arena arena;
        private MemorySegment buffer;

        State() {
            try {
                ctx = (MemorySegment) CREATE.invokeExact();
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
            if (ctx.address() == 0) {
                throw new IllegalStateException("ZSTD_createDCtx returned NULL");
            }
            arena = FFMSupport.sharedArena();
            buffer = arena.allocate(1 << 20, 64);
        }

        /** A source buffer of at least {@code length} bytes; a grown buffer replaces and frees the old one. */
        MemorySegment buffer(long length) {
            if (buffer.byteSize() < length) {
                Arena grown = FFMSupport.sharedArena();
                MemorySegment next = grown.allocate(Math.max(length, buffer.byteSize() * 2), 64);
                arena.close();
                arena = grown;
                buffer = next;
            }
            return buffer;
        }

        void free() {
            try {
                long ignored = (long) FREE.invokeExact(ctx);
            } catch (Throwable t) {
                // nothing more to release
            }
            arena.close();
        }
    }

    /** Idle states; at most {@link #POOL} are kept, the rest are freed when returned. */
    private static final ConcurrentLinkedQueue<State> IDLE = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger IDLE_COUNT = new AtomicInteger();
    private static final int POOL = Math.max(2, Runtime.getRuntime().availableProcessors());

    private static State borrow() {
        State state = IDLE.poll();
        if (state != null) {
            IDLE_COUNT.decrementAndGet();
            return state;
        }
        return new State();
    }

    private static void giveBack(State state) {
        if (IDLE_COUNT.incrementAndGet() <= POOL) {
            IDLE.offer(state);
        } else {
            IDLE_COUNT.decrementAndGet();
            state.free();
        }
    }

    private NativeZstd() {
    }

    static boolean available() {
        return CREATE != null && FREE != null && DECOMPRESS != null && IS_ERROR != null;
    }

    /** Decompresses {@code src} (native memory, a mapped file for instance) straight into {@code dst}. */
    static void decompress(MemorySegment src, MemorySegment dst) {
        State state = borrow();
        long expected = dst.byteSize();
        try {
            long n = (long) DECOMPRESS.invokeExact(state.ctx, dst, expected, src, src.byteSize());
            if ((int) IS_ERROR.invokeExact(n) != 0 || n != expected) {
                throw new GpuParquetReader.Fallback("native zstd: " + n + " of " + expected + " bytes");
            }
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new GpuParquetReader.Fallback("native zstd: " + t);
        } finally {
            giveBack(state);
        }
    }

    /**
     * Decompresses {@code src[offset, offset + length)} into {@code dst} at {@code dstOffset},
     * which has room for {@code expected} bytes; a different size is a {@link GpuParquetReader.Fallback}.
     */
    static void decompress(byte[] src, int offset, int length, MemorySegment dst, long dstOffset, int expected) {
        State state = borrow();
        try {
            MemorySegment in = state.buffer(length);
            MemorySegment.copy(src, offset, in, ValueLayout.JAVA_BYTE, 0, length);
            long n = (long) DECOMPRESS.invokeExact(state.ctx, dst.asSlice(dstOffset, expected), (long) expected, in, (long) length);
            if ((int) IS_ERROR.invokeExact(n) != 0 || n != expected) {
                throw new GpuParquetReader.Fallback("native zstd: " + n + " of " + expected + " bytes");
            }
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new GpuParquetReader.Fallback("native zstd: " + t);
        } finally {
            giveBack(state);
        }
    }
}
