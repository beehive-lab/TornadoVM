/*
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
package uk.ac.manchester.tornado.drivers.webgpu.ffm;

import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_CHAR;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_DOUBLE;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_FLOAT;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_INT;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_LONG;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_POINTER;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;

import uk.ac.manchester.tornado.api.options.WebGpuFlags;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * Panama bindings for wgpu-native 29 ({@code webgpu.h} and {@code wgpu.h}). WebGPU objects are passed around
 * as their addresses; the caller releases them. The offsets in the structs are those of a 64-bit C compiler.
 *
 * <p>A call that fails reports to the device's error handler, on the calling thread, and usually still
 * returns an object. Using such an object later can abort the process, so callers check for an error after
 * each group of calls, and always before {@link #submit}.</p>
 */
public final class WgpuAPI {

    // WGPUBufferUsage
    public static final long USAGE_MAP_READ = 0x1;
    public static final long USAGE_COPY_SRC = 0x4;
    public static final long USAGE_COPY_DST = 0x8;
    public static final long USAGE_UNIFORM = 0x40;
    public static final long USAGE_STORAGE = 0x80;
    public static final long USAGE_QUERY_RESOLVE = 0x200;

    // WGPUBackendType
    public static final int BACKEND_D3D12 = 4;
    public static final int BACKEND_METAL = 5;
    public static final int BACKEND_VULKAN = 6;

    // WGPUAdapterType
    public static final int ADAPTER_DISCRETE_GPU = 1;
    public static final int ADAPTER_INTEGRATED_GPU = 2;
    public static final int ADAPTER_CPU = 3;

    // WGPUFeatureName and WGPUNativeFeature
    public static final int FEATURE_TIMESTAMP_QUERY = 0x9;
    public static final int FEATURE_SHADER_F16 = 0xB;
    public static final int FEATURE_SUBGROUP = 0x30021;
    public static final int FEATURE_SHADER_INT64 = 0x30026;

    // WGPUBufferBindingType
    public static final int BINDING_UNIFORM = 2;
    public static final int BINDING_STORAGE = 3;
    public static final int BINDING_READ_ONLY_STORAGE = 4;

    /** WGPUErrorType_OutOfMemory. */
    public static final int ERROR_OUT_OF_MEMORY = 3;

    private static final int STYPE_SHADER_SOURCE_WGSL = 2;
    private static final int CALLBACK_SPONTANEOUS = 3;
    private static final int MAP_READ = 1;
    private static final long SHADER_STAGE_COMPUTE = 4;
    private static final int QUERY_TIMESTAMP = 2;
    private static final long WHOLE_SIZE = -1L;
    private static final long NULL_TERMINATED = -1L;
    private static final long BOUNDS_CHECKS = 1;
    /** How long to poll for the end of submitted work before the blocking wait. */
    private static final long POLL_NANOS = 2_000_000;

    private static final long LIMITS_BYTES = 152;

    /** An adapter's description. */
    public record AdapterInfo(String vendor, String architecture, String device, String description, int backend, int type, int subgroupMin, int subgroupMax) {
    }

    /** The limits a compute backend depends on. */
    public record Limits(int storageBuffers, long storageBinding, int storageOffsetAlignment, long bufferSize, int workgroupMemory, int workgroupThreads, int[] workgroupSize, int groupsPerDimension) {
    }

    /** One binding of a compute shader: a buffer ({@code offset} bytes in) and how the shader declares it. */
    public record Binding(int index, int type, long buffer, long offset) {
    }

    private static final SymbolLookup LIBRARY = load();

    private static final StructLayout CALLBACK_INFO = MemoryLayout.structLayout(C_POINTER, C_INT, MemoryLayout.paddingLayout(4), C_POINTER, C_POINTER, C_POINTER);
    private static final StructLayout FUTURE = MemoryLayout.structLayout(C_LONG);
    private static final StructLayout STRING_VIEW = MemoryLayout.structLayout(C_POINTER, C_LONG);

