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

import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * The system's native zstd ({@code libzstd.so.1}) through FFM, for page decompression on the host:
 * one decompression context per thread, decompressing straight into the off-heap staging buffer.
 * Faster than the pure-Java decoder the host reader shades. FFM needs no Java classes of the
 * library, so nothing has to be relocated. Absent library: {@link #available()} is false.
 */
final class NativeZstd {

    private static final MethodHandle CREATE;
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
        DECOMPRESS = lib == null ? null
                : FFMSupport.downcall(lib, FunctionDescriptor.of(C_LONG, C_POINTER, C_POINTER, C_LONG, C_POINTER, C_LONG), "ZSTD_decompressDCtx");
        IS_ERROR = lib == null ? null : FFMSupport.downcall(lib, FunctionDescriptor.of(C_INT, C_LONG), "ZSTD_isError");
    }

    /** A context and a native source buffer for each thread, kept for the life of the thread. */
    private static final ThreadLocal<MemorySegment[]> STATE = ThreadLocal.withInitial(() -> {
        try {
            MemorySegment ctx = (MemorySegment) CREATE.invokeExact();
            return new MemorySegment[] { ctx, Arena.global().allocate(1 << 20, 64) };
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    });

    private NativeZstd() {
    }

    static boolean available() {
        return CREATE != null && DECOMPRESS != null && IS_ERROR != null;
    }

    /** Decompresses {@code src} (native memory, a mapped file for instance) straight into {@code dst}. */
    static void decompress(MemorySegment src, MemorySegment dst) {
        MemorySegment[] state = STATE.get();
        long expected = dst.byteSize();
        try {
            long n = (long) DECOMPRESS.invokeExact(state[0], dst, expected, src, src.byteSize());
            if ((int) IS_ERROR.invokeExact(n) != 0 || n != expected) {
                throw new GpuParquetReader.Fallback("native zstd: " + n + " of " + expected + " bytes");
            }
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new GpuParquetReader.Fallback("native zstd: " + t);
        }
    }

    /**
     * Decompresses {@code src[offset, offset + length)} into {@code dst} at {@code dstOffset},
     * which has room for {@code expected} bytes; a different size is a {@link GpuParquetReader.Fallback}.
     */
    static void decompress(byte[] src, int offset, int length, MemorySegment dst, long dstOffset, int expected) {
        MemorySegment[] state = STATE.get();
        if (state[1].byteSize() < length) {
            state[1] = Arena.global().allocate(Math.max(length, state[1].byteSize() * 2), 64);
        }
        MemorySegment in = state[1];
        MemorySegment.copy(src, offset, in, ValueLayout.JAVA_BYTE, 0, length);
        try {
            long n = (long) DECOMPRESS.invokeExact(state[0], dst.asSlice(dstOffset, expected), (long) expected, in, (long) length);
            if ((int) IS_ERROR.invokeExact(n) != 0 || n != expected) {
                throw new GpuParquetReader.Fallback("native zstd: " + n + " of " + expected + " bytes");
            }
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new GpuParquetReader.Fallback("native zstd: " + t);
        }
    }
}
