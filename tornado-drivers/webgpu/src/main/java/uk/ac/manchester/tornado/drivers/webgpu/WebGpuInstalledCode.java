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
package uk.ac.manchester.tornado.drivers.webgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoMemoryException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.options.WebGpuFlags;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.drivers.common.KernelProfiling;
import uk.ac.manchester.tornado.drivers.webgpu.ffm.WgpuAPI;
import uk.ac.manchester.tornado.drivers.webgpu.mm.BufferRegion;
import uk.ac.manchester.tornado.runtime.common.KernelStackFrame;
import uk.ac.manchester.tornado.runtime.common.ProfilerActivation;
import uk.ac.manchester.tornado.runtime.common.TornadoInstalledCode;
import uk.ac.manchester.tornado.runtime.tasks.meta.TaskDataContext;
import uk.ac.manchester.tornado.tc.codegen.WgslEmitter;

/**
 * A WGSL kernel. The work-group size is part of a WebGPU pipeline, so there is one pipeline per size, created
 * at the first launch with it. {@link WgslEmitter} describes the bindings; a prebuilt kernel uses the same.
 */
public final class WebGpuInstalledCode implements TornadoInstalledCode {

    private static final Pattern BINDING = Pattern.compile("@group\\(0\\)\\s*@binding\\((\\d+)\\)\\s*var\\s*<\\s*(uniform|storage)\\s*(?:,\\s*(read_write|read)\\s*)?>");
    private static final Pattern WORKGROUP_ARRAY = Pattern.compile("var<workgroup>\\s*\\w+\\s*:\\s*array<(.+),\\s*(\\d+)u?\\s*>\\s*;");
    private static final String[] LOCAL_SIZE = { "tc_local_x", "tc_local_y", "tc_local_z" };
    private static final int DIMENSIONS = 3;

    private final WebGpuDeviceContext context;
    private final String entryPoint;
    /** The bindings the shader declares: index to WebGPU type. */
    private final Map<Integer, Integer> bindings = new TreeMap<>();
    private final List<String> localSizes;
    private final Map<List<Long>, Long> pipelines = new HashMap<>();
    private final long module;
    private final long bindGroupLayout;
    private final long pipelineLayout;
    private long uniforms;
    private long uniformBytes;
    private int[] lengthArguments = new int[0];
    private boolean valid = true;

    public WebGpuInstalledCode(WebGpuDeviceContext context, String entryPoint, String source) {
        this.context = context;
        this.entryPoint = entryPoint;
        var matcher = BINDING.matcher(source);
        while (matcher.find()) {
            bindings.put(Integer.parseInt(matcher.group(1)), matcher.group(2).equals("uniform") ? WgpuAPI.BINDING_UNIFORM
                    : "read_write".equals(matcher.group(3)) ? WgpuAPI.BINDING_STORAGE : WgpuAPI.BINDING_READ_ONLY_STORAGE);
        }
        localSizes = Arrays.stream(LOCAL_SIZE).filter(name -> source.contains("override " + name)).toList();
        checkWorkgroupMemory(source);
        synchronized (context) {
            long device = context.handle();
            module = WgpuAPI.createShaderModule(device, source, WebGpuFlags.BOUNDS_CHECKS.get());
            bindGroupLayout = WgpuAPI.createBindGroupLayout(device, bindings);
            pipelineLayout = WgpuAPI.createPipelineLayout(device, bindGroupLayout);
            try {
                context.check("Compiling kernel " + entryPoint);
            } catch (WebGpuException e) {
                releaseModule();
                throw new TornadoBailoutRuntimeException(e.getMessage() + "\n" + source, e);
            }
        }
    }

    /** Refuses a kernel with more local memory than the device has: wgpu-native would run it, with undefined results. */
    private void checkWorkgroupMemory(String source) {
        long bytes = 0;
        var arrays = WORKGROUP_ARRAY.matcher(source);
        while (arrays.find()) {
            bytes += elementBytes(arrays.group(1).trim()) * Long.parseLong(arrays.group(2));
        }
        long most = context.getDevice().getDeviceLocalMemorySize();
        if (bytes > most) {
            throw new TornadoMemoryException("[ERROR] Kernel " + entryPoint + " needs " + bytes + " bytes of local memory per work-group, but " + context.getDevice().getDeviceName()
                    + " allows at most " + most + " bytes");
        }
    }

