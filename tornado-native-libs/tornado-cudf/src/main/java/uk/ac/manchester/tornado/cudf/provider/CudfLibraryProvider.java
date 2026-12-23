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
package uk.ac.manchester.tornado.cudf.provider;

import java.util.Arrays;

import uk.ac.manchester.tornado.api.options.LibraryFlags;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.cudf.Cudf;
import uk.ac.manchester.tornado.cudf.ParquetReadArgs;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.library.spi.GpuCodeObjects;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryInvocation;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;

/**
 * {@link TornadoLibraryProvider} for RAPIDS cuDF: sort, grouped aggregation, running sum and inner
 * join, each running on the task graph's own stream. On AMD GPUs the same shim is built against
 * hipDF and runs on HIP devices.
 *
 * <p>
 * There is no handle to create and no workspace to size, which is the difference from cuSPARSE:
 * cuDF allocates through RMM per call and every buffer this module touches belongs to TornadoVM
 * already. The context therefore holds nothing: each call takes the stream of the thread running
 * the plan, which is looked up per call because a plan may run on different threads.
 *
 * <p>
 * {@link #canHandle} answers false when the shim is missing, which is the usual case. A provider
 * that declines is not an error -- the caller falls back the same way it would on a machine with
 * no device at all.
 */
public final class CudfLibraryProvider implements TornadoLibraryProvider {

    private static final class CudfContext implements LibraryContext {
    }

    /**
     * Whether the shim is present on this host, for callers that want to ask before building a
     * task graph around it. Usually false, and that is not a fault -- see the module README.
     */
    public static boolean isAvailable() {
        return CudfNativeLib.isAvailable();
    }

    @Override
    public String libraryName() {
        return Cudf.LIBRARY_NAME;
    }

    /**
     * Whether the loaded cuDF has code for this GPU architecture. hipDF is built for a fixed list of
     * AMD GPUs (the CDNA ones); on others it loads but has nothing to run, so the device is left to
     * another provider. Always true for RAPIDS libcudf and when the architecture is unknown.
     */
    public static boolean runsOnArchitecture(String architecture) {
        return !CudfNativeLib.isHipdf() || GpuCodeObjects.runsOn(LibraryFlags.CUDF_GPU_TARGETS, "libcudf.so", architecture);
    }

    /** Whether the shim is the hipDF build, whose tasks run on HIP devices rather than CUDA ones. */
    public static boolean isHipdf() {
        return CudfNativeLib.isHipdf();
    }

    @Override
    public boolean canHandle(TornadoXPUDevice device) {
        // CUDA devices, or HIP devices with the hipDF build: the Metal backend also implements
        // TornadoNativeStreamSupport
        TornadoVMBackendType backend = CudfNativeLib.isHipdf() ? TornadoVMBackendType.HIP : TornadoVMBackendType.CUDA;
        // -Dtornado.lib.tier=portable hands the library to the portable tiers on every device
        if ("portable".equals(LibraryFlags.TIER.get())) {
            return false;
        }
        return device.getTornadoVMBackend() == backend && device instanceof TornadoNativeStreamSupport stream && CudfNativeLib.isAvailable()
                && runsOnArchitecture(stream.getNativeArchitecture());
    }

    /** The options {@link #canHandle} reads, all dynamic. */
    @Override
    public Object selectionState() {
        return Arrays.asList(LibraryFlags.TIER.get(), LibraryFlags.GPU_TARGET_CHECK.get(), LibraryFlags.CUDF_GPU_TARGETS.find());
    }

    @Override
    public LibraryContext createContext(TornadoXPUDevice device, long executionPlanId) {
        CudfNativeLib.load();
        return new CudfContext();
    }

