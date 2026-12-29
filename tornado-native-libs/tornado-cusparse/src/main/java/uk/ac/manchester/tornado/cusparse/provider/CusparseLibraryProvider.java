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
package uk.ac.manchester.tornado.cusparse.provider;

import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryCallException;
import uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.cusparse.Cusparse;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryInvocation;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;

/**
 * {@link TornadoLibraryProvider} for NVIDIA cuSPARSE (FP32 sparse BLAS, CSR).
 * The per-(device, execution plan) context holds the cuSPARSE handle bound to
 * the plan's stream and a grow-only device workspace. Because the external
 * buffer size depends on the sparse structure (only known once the operand
 * device pointers are resolved at dispatch), {@link #prepare} pre-allocates a
 * default workspace so the small SpMV/SpMM buffers do not trigger an allocation
 * inside a CUDA-graph capture region. A shape that needs more than that is
 * rejected while capturing rather than allocated, which the driver would refuse.
 */
public final class CusparseLibraryProvider implements TornadoLibraryProvider {

    /** Default workspace: comfortably covers CSR SpMV/SpMM external buffers (typically bytes to KiB). */
    private static final long DEFAULT_WORKSPACE_BYTES = 8L << 20; // 8 MiB

    private static final class CusparseContext implements LibraryContext {
        private final long handle;
        /** The stream the handle is bound to. */
        private long stream;
        private long workspacePtr;
        private long workspaceBytes;
        /** Workspaces outgrown, kept until the context is destroyed: a CUDA graph captured earlier may point at one. */
        private final java.util.List<Long> retiredWorkspaces = new java.util.ArrayList<>();

        private CusparseContext(long handle, long stream) {
            this.handle = handle;
            this.stream = stream;
        }

        private void growWorkspace(long required, boolean capturing) {
            if (required > workspaceBytes) {
                if (capturing) {
                    // cudaMalloc is not legal inside a stream capture region: it would
                    // abort the capture with a cryptic driver error. Fail here instead,
                    // naming the size the workspace would have to be pre-sized to.
                    throw new TornadoRuntimeException("[ERROR] cuSPARSE needs a " + required + " byte workspace but only " + workspaceBytes
                            + " bytes were pre-allocated, and the workspace cannot grow while capturing a CUDA graph. Run this task graph once without CUDA graphs, or reduce the problem size.");
                }
                long ptr = CusparseNativeLib.allocateDeviceMemory(required);
                if (ptr == 0) {
                    throw new TornadoRuntimeException("[ERROR] Unable to allocate cuSPARSE workspace of " + required + " bytes");
                }
                if (workspacePtr != 0) {
                    // a CUDA graph captured earlier (by this plan or, pooled, another) may point at it
                    retiredWorkspaces.add(workspacePtr);
                }
                workspacePtr = ptr;
                workspaceBytes = required;
            }
        }
    }