    /** The bytes an element of WGSL type {@code type} takes in an array. */
    private static long elementBytes(String type) {
        int open = type.indexOf('<');
        if (open > 0) {
            long element = elementBytes(type.substring(open + 1, type.lastIndexOf('>')).trim());
            return switch (type.substring(0, open).trim()) {
                case "vec2" -> 2 * element;
                case "vec3", "vec4" -> 4 * element; // a vec3 is aligned as a vec4
                default -> element; // atomic
            };
        }
        return switch (type) {
            case "f16" -> Short.BYTES;
            case "i64", "u64" -> Long.BYTES;
            default -> Integer.BYTES;
        };
    }

    private void releaseModule() {
        WgpuAPI.releasePipelineLayout(pipelineLayout);
        WgpuAPI.releaseBindGroupLayout(bindGroupLayout);
        WgpuAPI.releaseShaderModule(module);
    }

    private long pipeline(long[] local) {
        var key = Arrays.stream(local).boxed().toList();
        var existing = pipelines.get(key);
        if (existing != null) {
            return existing;
        }
        var constants = new LinkedHashMap<String, Double>();
        for (int d = 0; d < DIMENSIONS; d++) {
            if (localSizes.contains(LOCAL_SIZE[d])) {
                constants.put(LOCAL_SIZE[d], (double) local[d]);
            }
        }
        long pipeline = WgpuAPI.createComputePipeline(context.handle(), module, pipelineLayout, entryPoint, constants);
        try {
            context.check("Compiling kernel " + entryPoint + " for work-groups of " + key);
        } catch (WebGpuException e) {
            WgpuAPI.releaseComputePipeline(pipeline);
            throw e;
        }
        pipelines.put(key, pipeline);
        return pipeline;
    }

    /** The scalar arguments as the uniform buffer holds them, after room for the grid. */
    private static int[] words(List<KernelStackFrame.CallArgument> arguments) {
        var words = new int[WgslEmitter.GEOMETRY_WORDS + 2 * arguments.size() + DIMENSIONS];
        int next = WgslEmitter.GEOMETRY_WORDS;
        for (var argument : arguments) {
            if (argument.isReferenceType() || argument.value() instanceof KernelStackFrame.KernelContextArgument) {
                continue;
            }
            switch (argument.value()) {
                case Long value -> {
                    words[next++] = (int) (long) value;
                    words[next++] = (int) (value >> Integer.SIZE);
                }
                case Integer value -> words[next++] = value;
                case Float value -> words[next++] = Float.floatToRawIntBits(value);
                case Short value -> words[next++] = value;
                case Byte value -> words[next++] = value;
                case Character value -> words[next++] = (short) (char) value;
                case Boolean value -> words[next++] = value ? 1 : 0;
                case HalfFloat value -> words[next++] = value.getHalfFloatValue();
                default -> throw new TornadoRuntimeException("[ERROR] The WebGPU backend cannot pass a " + argument.value().getClass().getName() + " to a kernel");
            }
        }
        return Arrays.copyOf(words, (next + DIMENSIONS) / 4 * 4);
    }

    private long bindGroup(List<KernelStackFrame.CallArgument> arguments, long bytes) {
        var entries = new ArrayList<WgpuAPI.Binding>();
        if (bindings.containsKey(WgslEmitter.ARGUMENTS_BINDING)) {
            if (uniformBytes < bytes) {
                WgpuAPI.releaseBuffer(uniforms);
                uniforms = 0;
                uniformBytes = 0;
                uniforms = context.createBuffer(bytes, WgpuAPI.USAGE_UNIFORM | WgpuAPI.USAGE_COPY_DST);
                uniformBytes = bytes;
            }
            entries.add(new WgpuAPI.Binding(WgslEmitter.ARGUMENTS_BINDING, WgpuAPI.BINDING_UNIFORM, uniforms, 0));
        }
        if (bindings.containsKey(WgslEmitter.ATOMICS_BINDING)) {
            entries.add(new WgpuAPI.Binding(WgslEmitter.ATOMICS_BINDING, WgpuAPI.BINDING_STORAGE, context.toAtomicAddress(), 0));
        }
        int index = WgslEmitter.FIRST_BUFFER_BINDING;
        for (var argument : arguments) {
            if (argument.isReferenceType()) {
                var type = bindings.get(index);
                if (type != null) {
                    entries.add(argument.value() instanceof BufferRegion region ? new WgpuAPI.Binding(index, type, region.buffer(), region.offset())
                            : new WgpuAPI.Binding(index, type, (long) argument.value(), 0));
                }
                index++;
            }
        }
        long group = WgpuAPI.createBindGroup(context.handle(), bindGroupLayout, entries);
        try {
            context.check("Binding the arguments of kernel " + entryPoint);
        } catch (WebGpuException e) {
            WgpuAPI.releaseBindGroup(group);
            throw e;
        }
        return group;
    }

