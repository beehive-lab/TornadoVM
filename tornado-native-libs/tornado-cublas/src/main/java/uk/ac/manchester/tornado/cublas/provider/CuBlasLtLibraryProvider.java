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

import java.util.HashMap;
import java.util.Map;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoDeviceFP8NotSupported;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.cublas.CuBlasLt;
import uk.ac.manchester.tornado.cublas.enums.CuBlasLtEpilogue;
import uk.ac.manchester.tornado.cublas.enums.CuBlasOperation;
import uk.ac.manchester.tornado.cublas.enums.CublasComputeType;
import uk.ac.manchester.tornado.cublas.enums.CudaDataType;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryInvocation;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;

/**
 * {@link TornadoLibraryProvider} for NVIDIA cuBLASLt (matmul with fused
 * epilogues). The per-(device, execution plan) context holds the cublasLt
 * handle, a device workspace, and a cache of matmul plans (descriptors +
 * heuristic algorithm) keyed by problem shape - descriptors are created once per
 * shape and replayed on every execution. The stream is passed per call: it is
 * the stream of the thread running the plan.
 */
public final class CuBlasLtLibraryProvider implements TornadoLibraryProvider {

    /** Default workspace recommended for cublasLtMatmul heuristics (32 MiB). */
    private static final long WORKSPACE_BYTES = 32L * 1024 * 1024;

    private static final class CuBlasLtContext implements LibraryContext {
        private final long handle;
        private final long workspacePtr;
        private final Map<String, Long> planCache = new HashMap<>();

        private CuBlasLtContext(long handle, long workspacePtr) {
            this.handle = handle;
            this.workspacePtr = workspacePtr;
        }
    }

    private record LtCall(CudaDataType inputType, CudaDataType outputType, CuBlasLtEpilogue epilogue, boolean hasBias, CublasComputeType computeType) {

        private LtCall(CudaDataType inputType, CudaDataType outputType, CuBlasLtEpilogue epilogue, boolean hasBias) {
            this(inputType, outputType, epilogue, hasBias, CublasComputeType.CUBLAS_COMPUTE_32F);
        }
    }

    private static final CudaDataType F32 = CudaDataType.CUDA_R_32F;
    private static final CudaDataType F16 = CudaDataType.CUDA_R_16F;
    private static final CublasComputeType TF32 = CublasComputeType.CUBLAS_COMPUTE_32F_FAST_TF32;

    /**
     * Dispatch registry: function name -> type/epilogue configuration. All
     * configurations share one marshaller ({@code ltMatmul}).
     */
    private static final Map<String, LtCall> FUNCTIONS = Map.ofEntries(//
            Map.entry("ltMatmulFP32", new LtCall(F32, F32, CuBlasLtEpilogue.CUBLASLT_EPILOGUE_DEFAULT, false)), //
            Map.entry("ltMatmulFP16", new LtCall(F16, F16, CuBlasLtEpilogue.CUBLASLT_EPILOGUE_DEFAULT, false)), //
            Map.entry("ltMatmulFP8", new LtCall(CudaDataType.CUDA_R_8F_E4M3, F16, CuBlasLtEpilogue.CUBLASLT_EPILOGUE_DEFAULT, false)), //
            Map.entry("ltMatmulBiasFP16", new LtCall(F16, F16, CuBlasLtEpilogue.CUBLASLT_EPILOGUE_BIAS, true)), //
            Map.entry("ltMatmulGeluBiasFP16", new LtCall(F16, F16, CuBlasLtEpilogue.CUBLASLT_EPILOGUE_GELU_BIAS, true)), //
            Map.entry("ltMatmulReluFP16", new LtCall(F16, F16, CuBlasLtEpilogue.CUBLASLT_EPILOGUE_RELU, false)), //
            Map.entry("ltMatmulGeluFP16", new LtCall(F16, F16, CuBlasLtEpilogue.CUBLASLT_EPILOGUE_GELU, false)), //
            Map.entry("ltMatmulReluBiasFP16", new LtCall(F16, F16, CuBlasLtEpilogue.CUBLASLT_EPILOGUE_RELU_BIAS, true)), //
            Map.entry("ltMatmulBiasFP32", new LtCall(F32, F32, CuBlasLtEpilogue.CUBLASLT_EPILOGUE_BIAS, true)), //
            Map.entry("ltMatmulGeluBiasFP32", new LtCall(F32, F32, CuBlasLtEpilogue.CUBLASLT_EPILOGUE_GELU_BIAS, true)), //
            Map.entry("ltMatmulReluBiasFP32", new LtCall(F32, F32, CuBlasLtEpilogue.CUBLASLT_EPILOGUE_RELU_BIAS, true)), //
            Map.entry("ltMatmulTF32", new LtCall(F32, F32, CuBlasLtEpilogue.CUBLASLT_EPILOGUE_DEFAULT, false, TF32)), //
            Map.entry("ltMatmulBiasTF32", new LtCall(F32, F32, CuBlasLtEpilogue.CUBLASLT_EPILOGUE_BIAS, true, TF32)), //
            Map.entry("ltMatmulGeluBiasTF32", new LtCall(F32, F32, CuBlasLtEpilogue.CUBLASLT_EPILOGUE_GELU_BIAS, true, TF32)), //
            Map.entry("ltMatmulReluBiasTF32", new LtCall(F32, F32, CuBlasLtEpilogue.CUBLASLT_EPILOGUE_RELU_BIAS, true, TF32)));

