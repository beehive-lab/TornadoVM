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
package uk.ac.manchester.tornado.drivers.opencl.ffm;

import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_INT;
import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_LONG;
import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_POINTER;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.findSymbol;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import uk.ac.manchester.tornado.runtime.ffm.DowncallHandles;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * Panama bindings for the OpenCL entry points the backend uses, replacing the hand-written
 * {@code libtornado-opencl} JNI library that used to sit between the Java layer and the ICD.
 *
 * <p>
 * Unlike the CUDA backend, whose JNI layer had to emulate OpenCL semantics on top of the CUDA
 * driver API, this is a straight binding: the Java layer already speaks OpenCL, so each method here
 * is the C function with the same name and shape. Handles ({@code cl_platform_id},
 * {@code cl_device_id}, {@code cl_context}, {@code cl_command_queue}, {@code cl_mem},
 * {@code cl_program}, {@code cl_kernel}, {@code cl_event}) are already carried as {@code long} by
 * the Java layer and are bound as {@code JAVA_LONG}; on every ABI Panama supports a pointer and a
 * 64-bit integer are passed in the same register class. Genuine memory arguments -- out parameters,
 * host buffers, work-size and event vectors -- are bound as {@code ADDRESS}, so Panama keeps the
 * owning arena alive across the call.
 *
 * <p>
 * The ICD loader exports one stable, unversioned symbol per entry point, so unlike the CUDA driver
 * API there are no versioned symbol aliases to pick between here.
 */
public final class OpenCLAPI {

    /** {@code CL_SUCCESS}. */
    public static final int CL_SUCCESS = 0;
    /** {@code CL_TRUE} / {@code CL_FALSE}, the {@code cl_bool} values. */
    public static final int CL_TRUE = 1;
    public static final int CL_FALSE = 0;
    /** {@code CL_CONTEXT_PLATFORM}, the context property naming the platform to create on. */
    public static final long CL_CONTEXT_PLATFORM = 0x1084L;

    private static final SymbolLookup LIBOPENCL = FFMSupport.loadLibrary("libOpenCL.so.1", "libOpenCL.so", "OpenCL.dll", "/System/Library/Frameworks/OpenCL.framework/OpenCL", "libOpenCL.dylib");

    private static final MemorySegment CL_GET_PLATFORM_IDS;
    private static final MemorySegment CL_GET_PLATFORM_INFO;
    private static final MemorySegment CL_GET_DEVICE_IDS;
    private static final MemorySegment CL_GET_DEVICE_INFO;

    private static final MemorySegment CL_CREATE_CONTEXT;
    private static final MemorySegment CL_RELEASE_CONTEXT;
    private static final MemorySegment CL_GET_CONTEXT_INFO;

    private static final MemorySegment CL_CREATE_COMMAND_QUEUE;
    private static final MemorySegment CL_RELEASE_COMMAND_QUEUE;
    private static final MemorySegment CL_GET_COMMAND_QUEUE_INFO;
    private static final MemorySegment CL_FLUSH;
    private static final MemorySegment CL_FINISH;

    private static final MemorySegment CL_CREATE_BUFFER;
    private static final MemorySegment CL_CREATE_SUB_BUFFER;
    private static final MemorySegment CL_RELEASE_MEM_OBJECT;

    private static final MemorySegment CL_CREATE_PROGRAM_WITH_SOURCE;
    private static final MemorySegment CL_CREATE_PROGRAM_WITH_BINARY;
    private static final MemorySegment CL_CREATE_PROGRAM_WITH_IL;
    private static final MemorySegment CL_BUILD_PROGRAM;
    private static final MemorySegment CL_RELEASE_PROGRAM;
    private static final MemorySegment CL_GET_PROGRAM_INFO;
    private static final MemorySegment CL_GET_PROGRAM_BUILD_INFO;

    private static final MemorySegment CL_CREATE_KERNEL;
    private static final MemorySegment CL_RELEASE_KERNEL;
    private static final MemorySegment CL_SET_KERNEL_ARG;
    private static final MemorySegment CL_GET_KERNEL_INFO;