    /** Launches the grid, in parts when it has more groups than one dispatch can. Returns the GPU time when {@code timed}. */
    private long launch(WebGpuGrid grid, List<KernelStackFrame.CallArgument> arguments, boolean timed) {
        long pipeline = pipeline(grid.local());
        var words = words(arguments);
        long group = bindGroup(arguments, (long) words.length * Integer.BYTES);
        long most = context.getDevice().limits().groupsPerDimension() & 0xffffffffL;
        long nanos = 0;
        try (var arena = Arena.ofConfined()) {
            var data = arena.allocate(ValueLayout.JAVA_INT, words.length);
            var first = new long[DIMENSIONS];
            for (first[2] = 0; first[2] < grid.groups(2); first[2] += most) {
                for (first[1] = 0; first[1] < grid.groups(1); first[1] += most) {
                    for (first[0] = 0; first[0] < grid.groups(0); first[0] += most) {
                        var groups = new int[DIMENSIONS];
                        for (int d = 0; d < DIMENSIONS; d++) {
                            groups[d] = (int) Math.min(most, grid.groups(d) - first[d]);
                            words[d] = (int) grid.global()[d];
                            words[DIMENSIONS + d] = (int) (grid.offset()[d] + first[d] * grid.local()[d]);
                            words[2 * DIMENSIONS + d] = (int) first[d];
                            words[3 * DIMENSIONS + d] = (int) grid.groups(d);
                        }
                        if (bindings.containsKey(WgslEmitter.ARGUMENTS_BINDING)) {
                            MemorySegment.copy(words, 0, data, ValueLayout.JAVA_INT, 0, words.length);
                            context.write(uniforms, 0, data, data.byteSize());
                        }
                        nanos += context.dispatch(entryPoint, pipeline, group, groups, timed);
                    }
                }
            }
        } finally {
            WgpuAPI.releaseBindGroup(group);
        }
        return nanos;
    }

    @Override
    public int launchWithDependencies(long executionPlanId, KernelStackFrame callWrapper, XPUBuffer atomicSpace, TaskDataContext meta, long batchThreads, int[] waitEvents) {
        // commands run in order
        return launchWithoutDependencies(executionPlanId, callWrapper, atomicSpace, meta, batchThreads);
    }

    @Override
    public int launchWithoutDependencies(long executionPlanId, KernelStackFrame callWrapper, XPUBuffer atomicSpace, TaskDataContext meta, long batchThreads) {
        var grid = WebGpuGrid.of(meta, batchThreads, context.getDevice());
        if (meta.isThreadInfoEnabled()) {
            meta.printThreadDims();
        }
        boolean timed = ProfilerActivation.isEnabled();
        int event;
        synchronized (context) {
            if (!valid) {
                throw new TornadoRuntimeException("[ERROR] The code of task " + meta.getId() + " has been released");
            }
            long queued = System.nanoTime();
            long nanos = launch(grid, callWrapper.getCallArguments(), timed);
            long end = System.nanoTime();
            event = context.record(entryPoint, queued, timed ? Math.max(queued, end - nanos) : queued, end);
        }
        if (timed) {
            KernelProfiling.recordKernel(executionPlanId, meta, context.event(event));
        }
        return event;
    }

    @Override
    public int[] getLengthArguments() {
        return lengthArguments;
    }

    @Override
    public void setLengthArguments(int[] positions) {
        lengthArguments = positions.clone();
    }

    @Override
    public boolean isValid() {
        return valid;
    }

    @Override
    public void invalidate() {
        synchronized (context) {
            if (valid) {
                valid = false;
                pipelines.values().forEach(WgpuAPI::releaseComputePipeline);
                pipelines.clear();
                WgpuAPI.releaseBuffer(uniforms);
                releaseModule();
            }
        }
    }
}