    @Override
    public String libraryName() {
        return CuBlasLt.LIBRARY_NAME;
    }

    @Override
    public boolean canHandle(TornadoXPUDevice device) {
        // CUDA devices only: the Metal backend also implements TornadoNativeStreamSupport
        return device.getTornadoVMBackend() == TornadoVMBackendType.CUDA && device instanceof TornadoNativeStreamSupport;
    }

    /** Pooled across execution plans: every call takes the stream explicitly, the workspace has a fixed size. */
    @Override
    public boolean poolable() {
        return true;
    }

    @Override
    public LibraryContext createContext(TornadoXPUDevice device, long executionPlanId) {
        CuBlasNativeLib.load();
        long handle = CuBlasLtNativeLib.ltCreate();
        if (handle == 0) {
            throw new TornadoRuntimeException("[ERROR] cublasLtCreate failed");
        }
        long workspacePtr = CuBlasNativeLib.allocateDeviceMemory(WORKSPACE_BYTES);
        if (workspacePtr == 0) {
            CuBlasLtNativeLib.ltDestroy(handle);
            throw new TornadoRuntimeException("[ERROR] Unable to allocate cuBLASLt workspace of " + WORKSPACE_BYTES + " bytes");
        }
        return new CuBlasLtContext(handle, workspacePtr);
    }

    @Override
    public void dispatch(String functionName, LibraryInvocation invocation) {
        var call = FUNCTIONS.get(functionName);
        if (call == null) {
            throw new TornadoRuntimeException("[ERROR] cuBLASLt function not supported: " + functionName);
        }
        ltMatmul((CuBlasLtContext) invocation.getContext(), functionName, call, invocation);
    }

    private static boolean isFP8(CudaDataType type) {
        return type == CudaDataType.CUDA_R_8F_E4M3 || type == CudaDataType.CUDA_R_8F_E5M2;
    }

    /**
     * Probes whether hardware FP8 matmul is usable at all, by asking cuBLASLt to
     * plan a minimal FP8 GEMM that satisfies every documented FP8 constraint
     * (TN layout, dimensions and leading dimensions multiples of 16, E4M3 in ->
     * FP16 out, FP32 compute).
     *
     * <p>This is the honest discriminator for a failed plan: the heuristic
     * reports the same "no algorithm" outcome whether FP8 is absent from the
     * (device, library) pair or the caller's own shape is malformed. A device
     * check cannot separate them either - FP8 needs sm_89+, but a Blackwell
     * sm_120 GPU satisfies that and still has no FP8 kernels in a pre-12.8
     * cuBLAS. Only cuBLASLt knows, so ask it: if this known-good plan also
     * fails, FP8 is genuinely unavailable; if it succeeds, the caller's request
     * was at fault and must still be reported as an error.</p>
     */
    private static boolean hasFP8Support(CuBlasLtContext context) {
        final int dim = 16;
        long probe = CuBlasLtNativeLib.ltCreatePlan(context.handle, //
                CuBlasOperation.CUBLAS_OP_T.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                dim, dim, dim, dim, dim, dim, //
                CudaDataType.CUDA_R_8F_E4M3.value(), CudaDataType.CUDA_R_8F_E4M3.value(), CudaDataType.CUDA_R_16F.value(), //
                CublasComputeType.CUBLAS_COMPUTE_32F.value(), CudaDataType.CUDA_R_32F.value(), //
                CuBlasLtEpilogue.CUBLASLT_EPILOGUE_DEFAULT.value(), WORKSPACE_BYTES);
        if (probe == 0) {
            return false;
        }
        CuBlasLtNativeLib.ltDestroyPlan(probe);
        return true;
    }

