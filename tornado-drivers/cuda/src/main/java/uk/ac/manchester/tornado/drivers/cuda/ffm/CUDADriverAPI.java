/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.drivers.cuda.ffm;

import uk.ac.manchester.tornado.runtime.ffm.DowncallHandles;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;
import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_CHAR;
import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_INT;
import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_LONG;
import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_POINTER;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.findSymbol;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;

/**
 * Panama bindings for the subset of the CUDA Driver API the backend uses. One static method per
 * entry point, named and shaped exactly like the C function so that the call sites read like the
 * driver documentation.
 *
 * <p>
 * Handle types that the Java layer already carries as {@code long} ({@code CUcontext},
 * {@code CUstream}, {@code CUevent}, {@code CUmodule}, {@code CUfunction}, {@code CUdeviceptr},
 * {@code CUgraph}, {@code CUgraphExec}) are bound as {@code JAVA_LONG}: on every ABI Panama
 * supports, a pointer and a 64-bit integer are passed in the same register class, and keeping them
 * as longs is what lets the existing Java code stay untouched. Genuine memory arguments -- out
 * parameters, host buffers, argument vectors -- are bound as {@code ADDRESS} so that Panama keeps
 * the owning arena alive across the call.
 *
 * <p>
 * Every binding names the versioned symbol the CUDA headers would have resolved
 * ({@code cuCtxCreate} is a macro for {@code cuCtxCreate_v2}) before the plain one: libcuda still
 * exports the unversioned symbols with the older, incompatible ABI.
 */
public final class CUDADriverAPI {

    /** CUresult success code. */
    public static final int CUDA_SUCCESS = 0;
    /** CUresult returned by cuEventQuery for an event that has not completed yet. */
    public static final int CUDA_ERROR_NOT_READY = 600;
    /** CUresult reported for an entry point this driver does not export. */
    public static final int CUDA_ERROR_NOT_SUPPORTED = 801;

    /** CUctx_flags: yield the CPU while waiting for the GPU. */
    public static final int CU_CTX_SCHED_AUTO = 0x00;
    public static final int CU_CTX_SCHED_SPIN = 0x01;
    public static final int CU_CTX_SCHED_YIELD = 0x02;
    public static final int CU_CTX_SCHED_BLOCKING_SYNC = 0x04;

    /** CUdevice_attribute values the backend queries. */
    public static final int CU_DEVICE_ATTRIBUTE_MAX_THREADS_PER_BLOCK = 1;
    /** {@code CU_FUNC_ATTRIBUTE_MAX_THREADS_PER_BLOCK}: the largest block a function can launch with (its registers allow). */
    public static final int CU_FUNC_ATTRIBUTE_MAX_THREADS_PER_BLOCK = 0;
    public static final int CU_DEVICE_ATTRIBUTE_MAX_BLOCK_DIM_X = 2;
    public static final int CU_DEVICE_ATTRIBUTE_MAX_BLOCK_DIM_Y = 3;
    public static final int CU_DEVICE_ATTRIBUTE_MAX_BLOCK_DIM_Z = 4;
    public static final int CU_DEVICE_ATTRIBUTE_MAX_SHARED_MEMORY_PER_BLOCK = 8;
    /** The most shared memory a block may use once its function opts in (above the 48 KB static limit). */
    public static final int CU_DEVICE_ATTRIBUTE_MAX_SHARED_MEMORY_PER_BLOCK_OPTIN = 97;
    /** {@code CUfunction_attribute}: the largest dynamic shared memory a launch of the function may request. */
    public static final int CU_FUNC_ATTRIBUTE_MAX_DYNAMIC_SHARED_SIZE_BYTES = 8;
    public static final int CU_DEVICE_ATTRIBUTE_TOTAL_CONSTANT_MEMORY = 9;
    public static final int CU_DEVICE_ATTRIBUTE_WARP_SIZE = 10;
    public static final int CU_DEVICE_ATTRIBUTE_CLOCK_RATE = 13;
    public static final int CU_DEVICE_ATTRIBUTE_MULTIPROCESSOR_COUNT = 16;
    public static final int CU_DEVICE_ATTRIBUTE_CONCURRENT_KERNELS = 31;
    public static final int CU_DEVICE_ATTRIBUTE_ASYNC_ENGINE_COUNT = 40;
    public static final int CU_DEVICE_ATTRIBUTE_COMPUTE_CAPABILITY_MAJOR = 75;
    public static final int CU_DEVICE_ATTRIBUTE_COMPUTE_CAPABILITY_MINOR = 76;

    /** CUjit_option values used to capture the driver's JIT diagnostics on a module load. */
    public static final int CU_JIT_ERROR_LOG_BUFFER = 5;
    public static final int CU_JIT_ERROR_LOG_BUFFER_SIZE_BYTES = 6;

    /** CUjitInputType values used when linking a relocatable image against the device runtime. */
    public static final int CU_JIT_INPUT_CUBIN = 0;
    public static final int CU_JIT_INPUT_PTX = 1;
    public static final int CU_JIT_INPUT_LIBRARY = 4;

    /** CUlimit: how many device-side launches may be outstanding before one fails. */
    public static final int CU_LIMIT_DEV_RUNTIME_PENDING_LAUNCH_COUNT = 0x04;

