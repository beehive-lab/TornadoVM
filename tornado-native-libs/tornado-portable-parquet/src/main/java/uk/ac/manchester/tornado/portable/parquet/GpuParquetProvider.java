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

import java.io.IOException;
import java.util.Arrays;
import java.util.Set;

import uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoLibraryTaskNotSupported;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.cudf.ParquetReadArgs;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryInvocation;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;

/**
 * The cuDF fixed-width Parquet read ({@code readParquetColumns}) decoded on the device, for a CUDA
 * or HIP device without a cuDF shim (see {@link GpuParquetReader}). It is listed before tier C in
 * this module's service file, and {@code ServiceLoader} keeps a file's order, so the registry asks
 * it first for that one function; every other Parquet function is tier C's. A read it does not
 * decode (a type, an encoding or a codec it lacks, or a case tier C refuses) goes to tier C within
 * the same call, before the device is touched. {@code -Dtornado.parquet.gpu=false} turns it off.
 */
public final class GpuParquetProvider implements TornadoLibraryProvider {

    static final Set<String> FUNCTIONS = Set.of("readParquetColumns");

    private static final class Context implements LibraryContext {
        private final GpuParquetReader.GpuContext gpu;

        private Context(GpuParquetReader.GpuContext gpu) {
            this.gpu = gpu;
        }
    }

    @Override
    public String libraryName() {
        return HostParquetProvider.LIBRARY_NAME;
    }

    @Override
    public boolean canHandle(TornadoXPUDevice device) {
        if (!GpuParquetReader.enabled() || !(device instanceof TornadoNativeStreamSupport)) {
            return false;
        }
        TornadoVMBackendType backend = device.getTornadoVMBackend();
        if ((backend != TornadoVMBackendType.CUDA && backend != TornadoVMBackendType.HIP) || DeviceCopy.forBackend(backend) == null) {
            return false;
        }
        return HostParquet.forced() || !HostParquet.nativeServes(backend);
    }

    @Override
    public boolean supports(String functionName) {
        return FUNCTIONS.contains(functionName);
    }

    /** {@code -Dtornado.parquet.gpu} and {@code -Dtornado.lib.tier}, which {@link #canHandle} reads. */
    @Override
    public Object selectionState() {
        return Arrays.asList(GpuParquetReader.enabled(), HostParquet.forced());
    }

    @Override
    public LibraryContext createContext(TornadoXPUDevice device, long executionPlanId) {
        DeviceCopy copy = DeviceCopy.forBackend(device.getTornadoVMBackend());
        if (copy == null) {
            throw new TornadoRuntimeException("[ERROR] GPU Parquet: no host-device copy for " + device.getTornadoVMBackend());
        }
        ParquetPrefetcher.install(copy, device);
        return new Context(new GpuParquetReader.GpuContext(device, copy));
    }

    @Override
    public void prepare(LibraryTaskDescriptor descriptor, LibraryContext context) {
        // the nested plans are built on the first dispatch, when the sizes are known
    }

    @Override
    public void dispatch(String functionName, LibraryInvocation invocation) {
        if (!FUNCTIONS.contains(functionName)) {
            throw new TornadoLibraryTaskNotSupported("[UNSUPPORTED] cuDF " + functionName + " has no GPU Parquet implementation");
        }
        if (invocation.isCapturing()) {
            throw new TornadoLibraryTaskNotSupported("[UNSUPPORTED] cuDF " + functionName + " reads files on the host, which a graph capture cannot record");
        }
        TornadoXPUDevice xpu = invocation.getDevice();
        TornadoNativeStreamSupport device = (TornadoNativeStreamSupport) xpu;
        device.makeNativeContextCurrent();
        long stream = device.getNativeStream(invocation.getExecutionPlanId());
        GpuParquetReader.GpuContext gpu = ((Context) invocation.getContext()).gpu;
        String path = invocation.getArg(0) == null ? null : invocation.getArg(0).toString();
        int rowGroupStart = ParquetReadArgs.rowGroupStart(invocation.getArg(1));
        int rowGroupCount = ParquetReadArgs.rowGroupCount(invocation.getArg(1), invocation.getArg(2));
        int[] columns = (int[]) invocation.getArg(3);
        int[] kinds = (int[]) invocation.getArg(4);
        long rows = ((long[]) invocation.getArg(5))[0];
        long stride = (Long) invocation.getArg(6);
        long outInt32 = invocation.getDevicePointer(7);
        long outInt64 = invocation.getDevicePointer(8);
        long outFp64 = invocation.getDevicePointer(9);
        long outValid = invocation.getDevicePointer(10);
        boolean nullable = (Boolean) invocation.getArg(11);
        try {
            try {
                // the outputs may still be in use by the calling plan's earlier work
                xpu.sync(invocation.getExecutionPlanId());
                String mode = GpuParquetReader.readParquetColumns(gpu, stream, path, rowGroupStart, rowGroupCount, columns, kinds, rows, stride, outInt32, outInt64, outFp64, outValid,
                        nullable);
                if (GpuParquetReader.VERBOSE) {
                    System.err.println("[tornado-parquet] GPU decode (" + mode + "): " + rows + " rows, " + columns.length + " columns, " + HostColumns.paths(path).size() + " files");
                }
            } catch (GpuParquetReader.Fallback fallback) {
                if (GpuParquetReader.VERBOSE) {
                    System.err.println("[tornado-parquet] GPU decode declined (" + fallback.getMessage() + "): tier C reads " + path);
                }
                HostReads.readParquetColumns(gpu.copy, stream, path, rowGroupStart, rowGroupCount, columns, kinds, rows, stride, outInt32, outInt64, outFp64, outValid,
                        nullable);
            } finally {
                device.makeNativeContextCurrent();
            }
        } catch (HostColumns.Refusal refusal) {
            throw new TornadoRuntimeException("[ERROR] cuDF " + functionName + " failed with status " + refusal.status + ": " + refusal.getMessage());
        } catch (IOException | RuntimeException e) {
            if (e instanceof TornadoRuntimeException || e instanceof TornadoLibraryTaskNotSupported) {
                throw (RuntimeException) e;
            }
            throw new TornadoRuntimeException("[ERROR] cuDF " + functionName + " failed with status 2: " + functionName + ": " + e);
        }
    }

    @Override
    public void destroyContext(LibraryContext context) {
        ((Context) context).gpu.close();
        // idle staging and device buffers of the prefetcher go with the reader's contexts
        ParquetPrefetcher.releaseIdle();
    }
}