    private static final MemorySegment CL_ENQUEUE_ND_RANGE_KERNEL;
    private static final MemorySegment CL_ENQUEUE_READ_BUFFER;
    private static final MemorySegment CL_ENQUEUE_WRITE_BUFFER;
    private static final MemorySegment CL_ENQUEUE_MAP_BUFFER;
    private static final MemorySegment CL_ENQUEUE_UNMAP_MEM_OBJECT;
    private static final MemorySegment CL_ENQUEUE_MARKER_WITH_WAIT_LIST;
    private static final MemorySegment CL_ENQUEUE_BARRIER_WITH_WAIT_LIST;

    private static final MemorySegment CL_ENQUEUE_WAIT_FOR_EVENTS;
    private static final MemorySegment CL_WAIT_FOR_EVENTS;
    private static final MemorySegment CL_GET_EVENT_INFO;
    private static final MemorySegment CL_GET_EVENT_PROFILING_INFO;
    private static final MemorySegment CL_RELEASE_EVENT;

    static {
        if (LIBOPENCL == null) {
            CL_GET_PLATFORM_IDS = null;
            CL_GET_PLATFORM_INFO = null;
            CL_GET_DEVICE_IDS = null;
            CL_GET_DEVICE_INFO = null;
            CL_CREATE_CONTEXT = null;
            CL_RELEASE_CONTEXT = null;
            CL_GET_CONTEXT_INFO = null;
            CL_CREATE_COMMAND_QUEUE = null;
            CL_RELEASE_COMMAND_QUEUE = null;
            CL_GET_COMMAND_QUEUE_INFO = null;
            CL_FLUSH = null;
            CL_FINISH = null;
            CL_CREATE_BUFFER = null;
            CL_CREATE_SUB_BUFFER = null;
            CL_RELEASE_MEM_OBJECT = null;
            CL_CREATE_PROGRAM_WITH_SOURCE = null;
            CL_CREATE_PROGRAM_WITH_BINARY = null;
            CL_CREATE_PROGRAM_WITH_IL = null;
            CL_BUILD_PROGRAM = null;
            CL_RELEASE_PROGRAM = null;
            CL_GET_PROGRAM_INFO = null;
            CL_GET_PROGRAM_BUILD_INFO = null;
            CL_CREATE_KERNEL = null;
            CL_RELEASE_KERNEL = null;
            CL_SET_KERNEL_ARG = null;
            CL_GET_KERNEL_INFO = null;
            CL_ENQUEUE_ND_RANGE_KERNEL = null;
            CL_ENQUEUE_READ_BUFFER = null;
            CL_ENQUEUE_WRITE_BUFFER = null;
            CL_ENQUEUE_MAP_BUFFER = null;
            CL_ENQUEUE_UNMAP_MEM_OBJECT = null;
            CL_ENQUEUE_MARKER_WITH_WAIT_LIST = null;
            CL_ENQUEUE_BARRIER_WITH_WAIT_LIST = null;
            CL_ENQUEUE_WAIT_FOR_EVENTS = null;
            CL_WAIT_FOR_EVENTS = null;
            CL_GET_EVENT_INFO = null;
            CL_GET_EVENT_PROFILING_INFO = null;
            CL_RELEASE_EVENT = null;
        } else {
            CL_GET_PLATFORM_IDS = findSymbol(LIBOPENCL, "clGetPlatformIDs");
            CL_GET_PLATFORM_INFO = findSymbol(LIBOPENCL, "clGetPlatformInfo");
            CL_GET_DEVICE_IDS = findSymbol(LIBOPENCL, "clGetDeviceIDs");
            CL_GET_DEVICE_INFO = findSymbol(LIBOPENCL, "clGetDeviceInfo");

            CL_CREATE_CONTEXT = findSymbol(LIBOPENCL, "clCreateContext");
            CL_RELEASE_CONTEXT = findSymbol(LIBOPENCL, "clReleaseContext");
            CL_GET_CONTEXT_INFO = findSymbol(LIBOPENCL, "clGetContextInfo");

            // Deprecated in OpenCL 2.0 in favour of clCreateCommandQueueWithProperties, but every
            // ICD still exports it and it is the one that takes the property bitfield the Java
            // layer already carries.
            CL_CREATE_COMMAND_QUEUE = findSymbol(LIBOPENCL, "clCreateCommandQueue");
            CL_RELEASE_COMMAND_QUEUE = findSymbol(LIBOPENCL, "clReleaseCommandQueue");
            CL_GET_COMMAND_QUEUE_INFO = findSymbol(LIBOPENCL, "clGetCommandQueueInfo");
            CL_FLUSH = findSymbol(LIBOPENCL, "clFlush");
            CL_FINISH = findSymbol(LIBOPENCL, "clFinish");

            CL_CREATE_BUFFER = findSymbol(LIBOPENCL, "clCreateBuffer");
            CL_CREATE_SUB_BUFFER = findSymbol(LIBOPENCL, "clCreateSubBuffer");
            CL_RELEASE_MEM_OBJECT = findSymbol(LIBOPENCL, "clReleaseMemObject");

            CL_CREATE_PROGRAM_WITH_SOURCE = findSymbol(LIBOPENCL, "clCreateProgramWithSource");
            CL_CREATE_PROGRAM_WITH_BINARY = findSymbol(LIBOPENCL, "clCreateProgramWithBinary");
            // OpenCL 2.1; absent on 1.2 ICDs, where SPIR-V ingestion is simply unsupported.
            CL_CREATE_PROGRAM_WITH_IL = findSymbol(LIBOPENCL, "clCreateProgramWithIL");
            CL_BUILD_PROGRAM = findSymbol(LIBOPENCL, "clBuildProgram");
            CL_RELEASE_PROGRAM = findSymbol(LIBOPENCL, "clReleaseProgram");
            CL_GET_PROGRAM_INFO = findSymbol(LIBOPENCL, "clGetProgramInfo");
            CL_GET_PROGRAM_BUILD_INFO = findSymbol(LIBOPENCL, "clGetProgramBuildInfo");

            CL_CREATE_KERNEL = findSymbol(LIBOPENCL, "clCreateKernel");
            CL_RELEASE_KERNEL = findSymbol(LIBOPENCL, "clReleaseKernel");
            CL_SET_KERNEL_ARG = findSymbol(LIBOPENCL, "clSetKernelArg");
            CL_GET_KERNEL_INFO = findSymbol(LIBOPENCL, "clGetKernelInfo");

            CL_ENQUEUE_ND_RANGE_KERNEL = findSymbol(LIBOPENCL, "clEnqueueNDRangeKernel");
            CL_ENQUEUE_READ_BUFFER = findSymbol(LIBOPENCL, "clEnqueueReadBuffer");
            CL_ENQUEUE_WRITE_BUFFER = findSymbol(LIBOPENCL, "clEnqueueWriteBuffer");
            CL_ENQUEUE_MAP_BUFFER = findSymbol(LIBOPENCL, "clEnqueueMapBuffer");
            CL_ENQUEUE_UNMAP_MEM_OBJECT = findSymbol(LIBOPENCL, "clEnqueueUnmapMemObject");
            CL_ENQUEUE_MARKER_WITH_WAIT_LIST = findSymbol(LIBOPENCL, "clEnqueueMarkerWithWaitList");
            CL_ENQUEUE_BARRIER_WITH_WAIT_LIST = findSymbol(LIBOPENCL, "clEnqueueBarrierWithWaitList");

            // OpenCL 1.1, removed from the 1.2 headers but still exported by most ICDs. When it is
            // missing the caller places a barrier on the same wait list instead, which orders the
            // queue the same way.
            CL_ENQUEUE_WAIT_FOR_EVENTS = findSymbol(LIBOPENCL, "clEnqueueWaitForEvents");
            CL_WAIT_FOR_EVENTS = findSymbol(LIBOPENCL, "clWaitForEvents");
            CL_GET_EVENT_INFO = findSymbol(LIBOPENCL, "clGetEventInfo");
            CL_GET_EVENT_PROFILING_INFO = findSymbol(LIBOPENCL, "clGetEventProfilingInfo");
            CL_RELEASE_EVENT = findSymbol(LIBOPENCL, "clReleaseEvent");
        }
    }