    /** CUstreamCaptureStatus / CUstreamCaptureMode values used by the CUDA-graph path. */
    public static final int CU_STREAM_CAPTURE_STATUS_NONE = 0;
    public static final int CU_STREAM_CAPTURE_STATUS_ACTIVE = 1;
    public static final int CU_STREAM_CAPTURE_MODE_GLOBAL = 0;

    private static final SymbolLookup LIBCUDA = FFMSupport.loadLibrary("libcuda.so.1", "libcuda.so", "nvcuda.dll", "libcuda.dylib");

    private static final MemorySegment CU_INIT;
    private static final MemorySegment CU_DRIVER_GET_VERSION;
    private static final MemorySegment CU_GET_ERROR_NAME;
    private static final MemorySegment CU_GET_ERROR_STRING;

    private static final MemorySegment CU_DEVICE_GET;
    private static final MemorySegment CU_DEVICE_GET_COUNT;
    private static final MemorySegment CU_DEVICE_GET_NAME;
    private static final MemorySegment CU_DEVICE_TOTAL_MEM;
    private static final MemorySegment CU_DEVICE_GET_ATTRIBUTE;

    private static final MemorySegment CU_CTX_SET_CURRENT;
    private static final MemorySegment CU_CTX_SYNCHRONIZE;
    private static final MemorySegment CU_DEVICE_PRIMARY_CTX_RETAIN;
    private static final MemorySegment CU_DEVICE_PRIMARY_CTX_RELEASE;
    private static final MemorySegment CU_DEVICE_PRIMARY_CTX_SET_FLAGS;

    private static final MemorySegment CU_STREAM_CREATE;
    private static final MemorySegment CU_STREAM_DESTROY;
    private static final MemorySegment CU_STREAM_SYNCHRONIZE;
    private static final MemorySegment CU_STREAM_WAIT_EVENT;

    private static final MemorySegment CU_EVENT_CREATE;
    private static final MemorySegment CU_EVENT_DESTROY;
    private static final MemorySegment CU_EVENT_RECORD;
    private static final MemorySegment CU_EVENT_QUERY;
    private static final MemorySegment CU_EVENT_SYNCHRONIZE;
    private static final MemorySegment CU_EVENT_ELAPSED_TIME;

    private static final MemorySegment CU_MEM_ALLOC;
    private static final MemorySegment CU_MEM_FREE;
    private static final MemorySegment CU_MEM_ALLOC_HOST;
    private static final MemorySegment CU_MEM_FREE_HOST;
    private static final MemorySegment CU_MEM_HOST_REGISTER;
    private static final MemorySegment CU_MEM_HOST_UNREGISTER;
    private static final MemorySegment CU_MEMCPY_HTOD_ASYNC;
    private static final MemorySegment CU_MEMCPY_DTOH_ASYNC;
    private static final MemorySegment CU_MEMCPY_DTOD;
    private static final MemorySegment CU_MEMSET_D8;

    private static final MemorySegment CU_MODULE_LOAD_DATA_EX;
    private static final MemorySegment CU_MODULE_GET_FUNCTION;
    private static final MemorySegment CU_MODULE_UNLOAD;
    private static final MemorySegment CU_LAUNCH_KERNEL;
    private static final MemorySegment CU_OCCUPANCY_MAX_POTENTIAL_BLOCK_SIZE;
    private static final MemorySegment CU_FUNC_GET_ATTRIBUTE;
    private static final MemorySegment CU_FUNC_SET_ATTRIBUTE;

    private static final MemorySegment CU_LINK_CREATE;
    private static final MemorySegment CU_LINK_ADD_DATA;
    private static final MemorySegment CU_LINK_ADD_FILE;
    private static final MemorySegment CU_LINK_COMPLETE;
    private static final MemorySegment CU_LINK_DESTROY;
    private static final MemorySegment CU_CTX_SET_LIMIT;

    private static final MemorySegment CU_STREAM_BEGIN_CAPTURE;
    private static final MemorySegment CU_STREAM_END_CAPTURE;
    private static final MemorySegment CU_STREAM_IS_CAPTURING;
    private static final MemorySegment CU_GRAPH_INSTANTIATE;
    private static final MemorySegment CU_GRAPH_EXEC_UPDATE;
    private static final MemorySegment CU_GRAPH_LAUNCH;
    private static final MemorySegment CU_GRAPH_EXEC_DESTROY;
    private static final MemorySegment CU_GRAPH_DESTROY;

