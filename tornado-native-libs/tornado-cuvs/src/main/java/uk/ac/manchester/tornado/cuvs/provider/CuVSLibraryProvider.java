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
package uk.ac.manchester.tornado.cuvs.provider;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.Arrays;
import java.util.Map;

import uk.ac.manchester.tornado.api.options.LibraryFlags;
import uk.ac.manchester.tornado.api.TornadoBackend;
import uk.ac.manchester.tornado.api.TornadoRuntime;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoLibraryTaskNotSupported;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.cuvs.CuVS;
import uk.ac.manchester.tornado.cuvs.CuVSAllNeighborsOptions;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.library.spi.GpuCodeObjects;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryInvocation;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;

/**
 * Library-task provider for NVIDIA cuVS, and on AMD GPUs for hipVS, its HIP port with the same C API.
 *
 * <p>One {@code cuvsResources_t} per execution plan, bound to the plan's CUDA stream with {@code cuvsStreamSet}, so
 * cuVS calls are ordered with the Java kernels and transfers of the same task graph. TornadoVM device buffers are
 * passed to cuVS zero-copy, as non-owning DLPack tensors on the CUDA device. cuVS allocates its own scratch memory
 * (through RMM).
 */
public final class CuVSLibraryProvider implements TornadoLibraryProvider {

    private static final class CuVSContext implements LibraryContext {
        private final long resources;
        private final int deviceId;
        /** The stream the resources are bound to. */
        private long stream;

        private CuVSContext(long resources, int deviceId, long stream) {
            this.resources = resources;
            this.deviceId = deviceId;
            this.stream = stream;
        }
    }

    @FunctionalInterface
    private interface CuVSCall {
        void invoke(CuVSContext context, LibraryInvocation invocation, Arena arena);
    }

    /** Dispatch registry: function name -> marshalling call. */
    private static final Map<String, CuVSCall> FUNCTIONS = Map.of(//
            "cuvsBruteForceKnn", CuVSLibraryProvider::bruteForceKnn, //
            "cuvsAllNeighborsBuild", CuVSLibraryProvider::allNeighbors, //
            "cuvsKMeansFit", CuVSLibraryProvider::kmeansFit, //
            "cuvsKMeansPredict", CuVSLibraryProvider::kmeansPredict);

