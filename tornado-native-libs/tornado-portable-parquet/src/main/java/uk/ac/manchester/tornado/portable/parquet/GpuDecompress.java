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
import java.lang.invoke.MethodHandle;

import org.apache.parquet.hadoop.metadata.CompressionCodecName;

import uk.ac.manchester.tornado.api.options.LibraryFlags;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * Batched page decompression on the device, with AMD hipCOMP (the ROCm port of nvCOMP, shipped
 * with hipDF): {@code hipcompBatched{Zstd,Snappy}DecompressAsync}, as cuDF's Parquet reader uses
 * nvCOMP. The library is {@code -Dtornado.hipcomp.library=<path>} or {@code libhipcomp.so} in the
 * SDK's {@code lib/} or on the library path; without it the reader decompresses on the host.
 */
final class GpuDecompress {

    /**
     * {@code -Dtornado.parquet.gpu.decompress=true} decompresses on the device with hipCOMP. Off by
     * default: hipCOMP's ZSTD kernel (a workgroup a page) is not yet faster than
     * native zstd on the host's cores.
     */
    static final String ENABLE_PROPERTY = "tornado.parquet.gpu.decompress";

    private static final GpuDecompress HIP = load();

    private final MethodHandle zstdTemp;
    private final MethodHandle zstdAsync;
    private final MethodHandle snappyTemp;
    private final MethodHandle snappyAsync;

    private GpuDecompress(SymbolLookup lib) {
        FunctionDescriptor temp = FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_POINTER);
        FunctionDescriptor async = FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG);
        zstdTemp = FFMSupport.downcall(lib, temp, "hipcompBatchedZstdDecompressGetTempSize");
        zstdAsync = FFMSupport.downcall(lib, async, "hipcompBatchedZstdDecompressAsync");
        snappyTemp = FFMSupport.downcall(lib, temp, "hipcompBatchedSnappyDecompressGetTempSize");
        snappyAsync = FFMSupport.downcall(lib, async, "hipcompBatchedSnappyDecompressAsync");
    }

    private static GpuDecompress load() {
        try {
            String configured = LibraryFlags.HIPCOMP_LIBRARY.find().orElse("");
            // through tornado.runtime, which has native access: this module may not
            SymbolLookup lib = !configured.isEmpty() ? FFMSupport.loadLibrary(configured) : FFMSupport.loadBundledLibrary("libhipcomp.so", "libhipcomp.so.0");
            if (lib == null) {
                return null;
            }
            GpuDecompress d = new GpuDecompress(lib);
            return d.zstdAsync != null && d.snappyAsync != null && d.zstdTemp != null && d.snappyTemp != null ? d : null;
        } catch (RuntimeException | LinkageError e) {
            if (GpuParquetReader.VERBOSE) {
                System.err.println("[tornado-parquet] hipCOMP not loaded: " + e);
            }
            return null;
        }
    }

    /** The decompressor for {@code backend}, or null (host decompression). */
    static GpuDecompress forBackend(TornadoVMBackendType backend) {
        if (!"true".equalsIgnoreCase(System.getProperty(ENABLE_PROPERTY, "false"))) {
            return null;
        }
        return backend == TornadoVMBackendType.HIP ? HIP : null;
    }

    static boolean decompresses(CompressionCodecName codec) {
        return codec == CompressionCodecName.ZSTD || codec == CompressionCodecName.SNAPPY;
    }

    long tempBytes(CompressionCodecName codec, long chunks, long maxUncompressed) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(C_LONG);
            int status = (int) (codec == CompressionCodecName.ZSTD ? zstdTemp : snappyTemp).invokeExact(chunks, maxUncompressed, out);
            if (status != 0) {
                throw new GpuParquetReader.Fallback("hipCOMP temp size status " + status);
            }
            return out.get(C_LONG, 0);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new GpuParquetReader.Fallback("hipCOMP: " + t);
        }
    }

    /** Queues the batched decompression on {@code stream}; every pointer is a device address. */
    void decompress(CompressionCodecName codec, long compressedPtrs, long compressedBytes, long uncompressedBytes, long actualBytes, long batch, long temp, long tempBytes,
            long uncompressedPtrs, long statuses, long stream) {
        try {
            int status = (int) (codec == CompressionCodecName.ZSTD ? zstdAsync : snappyAsync).invokeExact(compressedPtrs, compressedBytes, uncompressedBytes, actualBytes,
                    batch, temp, tempBytes, uncompressedPtrs, statuses, stream);
            if (status != 0) {
                throw new GpuParquetReader.Fallback("hipCOMP " + codec + " decompress status " + status);
            }
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new GpuParquetReader.Fallback("hipCOMP: " + t);
        }
    }
}
