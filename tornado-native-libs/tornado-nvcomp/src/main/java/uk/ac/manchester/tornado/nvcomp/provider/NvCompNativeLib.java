/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package uk.ac.manchester.tornado.nvcomp.provider;

import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_INT;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_LONG;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_POINTER;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.nvcomp.NvCompCodec;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * nvCOMP 5's batched decompression, and the CUDA driver calls that stage its pointer tables, through
 * {@code java.lang.foreign}.
 */
final class NvCompNativeLib {

    /** nvcompSuccess. */
    static final int NVCOMP_SUCCESS = 0;

    /**
     * nvcompBatched{Zstd,Snappy}DecompressOpts_t: 64 bytes passed by value, the backend first. All
     * zero is the default options of both: NVCOMP_DECOMPRESS_BACKEND_DEFAULT, reserved bytes zeroed.
     */
    private static final StructLayout OPTIONS = MemoryLayout.structLayout(C_INT.withName("backend"), MemoryLayout.sequenceLayout(60, ValueLayout.JAVA_BYTE).withName("reserved"));

    private static final MemorySegment DEFAULT_OPTIONS = FFMSupport.GLOBAL.allocate(OPTIONS);

    private static final SymbolLookup LIBNVCOMP = FFMSupport.loadLibrary("libnvcomp.so.5", "libnvcomp.so");
    private static final SymbolLookup LIBCUDA = FFMSupport.loadLibrary("libcuda.so.1", "libcuda.so");

    private static final MethodHandle[] TEMP_SIZE = new MethodHandle[NvCompCodec.values().length];
    private static final MethodHandle[] DECOMPRESS = new MethodHandle[NvCompCodec.values().length];

    private static final MethodHandle CU_MEM_ALLOC;
    private static final MethodHandle CU_MEM_FREE;
    private static final MethodHandle CU_MEMCPY_HTOD_ASYNC;
    private static final MethodHandle CU_MEMCPY_DTOH_ASYNC;
    private static final MethodHandle CU_STREAM_SYNCHRONIZE;