    static {
        if (LIBCUDA == null) {
            CU_INIT = null;
            CU_DRIVER_GET_VERSION = null;
            CU_GET_ERROR_NAME = null;
            CU_GET_ERROR_STRING = null;
            CU_DEVICE_GET = null;
            CU_DEVICE_GET_COUNT = null;
            CU_DEVICE_GET_NAME = null;
            CU_DEVICE_TOTAL_MEM = null;
            CU_DEVICE_GET_ATTRIBUTE = null;
            CU_CTX_SET_CURRENT = null;
            CU_CTX_SYNCHRONIZE = null;
            CU_DEVICE_PRIMARY_CTX_RETAIN = null;
            CU_DEVICE_PRIMARY_CTX_RELEASE = null;
            CU_DEVICE_PRIMARY_CTX_SET_FLAGS = null;
            CU_STREAM_CREATE = null;
            CU_STREAM_DESTROY = null;
            CU_STREAM_SYNCHRONIZE = null;
            CU_STREAM_WAIT_EVENT = null;
            CU_EVENT_CREATE = null;
            CU_EVENT_DESTROY = null;
            CU_EVENT_RECORD = null;
            CU_EVENT_QUERY = null;
            CU_EVENT_SYNCHRONIZE = null;
            CU_EVENT_ELAPSED_TIME = null;
            CU_MEM_ALLOC = null;
            CU_MEM_FREE = null;
            CU_MEM_ALLOC_HOST = null;
            CU_MEM_FREE_HOST = null;
            CU_MEM_HOST_REGISTER = null;
            CU_MEM_HOST_UNREGISTER = null;
            CU_MEMCPY_HTOD_ASYNC = null;
            CU_MEMCPY_DTOH_ASYNC = null;
            CU_MEMCPY_DTOD = null;
            CU_MEMSET_D8 = null;
            CU_MODULE_LOAD_DATA_EX = null;
            CU_MODULE_GET_FUNCTION = null;
            CU_MODULE_UNLOAD = null;
            CU_LAUNCH_KERNEL = null;
            CU_OCCUPANCY_MAX_POTENTIAL_BLOCK_SIZE = null;
            CU_FUNC_GET_ATTRIBUTE = null;
            CU_FUNC_SET_ATTRIBUTE = null;
            CU_LINK_CREATE = null;
            CU_LINK_ADD_DATA = null;
            CU_LINK_ADD_FILE = null;
            CU_LINK_COMPLETE = null;
            CU_LINK_DESTROY = null;
            CU_CTX_SET_LIMIT = null;
            CU_STREAM_BEGIN_CAPTURE = null;
            CU_STREAM_END_CAPTURE = null;
            CU_STREAM_IS_CAPTURING = null;
            CU_GRAPH_INSTANTIATE = null;
            CU_GRAPH_EXEC_UPDATE = null;
            CU_GRAPH_LAUNCH = null;
            CU_GRAPH_EXEC_DESTROY = null;
            CU_GRAPH_DESTROY = null;
        } else {
            CU_INIT = findSymbol(LIBCUDA, "cuInit");
            CU_DRIVER_GET_VERSION = findSymbol(LIBCUDA, "cuDriverGetVersion");
            CU_GET_ERROR_NAME = findSymbol(LIBCUDA, "cuGetErrorName");
            CU_GET_ERROR_STRING = findSymbol(LIBCUDA, "cuGetErrorString");

            CU_DEVICE_GET = findSymbol(LIBCUDA, "cuDeviceGet");
            CU_DEVICE_GET_COUNT = findSymbol(LIBCUDA, "cuDeviceGetCount");
            CU_DEVICE_GET_NAME = findSymbol(LIBCUDA, "cuDeviceGetName");
            CU_DEVICE_TOTAL_MEM = findSymbol(LIBCUDA, "cuDeviceTotalMem_v2", "cuDeviceTotalMem");
            CU_DEVICE_GET_ATTRIBUTE = findSymbol(LIBCUDA, "cuDeviceGetAttribute");

            CU_CTX_SET_CURRENT = findSymbol(LIBCUDA, "cuCtxSetCurrent");
            CU_CTX_SYNCHRONIZE = findSymbol(LIBCUDA, "cuCtxSynchronize");
            CU_DEVICE_PRIMARY_CTX_RETAIN = findSymbol(LIBCUDA, "cuDevicePrimaryCtxRetain");
            CU_DEVICE_PRIMARY_CTX_RELEASE = findSymbol(LIBCUDA, "cuDevicePrimaryCtxRelease_v2", "cuDevicePrimaryCtxRelease");
            CU_DEVICE_PRIMARY_CTX_SET_FLAGS = findSymbol(LIBCUDA, "cuDevicePrimaryCtxSetFlags_v2", "cuDevicePrimaryCtxSetFlags");

            CU_STREAM_CREATE = findSymbol(LIBCUDA, "cuStreamCreate");
            CU_STREAM_DESTROY = findSymbol(LIBCUDA, "cuStreamDestroy_v2", "cuStreamDestroy");
            CU_STREAM_SYNCHRONIZE = findSymbol(LIBCUDA, "cuStreamSynchronize");
            CU_STREAM_WAIT_EVENT = findSymbol(LIBCUDA, "cuStreamWaitEvent");

            CU_EVENT_CREATE = findSymbol(LIBCUDA, "cuEventCreate");
            CU_EVENT_DESTROY = findSymbol(LIBCUDA, "cuEventDestroy_v2", "cuEventDestroy");
            CU_EVENT_RECORD = findSymbol(LIBCUDA, "cuEventRecord");
            CU_EVENT_QUERY = findSymbol(LIBCUDA, "cuEventQuery");
            CU_EVENT_SYNCHRONIZE = findSymbol(LIBCUDA, "cuEventSynchronize");
            CU_EVENT_ELAPSED_TIME = findSymbol(LIBCUDA, "cuEventElapsedTime_v2", "cuEventElapsedTime");

            CU_MEM_ALLOC = findSymbol(LIBCUDA, "cuMemAlloc_v2", "cuMemAlloc");
            CU_MEM_FREE = findSymbol(LIBCUDA, "cuMemFree_v2", "cuMemFree");
            CU_MEM_ALLOC_HOST = findSymbol(LIBCUDA, "cuMemAllocHost_v2", "cuMemAllocHost");
            CU_MEM_FREE_HOST = findSymbol(LIBCUDA, "cuMemFreeHost");
            CU_MEM_HOST_REGISTER = findSymbol(LIBCUDA, "cuMemHostRegister_v2", "cuMemHostRegister");
            CU_MEM_HOST_UNREGISTER = findSymbol(LIBCUDA, "cuMemHostUnregister");
            CU_MEMCPY_HTOD_ASYNC = findSymbol(LIBCUDA, "cuMemcpyHtoDAsync_v2", "cuMemcpyHtoDAsync");
            CU_MEMCPY_DTOH_ASYNC = findSymbol(LIBCUDA, "cuMemcpyDtoHAsync_v2", "cuMemcpyDtoHAsync");
            CU_MEMCPY_DTOD = findSymbol(LIBCUDA, "cuMemcpyDtoD_v2", "cuMemcpyDtoD");
            CU_MEMSET_D8 = findSymbol(LIBCUDA, "cuMemsetD8_v2", "cuMemsetD8");

            CU_MODULE_LOAD_DATA_EX = findSymbol(LIBCUDA, "cuModuleLoadDataEx");
            CU_MODULE_GET_FUNCTION = findSymbol(LIBCUDA, "cuModuleGetFunction");
            CU_MODULE_UNLOAD = findSymbol(LIBCUDA, "cuModuleUnload");
            CU_LAUNCH_KERNEL = findSymbol(LIBCUDA, "cuLaunchKernel");
            CU_OCCUPANCY_MAX_POTENTIAL_BLOCK_SIZE = findSymbol(LIBCUDA, "cuOccupancyMaxPotentialBlockSize");
            CU_FUNC_GET_ATTRIBUTE = findSymbol(LIBCUDA, "cuFuncGetAttribute");
            CU_FUNC_SET_ATTRIBUTE = findSymbol(LIBCUDA, "cuFuncSetAttribute");

            // Linker, used only for modules that launch kernels from the device: their relocatable
            // image has to be linked against libcudadevrt before it can be loaded.
            CU_LINK_CREATE = findSymbol(LIBCUDA, "cuLinkCreate_v2", "cuLinkCreate");
            CU_LINK_ADD_DATA = findSymbol(LIBCUDA, "cuLinkAddData_v2", "cuLinkAddData");
            CU_LINK_ADD_FILE = findSymbol(LIBCUDA, "cuLinkAddFile_v2", "cuLinkAddFile");
            CU_LINK_COMPLETE = findSymbol(LIBCUDA, "cuLinkComplete");
            CU_LINK_DESTROY = findSymbol(LIBCUDA, "cuLinkDestroy");
            CU_CTX_SET_LIMIT = findSymbol(LIBCUDA, "cuCtxSetLimit");

            CU_STREAM_BEGIN_CAPTURE = findSymbol(LIBCUDA, "cuStreamBeginCapture_v2", "cuStreamBeginCapture");
            CU_STREAM_END_CAPTURE = findSymbol(LIBCUDA, "cuStreamEndCapture");
            CU_STREAM_IS_CAPTURING = findSymbol(LIBCUDA, "cuStreamIsCapturing");
            CU_GRAPH_INSTANTIATE = findSymbol(LIBCUDA, "cuGraphInstantiateWithFlags");
            CU_GRAPH_EXEC_UPDATE = findSymbol(LIBCUDA, "cuGraphExecUpdate_v2");
            CU_GRAPH_LAUNCH = findSymbol(LIBCUDA, "cuGraphLaunch");
            CU_GRAPH_EXEC_DESTROY = findSymbol(LIBCUDA, "cuGraphExecDestroy");
            CU_GRAPH_DESTROY = findSymbol(LIBCUDA, "cuGraphDestroy");
        }
    }