    private static final MethodHandle CREATE_INSTANCE = object("wgpuCreateInstance", C_POINTER);
    private static final MethodHandle ENUMERATE_ADAPTERS = bind("wgpuInstanceEnumerateAdapters", FunctionDescriptor.of(C_LONG, C_POINTER, C_POINTER, C_POINTER));
    private static final MethodHandle ADAPTER_GET_INFO = bind("wgpuAdapterGetInfo", FunctionDescriptor.of(C_INT, C_POINTER, C_POINTER));
    private static final MethodHandle ADAPTER_GET_LIMITS = bind("wgpuAdapterGetLimits", FunctionDescriptor.of(C_INT, C_POINTER, C_POINTER));
    private static final MethodHandle ADAPTER_HAS_FEATURE = bind("wgpuAdapterHasFeature", FunctionDescriptor.of(C_INT, C_POINTER, C_INT));
    private static final MethodHandle ADAPTER_REQUEST_DEVICE = bind("wgpuAdapterRequestDevice", FunctionDescriptor.of(FUTURE, C_POINTER, C_POINTER, CALLBACK_INFO));
    private static final MethodHandle DEVICE_GET_QUEUE = object("wgpuDeviceGetQueue", C_POINTER);
    private static final MethodHandle DEVICE_POLL = bind("wgpuDevicePoll", FunctionDescriptor.of(C_INT, C_POINTER, C_INT, C_POINTER));
    private static final MethodHandle CREATE_BUFFER = object("wgpuDeviceCreateBuffer", C_POINTER, C_POINTER);
    private static final MethodHandle CREATE_SHADER_MODULE = object("wgpuDeviceCreateShaderModuleTrusted", C_POINTER, C_POINTER, C_LONG);
    private static final MethodHandle CREATE_BIND_GROUP_LAYOUT = object("wgpuDeviceCreateBindGroupLayout", C_POINTER, C_POINTER);
    private static final MethodHandle CREATE_PIPELINE_LAYOUT = object("wgpuDeviceCreatePipelineLayout", C_POINTER, C_POINTER);
    private static final MethodHandle CREATE_COMPUTE_PIPELINE = object("wgpuDeviceCreateComputePipeline", C_POINTER, C_POINTER);
    private static final MethodHandle CREATE_BIND_GROUP = object("wgpuDeviceCreateBindGroup", C_POINTER, C_POINTER);
    private static final MethodHandle CREATE_QUERY_SET = object("wgpuDeviceCreateQuerySet", C_POINTER, C_POINTER);
    private static final MethodHandle CREATE_COMMAND_ENCODER = object("wgpuDeviceCreateCommandEncoder", C_POINTER, C_POINTER);
    private static final MethodHandle BEGIN_COMPUTE_PASS = object("wgpuCommandEncoderBeginComputePass", C_POINTER, C_POINTER);
    private static final MethodHandle ENCODER_FINISH = object("wgpuCommandEncoderFinish", C_POINTER, C_POINTER);
    private static final MethodHandle COPY_BUFFER = call("wgpuCommandEncoderCopyBufferToBuffer", C_POINTER, C_POINTER, C_LONG, C_POINTER, C_LONG, C_LONG);
    private static final MethodHandle RESOLVE_QUERY_SET = call("wgpuCommandEncoderResolveQuerySet", C_POINTER, C_POINTER, C_INT, C_INT, C_POINTER, C_LONG);
    private static final MethodHandle PASS_SET_PIPELINE = call("wgpuComputePassEncoderSetPipeline", C_POINTER, C_POINTER);
    private static final MethodHandle PASS_SET_BIND_GROUP = call("wgpuComputePassEncoderSetBindGroup", C_POINTER, C_INT, C_POINTER, C_LONG, C_POINTER);
    private static final MethodHandle PASS_DISPATCH = call("wgpuComputePassEncoderDispatchWorkgroups", C_POINTER, C_INT, C_INT, C_INT);
    private static final MethodHandle PASS_END = call("wgpuComputePassEncoderEnd", C_POINTER);
    private static final MethodHandle QUEUE_SUBMIT = call("wgpuQueueSubmit", C_POINTER, C_LONG, C_POINTER);
    private static final MethodHandle QUEUE_WRITE_BUFFER = call("wgpuQueueWriteBuffer", C_POINTER, C_POINTER, C_LONG, C_POINTER, C_LONG);
    private static final MethodHandle QUEUE_TIMESTAMP_PERIOD = bind("wgpuQueueGetTimestampPeriod", FunctionDescriptor.of(C_FLOAT, C_POINTER));
    private static final MethodHandle BUFFER_MAP = bind("wgpuBufferMapAsync", FunctionDescriptor.of(FUTURE, C_POINTER, C_LONG, C_LONG, C_LONG, CALLBACK_INFO));
    private static final MethodHandle BUFFER_MAPPED_RANGE = object("wgpuBufferGetConstMappedRange", C_POINTER, C_LONG, C_LONG);
    private static final MethodHandle BUFFER_UNMAP = call("wgpuBufferUnmap", C_POINTER);
    private static final MethodHandle RELEASE_BUFFER = call("wgpuBufferRelease", C_POINTER);
    private static final MethodHandle RELEASE_SHADER_MODULE = call("wgpuShaderModuleRelease", C_POINTER);
    private static final MethodHandle RELEASE_BIND_GROUP_LAYOUT = call("wgpuBindGroupLayoutRelease", C_POINTER);
    private static final MethodHandle RELEASE_PIPELINE_LAYOUT = call("wgpuPipelineLayoutRelease", C_POINTER);
    private static final MethodHandle RELEASE_COMPUTE_PIPELINE = call("wgpuComputePipelineRelease", C_POINTER);
    private static final MethodHandle RELEASE_BIND_GROUP = call("wgpuBindGroupRelease", C_POINTER);
    private static final MethodHandle RELEASE_ENCODER = call("wgpuCommandEncoderRelease", C_POINTER);
    private static final MethodHandle RELEASE_PASS = call("wgpuComputePassEncoderRelease", C_POINTER);
    private static final MethodHandle RELEASE_COMMAND_BUFFER = call("wgpuCommandBufferRelease", C_POINTER);