    private OpenCLAPI() {
    }

    /**
     * The handles of the functions above, which take the address as their first argument. Initialised
     * when a native image is built, so nothing here may depend on the machine it runs on; see
     * {@link DowncallHandles}.
     */
    private static final class Handles {
        static final MethodHandle CL_GET_PLATFORM_IDS = DowncallHandles.ofInt(C_INT, C_POINTER, C_POINTER);
        static final MethodHandle CL_GET_PLATFORM_INFO = DowncallHandles.ofInt(C_LONG, C_INT, C_LONG, C_POINTER, C_POINTER);
        static final MethodHandle CL_GET_DEVICE_IDS = DowncallHandles.ofInt(C_LONG, C_LONG, C_INT, C_POINTER, C_POINTER);
        static final MethodHandle CL_GET_DEVICE_INFO = DowncallHandles.ofInt(C_LONG, C_INT, C_LONG, C_POINTER, C_POINTER);
        static final MethodHandle CL_CREATE_CONTEXT = DowncallHandles.of(FunctionDescriptor.of(C_POINTER, C_POINTER, C_INT, C_POINTER, C_POINTER, C_POINTER, C_POINTER));
        static final MethodHandle CL_RELEASE_CONTEXT = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CL_GET_CONTEXT_INFO = DowncallHandles.ofInt(C_LONG, C_INT, C_LONG, C_POINTER, C_POINTER);
        static final MethodHandle CL_CREATE_COMMAND_QUEUE = DowncallHandles.of(FunctionDescriptor.of(C_POINTER, C_LONG, C_LONG, C_LONG, C_POINTER));
        static final MethodHandle CL_RELEASE_COMMAND_QUEUE = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CL_GET_COMMAND_QUEUE_INFO = DowncallHandles.ofInt(C_LONG, C_INT, C_LONG, C_POINTER, C_POINTER);
        static final MethodHandle CL_FLUSH = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CL_FINISH = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CL_CREATE_BUFFER = DowncallHandles.of(FunctionDescriptor.of(C_POINTER, C_LONG, C_LONG, C_LONG, C_LONG, C_POINTER));
        static final MethodHandle CL_CREATE_SUB_BUFFER = DowncallHandles.of(FunctionDescriptor.of(C_POINTER, C_LONG, C_LONG, C_INT, C_POINTER, C_POINTER));
        static final MethodHandle CL_RELEASE_MEM_OBJECT = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CL_CREATE_PROGRAM_WITH_SOURCE = DowncallHandles.of(FunctionDescriptor.of(C_POINTER, C_LONG, C_INT, C_POINTER, C_POINTER, C_POINTER));
        static final MethodHandle CL_CREATE_PROGRAM_WITH_BINARY = DowncallHandles.of(FunctionDescriptor.of(C_POINTER, C_LONG, C_INT, C_POINTER, C_POINTER, C_POINTER, C_POINTER, C_POINTER));
        static final MethodHandle CL_CREATE_PROGRAM_WITH_IL = DowncallHandles.of(FunctionDescriptor.of(C_POINTER, C_LONG, C_POINTER, C_LONG, C_POINTER));
        static final MethodHandle CL_BUILD_PROGRAM = DowncallHandles.ofInt(C_LONG, C_INT, C_POINTER, C_POINTER, C_POINTER, C_POINTER);
        static final MethodHandle CL_RELEASE_PROGRAM = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CL_GET_PROGRAM_INFO = DowncallHandles.ofInt(C_LONG, C_INT, C_LONG, C_POINTER, C_POINTER);
        static final MethodHandle CL_GET_PROGRAM_BUILD_INFO = DowncallHandles.ofInt(C_LONG, C_LONG, C_INT, C_LONG, C_POINTER, C_POINTER);
        static final MethodHandle CL_CREATE_KERNEL = DowncallHandles.of(FunctionDescriptor.of(C_POINTER, C_LONG, C_POINTER, C_POINTER));
        static final MethodHandle CL_RELEASE_KERNEL = DowncallHandles.ofInt(C_LONG);
        static final MethodHandle CL_SET_KERNEL_ARG = DowncallHandles.ofInt(C_LONG, C_INT, C_LONG, C_POINTER);
        static final MethodHandle CL_GET_KERNEL_INFO = DowncallHandles.ofInt(C_LONG, C_INT, C_LONG, C_POINTER, C_POINTER);
        static final MethodHandle CL_ENQUEUE_ND_RANGE_KERNEL = DowncallHandles.ofInt(C_LONG, C_LONG, C_INT, C_POINTER, C_POINTER, C_POINTER, C_INT, C_POINTER, C_POINTER);
        static final MethodHandle CL_ENQUEUE_READ_BUFFER = DowncallHandles.ofInt(C_LONG, C_LONG, C_INT, C_LONG, C_LONG, C_LONG, C_INT, C_POINTER, C_POINTER);
        static final MethodHandle CL_ENQUEUE_WRITE_BUFFER = DowncallHandles.ofInt(C_LONG, C_LONG, C_INT, C_LONG, C_LONG, C_LONG, C_INT, C_POINTER, C_POINTER);
        static final MethodHandle CL_ENQUEUE_MAP_BUFFER = DowncallHandles.of(FunctionDescriptor.of(C_POINTER, C_LONG, C_LONG, C_INT, C_LONG, C_LONG, C_LONG, C_INT, C_POINTER, C_POINTER, C_POINTER));
        static final MethodHandle CL_ENQUEUE_UNMAP_MEM_OBJECT = DowncallHandles.ofInt(C_LONG, C_LONG, C_LONG, C_INT, C_POINTER, C_POINTER);
        static final MethodHandle CL_ENQUEUE_MARKER_WITH_WAIT_LIST = DowncallHandles.ofInt(C_LONG, C_INT, C_POINTER, C_POINTER);
        static final MethodHandle CL_ENQUEUE_BARRIER_WITH_WAIT_LIST = DowncallHandles.ofInt(C_LONG, C_INT, C_POINTER, C_POINTER);
        static final MethodHandle CL_ENQUEUE_WAIT_FOR_EVENTS = DowncallHandles.ofInt(C_LONG, C_INT, C_POINTER);
        static final MethodHandle CL_WAIT_FOR_EVENTS = DowncallHandles.ofInt(C_INT, C_POINTER);
        static final MethodHandle CL_GET_EVENT_INFO = DowncallHandles.ofInt(C_LONG, C_INT, C_LONG, C_POINTER, C_POINTER);
        static final MethodHandle CL_GET_EVENT_PROFILING_INFO = DowncallHandles.ofInt(C_LONG, C_INT, C_LONG, C_POINTER, C_POINTER);
        static final MethodHandle CL_RELEASE_EVENT = DowncallHandles.ofInt(C_LONG);

