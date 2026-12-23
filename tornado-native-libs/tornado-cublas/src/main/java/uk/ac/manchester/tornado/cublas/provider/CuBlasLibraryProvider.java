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
package uk.ac.manchester.tornado.cublas.provider;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.cublas.CuBlas;
import uk.ac.manchester.tornado.cublas.CuBlasOptions;
import uk.ac.manchester.tornado.cublas.enums.CuBlasMathMode;
import uk.ac.manchester.tornado.cublas.enums.CublasComputeType;
import uk.ac.manchester.tornado.cublas.enums.CudaDataType;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryInvocation;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;

/**
 * {@link TornadoLibraryProvider} for NVIDIA cuBLAS. Discovered by the TornadoVM
 * runtime via {@link java.util.ServiceLoader}; creates one cuBLAS handle per
 * (device, execution plan) bound to the plan's CUDA stream, and dispatches
 * library-task calls with TornadoVM-managed device buffers.
 *
 * <p>
 * Adding a function = one entry in {@link #FUNCTIONS} + one marshalling method
 * + one JNI wrapper in {@link CuBlasNativeLib} (+ a factory in
 * {@link CuBlas} and a test). Per-call tuning arrives as a
 * {@link CuBlasOptions} through the descriptor's opaque tuning field.
 * </p>
 */
public final class CuBlasLibraryProvider implements TornadoLibraryProvider {

    private static final class CuBlasContext implements LibraryContext {
        private final long handle;
        /** The stream the handle is bound to. */
        private long stream;
        private long workspacePtr;
        private long workspaceBytes;
        /** Workspaces outgrown, kept until the context is destroyed: a CUDA graph captured earlier may point at one. */
        private final List<Long> retiredWorkspaces = new ArrayList<>();

        private CuBlasContext(long handle, long stream) {
            this.handle = handle;
            this.stream = stream;
        }
    }

    @FunctionalInterface
    private interface CuBlasCall {
        int invoke(long handle, LibraryInvocation invocation);
    }

    /**
     * Dispatch registry: function name -> marshalling call.
     */
    private static final Map<String, CuBlasCall> FUNCTIONS = Map.ofEntries(//
            Map.entry("cublasSgemv", CuBlasLibraryProvider::sgemv), //
            Map.entry("cublasSdot", CuBlasLibraryProvider::sdot), //
            Map.entry("cublasSnrm2", CuBlasLibraryProvider::snrm2), //
            Map.entry("cublasSasum", CuBlasLibraryProvider::sasum), //
            Map.entry("cublasIsamax", CuBlasLibraryProvider::isamax), //
            Map.entry("cublasIsamin", CuBlasLibraryProvider::isamin), //
            Map.entry("cublasSgemm", CuBlasLibraryProvider::sgemm), //
            Map.entry("cublasDgemm", CuBlasLibraryProvider::dgemm), //
            Map.entry("cublasSgemmStridedBatched", CuBlasLibraryProvider::sgemmStridedBatched), //
            Map.entry("cublasGemmExFP16", (handle, inv) -> gemmEx(handle, inv, CudaDataType.CUDA_R_16F, CudaDataType.CUDA_R_16F)), //
            Map.entry("cublasGemmExFP16FP32", (handle, inv) -> gemmEx(handle, inv, CudaDataType.CUDA_R_16F, CudaDataType.CUDA_R_32F)), //
            Map.entry("cublasGemmExFP16FP32At", (handle, inv) -> gemmEx(handle, inv, CudaDataType.CUDA_R_16F, CudaDataType.CUDA_R_32F, 13)), //
            Map.entry("cublasGemmExBF16", (handle, inv) -> gemmEx(handle, inv, CudaDataType.CUDA_R_16BF, CudaDataType.CUDA_R_16BF)), //
            Map.entry("cublasGemmExBF16FP32", (handle, inv) -> gemmEx(handle, inv, CudaDataType.CUDA_R_16BF, CudaDataType.CUDA_R_32F)));

    /** cublasGemmAlgo_t CUBLAS_GEMM_DEFAULT: heuristic algorithm selection. */
    private static final int CUBLAS_GEMM_DEFAULT = -1;