    /**
     * Whether cuSPARSE can actually be reached on this host. The provider no longer ships a JNI library
     * of its own, so "is the library there" is a question about the CUDA Toolkit rather than about
     * TornadoVM's own artifacts; tests and callers ask it here instead of probing for a .so.
     */
    public static boolean isAvailable() {
        try {
            CusparseNativeLib.load();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    public String libraryName() {
        return Cusparse.LIBRARY_NAME;
    }

    @Override
    public boolean canHandle(TornadoXPUDevice device) {
        // CUDA devices only: the Metal backend also implements TornadoNativeStreamSupport
        return device.getTornadoVMBackend() == TornadoVMBackendType.CUDA && device instanceof TornadoNativeStreamSupport;
    }

    /** Pooled across execution plans: the borrowing plan's stream is bound at every call, outgrown workspaces are kept. */
    @Override
    public boolean poolable() {
        return true;
    }

    @Override
    public LibraryContext createContext(TornadoXPUDevice device, long executionPlanId) {
        CusparseNativeLib.load();
        long stream = ((TornadoNativeStreamSupport) device).getNativeStream(executionPlanId);
        long handle = CusparseNativeLib.cusparseCreateHandle();
        if (handle == 0) {
            throw new TornadoRuntimeException("[ERROR] cusparseCreate failed");
        }
        CusparseNativeLib.checkStatus(CusparseNativeLib.cusparseSetStreamNative(handle, stream), "cusparseSetStream");
        return new CusparseContext(handle, stream);
    }

    @Override
    public void prepare(LibraryTaskDescriptor descriptor, LibraryContext context) {
        // The exact buffer size needs the operand device pointers (resolved only
        // at dispatch), so pre-allocate a default workspace here to keep dispatch
        // allocation-free and CUDA-graph-capture-safe for the common small cases.
        ((CusparseContext) context).growWorkspace(DEFAULT_WORKSPACE_BYTES, false);
    }

    @Override
    public void bindStream(LibraryContext context, TornadoXPUDevice device, long executionPlanId) {
        bind((CusparseContext) context, ((TornadoNativeStreamSupport) device).getNativeStream(executionPlanId));
    }

    @Override
    public void unbindStream(LibraryContext context) {
        bind((CusparseContext) context, 0L);
    }

    /** Binds the handle to {@code stream} if it is bound to another. */
    private static void bind(CusparseContext context, long stream) {
        if (stream != context.stream) {
            CusparseNativeLib.checkStatus(CusparseNativeLib.cusparseSetStreamNative(context.handle, stream), "cusparseSetStream");
            context.stream = stream;
        }
    }

    @Override
    public void dispatch(String functionName, LibraryInvocation invocation) {
        var context = (CusparseContext) invocation.getContext();
        // The stream belongs to the thread that runs the plan, which need not be the one that
        // created this context: follow it, or the call runs on another thread's stream, unordered
        // with the kernels that produce its inputs.
        bind(context, ((TornadoNativeStreamSupport) invocation.getDevice()).getNativeStream(invocation.getExecutionPlanId()));
        int status = switch (functionName) {
            case "cusparseSpMV" -> spmv(context, invocation);
            case "cusparseSpMM" -> spmm(context, invocation);
            default -> throw new TornadoRuntimeException("[ERROR] cuSPARSE function not supported: " + functionName);
        };
        CusparseNativeLib.checkStatus(status, functionName);
    }

    // (rows, cols, nnz, alpha, csrRowOffsets, csrColInd, csrValues, x, beta, y)
    private static int spmv(CusparseContext context, LibraryInvocation invocation) {
        int rows = (int) invocation.getArg(0);
        int cols = (int) invocation.getArg(1);
        int nnz = (int) invocation.getArg(2);
        float alpha = (float) invocation.getArg(3);
        long dRow = invocation.getDevicePointer(4);
        long dCol = invocation.getDevicePointer(5);
        long dVal = invocation.getDevicePointer(6);
        long dX = invocation.getDevicePointer(7);
        float beta = (float) invocation.getArg(8);
        long dY = invocation.getDevicePointer(9);
        long needed = CusparseNativeLib.spmvBufferSize(context.handle, rows, cols, nnz, dRow, dCol, dVal, dX, dY, alpha, beta);
        if (needed < 0) {
            throw new TornadoLibraryCallException("[ERROR] cusparseSpMV_bufferSize failed");
        }
        context.growWorkspace(needed, invocation.isCapturing());
        return CusparseNativeLib.spmv(context.handle, rows, cols, nnz, dRow, dCol, dVal, dX, dY, alpha, beta, context.workspacePtr);
    }

    // (rows, k, n, nnz, alpha, csrRowOffsets, csrColInd, csrValues, b, beta, c)
    private static int spmm(CusparseContext context, LibraryInvocation invocation) {
        int rows = (int) invocation.getArg(0);
        int k = (int) invocation.getArg(1);
        int n = (int) invocation.getArg(2);
        int nnz = (int) invocation.getArg(3);
        float alpha = (float) invocation.getArg(4);
        long dRow = invocation.getDevicePointer(5);
        long dCol = invocation.getDevicePointer(6);
        long dVal = invocation.getDevicePointer(7);
        long dB = invocation.getDevicePointer(8);
        float beta = (float) invocation.getArg(9);
        long dC = invocation.getDevicePointer(10);
        long needed = CusparseNativeLib.spmmBufferSize(context.handle, rows, k, n, nnz, dRow, dCol, dVal, dB, dC, alpha, beta);
        if (needed < 0) {
            throw new TornadoLibraryCallException("[ERROR] cusparseSpMM_bufferSize failed");
        }
        context.growWorkspace(needed, invocation.isCapturing());
        return CusparseNativeLib.spmm(context.handle, rows, k, n, nnz, dRow, dCol, dVal, dB, dC, alpha, beta, context.workspacePtr);
    }

    @Override
    public void destroyContext(LibraryContext context) {
        var cusparseContext = (CusparseContext) context;
        for (long retired : cusparseContext.retiredWorkspaces) {
            CusparseNativeLib.freeDeviceMemory(retired);
        }
        cusparseContext.retiredWorkspaces.clear();
        if (cusparseContext.workspacePtr != 0) {
            CusparseNativeLib.freeDeviceMemory(cusparseContext.workspacePtr);
            cusparseContext.workspacePtr = 0;
        }
        CusparseNativeLib.cusparseDestroyHandle(cusparseContext.handle);
    }
}