    /** Whether the cuVS C library can be loaded on this host. */
    public static boolean isAvailable() {
        try {
            CuVSNativeLib.load();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Direct, synchronous host-dataset all-neighbors build; see {@link CuVS#allNeighborsOnHost}. */
    public static void allNeighborsOnHost(MemorySegment dataset, long rows, int dim, int k, int algo, int metric, MemorySegment neighbors, MemorySegment distances,
            CuVSAllNeighborsOptions options) {
        CuVSNativeLib.load();
        // A host call has no task device: its resources go to the thread's current native device,
        // which the library must have code for.
        String architecture = hostCallArchitecture();
        if (!runsOnArchitecture(architecture)) {
            throw new TornadoLibraryTaskNotSupported("[UNSUPPORTED] cuVS allNeighborsOnHost: hipVS has no code for " + architecture + " (it has "
                    + GpuCodeObjects.targets(LibraryFlags.CUVS_GPU_TARGETS, "libcuvs.so") + ")");
        }
        CuVSNativeLib.allNeighborsOnHost(dataset, rows, dim, algo, metric, k, neighbors, distances, options);
    }

    @Override
    public String libraryName() {
        return CuVS.LIBRARY_NAME;
    }

    @Override
    public boolean canHandle(TornadoXPUDevice device) {
        // CUDA devices, or HIP devices with hipVS: the Metal backend also implements TornadoNativeStreamSupport
        TornadoVMBackendType backend = CuVSNativeLib.isHipvs() ? TornadoVMBackendType.HIP : TornadoVMBackendType.CUDA;
        return device.getTornadoVMBackend() == backend && device instanceof TornadoNativeStreamSupport stream && runsOnArchitecture(stream.getNativeArchitecture());
    }

    /**
     * Whether the loaded cuVS has code for this GPU architecture. hipVS is built for a fixed list of
     * AMD GPUs (the CDNA ones); on others it loads but has nothing to run, so the device is left to
     * another provider. Always true for NVIDIA cuVS and when the architecture is unknown.
     */
    public static boolean runsOnArchitecture(String architecture) {
        return !CuVSNativeLib.isHipvs() || GpuCodeObjects.runsOn(LibraryFlags.CUVS_GPU_TARGETS, "libcuvs.so", architecture);
    }

    /**
     * The architecture of the device a host call runs on: with hipVS, the thread's current HIP
     * device, matched to TornadoVM's HIP device of the same ordinal (the HIP backend lists devices in
     * HIP's order); the default device when the current one cannot be asked. Null when unknown.
     */
    private static String hostCallArchitecture() {
        TornadoRuntime runtime = TornadoRuntimeProvider.getTornadoRuntime();
        int ordinal = CuVSNativeLib.isHipvs() ? CuVSNativeLib.currentHipDevice() : -1;
        if (ordinal >= 0) {
            for (int b = 0; b < runtime.getNumBackends(); b++) {
                if (runtime.getBackendType(b) == TornadoVMBackendType.HIP) {
                    TornadoBackend backend = runtime.getBackend(b);
                    if (ordinal < backend.getNumDevices() && backend.getDevice(ordinal) instanceof TornadoNativeStreamSupport stream) {
                        return stream.getNativeArchitecture();
                    }
                }
            }
        }
        return runtime.getDefaultDevice() instanceof TornadoNativeStreamSupport stream ? stream.getNativeArchitecture() : null;
    }

    /** Whether the library is hipVS, whose tasks run on HIP devices rather than CUDA ones. */
    public static boolean isHipvs() {
        return CuVSNativeLib.isHipvs();
    }

    /** The options {@link #canHandle} reads, both dynamic. */
    @Override
    public Object selectionState() {
        return Arrays.asList(LibraryFlags.GPU_TARGET_CHECK.get(), LibraryFlags.CUVS_GPU_TARGETS.find());
    }

    @Override
    public LibraryContext createContext(TornadoXPUDevice device, long executionPlanId) {
        CuVSNativeLib.load();
        long stream = ((TornadoNativeStreamSupport) device).getNativeStream(executionPlanId);
        long resources = CuVSNativeLib.resourcesCreate();
        CuVSNativeLib.streamSet(resources, stream);
        return new CuVSContext(resources, CuVSNativeLib.deviceId(resources), stream);
    }

    @Override
    public void dispatch(String functionName, LibraryInvocation invocation) {
        CuVSCall call = FUNCTIONS.get(functionName);
        if (call == null) {
            throw new TornadoRuntimeException("[ERROR] cuVS function not supported: " + functionName);
        }
        if (invocation.isCapturing()) {
            throw new TornadoRuntimeException("[ERROR] cuVS library tasks cannot be captured in a CUDA graph (cuVS allocates scratch memory during the call)");
        }
        CuVSContext context = (CuVSContext) invocation.getContext();
        // The stream belongs to the thread that runs the plan, which need not be the one that
        // created this context: follow it, or the call runs on another thread's stream, unordered
        // with the kernels that produce its inputs.
        long stream = ((TornadoNativeStreamSupport) invocation.getDevice()).getNativeStream(invocation.getExecutionPlanId());
        if (stream != context.stream) {
            CuVSNativeLib.streamSet(context.resources, stream);
            context.stream = stream;
        }
        try (Arena arena = Arena.ofConfined()) {
            call.invoke(context, invocation, arena);
        }
    }

    @Override
    public void destroyContext(LibraryContext context) {
        CuVSNativeLib.resourcesDestroy(((CuVSContext) context).resources);
    }

    private static MemorySegment floats(CuVSContext ctx, LibraryInvocation inv, Arena arena, int arg, long rows, long cols) {
        return CuVSNativeLib.deviceTensor(arena, inv.getDevicePointer(arg), ctx.deviceId, CuVSNativeLib.DL_FLOAT, 32, rows, cols);
    }

    /** (dataset, nRows, dim, queries, nQueries, k, metric, neighbors, distances). */
    private static void bruteForceKnn(CuVSContext ctx, LibraryInvocation inv, Arena arena) {
        int nRows = (int) inv.getArg(1);
        int dim = (int) inv.getArg(2);
        int nQueries = (int) inv.getArg(4);
        int k = (int) inv.getArg(5);
        int metric = (int) inv.getArg(6);
        MemorySegment dataset = floats(ctx, inv, arena, 0, nRows, dim);
        MemorySegment queries = floats(ctx, inv, arena, 3, nQueries, dim);
        MemorySegment neighbors = CuVSNativeLib.deviceTensor(arena, inv.getDevicePointer(7), ctx.deviceId, CuVSNativeLib.DL_INT, 64, nQueries, k);
        MemorySegment distances = floats(ctx, inv, arena, 8, nQueries, k);
        CuVSNativeLib.bruteForceKnn(ctx.resources, dataset, queries, metric, neighbors, distances);
    }

    /** (dataset, nRows, dim, k, algo, metric, neighbors, distances). */
    private static void allNeighbors(CuVSContext ctx, LibraryInvocation inv, Arena arena) {
        int nRows = (int) inv.getArg(1);
        int dim = (int) inv.getArg(2);
        int k = (int) inv.getArg(3);
        int algo = (int) inv.getArg(4);
        int metric = (int) inv.getArg(5);
        MemorySegment dataset = floats(ctx, inv, arena, 0, nRows, dim);
        MemorySegment neighbors = CuVSNativeLib.deviceTensor(arena, inv.getDevicePointer(6), ctx.deviceId, CuVSNativeLib.DL_INT, 64, nRows, k);
        MemorySegment distances = floats(ctx, inv, arena, 7, nRows, k);
        CuVSNativeLib.allNeighbors(ctx.resources, dataset, algo, metric, k, neighbors, distances, //
                inv.getTuning() instanceof CuVSAllNeighborsOptions options ? options : null);
    }

    /** (data, nRows, dim, nClusters, maxIter, centroids). */
    private static void kmeansFit(CuVSContext ctx, LibraryInvocation inv, Arena arena) {
        int nRows = (int) inv.getArg(1);
        int dim = (int) inv.getArg(2);
        int nClusters = (int) inv.getArg(3);
        int maxIter = (int) inv.getArg(4);
        MemorySegment data = floats(ctx, inv, arena, 0, nRows, dim);
        MemorySegment centroids = floats(ctx, inv, arena, 5, nClusters, dim);
        CuVSNativeLib.kmeansFit(ctx.resources, data, nClusters, maxIter, centroids);
    }

    /** (data, nRows, dim, centroids, nClusters, labels). */
    private static void kmeansPredict(CuVSContext ctx, LibraryInvocation inv, Arena arena) {
        int nRows = (int) inv.getArg(1);
        int dim = (int) inv.getArg(2);
        int nClusters = (int) inv.getArg(4);
        MemorySegment data = floats(ctx, inv, arena, 0, nRows, dim);
        MemorySegment centroids = floats(ctx, inv, arena, 3, nClusters, dim);
        MemorySegment labels = CuVSNativeLib.deviceTensor(arena, inv.getDevicePointer(5), ctx.deviceId, CuVSNativeLib.DL_INT, 32, nRows, 0);
        CuVSNativeLib.kmeansPredict(ctx.resources, data, nClusters, centroids, labels);
    }
}