    @Override
    public void dispatch(String functionName, LibraryInvocation invocation) {
        // The stream belongs to the thread that runs the plan, which need not be the one that
        // created this context: follow it, or the call runs on another thread's stream, unordered
        // with the kernels that produce its inputs.
        long stream = ((TornadoNativeStreamSupport) invocation.getDevice()).getNativeStream(invocation.getExecutionPlanId());
        int status = switch (functionName) {
            case "readParquet" -> CudfNativeLib.readParquet(stream, pathOf(invocation.getArg(0)), (Integer) invocation.getArg(1), (Integer) invocation.getArg(2),
                    (Integer) invocation.getArg(3), (int[]) invocation.getArg(4), (Long) invocation.getArg(5), invocation.getDevicePointer(6), invocation.getDevicePointer(7),
                    (Integer) invocation.getArg(8));
            case "readParquetStrings" -> {
                // The decoded byte count is reported back through the caller's own dims buffer
                // rather than returned, because a library task has no return value. The status is
                // what the interpreter checks, so success is 0 here and the size is a side effect.
                CudfNativeLib.readParquetStrings(stream, pathOf(invocation.getArg(0)), (Integer) invocation.getArg(1), (Integer) invocation.getArg(2),
                        (Integer) invocation.getArg(3), (Long) invocation.getArg(4), invocation.getDevicePointer(5), invocation.getDevicePointer(6),
                        (Long) invocation.getArg(7));
                yield 0;
            }
            case "containsRe" -> CudfNativeLib.containsRe(stream, (Long) invocation.getArg(0), invocation.getDevicePointer(1), invocation.getDevicePointer(2),
                    (Long) invocation.getArg(3), pathOf(invocation.getArg(4)), invocation.getDevicePointer(5));
            case "readParquetColumns" -> CudfNativeLib.readParquetColumns(stream, pathOf(invocation.getArg(0)), ParquetReadArgs.rowGroupStart(invocation.getArg(1)),
                    ParquetReadArgs.rowGroupCount(invocation.getArg(1), invocation.getArg(2)),
                    (int[]) invocation.getArg(3), (int[]) invocation.getArg(4), ((long[]) invocation.getArg(5))[0], (Long) invocation.getArg(6), invocation.getDevicePointer(7),
                    invocation.getDevicePointer(8), invocation.getDevicePointer(9), invocation.getDevicePointer(10), (Boolean) invocation.getArg(11));
            case "containedIn" -> {
                // The sizes travel in a host holder for the reason the path does: they are read
                // when the task runs, so one plan can probe a different set for every file.
                int[] sizes = (int[]) invocation.getArg(0);
                yield CudfNativeLib.contains(stream, (Integer) invocation.getArg(4), invocation.getDevicePointer(2), sizes[1], invocation.getDevicePointer(1), sizes[0],
                        invocation.getDevicePointer(3));
            }
            case "writeParquetColumns" -> CudfNativeLib.writeParquetColumns(stream, pathOf(invocation.getArg(0)), pathOf(invocation.getArg(1)), (int[]) invocation.getArg(2),
                    (int[]) invocation.getArg(3), (int[]) invocation.getArg(4), ((long[]) invocation.getArg(5))[0], invocation.getDevicePointer(6), (Long) invocation.getArg(7),
                    invocation.getDevicePointer(8), invocation.getDevicePointer(9), invocation.getDevicePointer(10), invocation.getDevicePointer(11), (Integer) invocation.getArg(12),
                    (Integer) invocation.getArg(13));
            case "writeParquetColumnsWithStrings" -> {
                long[] settings = (long[]) invocation.getArg(16);
                yield CudfNativeLib.writeParquetColumnsWithStrings(stream, pathOf(invocation.getArg(0)), pathOf(invocation.getArg(1)), (int[]) invocation.getArg(2),
                        (int[]) invocation.getArg(3), (int[]) invocation.getArg(4), ((long[]) invocation.getArg(5))[0], invocation.getDevicePointer(6), (Long) invocation.getArg(7),
                        invocation.getDevicePointer(8), invocation.getDevicePointer(9), invocation.getDevicePointer(10), invocation.getDevicePointer(11), (int) settings[0],
                        (int) settings[1], invocation.getDevicePointer(12), invocation.getDevicePointer(13), settings[2], invocation.getDevicePointer(14),
                        invocation.getDevicePointer(15), settings[3]);
            }
            case "sortKeys" -> CudfNativeLib.sortKeys(stream, (Integer) invocation.getArg(3), invocation.getDevicePointer(1), ((int[]) invocation.getArg(0))[0],
                    invocation.getDevicePointer(2));
            case "readParquetStringColumns" -> CudfNativeLib.readParquetStringColumns(stream, pathOf(invocation.getArg(0)), (int[]) invocation.getArg(1),
                    ((long[]) invocation.getArg(2))[0], (Long) invocation.getArg(3), invocation.getDevicePointer(4), invocation.getDevicePointer(5), (Long) invocation.getArg(6),
                    invocation.getDevicePointer(7), (Integer) invocation.getArg(8));
            case "groupAggregateLongs" -> {
                int[] size = (int[]) invocation.getArg(0);
                yield CudfNativeLib.groupAggregateLongs(stream, size[0], size[1], size[2], (Integer) invocation.getArg(1), invocation.getDevicePointer(2),
                        invocation.getDevicePointer(3), (Integer) invocation.getArg(4), invocation.getDevicePointer(5), invocation.getDevicePointer(6), invocation.getDevicePointer(7));
            }
            case "sortedOrderLongs" -> {
                int[] size = (int[]) invocation.getArg(0);
                yield CudfNativeLib.sortedOrderLongs(stream, invocation.getDevicePointer(1), size[0], size[1], (Integer) invocation.getArg(2), invocation.getDevicePointer(3));
            }
            case "sortedOrder" -> CudfNativeLib.sortedOrder(stream, invocation.getDevicePointer(1), (Integer) invocation.getArg(0), invocation.getDevicePointer(2));
            case "groupSum" -> CudfNativeLib.groupSum(stream, invocation.getDevicePointer(1), invocation.getDevicePointer(2), (Integer) invocation.getArg(0), invocation.getDevicePointer(3),
                    invocation.getDevicePointer(4), invocation.getDevicePointer(5));
            case "runningSum" -> CudfNativeLib.runningSum(stream, invocation.getDevicePointer(1), (Integer) invocation.getArg(0), invocation.getDevicePointer(2));
            case "innerJoin" -> CudfNativeLib.innerJoin(stream, invocation.getDevicePointer(1), (Integer) invocation.getArg(0), invocation.getDevicePointer(3), (Integer) invocation.getArg(2),
                    (Integer) invocation.getArg(4), invocation.getDevicePointer(5), invocation.getDevicePointer(6), invocation.getDevicePointer(7));
            case "groupAggregate" -> CudfNativeLib.groupAggregate(stream, invocation.getDevicePointer(3), invocation.getDevicePointer(4), (Integer) invocation.getArg(0),
                    (Integer) invocation.getArg(1), (Integer) invocation.getArg(2), invocation.getDevicePointer(5), invocation.getDevicePointer(6), invocation.getDevicePointer(7));
            case "reduce" -> CudfNativeLib.reduce(stream, invocation.getDevicePointer(2), (Integer) invocation.getArg(0), (Integer) invocation.getArg(1), invocation.getDevicePointer(3));
            case "selectedIndices" -> CudfNativeLib.selectedIndices(stream, invocation.getDevicePointer(2), (Integer) invocation.getArg(0), (Integer) invocation.getArg(1),
                    invocation.getDevicePointer(3), invocation.getDevicePointer(4));
            case "sortedOrderMulti" -> CudfNativeLib.sortedOrderMulti(stream, invocation.getDevicePointer(3), (Integer) invocation.getArg(0), (Integer) invocation.getArg(1),
                    (Integer) invocation.getArg(2), invocation.getDevicePointer(4));
            default -> throw new TornadoRuntimeException("[ERROR] cuDF function not supported: " + functionName);
        };
        CudfNativeLib.checkStatus(status, functionName);
    }

    @Override
    public void destroyContext(LibraryContext context) {
        // Nothing to release: the streams belong to the execution plan and cuDF's own allocations
        // are freed inside the shim before it returns.
    }

    /**
     * The path, whether it was captured directly or handed over in a one-element holder.
     *
     * <p>A holder is what lets one execution plan read many files: the argument reference is fixed
     * when the graph is built, but its contents are read here, when the task runs.
     */
    private static String pathOf(Object arg) {
        if (arg instanceof CharSequence && !(arg instanceof String)) {
            return arg.toString();
        }
        return (String) arg;
    }
}