    private CUDADriverAPI() {
    }

    /**
     * The handles of the functions above, which take the address as their first argument. Initialised
     * when a native image is built, so nothing here may depend on the machine it runs on; see
     * {@link DowncallHandles}.
     */
    private static final class Handles {
        static final MethodHandle CU_INIT = DowncallHandles.ofInt(C_INT);
        static final MethodHandle CU_DRIVER_GET_VERSION = DowncallHandles.ofInt(C_POINTER);
        static final MethodHandle CU_GET_ERROR_NAME = DowncallHandles.ofInt(C_INT, C_POINTER);
        static final MethodHandle CU_GET_ERROR_STRING = DowncallHandles.ofInt(C_INT, C_POINTER);
        static final MethodHandle CU_DEVICE_GET = DowncallHandles.ofInt(C_POINTER, C_INT);
        static final MethodHandle CU_DEVICE_GET_COUNT = DowncallHandles.ofInt(C_POINTER);
        static final MethodHandle CU_DEVICE_GET_NAME = DowncallHandles.ofInt(C_POINTER, C_INT, C_INT);
        static final MethodHandle CU_DEVICE_TOTAL_MEM = DowncallHandles.ofInt(C_POINTER, C_INT);
        static final MethodHandle CU_DEVICE_GET_ATTRIBUTE = DowncallHandles.ofInt(C_POINTER, C_INT, C_INT);
        static final MethodHandle CU_CTX_SET_CURRENT = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CU_CTX_SYNCHRONIZE = DowncallHandles.ofInt();
        static final MethodHandle CU_DEVICE_PRIMARY_CTX_RETAIN = DowncallHandles.ofInt(C_POINTER, C_INT);
        static final MethodHandle CU_DEVICE_PRIMARY_CTX_RELEASE = DowncallHandles.ofInt(C_INT);
        static final MethodHandle CU_DEVICE_PRIMARY_CTX_SET_FLAGS = DowncallHandles.ofInt(C_INT, C_INT);
        static final MethodHandle CU_STREAM_CREATE = DowncallHandles.ofInt(C_POINTER, C_INT);
        static final MethodHandle CU_STREAM_DESTROY = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CU_STREAM_SYNCHRONIZE = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CU_STREAM_WAIT_EVENT = DowncallHandles.ofInt(C_LONG, C_LONG, C_INT);
        static final MethodHandle CU_EVENT_CREATE = DowncallHandles.ofInt(C_POINTER, C_INT);
        static final MethodHandle CU_EVENT_DESTROY = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CU_EVENT_RECORD = DowncallHandles.ofInt(C_LONG, C_LONG);
        static final MethodHandle CU_EVENT_QUERY = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CU_EVENT_SYNCHRONIZE = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CU_EVENT_ELAPSED_TIME = DowncallHandles.ofInt(C_POINTER, C_LONG, C_LONG);
        static final MethodHandle CU_MEM_ALLOC = DowncallHandles.ofInt(C_POINTER, C_LONG);
        static final MethodHandle CU_MEM_FREE = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CU_MEM_ALLOC_HOST = DowncallHandles.ofInt(C_POINTER, C_LONG);
        static final MethodHandle CU_MEM_FREE_HOST = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CU_MEM_HOST_REGISTER = DowncallHandles.ofInt(C_LONG, C_LONG, C_INT);
        static final MethodHandle CU_MEM_HOST_UNREGISTER = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CU_MEMCPY_HTOD_ASYNC = DowncallHandles.ofInt(C_LONG, C_LONG, C_LONG, C_LONG);
        static final MethodHandle CU_MEMCPY_DTOH_ASYNC = DowncallHandles.ofInt(C_LONG, C_LONG, C_LONG, C_LONG);
        static final MethodHandle CU_MEMCPY_DTOD = DowncallHandles.ofInt(C_LONG, C_LONG, C_LONG);
        static final MethodHandle CU_MEMSET_D8 = DowncallHandles.ofInt(C_LONG, C_CHAR, C_LONG);
        static final MethodHandle CU_MODULE_LOAD_DATA_EX = DowncallHandles.ofInt(C_POINTER, C_POINTER, C_INT, C_POINTER, C_POINTER);
        static final MethodHandle CU_MODULE_GET_FUNCTION = DowncallHandles.ofInt(C_POINTER, C_LONG, C_POINTER);
        static final MethodHandle CU_MODULE_UNLOAD = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CU_LAUNCH_KERNEL = DowncallHandles.ofInt(C_LONG, C_INT, C_INT, C_INT, C_INT, C_INT, C_INT, C_INT, C_LONG, C_POINTER, C_POINTER);
        static final MethodHandle CU_OCCUPANCY_MAX_POTENTIAL_BLOCK_SIZE = DowncallHandles.ofInt(C_POINTER, C_POINTER, C_LONG, C_LONG, C_LONG, C_INT);
        static final MethodHandle CU_FUNC_GET_ATTRIBUTE = DowncallHandles.ofInt(C_POINTER, C_INT, C_LONG);
        static final MethodHandle CU_FUNC_SET_ATTRIBUTE = DowncallHandles.ofInt(C_LONG, C_INT, C_INT);
        static final MethodHandle CU_LINK_CREATE = DowncallHandles.ofInt(C_INT, C_POINTER, C_POINTER, C_POINTER);
        static final MethodHandle CU_LINK_ADD_DATA = DowncallHandles.ofInt(C_LONG, C_INT, C_POINTER, C_LONG, C_POINTER, C_INT, C_POINTER, C_POINTER);
        static final MethodHandle CU_LINK_ADD_FILE = DowncallHandles.ofInt(C_LONG, C_INT, C_POINTER, C_INT, C_POINTER, C_POINTER);
        static final MethodHandle CU_LINK_COMPLETE = DowncallHandles.ofInt(C_LONG, C_POINTER, C_POINTER);
        static final MethodHandle CU_LINK_DESTROY = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CU_CTX_SET_LIMIT = DowncallHandles.ofInt(C_INT, C_LONG);
        static final MethodHandle CU_STREAM_BEGIN_CAPTURE = DowncallHandles.ofInt(C_LONG, C_INT);
        static final MethodHandle CU_STREAM_END_CAPTURE = DowncallHandles.ofInt(C_LONG, C_POINTER);
        static final MethodHandle CU_STREAM_IS_CAPTURING = DowncallHandles.ofInt(C_LONG, C_POINTER);
        static final MethodHandle CU_GRAPH_INSTANTIATE = DowncallHandles.ofInt(C_POINTER, C_LONG, C_LONG);
        static final MethodHandle CU_GRAPH_EXEC_UPDATE = DowncallHandles.ofInt(C_LONG, C_LONG, C_POINTER);
        static final MethodHandle CU_GRAPH_LAUNCH = DowncallHandles.ofInt(C_LONG, C_LONG);
        static final MethodHandle CU_GRAPH_EXEC_DESTROY = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CU_GRAPH_DESTROY = DowncallHandles.ofInt(C_LONG);