    /** Writes the status and the object a request's callback receives to the memory its user data points at. */
    private static final MemorySegment REQUEST_DONE = LIBRARY == null ? null : upcall("requestDone",
            FunctionDescriptor.ofVoid(C_INT, C_POINTER, STRING_VIEW, C_POINTER, C_POINTER), MethodHandles.lookup());
    private static final MemorySegment MAP_DONE = LIBRARY == null ? null : upcall("mapDone", FunctionDescriptor.ofVoid(C_INT, STRING_VIEW, C_POINTER, C_POINTER), MethodHandles.lookup());

    private WgpuAPI() {
    }

    private static SymbolLookup load() {
        var configured = WebGpuFlags.LIBRARY.get();
        return configured.isEmpty()
                ? FFMSupport.loadBundledLibrary("libwgpu_native.dylib", "libwgpu_native.so", "wgpu_native.dll", "/opt/homebrew/lib/libwgpu_native.dylib", "/usr/local/lib/libwgpu_native.dylib",
                        "/usr/local/lib/libwgpu_native.so")
                : FFMSupport.loadLibrary(configured);
    }

    private static MethodHandle bind(String name, FunctionDescriptor descriptor) {
        return LIBRARY == null ? null : FFMSupport.downcall(LIBRARY, descriptor, name);
    }

    /** A function that returns a WebGPU object or another pointer. */
    private static MethodHandle object(String name, MemoryLayout... parameters) {
        return bind(name, FunctionDescriptor.of(C_POINTER, parameters));
    }

    private static MethodHandle call(String name, MemoryLayout... parameters) {
        return bind(name, FunctionDescriptor.ofVoid(parameters));
    }

