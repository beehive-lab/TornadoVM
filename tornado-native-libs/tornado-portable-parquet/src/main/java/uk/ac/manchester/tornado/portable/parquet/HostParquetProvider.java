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
 * Tier C of the cuDF library tasks: the Parquet reads and writes on the host, with parquet-java,
 * for a CUDA or HIP device that has no cuDF shim (an AMD GPU that hipDF does not support, or an
 * NVIDIA GPU without RAPIDS). The other cuDF functions report unsupported here;
 * their portable versions are tier B ({@code PortableCudf}).
 *
 * <p>It takes a device only when the native provider cannot, or when {@code -Dtornado.lib.tier=portable}
 * asks for the portable tiers everywhere -- which the native provider honours too, so the choice
 * does not depend on the order in which the two are discovered.
 */
public final class HostParquetProvider implements TornadoLibraryProvider {

    /** {@code Cudf.LIBRARY_NAME}. */
    static final String LIBRARY_NAME = "rapids/cudf";

    private static final class HostContext implements LibraryContext {
        private final DeviceCopy copy;

        private HostContext(DeviceCopy copy) {
            this.copy = copy;
        }
    }

    @Override
    public String libraryName() {
        return LIBRARY_NAME;
    }

    @Override
    public boolean canHandle(TornadoXPUDevice device) {
        if (!(device instanceof TornadoNativeStreamSupport)) {
            return false;
        }
        TornadoVMBackendType backend = device.getTornadoVMBackend();
        if ((backend != TornadoVMBackendType.CUDA && backend != TornadoVMBackendType.HIP) || DeviceCopy.forBackend(backend) == null) {
            return false;
        }
        return HostParquet.forced() || !HostParquet.nativeServes(backend);
    }

    /** Only the Parquet reads and writes: the compute functions are tier B's (PortableCudfProvider). */
    @Override
    public boolean supports(String functionName) {
        return HostParquet.FUNCTIONS.contains(functionName);
    }

    /** {@code -Dtornado.lib.tier}, which {@link #canHandle} reads. */
    @Override
    public Object selectionState() {
        return HostParquet.forced();
    }

    @Override
    public LibraryContext createContext(TornadoXPUDevice device, long executionPlanId) {
        DeviceCopy copy = DeviceCopy.forBackend(device.getTornadoVMBackend());
        if (copy == null) {
            throw new TornadoRuntimeException("[ERROR] tier C Parquet: no host-device copy for " + device.getTornadoVMBackend());
        }
        return new HostContext(copy);
    }

    @Override
    public void prepare(LibraryTaskDescriptor descriptor, LibraryContext context) {
        // nothing per shape: every call opens its file and stages its own host memory
    }

    @Override
    public void dispatch(String functionName, LibraryInvocation invocation) {
        if (!HostParquet.FUNCTIONS.contains(functionName)) {
            throw new TornadoLibraryTaskNotSupported("[UNSUPPORTED] cuDF " + functionName + " has no host (tier C) implementation; only the Parquet reads and writes do. "
                    + "Its portable version is tier B, PortableCudf");
        }
        if (invocation.isCapturing()) {
            throw new TornadoLibraryTaskNotSupported("[UNSUPPORTED] cuDF " + functionName + " in tier C reads and writes files on the host, which a graph capture cannot record");
        }
        TornadoNativeStreamSupport device = (TornadoNativeStreamSupport) invocation.getDevice();
        device.makeNativeContextCurrent();
        long stream = device.getNativeStream(invocation.getExecutionPlanId());
        DeviceCopy copy = ((HostContext) invocation.getContext()).copy;
        try {
            switch (functionName) {
                case "readParquet" -> HostReads.readParquet(copy, stream, pathOf(invocation.getArg(0)), (Integer) invocation.getArg(1), (Integer) invocation.getArg(2),
                        (Integer) invocation.getArg(3), (int[]) invocation.getArg(4), (Long) invocation.getArg(5), invocation.getDevicePointer(6), invocation.getDevicePointer(7),
                        (Integer) invocation.getArg(8));
                case "readParquetStrings" -> HostReads.readParquetStrings(copy, stream, pathOf(invocation.getArg(0)), (Integer) invocation.getArg(1),
                        (Integer) invocation.getArg(2), (Integer) invocation.getArg(3), (Long) invocation.getArg(4), invocation.getDevicePointer(5), invocation.getDevicePointer(6),
                        (Long) invocation.getArg(7));
                case "readParquetColumns" -> HostReads.readParquetColumns(copy, stream, pathOf(invocation.getArg(0)),
                        ParquetReadArgs.rowGroupStart(invocation.getArg(1)), ParquetReadArgs.rowGroupCount(invocation.getArg(1), invocation.getArg(2)),
                        (int[]) invocation.getArg(3), (int[]) invocation.getArg(4), ((long[]) invocation.getArg(5))[0], (Long) invocation.getArg(6),
                        invocation.getDevicePointer(7), invocation.getDevicePointer(8), invocation.getDevicePointer(9), invocation.getDevicePointer(10),
                        (Boolean) invocation.getArg(11));
                case "readParquetStringColumns" -> HostReads.readParquetStringColumns(copy, stream, pathOf(invocation.getArg(0)), (int[]) invocation.getArg(1),
                        ((long[]) invocation.getArg(2))[0], (Long) invocation.getArg(3), invocation.getDevicePointer(4), invocation.getDevicePointer(5), (Long) invocation.getArg(6),
                        invocation.getDevicePointer(7), (Integer) invocation.getArg(8));
                case "writeParquetColumns" -> HostWrites.write(copy, stream, pathOf(invocation.getArg(0)), pathOf(invocation.getArg(1)), (int[]) invocation.getArg(2),
                        (int[]) invocation.getArg(3), (int[]) invocation.getArg(4), ((long[]) invocation.getArg(5))[0], invocation.getDevicePointer(6), (Long) invocation.getArg(7),
                        invocation.getDevicePointer(8), invocation.getDevicePointer(9), invocation.getDevicePointer(10), invocation.getDevicePointer(11),
                        (Integer) invocation.getArg(12), (Integer) invocation.getArg(13), null);
                case "writeParquetColumnsWithStrings" -> {
                    long[] settings = (long[]) invocation.getArg(16);
                    HostWrites.write(copy, stream, pathOf(invocation.getArg(0)), pathOf(invocation.getArg(1)), (int[]) invocation.getArg(2), (int[]) invocation.getArg(3),
                            (int[]) invocation.getArg(4), ((long[]) invocation.getArg(5))[0], invocation.getDevicePointer(6), (Long) invocation.getArg(7),
                            invocation.getDevicePointer(8), invocation.getDevicePointer(9), invocation.getDevicePointer(10), invocation.getDevicePointer(11), (int) settings[0],
                            (int) settings[1], new HostWrites.StringInputs(invocation.getDevicePointer(12), invocation.getDevicePointer(13), settings[2],
                                    invocation.getDevicePointer(14), invocation.getDevicePointer(15), settings[3]));
                }
                default -> throw new IllegalStateException(functionName);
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
        // nothing held between calls
    }

    private static String pathOf(Object arg) {
        return arg == null ? null : arg.toString();
    }
}