        private Handles() {
        }
    }

    /** Whether libcuda could be opened at all; false on a machine with no NVIDIA driver. */
    public static boolean isAvailable() {
        return LIBCUDA != null && CU_INIT != null;
    }

    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException e) {
            throw e;
        }
        if (t instanceof Error e) {
            throw e;
        }
        throw new IllegalStateException(t);
    }

    public static int cuInit(int flags) {
        try {
            return (int) Handles.CU_INIT.invokeExact(CU_INIT, flags);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuDriverGetVersion(MemorySegment driverVersion) {
        try {
            return (int) Handles.CU_DRIVER_GET_VERSION.invokeExact(CU_DRIVER_GET_VERSION, driverVersion);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuGetErrorName(int error, MemorySegment str) {
        try {
            return (int) Handles.CU_GET_ERROR_NAME.invokeExact(CU_GET_ERROR_NAME, error, str);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuGetErrorString(int error, MemorySegment str) {
        try {
            return (int) Handles.CU_GET_ERROR_STRING.invokeExact(CU_GET_ERROR_STRING, error, str);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuDeviceGet(MemorySegment device, int ordinal) {
        try {
            return (int) Handles.CU_DEVICE_GET.invokeExact(CU_DEVICE_GET, device, ordinal);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuDeviceGetCount(MemorySegment count) {
        try {
            return (int) Handles.CU_DEVICE_GET_COUNT.invokeExact(CU_DEVICE_GET_COUNT, count);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuDeviceGetName(MemorySegment name, int len, int device) {
        try {
            return (int) Handles.CU_DEVICE_GET_NAME.invokeExact(CU_DEVICE_GET_NAME, name, len, device);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuDeviceTotalMem(MemorySegment bytes, int device) {
        try {
            return (int) Handles.CU_DEVICE_TOTAL_MEM.invokeExact(CU_DEVICE_TOTAL_MEM, bytes, device);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuDeviceGetAttribute(MemorySegment value, int attribute, int device) {
        try {
            return (int) Handles.CU_DEVICE_GET_ATTRIBUTE.invokeExact(CU_DEVICE_GET_ATTRIBUTE, value, attribute, device);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuCtxSetCurrent(long context) {
        try {
            return (int) Handles.CU_CTX_SET_CURRENT.invokeExact(CU_CTX_SET_CURRENT, context);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuCtxSynchronize() {
        try {
            return (int) Handles.CU_CTX_SYNCHRONIZE.invokeExact(CU_CTX_SYNCHRONIZE);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuDevicePrimaryCtxRetain(MemorySegment context, int device) {
        try {
            return (int) Handles.CU_DEVICE_PRIMARY_CTX_RETAIN.invokeExact(CU_DEVICE_PRIMARY_CTX_RETAIN, context, device);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuDevicePrimaryCtxRelease(int device) {
        try {
            return (int) Handles.CU_DEVICE_PRIMARY_CTX_RELEASE.invokeExact(CU_DEVICE_PRIMARY_CTX_RELEASE, device);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuDevicePrimaryCtxSetFlags(int device, int flags) {
        try {
            return (int) Handles.CU_DEVICE_PRIMARY_CTX_SET_FLAGS.invokeExact(CU_DEVICE_PRIMARY_CTX_SET_FLAGS, device, flags);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuStreamCreate(MemorySegment stream, int flags) {
        try {
            return (int) Handles.CU_STREAM_CREATE.invokeExact(CU_STREAM_CREATE, stream, flags);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuStreamDestroy(long stream) {
        try {
            return (int) Handles.CU_STREAM_DESTROY.invokeExact(CU_STREAM_DESTROY, stream);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuStreamSynchronize(long stream) {
        try {
            return (int) Handles.CU_STREAM_SYNCHRONIZE.invokeExact(CU_STREAM_SYNCHRONIZE, stream);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuStreamWaitEvent(long stream, long event, int flags) {
        try {
            return (int) Handles.CU_STREAM_WAIT_EVENT.invokeExact(CU_STREAM_WAIT_EVENT, stream, event, flags);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuEventCreate(MemorySegment event, int flags) {
        try {
            return (int) Handles.CU_EVENT_CREATE.invokeExact(CU_EVENT_CREATE, event, flags);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuEventDestroy(long event) {
        try {
            return (int) Handles.CU_EVENT_DESTROY.invokeExact(CU_EVENT_DESTROY, event);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuEventRecord(long event, long stream) {
        try {
            return (int) Handles.CU_EVENT_RECORD.invokeExact(CU_EVENT_RECORD, event, stream);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuEventQuery(long event) {
        try {
            return (int) Handles.CU_EVENT_QUERY.invokeExact(CU_EVENT_QUERY, event);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuEventSynchronize(long event) {
        try {
            return (int) Handles.CU_EVENT_SYNCHRONIZE.invokeExact(CU_EVENT_SYNCHRONIZE, event);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuEventElapsedTime(MemorySegment milliseconds, long start, long end) {
        try {
            return (int) Handles.CU_EVENT_ELAPSED_TIME.invokeExact(CU_EVENT_ELAPSED_TIME, milliseconds, start, end);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuMemAlloc(MemorySegment devicePointer, long byteSize) {
        try {
            return (int) Handles.CU_MEM_ALLOC.invokeExact(CU_MEM_ALLOC, devicePointer, byteSize);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuMemFree(long devicePointer) {
        try {
            return (int) Handles.CU_MEM_FREE.invokeExact(CU_MEM_FREE, devicePointer);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuMemAllocHost(MemorySegment hostPointer, long byteSize) {
        try {
            return (int) Handles.CU_MEM_ALLOC_HOST.invokeExact(CU_MEM_ALLOC_HOST, hostPointer, byteSize);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuMemFreeHost(long hostPointer) {
        try {
            return (int) Handles.CU_MEM_FREE_HOST.invokeExact(CU_MEM_FREE_HOST, hostPointer);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuMemHostRegister(long hostPointer, long byteSize, int flags) {
        try {
            return (int) Handles.CU_MEM_HOST_REGISTER.invokeExact(CU_MEM_HOST_REGISTER, hostPointer, byteSize, flags);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuMemHostUnregister(long hostPointer) {
        try {
            return (int) Handles.CU_MEM_HOST_UNREGISTER.invokeExact(CU_MEM_HOST_UNREGISTER, hostPointer);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuMemcpyHtoDAsync(long destinationDevice, long sourceHost, long byteCount, long stream) {
        try {
            return (int) Handles.CU_MEMCPY_HTOD_ASYNC.invokeExact(CU_MEMCPY_HTOD_ASYNC, destinationDevice, sourceHost, byteCount, stream);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuMemcpyDtoHAsync(long destinationHost, long sourceDevice, long byteCount, long stream) {
        try {
            return (int) Handles.CU_MEMCPY_DTOH_ASYNC.invokeExact(CU_MEMCPY_DTOH_ASYNC, destinationHost, sourceDevice, byteCount, stream);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuMemcpyDtoD(long destinationDevice, long sourceDevice, long byteCount) {
        try {
            return (int) Handles.CU_MEMCPY_DTOD.invokeExact(CU_MEMCPY_DTOD, destinationDevice, sourceDevice, byteCount);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuMemsetD8(long destinationDevice, byte value, long count) {
        try {
            return (int) Handles.CU_MEMSET_D8.invokeExact(CU_MEMSET_D8, destinationDevice, value, count);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuModuleLoadDataEx(MemorySegment module, MemorySegment image, int numOptions, MemorySegment options, MemorySegment optionValues) {
        try {
            return (int) Handles.CU_MODULE_LOAD_DATA_EX.invokeExact(CU_MODULE_LOAD_DATA_EX, module, image, numOptions, options, optionValues);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuLinkCreate(int numOptions, MemorySegment options, MemorySegment optionValues, MemorySegment stateOut) {
        try {
            return (int) Handles.CU_LINK_CREATE.invokeExact(CU_LINK_CREATE, numOptions, options, optionValues, stateOut);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuLinkAddData(long state, int type, MemorySegment data, long size, MemorySegment name, int numOptions, MemorySegment options, MemorySegment optionValues) {
        try {
            return (int) Handles.CU_LINK_ADD_DATA.invokeExact(CU_LINK_ADD_DATA, state, type, data, size, name, numOptions, options, optionValues);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuLinkAddFile(long state, int type, MemorySegment path, int numOptions, MemorySegment options, MemorySegment optionValues) {
        try {
            return (int) Handles.CU_LINK_ADD_FILE.invokeExact(CU_LINK_ADD_FILE, state, type, path, numOptions, options, optionValues);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuLinkComplete(long state, MemorySegment cubinOut, MemorySegment sizeOut) {
        try {
            return (int) Handles.CU_LINK_COMPLETE.invokeExact(CU_LINK_COMPLETE, state, cubinOut, sizeOut);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuLinkDestroy(long state) {
        try {
            return (int) Handles.CU_LINK_DESTROY.invokeExact(CU_LINK_DESTROY, state);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuCtxSetLimit(int limit, long value) {
        try {
            return (int) Handles.CU_CTX_SET_LIMIT.invokeExact(CU_CTX_SET_LIMIT, limit, value);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuModuleGetFunction(MemorySegment function, long module, MemorySegment name) {
        try {
            return (int) Handles.CU_MODULE_GET_FUNCTION.invokeExact(CU_MODULE_GET_FUNCTION, function, module, name);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuModuleUnload(long module) {
        try {
            return (int) Handles.CU_MODULE_UNLOAD.invokeExact(CU_MODULE_UNLOAD, module);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuLaunchKernel(long function, int gridDimX, int gridDimY, int gridDimZ, int blockDimX, int blockDimY, int blockDimZ, int sharedMemBytes, long stream, MemorySegment kernelParams,
            MemorySegment extra) {
        try {
            return (int) Handles.CU_LAUNCH_KERNEL.invokeExact(CU_LAUNCH_KERNEL, function, gridDimX, gridDimY, gridDimZ, blockDimX, blockDimY, blockDimZ, sharedMemBytes, stream, kernelParams, extra);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuOccupancyMaxPotentialBlockSize(MemorySegment minGridSize, MemorySegment blockSize, long function, long blockSizeToDynamicSMemSize, long dynamicSMemSize, int blockSizeLimit) {
        try {
            return (int) Handles.CU_OCCUPANCY_MAX_POTENTIAL_BLOCK_SIZE.invokeExact(CU_OCCUPANCY_MAX_POTENTIAL_BLOCK_SIZE, minGridSize, blockSize, function, blockSizeToDynamicSMemSize,
                    dynamicSMemSize, blockSizeLimit);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuFuncSetAttribute(long function, int attribute, int value) {
        try {
            return (int) Handles.CU_FUNC_SET_ATTRIBUTE.invokeExact(CU_FUNC_SET_ATTRIBUTE, function, attribute, value);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuFuncGetAttribute(MemorySegment value, int attribute, long function) {
        try {
            return (int) Handles.CU_FUNC_GET_ATTRIBUTE.invokeExact(CU_FUNC_GET_ATTRIBUTE, value, attribute, function);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuStreamBeginCapture(long stream, int mode) {
        if (CU_STREAM_BEGIN_CAPTURE == null) {
            return CUDA_ERROR_NOT_SUPPORTED;
        }
        try {
            return (int) Handles.CU_STREAM_BEGIN_CAPTURE.invokeExact(CU_STREAM_BEGIN_CAPTURE, stream, mode);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuStreamEndCapture(long stream, MemorySegment graph) {
        if (CU_STREAM_END_CAPTURE == null) {
            return CUDA_ERROR_NOT_SUPPORTED;
        }
        try {
            return (int) Handles.CU_STREAM_END_CAPTURE.invokeExact(CU_STREAM_END_CAPTURE, stream, graph);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuStreamIsCapturing(long stream, MemorySegment captureStatus) {
        if (CU_STREAM_IS_CAPTURING == null) {
            return CUDA_ERROR_NOT_SUPPORTED;
        }
        try {
            return (int) Handles.CU_STREAM_IS_CAPTURING.invokeExact(CU_STREAM_IS_CAPTURING, stream, captureStatus);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuGraphInstantiateWithFlags(MemorySegment graphExec, long graph, long flags) {
        if (CU_GRAPH_INSTANTIATE == null) {
            return CUDA_ERROR_NOT_SUPPORTED;
        }
        try {
            return (int) Handles.CU_GRAPH_INSTANTIATE.invokeExact(CU_GRAPH_INSTANTIATE, graphExec, graph, flags);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuGraphExecUpdate(long graphExec, long graph, MemorySegment resultInfo) {
        if (CU_GRAPH_EXEC_UPDATE == null) {
            return CUDA_ERROR_NOT_SUPPORTED;
        }
        try {
            return (int) Handles.CU_GRAPH_EXEC_UPDATE.invokeExact(CU_GRAPH_EXEC_UPDATE, graphExec, graph, resultInfo);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuGraphLaunch(long graphExec, long stream) {
        if (CU_GRAPH_LAUNCH == null) {
            return CUDA_ERROR_NOT_SUPPORTED;
        }
        try {
            return (int) Handles.CU_GRAPH_LAUNCH.invokeExact(CU_GRAPH_LAUNCH, graphExec, stream);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuGraphExecDestroy(long graphExec) {
        if (CU_GRAPH_EXEC_DESTROY == null) {
            return CUDA_ERROR_NOT_SUPPORTED;
        }
        try {
            return (int) Handles.CU_GRAPH_EXEC_DESTROY.invokeExact(CU_GRAPH_EXEC_DESTROY, graphExec);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int cuGraphDestroy(long graph) {
        if (CU_GRAPH_DESTROY == null) {
            return CUDA_ERROR_NOT_SUPPORTED;
        }
        try {
            return (int) Handles.CU_GRAPH_DESTROY.invokeExact(CU_GRAPH_DESTROY, graph);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** The {@code CUDA_ERROR_*} name for a CUresult, or the bare number when the driver has none. */
    public static String errorName(int result) {
        try (var arena = Arena.ofConfined()) {
            var out = FFMSupport.allocatePointer(arena);
            if (cuGetErrorName(result, out) != CUDA_SUCCESS) {
                return Integer.toString(result);
            }
            var name = FFMSupport.readCString(out.get(C_POINTER, 0));
            return name == null ? Integer.toString(result) : name;
        }
    }

    /**
     * The message a failed driver call is reported with: the call that failed, the
     * {@code CUDA_ERROR_*} name and numeric CUresult, and the driver's own description of it.
     */
    public static String describe(String call, int result) {
        var message = new StringBuilder(call).append(" failed: ").append(errorName(result)).append(" (").append(result).append(")");
        var text = errorString(result);
        if (text != null) {
            message.append(" - ").append(text);
        }
        return message.toString();
    }

    /** The human-readable description for a CUresult, or {@code null} when the driver has none. */
    public static String errorString(int result) {
        try (var arena = Arena.ofConfined()) {
            var out = FFMSupport.allocatePointer(arena);
            if (cuGetErrorString(result, out) != CUDA_SUCCESS) {
                return null;
            }
            return FFMSupport.readCString(out.get(C_POINTER, 0));
        }
    }
}