    /**
     * (transa, transb, m, n, k, alpha, A, lda, B, ldb, beta, C, ldc [, bias]).
     */
    private static void ltMatmul(CuBlasLtContext context, String functionName, LtCall call, LibraryInvocation invocation) {
        final int transa = (int) invocation.getArg(0);
        final int transb = (int) invocation.getArg(1);
        final int m = (int) invocation.getArg(2);
        final int n = (int) invocation.getArg(3);
        final int k = (int) invocation.getArg(4);
        final float alpha = (float) invocation.getArg(5);
        final int lda = (int) invocation.getArg(7);
        final int ldb = (int) invocation.getArg(9);
        final float beta = (float) invocation.getArg(10);
        final int ldc = (int) invocation.getArg(12);
        final long biasPtr = call.hasBias() ? invocation.getDevicePointer(13) : 0;

        var planKey = functionName + ":" + transa + ":" + transb + ":" + m + ":" + n + ":" + k + ":" + lda + ":" + ldb + ":" + ldc;
        var plan = context.planCache.get(planKey);
        if (plan == null) {
            plan = CuBlasLtNativeLib.ltCreatePlan(context.handle, transa, transb, m, n, k, lda, ldb, ldc, //
                    call.inputType().value(), call.inputType().value(), call.outputType().value(), //
                    call.computeType().value(), CudaDataType.CUDA_R_32F.value(), //
                    call.epilogue().value(), WORKSPACE_BYTES);
            if (plan == 0) {
                if (isFP8(call.inputType()) && !hasFP8Support(context)) {
                    throw new TornadoDeviceFP8NotSupported("[UNSUPPORTED] hardware FP8 matmul is not available for this device/cuBLAS pair " //
                            + "(requires FP8 tensor cores - Ada sm_89 or later - and a cuBLAS carrying FP8 kernels for that architecture; " //
                            + "Blackwell sm_120 needs CUDA 12.8+). Function: " + functionName);
                }
                throw new TornadoRuntimeException("[ERROR] cublasLtMatmul plan creation failed for " + functionName + " (" + planKey + ")");
            }
            context.planCache.put(planKey, plan);
        }

        // The stream belongs to the thread that runs the plan, which need not be the one that
        // created this context: follow it, or the call runs on another thread's stream, unordered
        // with the kernels that produce its inputs.
        long stream = ((TornadoNativeStreamSupport) invocation.getDevice()).getNativeStream(invocation.getExecutionPlanId());
        int status = CuBlasLtNativeLib.ltExecutePlan(context.handle, plan, stream, alpha, //
                invocation.getDevicePointer(6), invocation.getDevicePointer(8), beta, //
                invocation.getDevicePointer(11), biasPtr, context.workspacePtr, WORKSPACE_BYTES);
        CuBlasNativeLib.checkStatus(status, functionName);
    }

    @Override
    public void destroyContext(LibraryContext context) {
        var ltContext = (CuBlasLtContext) context;
        for (var plan : ltContext.planCache.values()) {
            CuBlasLtNativeLib.ltDestroyPlan(plan);
        }
        ltContext.planCache.clear();
        CuBlasNativeLib.freeDeviceMemory(ltContext.workspacePtr);
        CuBlasLtNativeLib.ltDestroy(ltContext.handle);
    }
}