    private static MemorySegment upcall(String method, FunctionDescriptor descriptor, MethodHandles.Lookup lookup) {
        try {
            return FFMSupport.upcallStub(lookup.findStatic(WgpuAPI.class, method, descriptor.toMethodType()), descriptor, FFMSupport.GLOBAL);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Whether wgpu-native was found and has the functions this backend calls. */
    public static boolean isAvailable() {
        return LIBRARY != null && ENUMERATE_ADAPTERS != null && CREATE_SHADER_MODULE != null && DEVICE_POLL != null && QUEUE_TIMESTAMP_PERIOD != null && BUFFER_MAP != null;
    }

    private static RuntimeException failure(Throwable t) {
        if (t instanceof Error e) {
            throw e;
        }
        return t instanceof RuntimeException e ? e : new IllegalStateException(t);
    }

    private static MemorySegment pointer(long address) {
        return MemorySegment.ofAddress(address);
    }

    // ---------------------------------------------------------------- strings

    private static void putString(SegmentAllocator arena, MemorySegment struct, long offset, String text) {
        var bytes = text.getBytes(StandardCharsets.UTF_8);
        var copy = arena.allocate(Math.max(1, bytes.length));
        MemorySegment.copy(bytes, 0, copy, C_CHAR, 0, bytes.length);
        struct.set(C_POINTER, offset, copy);
        struct.set(C_LONG, offset + 8, bytes.length);
    }

    private static String getString(MemorySegment struct, long offset) {
        var data = struct.get(C_POINTER, offset);
        long length = struct.get(C_LONG, offset + 8);
        if (data.address() == 0) {
            return "";
        }
        return length == NULL_TERMINATED ? FFMSupport.readCString(data) : new String(FFMSupport.asSegment(data.address(), length).toArray(C_CHAR), StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------- adapters and devices

    public static long createInstance() {
        try {
            return ((MemorySegment) CREATE_INSTANCE.invokeExact(MemorySegment.NULL)).address();
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    public static List<Long> adapters(long instance) {
        try (var arena = Arena.ofConfined()) {
            long count = (long) ENUMERATE_ADAPTERS.invokeExact(pointer(instance), MemorySegment.NULL, MemorySegment.NULL);
            var array = arena.allocate(C_POINTER, Math.max(1, count));
            count = (long) ENUMERATE_ADAPTERS.invokeExact(pointer(instance), MemorySegment.NULL, array);
            var adapters = new ArrayList<Long>();
            for (long i = 0; i < count; i++) {
                adapters.add(array.getAtIndex(C_POINTER, i).address());
            }
            return adapters;
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    public static AdapterInfo adapterInfo(long adapter) {
        try (var arena = Arena.ofConfined()) {
            var info = arena.allocate(96, 8);
            int status = (int) ADAPTER_GET_INFO.invokeExact(pointer(adapter), info);
            return new AdapterInfo(getString(info, 8), getString(info, 24), getString(info, 40), getString(info, 56), info.get(C_INT, 72), info.get(C_INT, 76), //
                    info.get(C_INT, 88), info.get(C_INT, 92));
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    private static MemorySegment adapterLimits(SegmentAllocator arena, long adapter) throws Throwable {
        var limits = arena.allocate(LIMITS_BYTES, 8);
        int status = (int) ADAPTER_GET_LIMITS.invokeExact(pointer(adapter), limits);
        return limits;
    }

    public static Limits limits(long adapter) {
        try (var arena = Arena.ofConfined()) {
            var l = adapterLimits(arena, adapter);
            return new Limits(l.get(C_INT, 52), l.get(C_LONG, 72), l.get(C_INT, 84), l.get(C_LONG, 96), l.get(C_INT, 124), l.get(C_INT, 128), new int[] { l.get(C_INT, 132), l.get(C_INT, 136), l.get(
                    C_INT, 140) }, l.get(C_INT, 144));
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    public static boolean hasFeature(long adapter, int feature) {
        try {
            return (int) ADAPTER_HAS_FEATURE.invokeExact(pointer(adapter), feature) != 0;
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    /**
     * A device with the adapter's limits and {@code features}, or 0. {@code onError} receives the type and the
     * message of each error, on the thread of the call that caused it; it must not throw.
     */
    public static long requestDevice(long adapter, List<Integer> features, BiConsumer<Integer, String> onError) {
        try (var arena = Arena.ofConfined()) {
            var handler = MethodHandles.lookup().findStatic(WgpuAPI.class, "deviceError",
                    MethodType.methodType(void.class, BiConsumer.class, MemorySegment.class, int.class, MemorySegment.class, MemorySegment.class, MemorySegment.class)).bindTo(onError);
            var lost = MethodHandles.lookup().findStatic(WgpuAPI.class, "deviceLost",
                    MethodType.methodType(void.class, BiConsumer.class, MemorySegment.class, int.class, MemorySegment.class, MemorySegment.class, MemorySegment.class)).bindTo(onError);
            var signature = FunctionDescriptor.ofVoid(C_POINTER, C_INT, STRING_VIEW, C_POINTER, C_POINTER);

            var wanted = arena.allocate(C_INT, Math.max(1, features.size()));
            for (int i = 0; i < features.size(); i++) {
                wanted.setAtIndex(C_INT, i, features.get(i));
            }
            var descriptor = arena.allocate(144, 8);
            descriptor.set(C_LONG, 24, features.size());
            descriptor.set(C_POINTER, 32, wanted);
            descriptor.set(C_POINTER, 40, adapterLimits(arena, adapter));
            descriptor.set(C_INT, 80, CALLBACK_SPONTANEOUS);
            descriptor.set(C_POINTER, 88, FFMSupport.upcallStub(lost, signature, FFMSupport.GLOBAL));
            descriptor.set(C_POINTER, 120, FFMSupport.upcallStub(handler, signature, FFMSupport.GLOBAL));

            var result = arena.allocate(16, 8);
            var future = (MemorySegment) ADAPTER_REQUEST_DEVICE.invokeExact((SegmentAllocator) arena, pointer(adapter), descriptor, callback(arena, REQUEST_DONE, result));
            return result.get(C_POINTER, 8).address();
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    private static MemorySegment callback(SegmentAllocator arena, MemorySegment function, MemorySegment userData) {
        var info = arena.allocate(CALLBACK_INFO);
        info.set(C_INT, 8, CALLBACK_SPONTANEOUS);
        info.set(C_POINTER, 16, function);
        info.set(C_POINTER, 24, userData);
        return info;
    }

    private static void requestDone(int status, MemorySegment object, MemorySegment message, MemorySegment result, MemorySegment unused) {
        var memory = FFMSupport.asSegment(result.address(), 16);
        memory.set(C_INT, 0, status);
        memory.set(C_POINTER, 8, object);
    }

    private static void mapDone(int status, MemorySegment message, MemorySegment result, MemorySegment unused) {
        FFMSupport.asSegment(result.address(), 4).set(C_INT, 0, status);
    }

    private static void deviceError(BiConsumer<Integer, String> onError, MemorySegment device, int type, MemorySegment message, MemorySegment data1, MemorySegment data2) {
        try {
            onError.accept(type, getString(message, 0));
        } catch (Throwable t) {
            // an exception that leaves an upcall ends the process
        }
    }

    private static void deviceLost(BiConsumer<Integer, String> onError, MemorySegment device, int reason, MemorySegment message, MemorySegment data1, MemorySegment data2) {
        deviceError(onError, device, 0, message, data1, data2);
    }

    public static long queue(long device) {
        try {
            return ((MemorySegment) DEVICE_GET_QUEUE.invokeExact(pointer(device))).address();
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    /**
     * Runs what is due after finished work (freeing memory, callbacks); with {@code wait}, first waits for all submitted work.
     *
     * @return whether all submitted work has finished
     */
    public static boolean poll(long device, boolean wait) {
        try {
            return (int) DEVICE_POLL.invokeExact(pointer(device), wait ? 1 : 0, MemorySegment.NULL) != 0;
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    /**
     * Waits for all submitted work. The blocking wait of wgpu-native can take over a millisecond longer than the work, so this
     * polls first, for a time short enough not to keep a CPU core busy during long kernels.
     */
    public static void await(long device) {
        long start = System.nanoTime();
        while (System.nanoTime() - start < POLL_NANOS) {
            if (poll(device, false)) {
                return;
            }
            Thread.onSpinWait();
        }
        poll(device, true);
    }

    public static float timestampPeriod(long queue) {
        try {
            return (float) QUEUE_TIMESTAMP_PERIOD.invokeExact(pointer(queue));
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    // ---------------------------------------------------------------- objects

    private static long create(MethodHandle function, long device, MemorySegment descriptor) {
        try {
            return ((MemorySegment) function.invokeExact(pointer(device), descriptor)).address();
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    public static long createBuffer(long device, long bytes, long usage) {
        try (var arena = Arena.ofConfined()) {
            var descriptor = arena.allocate(48, 8);
            descriptor.set(C_LONG, 24, usage);
            descriptor.set(C_LONG, 32, bytes);
            return create(CREATE_BUFFER, device, descriptor);
        }
    }

    /** With {@code boundsChecks}, accesses outside a buffer are clamped to it; without, they are undefined, as in the other backends. */
    public static long createShaderModule(long device, String wgsl, boolean boundsChecks) {
        try (var arena = Arena.ofConfined()) {
            var source = arena.allocate(32, 8);
            source.set(C_INT, 8, STYPE_SHADER_SOURCE_WGSL);
            putString(arena, source, 16, wgsl);
            var descriptor = arena.allocate(24, 8);
            descriptor.set(C_POINTER, 0, source);
            return ((MemorySegment) CREATE_SHADER_MODULE.invokeExact(pointer(device), descriptor, boundsChecks ? BOUNDS_CHECKS : 0L)).address();
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    /** The layout of bind group 0: binding index to type. */
    public static long createBindGroupLayout(long device, Map<Integer, Integer> bindings) {
        try (var arena = Arena.ofConfined()) {
            var entries = arena.allocate(120L * Math.max(1, bindings.size()), 8);
            long at = 0;
            for (var binding : new TreeMap<>(bindings).entrySet()) {
                entries.set(C_INT, at + 8, binding.getKey());
                entries.set(C_LONG, at + 16, SHADER_STAGE_COMPUTE);
                entries.set(C_INT, at + 40, binding.getValue());
                at += 120;
            }
            var descriptor = arena.allocate(40, 8);
            descriptor.set(C_LONG, 24, bindings.size());
            descriptor.set(C_POINTER, 32, entries);
            return create(CREATE_BIND_GROUP_LAYOUT, device, descriptor);
        }
    }

    public static long createPipelineLayout(long device, long bindGroupLayout) {
        try (var arena = Arena.ofConfined()) {
            var layouts = arena.allocate(C_POINTER);
            layouts.set(C_POINTER, 0, pointer(bindGroupLayout));
            var descriptor = arena.allocate(48, 8);
            descriptor.set(C_LONG, 24, 1);
            descriptor.set(C_POINTER, 32, layouts);
            return create(CREATE_PIPELINE_LAYOUT, device, descriptor);
        }
    }

    public static long createComputePipeline(long device, long module, long layout, String entryPoint, Map<String, Double> constants) {
        try (var arena = Arena.ofConfined()) {
            var entries = arena.allocate(32L * Math.max(1, constants.size()), 8);
            long at = 0;
            for (var constant : constants.entrySet()) {
                putString(arena, entries, at + 8, constant.getKey());
                entries.set(C_DOUBLE, at + 24, constant.getValue());
                at += 32;
            }
            var descriptor = arena.allocate(80, 8);
            descriptor.set(C_POINTER, 24, pointer(layout));
            descriptor.set(C_POINTER, 40, pointer(module));
            putString(arena, descriptor, 48, entryPoint);
            descriptor.set(C_LONG, 64, constants.size());
            descriptor.set(C_POINTER, 72, entries);
            return create(CREATE_COMPUTE_PIPELINE, device, descriptor);
        }
    }

    public static long createBindGroup(long device, long layout, List<Binding> bindings) {
        try (var arena = Arena.ofConfined()) {
            var entries = arena.allocate(56L * Math.max(1, bindings.size()), 8);
            long at = 0;
            for (var binding : bindings) {
                entries.set(C_INT, at + 8, binding.index());
                entries.set(C_POINTER, at + 16, pointer(binding.buffer()));
                entries.set(C_LONG, at + 24, binding.offset());
                entries.set(C_LONG, at + 32, WHOLE_SIZE);
                at += 56;
            }
            var descriptor = arena.allocate(48, 8);
            descriptor.set(C_POINTER, 24, pointer(layout));
            descriptor.set(C_LONG, 32, bindings.size());
            descriptor.set(C_POINTER, 40, entries);
            return create(CREATE_BIND_GROUP, device, descriptor);
        }
    }

    public static long createTimestampQuerySet(long device, int count) {
        try (var arena = Arena.ofConfined()) {
            var descriptor = arena.allocate(32, 8);
            descriptor.set(C_INT, 24, QUERY_TIMESTAMP);
            descriptor.set(C_INT, 28, count);
            return create(CREATE_QUERY_SET, device, descriptor);
        }
    }

    private static void release(MethodHandle function, long object) {
        if (object != 0) {
            try {
                function.invokeExact(pointer(object));
            } catch (Throwable t) {
                throw failure(t);
            }
        }
    }

    /** The memory is freed once submitted work no longer uses it. */
    public static void releaseBuffer(long buffer) {
        release(RELEASE_BUFFER, buffer);
    }

    public static void releaseShaderModule(long module) {
        release(RELEASE_SHADER_MODULE, module);
    }

    public static void releaseBindGroupLayout(long layout) {
        release(RELEASE_BIND_GROUP_LAYOUT, layout);
    }

    public static void releasePipelineLayout(long layout) {
        release(RELEASE_PIPELINE_LAYOUT, layout);
    }

    public static void releaseComputePipeline(long pipeline) {
        release(RELEASE_COMPUTE_PIPELINE, pipeline);
    }

    public static void releaseBindGroup(long group) {
        release(RELEASE_BIND_GROUP, group);
    }

    public static void releaseCommandBuffer(long commands) {
        release(RELEASE_COMMAND_BUFFER, commands);
    }

    // ---------------------------------------------------------------- commands

    public static long createCommandEncoder(long device) {
        return create(CREATE_COMMAND_ENCODER, device, MemorySegment.NULL);
    }

    /** Encodes one dispatch. With a {@code querySet}, its queries 0 and 1 take the times it starts and ends. */
    public static void dispatch(long encoder, long pipeline, long bindGroup, int x, int y, int z, long querySet) {
        try (var arena = Arena.ofConfined()) {
            var descriptor = MemorySegment.NULL;
            if (querySet != 0) {
                var timestamps = arena.allocate(24, 8);
                timestamps.set(C_POINTER, 8, pointer(querySet));
                timestamps.set(C_INT, 20, 1);
                descriptor = arena.allocate(32, 8);
                descriptor.set(C_POINTER, 24, timestamps);
            }
            var pass = (MemorySegment) BEGIN_COMPUTE_PASS.invokeExact(pointer(encoder), descriptor);
            PASS_SET_PIPELINE.invokeExact(pass, pointer(pipeline));
            PASS_SET_BIND_GROUP.invokeExact(pass, 0, pointer(bindGroup), 0L, MemorySegment.NULL);
            PASS_DISPATCH.invokeExact(pass, x, y, z);
            PASS_END.invokeExact(pass);
            RELEASE_PASS.invokeExact(pass);
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    public static void copyBuffer(long encoder, long from, long fromOffset, long to, long toOffset, long bytes) {
        try {
            COPY_BUFFER.invokeExact(pointer(encoder), pointer(from), fromOffset, pointer(to), toOffset, bytes);
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    public static void resolveQuerySet(long encoder, long querySet, int count, long buffer) {
        try {
            RESOLVE_QUERY_SET.invokeExact(pointer(encoder), pointer(querySet), 0, count, pointer(buffer), 0L);
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    /** Ends the encoder, which is released, and returns its command buffer. */
    public static long finish(long encoder) {
        long commands = create(ENCODER_FINISH, encoder, MemorySegment.NULL);
        release(RELEASE_ENCODER, encoder);
        return commands;
    }

    /** Submits {@code commands}, which must have been encoded without an error, or only the pending buffer writes when it is 0. */
    public static void submit(long queue, long commands) {
        try (var arena = Arena.ofConfined()) {
            var array = arena.allocate(C_POINTER);
            array.set(C_POINTER, 0, pointer(commands));
            QUEUE_SUBMIT.invokeExact(pointer(queue), commands == 0 ? 0L : 1L, array);
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    /** Copies {@code bytes} of native memory now; the buffer changes before the next submitted commands run. */
    public static void writeBuffer(long queue, long buffer, long offset, MemorySegment data, long bytes) {
        try {
            QUEUE_WRITE_BUFFER.invokeExact(pointer(queue), pointer(buffer), offset, data, bytes);
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    /** Waits for submitted work and maps the first {@code bytes} of a buffer for reading; null if it cannot be mapped. */
    public static MemorySegment map(long device, long buffer, long bytes) {
        try (var arena = Arena.ofConfined()) {
            var status = arena.allocate(C_INT);
            var future = (MemorySegment) BUFFER_MAP.invokeExact((SegmentAllocator) arena, pointer(buffer), (long) MAP_READ, 0L, bytes, callback(arena, MAP_DONE, status));
            await(device);
            if (status.get(C_INT, 0) != 1) {
                return null;
            }
            var mapped = (MemorySegment) BUFFER_MAPPED_RANGE.invokeExact(pointer(buffer), 0L, bytes);
            return FFMSupport.asSegment(mapped.address(), bytes);
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    public static void unmap(long buffer) {
        release(BUFFER_UNMAP, buffer);
    }
}