        private Handles() {
        }
    }

    /** Whether an OpenCL ICD loader could be opened at all. */
    public static boolean isAvailable() {
        return LIBOPENCL != null && CL_GET_PLATFORM_IDS != null;
    }

    /** SPIR-V ingestion needs OpenCL 2.1; 1.2 ICDs do not export it. */
    public static boolean hasCreateProgramWithIL() {
        return CL_CREATE_PROGRAM_WITH_IL != null;
    }

    /**
     * The context error callback, held for the life of the VM because OpenCL keeps the pointer for
     * as long as the context lives. Asynchronous OpenCL errors -- the ones that surface after the
     * call that caused them has already returned -- arrive here and nowhere else, so without it
     * they are silently lost.
     */
    private static final class ContextNotify {

        private static final MemorySegment STUB = createStub();

        private static MemorySegment createStub() {
            try {
                var handle = MethodHandles.lookup().findStatic(ContextNotify.class, "onError",
                        MethodType.methodType(void.class, MemorySegment.class, MemorySegment.class, long.class, MemorySegment.class));
                return FFMSupport.upcallStub(handle, FunctionDescriptor.ofVoid(C_POINTER, C_POINTER, C_LONG, C_POINTER), FFMSupport.GLOBAL);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private static void onError(MemorySegment errorInfo, MemorySegment privateInfo, long privateInfoSize, MemorySegment userData) {
            // An exception thrown out of an upcall crashes the caller, which here is the OpenCL
            // driver reporting a problem; report and return instead.
            try {
                System.out.println("[TornadoVM-OpenCL] asynchronous error: " + FFMSupport.readCString(errorInfo));
            } catch (RuntimeException e) {
                System.out.println("[TornadoVM-OpenCL] asynchronous error (details unavailable)");
            }
        }
    }

    /** The {@code pfn_notify} callback to hand to {@code clCreateContext}. */
    public static MemorySegment contextNotifyCallback() {
        return ContextNotify.STUB;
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

    public static int clGetPlatformIDs(int numEntries, MemorySegment platforms, MemorySegment numPlatforms) {
        try {
            return (int) Handles.CL_GET_PLATFORM_IDS.invokeExact(CL_GET_PLATFORM_IDS, numEntries, platforms, numPlatforms);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clGetPlatformInfo(long platform, int paramName, long paramValueSize, MemorySegment paramValue, MemorySegment paramValueSizeRet) {
        try {
            return (int) Handles.CL_GET_PLATFORM_INFO.invokeExact(CL_GET_PLATFORM_INFO, platform, paramName, paramValueSize, paramValue, paramValueSizeRet);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clGetDeviceIDs(long platform, long deviceType, int numEntries, MemorySegment devices, MemorySegment numDevices) {
        try {
            return (int) Handles.CL_GET_DEVICE_IDS.invokeExact(CL_GET_DEVICE_IDS, platform, deviceType, numEntries, devices, numDevices);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clGetDeviceInfo(long device, int paramName, long paramValueSize, MemorySegment paramValue, MemorySegment paramValueSizeRet) {
        try {
            return (int) Handles.CL_GET_DEVICE_INFO.invokeExact(CL_GET_DEVICE_INFO, device, paramName, paramValueSize, paramValue, paramValueSizeRet);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static long clCreateContext(MemorySegment properties, int numDevices, MemorySegment devices, MemorySegment callback, MemorySegment userData, MemorySegment errcodeRet) {
        try {
            var context = (MemorySegment) Handles.CL_CREATE_CONTEXT.invokeExact(CL_CREATE_CONTEXT, properties, numDevices, devices, callback, userData, errcodeRet);
            return context.address();
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clReleaseContext(long context) {
        try {
            return (int) Handles.CL_RELEASE_CONTEXT.invokeExact(CL_RELEASE_CONTEXT, context);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clGetContextInfo(long context, int paramName, long paramValueSize, MemorySegment paramValue, MemorySegment paramValueSizeRet) {
        try {
            return (int) Handles.CL_GET_CONTEXT_INFO.invokeExact(CL_GET_CONTEXT_INFO, context, paramName, paramValueSize, paramValue, paramValueSizeRet);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static long clCreateCommandQueue(long context, long device, long properties, MemorySegment errcodeRet) {
        try {
            var queue = (MemorySegment) Handles.CL_CREATE_COMMAND_QUEUE.invokeExact(CL_CREATE_COMMAND_QUEUE, context, device, properties, errcodeRet);
            return queue.address();
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clReleaseCommandQueue(long queue) {
        try {
            return (int) Handles.CL_RELEASE_COMMAND_QUEUE.invokeExact(CL_RELEASE_COMMAND_QUEUE, queue);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clGetCommandQueueInfo(long queue, int paramName, long paramValueSize, MemorySegment paramValue, MemorySegment paramValueSizeRet) {
        try {
            return (int) Handles.CL_GET_COMMAND_QUEUE_INFO.invokeExact(CL_GET_COMMAND_QUEUE_INFO, queue, paramName, paramValueSize, paramValue, paramValueSizeRet);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clFlush(long queue) {
        try {
            return (int) Handles.CL_FLUSH.invokeExact(CL_FLUSH, queue);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clFinish(long queue) {
        try {
            return (int) Handles.CL_FINISH.invokeExact(CL_FINISH, queue);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static long clCreateBuffer(long context, long flags, long size, long hostPointer, MemorySegment errcodeRet) {
        try {
            var buffer = (MemorySegment) Handles.CL_CREATE_BUFFER.invokeExact(CL_CREATE_BUFFER, context, flags, size, hostPointer, errcodeRet);
            return buffer.address();
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static long clCreateSubBuffer(long buffer, long flags, int createType, MemorySegment createInfo, MemorySegment errcodeRet) {
        try {
            var subBuffer = (MemorySegment) Handles.CL_CREATE_SUB_BUFFER.invokeExact(CL_CREATE_SUB_BUFFER, buffer, flags, createType, createInfo, errcodeRet);
            return subBuffer.address();
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clReleaseMemObject(long memory) {
        try {
            return (int) Handles.CL_RELEASE_MEM_OBJECT.invokeExact(CL_RELEASE_MEM_OBJECT, memory);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static long clCreateProgramWithSource(long context, int count, MemorySegment strings, MemorySegment lengths, MemorySegment errcodeRet) {
        try {
            var program = (MemorySegment) Handles.CL_CREATE_PROGRAM_WITH_SOURCE.invokeExact(CL_CREATE_PROGRAM_WITH_SOURCE, context, count, strings, lengths, errcodeRet);
            return program.address();
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static long clCreateProgramWithBinary(long context, int numDevices, MemorySegment devices, MemorySegment lengths, MemorySegment binaries, MemorySegment binaryStatus,
            MemorySegment errcodeRet) {
        try {
            var program = (MemorySegment) Handles.CL_CREATE_PROGRAM_WITH_BINARY.invokeExact(CL_CREATE_PROGRAM_WITH_BINARY, context, numDevices, devices, lengths, binaries, binaryStatus, errcodeRet);
            return program.address();
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static long clCreateProgramWithIL(long context, MemorySegment il, long length, MemorySegment errcodeRet) {
        if (CL_CREATE_PROGRAM_WITH_IL == null) {
            return 0;
        }
        try {
            var program = (MemorySegment) Handles.CL_CREATE_PROGRAM_WITH_IL.invokeExact(CL_CREATE_PROGRAM_WITH_IL, context, il, length, errcodeRet);
            return program.address();
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clBuildProgram(long program, int numDevices, MemorySegment devices, MemorySegment options, MemorySegment callback, MemorySegment userData) {
        try {
            return (int) Handles.CL_BUILD_PROGRAM.invokeExact(CL_BUILD_PROGRAM, program, numDevices, devices, options, callback, userData);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clReleaseProgram(long program) {
        try {
            return (int) Handles.CL_RELEASE_PROGRAM.invokeExact(CL_RELEASE_PROGRAM, program);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clGetProgramInfo(long program, int paramName, long paramValueSize, MemorySegment paramValue, MemorySegment paramValueSizeRet) {
        try {
            return (int) Handles.CL_GET_PROGRAM_INFO.invokeExact(CL_GET_PROGRAM_INFO, program, paramName, paramValueSize, paramValue, paramValueSizeRet);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clGetProgramBuildInfo(long program, long device, int paramName, long paramValueSize, MemorySegment paramValue, MemorySegment paramValueSizeRet) {
        try {
            return (int) Handles.CL_GET_PROGRAM_BUILD_INFO.invokeExact(CL_GET_PROGRAM_BUILD_INFO, program, device, paramName, paramValueSize, paramValue, paramValueSizeRet);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static long clCreateKernel(long program, MemorySegment kernelName, MemorySegment errcodeRet) {
        try {
            var kernel = (MemorySegment) Handles.CL_CREATE_KERNEL.invokeExact(CL_CREATE_KERNEL, program, kernelName, errcodeRet);
            return kernel.address();
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clReleaseKernel(long kernel) {
        try {
            return (int) Handles.CL_RELEASE_KERNEL.invokeExact(CL_RELEASE_KERNEL, kernel);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clSetKernelArg(long kernel, int index, long size, MemorySegment value) {
        try {
            return (int) Handles.CL_SET_KERNEL_ARG.invokeExact(CL_SET_KERNEL_ARG, kernel, index, size, value);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clGetKernelInfo(long kernel, int paramName, long paramValueSize, MemorySegment paramValue, MemorySegment paramValueSizeRet) {
        try {
            return (int) Handles.CL_GET_KERNEL_INFO.invokeExact(CL_GET_KERNEL_INFO, kernel, paramName, paramValueSize, paramValue, paramValueSizeRet);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clEnqueueNDRangeKernel(long queue, long kernel, int workDim, MemorySegment globalWorkOffset, MemorySegment globalWorkSize, MemorySegment localWorkSize, int numEventsInWaitList,
            MemorySegment eventWaitList, MemorySegment event) {
        try {
            return (int) Handles.CL_ENQUEUE_ND_RANGE_KERNEL.invokeExact(CL_ENQUEUE_ND_RANGE_KERNEL, queue, kernel, workDim, globalWorkOffset, globalWorkSize, localWorkSize,
                    numEventsInWaitList, eventWaitList, event);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clEnqueueReadBuffer(long queue, long buffer, int blocking, long offset, long size, long pointer, int numEventsInWaitList, MemorySegment eventWaitList, MemorySegment event) {
        try {
            return (int) Handles.CL_ENQUEUE_READ_BUFFER.invokeExact(CL_ENQUEUE_READ_BUFFER, queue, buffer, blocking, offset, size, pointer, numEventsInWaitList, eventWaitList, event);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clEnqueueWriteBuffer(long queue, long buffer, int blocking, long offset, long size, long pointer, int numEventsInWaitList, MemorySegment eventWaitList, MemorySegment event) {
        try {
            return (int) Handles.CL_ENQUEUE_WRITE_BUFFER.invokeExact(CL_ENQUEUE_WRITE_BUFFER, queue, buffer, blocking, offset, size, pointer, numEventsInWaitList, eventWaitList, event);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static long clEnqueueMapBuffer(long queue, long buffer, int blocking, long mapFlags, long offset, long size, int numEventsInWaitList, MemorySegment eventWaitList, MemorySegment event,
            MemorySegment errcodeRet) {
        try {
            var mapped = (MemorySegment) Handles.CL_ENQUEUE_MAP_BUFFER.invokeExact(CL_ENQUEUE_MAP_BUFFER, queue, buffer, blocking, mapFlags, offset, size, numEventsInWaitList,
                    eventWaitList, event, errcodeRet);
            return mapped.address();
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clEnqueueUnmapMemObject(long queue, long memory, long mappedPointer, int numEventsInWaitList, MemorySegment eventWaitList, MemorySegment event) {
        try {
            return (int) Handles.CL_ENQUEUE_UNMAP_MEM_OBJECT.invokeExact(CL_ENQUEUE_UNMAP_MEM_OBJECT, queue, memory, mappedPointer, numEventsInWaitList, eventWaitList, event);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clEnqueueMarkerWithWaitList(long queue, int numEventsInWaitList, MemorySegment eventWaitList, MemorySegment event) {
        try {
            return (int) Handles.CL_ENQUEUE_MARKER_WITH_WAIT_LIST.invokeExact(CL_ENQUEUE_MARKER_WITH_WAIT_LIST, queue, numEventsInWaitList, eventWaitList, event);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clEnqueueBarrierWithWaitList(long queue, int numEventsInWaitList, MemorySegment eventWaitList, MemorySegment event) {
        try {
            return (int) Handles.CL_ENQUEUE_BARRIER_WITH_WAIT_LIST.invokeExact(CL_ENQUEUE_BARRIER_WITH_WAIT_LIST, queue, numEventsInWaitList, eventWaitList, event);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Whether the deprecated OpenCL 1.1 {@code clEnqueueWaitForEvents} is exported. */
    public static boolean hasEnqueueWaitForEvents() {
        return CL_ENQUEUE_WAIT_FOR_EVENTS != null;
    }

    public static int clEnqueueWaitForEvents(long queue, int numEvents, MemorySegment events) {
        try {
            return (int) Handles.CL_ENQUEUE_WAIT_FOR_EVENTS.invokeExact(CL_ENQUEUE_WAIT_FOR_EVENTS, queue, numEvents, events);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clWaitForEvents(int numEvents, MemorySegment events) {
        try {
            return (int) Handles.CL_WAIT_FOR_EVENTS.invokeExact(CL_WAIT_FOR_EVENTS, numEvents, events);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clGetEventInfo(long event, int paramName, long paramValueSize, MemorySegment paramValue, MemorySegment paramValueSizeRet) {
        try {
            return (int) Handles.CL_GET_EVENT_INFO.invokeExact(CL_GET_EVENT_INFO, event, paramName, paramValueSize, paramValue, paramValueSizeRet);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clGetEventProfilingInfo(long event, int paramName, long paramValueSize, MemorySegment paramValue, MemorySegment paramValueSizeRet) {
        try {
            return (int) Handles.CL_GET_EVENT_PROFILING_INFO.invokeExact(CL_GET_EVENT_PROFILING_INFO, event, paramName, paramValueSize, paramValue, paramValueSizeRet);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int clReleaseEvent(long event) {
        try {
            return (int) Handles.CL_RELEASE_EVENT.invokeExact(CL_RELEASE_EVENT, event);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }
}