    static {
        if (LIBNVCOMP != null) {
            // (num_chunks, max_uncompressed_chunk_bytes, opts, *temp_bytes, max_total_uncompressed_bytes)
            FunctionDescriptor temp = FunctionDescriptor.of(C_INT, C_LONG, C_LONG, OPTIONS, C_POINTER, C_LONG);
            // (compressed_ptrs, compressed_bytes, uncompressed_buffer_bytes, uncompressed_bytes_out, num_chunks,
            // temp, temp_bytes, uncompressed_ptrs, opts, statuses, stream)
            FunctionDescriptor run = FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, OPTIONS, C_LONG, C_LONG);
            for (NvCompCodec codec : NvCompCodec.values()) {
                String name = switch (codec) {
                    case ZSTD -> "Zstd";
                    case SNAPPY -> "Snappy";
                };
                TEMP_SIZE[codec.ordinal()] = FFMSupport.downcall(LIBNVCOMP, temp, "nvcompBatched" + name + "DecompressGetTempSizeAsync");
                DECOMPRESS[codec.ordinal()] = FFMSupport.downcall(LIBNVCOMP, run, "nvcompBatched" + name + "DecompressAsync");
            }
        }
        if (LIBCUDA != null) {
            CU_MEM_ALLOC = FFMSupport.downcall(LIBCUDA, FunctionDescriptor.of(C_INT, C_POINTER, C_LONG), "cuMemAlloc_v2");
            CU_MEM_FREE = FFMSupport.downcall(LIBCUDA, FunctionDescriptor.of(C_INT, C_LONG), "cuMemFree_v2");
            CU_MEMCPY_HTOD_ASYNC = FFMSupport.downcall(LIBCUDA, FunctionDescriptor.of(C_INT, C_LONG, C_POINTER, C_LONG, C_LONG), "cuMemcpyHtoDAsync_v2");
            CU_MEMCPY_DTOH_ASYNC = FFMSupport.downcall(LIBCUDA, FunctionDescriptor.of(C_INT, C_POINTER, C_LONG, C_LONG, C_LONG), "cuMemcpyDtoHAsync_v2");
            CU_STREAM_SYNCHRONIZE = FFMSupport.downcall(LIBCUDA, FunctionDescriptor.of(C_INT, C_LONG), "cuStreamSynchronize");
        } else {
            CU_MEM_ALLOC = null;
            CU_MEM_FREE = null;
            CU_MEMCPY_HTOD_ASYNC = null;
            CU_MEMCPY_DTOH_ASYNC = null;
            CU_STREAM_SYNCHRONIZE = null;
        }
    }

    private NvCompNativeLib() {
    }

    static boolean isAvailable() {
        if (LIBNVCOMP == null || CU_MEM_ALLOC == null || CU_MEM_FREE == null || CU_MEMCPY_HTOD_ASYNC == null || CU_MEMCPY_DTOH_ASYNC == null || CU_STREAM_SYNCHRONIZE == null) {
            return false;
        }
        for (NvCompCodec codec : NvCompCodec.values()) {
            if (TEMP_SIZE[codec.ordinal()] == null || DECOMPRESS[codec.ordinal()] == null) {
                return false;
            }
        }
        return true;
    }

    static void load() {
        if (!isAvailable()) {
            throw new TornadoRuntimeException("[ERROR] Unable to load nvCOMP 5. Put libnvcomp.so.5 (nvCOMP's own packages or cuDF's ship it) on the library path.");
        }
    }

    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException runtimeException) {
            return runtimeException;
        }
        if (t instanceof Error error) {
            throw error;
        }
        return new IllegalStateException(t);
    }

    static long tempBytes(NvCompCodec codec, long chunks, long maxChunkBytes, long totalBytes) {
        MemorySegment out = FFMSupport.scratchLong();
        try {
            check((int) TEMP_SIZE[codec.ordinal()].invokeExact(chunks, maxChunkBytes, DEFAULT_OPTIONS, out, totalBytes), "nvcompBatchedDecompressGetTempSizeAsync");
        } catch (Throwable t) {
            throw rethrow(t);
        }
        return out.get(C_LONG, 0);
    }

    static int decompress(NvCompCodec codec, long compressedPtrs, long compressedBytes, long bufferBytes, long actualBytes, long chunks, long temp, long tempBytes, long plainPtrs,
            long statuses, long stream) {
        try {
            return (int) DECOMPRESS[codec.ordinal()].invokeExact(compressedPtrs, compressedBytes, bufferBytes, actualBytes, chunks, temp, tempBytes, plainPtrs, DEFAULT_OPTIONS, statuses,
                    stream);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    static long memAlloc(long bytes) {
        MemorySegment out = FFMSupport.scratchLong();
        try {
            checkCuda((int) CU_MEM_ALLOC.invokeExact(out, bytes), "cuMemAlloc");
        } catch (Throwable t) {
            throw rethrow(t);
        }
        return out.get(C_LONG, 0);
    }

    static void memFree(long pointer) {
        if (pointer == 0) {
            return;
        }
        try {
            int ignored = (int) CU_MEM_FREE.invokeExact(pointer);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    static void copyToDevice(long device, MemorySegment host, long bytes, long stream) {
        try {
            checkCuda((int) CU_MEMCPY_HTOD_ASYNC.invokeExact(device, host, bytes, stream), "cuMemcpyHtoDAsync");
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    static void copyToHost(MemorySegment host, long device, long bytes, long stream) {
        try {
            checkCuda((int) CU_MEMCPY_DTOH_ASYNC.invokeExact(host, device, bytes, stream), "cuMemcpyDtoHAsync");
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    static void synchronize(long stream) {
        try {
            checkCuda((int) CU_STREAM_SYNCHRONIZE.invokeExact(stream), "cuStreamSynchronize");
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    static void check(int status, String call) {
        if (status != NVCOMP_SUCCESS) {
            throw new TornadoRuntimeException("[ERROR] " + call + " failed with nvcompStatus_t " + status);
        }
    }

    private static void checkCuda(int status, String call) {
        if (status != 0) {
            throw new TornadoRuntimeException("[ERROR] " + call + " failed with CUresult " + status);
        }
    }
}