    /**
     * Whether cuBLAS can actually be reached on this host. The provider no longer ships a JNI library
     * of its own, so "is the library there" is a question about the CUDA Toolkit rather than about
     * TornadoVM's own artifacts; tests and callers ask it here instead of probing for a .so.
     */
    public static boolean isAvailable() {
        try {
            CuBlasNativeLib.load();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    public String libraryName() {
        return CuBlas.LIBRARY_NAME;
    }

    @Override
    public boolean canHandle(TornadoXPUDevice device) {
        // CUDA devices only: the Metal backend also implements TornadoNativeStreamSupport
        return device.getTornadoVMBackend() == TornadoVMBackendType.CUDA && device instanceof TornadoNativeStreamSupport;
    }

    /**
     * Pooled across execution plans: the borrowing plan's stream is bound at every call, the math
     * mode is restored after each call, and outgrown workspaces are kept until the context is destroyed.
     */
    @Override
    public boolean poolable() {
        return true;
    }

    @Override
    public LibraryContext createContext(TornadoXPUDevice device, long executionPlanId) {
        CuBlasNativeLib.load();
        long stream = ((TornadoNativeStreamSupport) device).getNativeStream(executionPlanId);
        long handle = CuBlasNativeLib.cublasCreate();
        if (handle == 0) {
            throw new TornadoRuntimeException("[ERROR] cublasCreate failed");
        }
        CuBlasNativeLib.checkStatus(CuBlasNativeLib.cublasSetStream(handle, stream), "cublasSetStream");
        return new CuBlasContext(handle, stream);
    }

    /**
     * Pre-allocates the workspace requested through the descriptor's tuning options.
     * cudaMalloc is not legal inside a CUDA-graph capture region, so the allocation
     * has to happen here rather than on the first {@link #dispatch}.
     */
    @Override
    public void prepare(LibraryTaskDescriptor descriptor, LibraryContext context) {
        if (descriptor.getTuning() instanceof CuBlasOptions options && options.getWorkspaceBytes() > 0) {
            ensureWorkspace((CuBlasContext) context, options.getWorkspaceBytes());
        }
    }

    /**
     * Workspace of a pooled handle that was not given a larger one: cuBLAS's own default workspace
     * pool keeps a workspace per stream the handle is used with (a pooled handle sees the streams of
     * many plans) and allocates it on first use, which may be inside a CUDA-graph capture. 32 MiB is
     * cuBLAS's recommendation for Hopper and later GPUs.
     */
    private static final long POOLED_WORKSPACE_BYTES = 32L << 20;

    /** Called only for pooled handles, before every prepare and dispatch (first: before a capture). */
    @Override
    public void bindStream(LibraryContext context, TornadoXPUDevice device, long executionPlanId) {
        CuBlasContext cuBlasContext = (CuBlasContext) context;
        bind(cuBlasContext, ((TornadoNativeStreamSupport) device).getNativeStream(executionPlanId));
        if (cuBlasContext.workspacePtr == 0) {
            ensureWorkspace(cuBlasContext, POOLED_WORKSPACE_BYTES);
        }
    }

    @Override
    public void unbindStream(LibraryContext context) {
        bind((CuBlasContext) context, 0L);
    }

    /**
     * Binds the handle to {@code stream} if it is bound to another. cublasSetStream also resets the
     * handle to cuBLAS's default workspace, so the context's own workspace is set again.
     */
    private static void bind(CuBlasContext context, long stream) {
        if (stream != context.stream) {
            CuBlasNativeLib.checkStatus(CuBlasNativeLib.cublasSetStream(context.handle, stream), "cublasSetStream");
            context.stream = stream;
            if (context.workspacePtr != 0) {
                CuBlasNativeLib.checkStatus(CuBlasNativeLib.cublasSetWorkspace(context.handle, context.workspacePtr, context.workspaceBytes), "cublasSetWorkspace");
            }
        }
    }

    @Override
    public void dispatch(String functionName, LibraryInvocation invocation) {
        var call = FUNCTIONS.get(functionName);
        if (call == null) {
            throw new TornadoRuntimeException("[ERROR] cuBLAS function not supported: " + functionName);
        }
        var context = (CuBlasContext) invocation.getContext();
        CuBlasOptions options = (invocation.getTuning() instanceof CuBlasOptions cuBlasOptions) ? cuBlasOptions : null;

        // The stream belongs to the thread that runs the plan, which need not be the one that
        // created this context: follow it, or the call runs on another thread's stream, unordered
        // with the kernels that produce its inputs.
        bind(context, ((TornadoNativeStreamSupport) invocation.getDevice()).getNativeStream(invocation.getExecutionPlanId()));

        try {
            // inside the try: a failure after the math mode is set must still restore it (the handle may serve other plans)
            applyOptions(context, options);
            CuBlasNativeLib.checkStatus(call.invoke(context.handle, invocation), functionName);
        } finally {
            resetOptions(context, options);
        }
    }

    /**
     * Applies per-call handle configuration. The math mode is restored to the
     * default after the call ({@link #resetOptions}) because the handle is
     * shared by all calls of the execution plan. The workspace is a context
     * property: allocated lazily, grow-only, freed with the context.
     */
    private void applyOptions(CuBlasContext context, CuBlasOptions options) {
        if (options == null) {
            return;
        }
        ensureWorkspace(context, options.getWorkspaceBytes());
        if (options.getMathMode() != CuBlasMathMode.CUBLAS_DEFAULT_MATH) {
            CuBlasNativeLib.checkStatus(CuBlasNativeLib.cublasSetMathMode(context.handle, options.getMathMode().value()), "cublasSetMathMode");
        }
    }

    /**
     * Grow-only device workspace bound to the handle. A no-op once the context
     * already holds at least {@code bytes}, which is what keeps {@link #dispatch}
     * allocation-free after {@link #prepare} has run.
     */
    private static void ensureWorkspace(CuBlasContext context, long bytes) {
        if (bytes <= context.workspaceBytes) {
            return;
        }
        if (context.workspacePtr != 0) {
            // a CUDA graph captured earlier (by this plan or, pooled, another) may point at it
            context.retiredWorkspaces.add(context.workspacePtr);
            context.workspacePtr = 0;
            context.workspaceBytes = 0;
        }
        long ptr = CuBlasNativeLib.allocateDeviceMemory(bytes);
        if (ptr == 0) {
            throw new TornadoRuntimeException("[ERROR] Unable to allocate cuBLAS workspace of " + bytes + " bytes");
        }
        context.workspacePtr = ptr;
        context.workspaceBytes = bytes;
        CuBlasNativeLib.checkStatus(CuBlasNativeLib.cublasSetWorkspace(context.handle, context.workspacePtr, context.workspaceBytes), "cublasSetWorkspace");
    }

    private void resetOptions(CuBlasContext context, CuBlasOptions options) {
        if (options != null && options.getMathMode() != CuBlasMathMode.CUBLAS_DEFAULT_MATH) {
            CuBlasNativeLib.cublasSetMathMode(context.handle, CuBlasMathMode.CUBLAS_DEFAULT_MATH.value());
        }
    }

    @Override
    public void destroyContext(LibraryContext context) {
        var cuBlasContext = (CuBlasContext) context;
        for (long retired : cuBlasContext.retiredWorkspaces) {
            CuBlasNativeLib.freeDeviceMemory(retired);
        }
        cuBlasContext.retiredWorkspaces.clear();
        if (cuBlasContext.workspacePtr != 0) {
            CuBlasNativeLib.freeDeviceMemory(cuBlasContext.workspacePtr);
            cuBlasContext.workspacePtr = 0;
        }
        CuBlasNativeLib.cublasDestroy(cuBlasContext.handle);
    }

    // ------------------------------------------------------------------
    // Marshalling: one method per cuBLAS function, positional argument
    // order matching the corresponding CuBlas factory.
    // ------------------------------------------------------------------

    /** (trans, m, n, alpha, A, lda, x, incx, beta, y, incy). */
    private static int sgemv(long handle, LibraryInvocation invocation) {
        return CuBlasNativeLib.cublasSgemv(handle, //
                (int) invocation.getArg(0), //
                (int) invocation.getArg(1), //
                (int) invocation.getArg(2), //
                (float) invocation.getArg(3), //
                invocation.getDevicePointer(4), //
                (int) invocation.getArg(5), //
                invocation.getDevicePointer(6), //
                (int) invocation.getArg(7), //
                (float) invocation.getArg(8), //
                invocation.getDevicePointer(9), //
                (int) invocation.getArg(10));
    }

    /** (transa, transb, m, n, k, alpha, A, lda, strideA, B, ldb, strideB, beta, C, ldc, strideC, batchCount). */
    private static int sgemmStridedBatched(long handle, LibraryInvocation invocation) {
        return CuBlasNativeLib.cublasSgemmStridedBatched(handle, //
                (int) invocation.getArg(0), //
                (int) invocation.getArg(1), //
                (int) invocation.getArg(2), //
                (int) invocation.getArg(3), //
                (int) invocation.getArg(4), //
                (float) invocation.getArg(5), //
                invocation.getDevicePointer(6), //
                (int) invocation.getArg(7), //
                (long) invocation.getArg(8), //
                invocation.getDevicePointer(9), //
                (int) invocation.getArg(10), //
                (long) invocation.getArg(11), //
                (float) invocation.getArg(12), //
                invocation.getDevicePointer(13), //
                (int) invocation.getArg(14), //
                (long) invocation.getArg(15), //
                (int) invocation.getArg(16));
    }

    /**
     * Byte offset of the output pointer: the argument at {@code offsetArg} counts output elements,
     * or there is no offset when {@code offsetArg} is negative.
     */
    private static long outputOffsetBytes(LibraryInvocation invocation, CudaDataType outputType, int offsetArg) {
        if (offsetArg < 0) {
            return 0L;
        }
        long bytes = switch (outputType) {
            case CUDA_R_32F -> Float.BYTES;
            case CUDA_R_16F, CUDA_R_16BF -> Short.BYTES;
            default -> throw new IllegalArgumentException("Unsupported gemmEx output type: " + outputType);
        };
        return (int) invocation.getArg(offsetArg) * bytes;
    }

    /**
     * (transa, transb, m, n, k, alpha, A, lda, B, ldb, beta, C, ldc) with FP16
     * inputs, the given output type, and FP32 Tensor Core accumulation.
     */
    private static int gemmEx(long handle, LibraryInvocation invocation, CudaDataType inputType, CudaDataType outputType) {
        return gemmEx(handle, invocation, inputType, outputType, -1);
    }

    /**
     * {@link #gemmEx(long, LibraryInvocation, CudaDataType, CudaDataType)} with the output pointer
     * advanced by the element count at argument {@code offsetArg} (none when negative).
     */
    private static int gemmEx(long handle, LibraryInvocation invocation, CudaDataType inputType, CudaDataType outputType, int offsetArg) {
        return CuBlasNativeLib.cublasGemmEx(handle, //
                (int) invocation.getArg(0), //
                (int) invocation.getArg(1), //
                (int) invocation.getArg(2), //
                (int) invocation.getArg(3), //
                (int) invocation.getArg(4), //
                (float) invocation.getArg(5), //
                invocation.getDevicePointer(6), inputType.value(), //
                (int) invocation.getArg(7), //
                invocation.getDevicePointer(8), inputType.value(), //
                (int) invocation.getArg(9), //
                (float) invocation.getArg(10), //
                invocation.getDevicePointer(11) + outputOffsetBytes(invocation, outputType, offsetArg), outputType.value(), //
                (int) invocation.getArg(12), //
                CublasComputeType.CUBLAS_COMPUTE_32F.value(), CUBLAS_GEMM_DEFAULT);
    }

    /** (transa, transb, m, n, k, alpha, A, lda, B, ldb, beta, C, ldc). */
    // (n, x, incx, y, incy, result)
    private static int sdot(long handle, LibraryInvocation invocation) {
        return CuBlasNativeLib.cublasSdot(handle, (int) invocation.getArg(0), invocation.getDevicePointer(1), (int) invocation.getArg(2), invocation.getDevicePointer(3),
                (int) invocation.getArg(4), invocation.getDevicePointer(5));
    }

    // (n, x, incx, result)
    private static int snrm2(long handle, LibraryInvocation invocation) {
        return CuBlasNativeLib.cublasSnrm2(handle, (int) invocation.getArg(0), invocation.getDevicePointer(1), (int) invocation.getArg(2), invocation.getDevicePointer(3));
    }

    // (n, x, incx, result)
    private static int sasum(long handle, LibraryInvocation invocation) {
        return CuBlasNativeLib.cublasSasum(handle, (int) invocation.getArg(0), invocation.getDevicePointer(1), (int) invocation.getArg(2), invocation.getDevicePointer(3));
    }

    // (n, x, incx, result)
    private static int isamax(long handle, LibraryInvocation invocation) {
        return CuBlasNativeLib.cublasIsamax(handle, (int) invocation.getArg(0), invocation.getDevicePointer(1), (int) invocation.getArg(2), invocation.getDevicePointer(3));
    }

    // (n, x, incx, result)
    private static int isamin(long handle, LibraryInvocation invocation) {
        return CuBlasNativeLib.cublasIsamin(handle, (int) invocation.getArg(0), invocation.getDevicePointer(1), (int) invocation.getArg(2), invocation.getDevicePointer(3));
    }

    private static int sgemm(long handle, LibraryInvocation invocation) {
        return CuBlasNativeLib.cublasSgemm(handle, //
                (int) invocation.getArg(0), //
                (int) invocation.getArg(1), //
                (int) invocation.getArg(2), //
                (int) invocation.getArg(3), //
                (int) invocation.getArg(4), //
                (float) invocation.getArg(5), //
                invocation.getDevicePointer(6), //
                (int) invocation.getArg(7), //
                invocation.getDevicePointer(8), //
                (int) invocation.getArg(9), //
                (float) invocation.getArg(10), //
                invocation.getDevicePointer(11), //
                (int) invocation.getArg(12));
    }

    private static int dgemm(long handle, LibraryInvocation invocation) {
        return CuBlasNativeLib.cublasDgemm(handle, //
                (int) invocation.getArg(0), //
                (int) invocation.getArg(1), //
                (int) invocation.getArg(2), //
                (int) invocation.getArg(3), //
                (int) invocation.getArg(4), //
                (double) invocation.getArg(5), //
                invocation.getDevicePointer(6), //
                (int) invocation.getArg(7), //
                invocation.getDevicePointer(8), //
                (int) invocation.getArg(9), //
                (double) invocation.getArg(10), //
                invocation.getDevicePointer(11), //
                (int) invocation.getArg(12));
    }
}
