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
package uk.ac.manchester.tornado.drivers.tpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.reflect.Array;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.drivers.common.KernelProfiling;
import uk.ac.manchester.tornado.drivers.common.utils.EventDescriptor;
import uk.ac.manchester.tornado.drivers.tpu.TPUDeviceContext.Module;
import uk.ac.manchester.tornado.drivers.tpu.TPUDeviceContext.ModuleKey;
import uk.ac.manchester.tornado.runtime.common.KernelStackFrame;
import uk.ac.manchester.tornado.runtime.common.KernelStackFrame.CallArgument;
import uk.ac.manchester.tornado.runtime.common.ProfilerActivation;
import uk.ac.manchester.tornado.runtime.common.RuntimeUtilities;
import uk.ac.manchester.tornado.runtime.common.TornadoInstalledCode;
import uk.ac.manchester.tornado.runtime.tasks.meta.TaskDataContext;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloArguments;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloEmitter;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloKernel;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloTarget;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloType;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.IrParser;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.runtime.TcCompiler;

/**
 * A kernel as TC's intermediate representation. An XLA module has static shapes, so the module is emitted
 * and compiled when the grid and the lengths of the arrays are known, and kept for the next launch with
 * the same ones.
 */
public final class TPUInstalledCode implements TornadoInstalledCode {

    private final TPUDeviceContext context;
    private final String name;
    private final String source;
    private final Function function;
    private final int[] arrays;
    /** The arrays and fields of the task's arguments, or null when they are taken from each launch. */
    private final HloArguments compiledFor;
    private boolean valid = true;

    TPUInstalledCode(TPUDeviceContext context, String name, String source) {
        this(context, name, source, null);
    }

    /** A kernel with objects among its arguments, compiled for the arrays and fields that the task's have. */
    TPUInstalledCode(TPUDeviceContext context, TcCompiler.TensorKernel kernel) {
        this(context, kernel.entryName(), kernel.ir(), kernel.arguments());
    }

    private TPUInstalledCode(TPUDeviceContext context, String name, String source, HloArguments compiledFor) {
        this.context = context;
        this.name = name;
        this.source = source;
        this.function = IrParser.parseFunction(source);
        this.compiledFor = compiledFor;
        this.arrays = compiledFor != null ? new int[0] : IntStream.range(0, function.params().size()).filter(i -> function.params().get(i).type() instanceof Type.ArrayType).toArray();
    }

    /** All arrays, as their lengths are the module's shapes, unless the kernel was compiled for those of its task. */
    @Override
    public int[] getLengthArguments() {
        return arrays.clone();
    }

    @Override
    public void setLengthArguments(int[] positions) {
        // The kernel's own list, of those its code reads, is part of the one above.
    }

    /**
     * The module for the task's grid.
     *
     * @param lengths elements of each array parameter, in the order of {@link #getLengthArguments}
     * @param same    what tells whether two of these arrays are the same one, in the same order: a write through one has to reach the other
     * @throws HloEmitter.UnsupportedException when XLA has no counterpart for something in the kernel
     */
    Module module(TaskDataContext meta, long batchThreads, List<Long> lengths, List<?> same) {
        var grid = Grid.of(name, meta, batchThreads);
        boolean strict = meta != null && meta.isStrictFloatingPoint();
        var passed = compiledFor != null ? compiledFor : describe(lengths, same);
        var key = new ModuleKey(source, boxed(grid.global()), boxed(grid.local()), passed, strict);
        return context.module(key, () -> {
            var kernel = HloEmitter.emit(function, name, grid.global(), grid.local(), null, passed, !strict, HloTarget.XLA);
            if (meta != null && meta.isPrintKernelEnabled()) {
                RuntimeUtilities.dumpKernel(kernel.text().getBytes(StandardCharsets.UTF_8));
            }
            return kernel;
        });
    }

    private HloArguments describe(List<Long> lengths, List<?> same) {
        var byParameter = new HashMap<Integer, Long>();
        var sameAs = new HashMap<Integer, Integer>();
        for (int i = 0; i < arrays.length; i++) {
            byParameter.put(arrays[i], lengths.get(i));
            int first = firstOf(same, i);
            if (first != i) {
                sameAs.put(arrays[i], arrays[first]);
            }
        }
        return new HloArguments(byParameter, Map.of(), sameAs, Set.of());
    }

    private static int firstOf(List<?> arrays, int i) {
        int first = 0;
        while (!arrays.get(first).equals(arrays.get(i))) {
            first++;
        }
        return first;
    }

    private static List<Long> boxed(long[] values) {
        return LongStream.of(values).boxed().toList();
    }

    private int launch(long executionPlanId, KernelStackFrame frame, TaskDataContext meta, long batchThreads) {
        long queued = System.nanoTime();
        if (meta != null && meta.isThreadInfoEnabled()) {
            meta.printThreadDims();
        }
        var arguments = frame.getCallArguments();
        int parameters = function.params().size();
        var lengths = arguments.subList(parameters, parameters + arrays.length).stream().map(a -> (Long) a.value()).toList();
        Module module;
        try {
            module = module(meta, batchThreads, lengths, Arrays.stream(arrays).mapToObj(i -> arguments.get(i).value()).toList());
        } catch (HloEmitter.UnsupportedException e) {
            throw new TornadoRuntimeException("[ERROR] The TPU backend cannot run kernel " + name + ": " + e.getMessage());
        }
        var label = EventDescriptor.DESC_PARALLEL_KERNEL.getNameDescription() + " " + name;
        TPUEvent event;
        if (module.kernel().outputs().isEmpty()) {
            // A kernel that writes nothing has nothing to run.
            event = new TPUEvent(label, queued);
        } else {
            synchronized (context) {
                event = new TPUEvent(context.client(), label, queued, execute(module, arguments));
            }
        }
        int id = context.register(executionPlanId, event);
        if (meta != null && ProfilerActivation.isEnabled()) {
            KernelProfiling.recordKernel(executionPlanId, meta, event);
        }
        return id;
    }

    /** Starts the module and makes its results the contents of the arrays it writes; returns the PJRT event. */
    private long execute(Module module, List<CallArgument> arguments) {
        var kernel = module.kernel();
        if (compiledFor != null) {
            checkAliases(kernel, arguments);
        }
        var client = context.client();
        var device = context.getDevice().handle();
        var handles = new long[kernel.inputs().size()];
        var scalars = new ArrayList<Long>();
        try (var arena = Arena.ofConfined()) {
            for (int i = 0; i < handles.length; i++) {
                var input = kernel.inputs().get(i);
                var value = arguments.get(input.parameter()).value();
                var constant = value instanceof TPUWrappedArrayBuffer wrapped ? wrapped.primitiveField(input.field()) : null;
                if (constant != null) {
                    handles[i] = client.upload(scalar(arena, input.type(), Array.get(constant, 0)), DeviceBuffer.pjrtType(input.type()), new long[] { 1 }, device);
                    scalars.add(handles[i]);
                } else if (input.scalar()) {
                    handles[i] = client.upload(scalar(arena, input.type(), value), DeviceBuffer.pjrtType(input.type()), new long[0], device);
                    scalars.add(handles[i]);
                } else {
                    handles[i] = context.buffer(bufferOf(arguments, input)).argument(input.type(), input.count());
                }
            }
            var execution = client.execute(module.executable(), handles, kernel.outputs().size());
            for (int i = 0; i < execution.outputs().length; i++) {
                var output = kernel.outputs().get(i);
                context.buffer(bufferOf(arguments, output)).update(execution.outputs()[i], output.type(), output.count());
            }
            return execution.event();
        } finally {
            scalars.forEach(client::destroyBuffer);
        }
    }

    private static long bufferOf(List<CallArgument> arguments, HloKernel.Argument argument) {
        return switch (arguments.get(argument.parameter()).value()) {
            case TPUObjectBuffer object -> object.field(argument.field());
            case TPUWrappedArrayBuffer wrapped when wrapped.primitiveField(argument.field()) == null -> wrapped.toBuffer();
            case Long buffer -> buffer;
            default -> throw new TornadoRuntimeException("[ERROR] Kernel argument " + argument.parameter() + " has no field " + argument.field() + " that a TPU kernel can write");
        };
    }

    /** The module takes arrays for different ones unless the task was given one twice, so a store through one name would not be seen through another. */
    private void checkAliases(HloKernel kernel, List<CallArgument> arguments) {
        for (var output : kernel.outputs()) {
            long written = bufferOf(arguments, output);
            for (var other : Stream.concat(kernel.inputs().stream(), kernel.outputs().stream()).toList()) {
                boolean same = other.parameter() == output.parameter() && other.field().equals(output.field());
                if (!same && !other.scalar() && !isConstant(arguments, other) && bufferOf(arguments, other) == written) {
                    throw new TornadoRuntimeException("[ERROR] " + name + " was compiled for different arrays as arguments " + output.parameter() + " and " + other.parameter()
                            + ", and is given one array for both");
                }
            }
        }
    }

    private static boolean isConstant(List<CallArgument> arguments, HloKernel.Argument argument) {
        return arguments.get(argument.parameter()).value() instanceof TPUWrappedArrayBuffer wrapped && wrapped.primitiveField(argument.field()) != null;
    }

    private static MemorySegment scalar(Arena arena, HloType type, Object value) {
        var segment = arena.allocate(8, 8);
        long bits = switch (value) {
            case Boolean b -> b ? 1 : 0;
            case Character c -> c;
            case HalfFloat h -> h.getHalfFloatValue();
            case Number n -> n.longValue();
            default -> throw new TornadoRuntimeException("[ERROR] A kernel argument of type " + value.getClass().getName() + " is not supported on the TPU backend");
        };
        switch (type) {
            case PRED, S8, U8 -> segment.set(ValueLayout.JAVA_BYTE, 0, (byte) bits);
            case S16, U16 -> segment.set(ValueLayout.JAVA_SHORT, 0, (short) bits);
            case S32 -> segment.set(ValueLayout.JAVA_INT, 0, (int) bits);
            case S64 -> segment.set(ValueLayout.JAVA_LONG, 0, bits);
            case F32 -> segment.set(ValueLayout.JAVA_FLOAT, 0, ((Number) value).floatValue());
            case F64 -> segment.set(ValueLayout.JAVA_DOUBLE, 0, ((Number) value).doubleValue());
            case F16 -> segment.set(ValueLayout.JAVA_SHORT, 0, value instanceof HalfFloat ? (short) bits : Float.floatToFloat16(((Number) value).floatValue()));
            case BF16 -> throw new TornadoRuntimeException("[ERROR] A bfloat16 kernel argument is not supported on the TPU backend");
        }
        return segment;
    }

    @Override
    public int launchWithDependencies(long executionPlanId, KernelStackFrame callWrapper, XPUBuffer atomicSpace, TaskDataContext meta, long batchThreads, int[] waitEvents) {
        // The buffers order the launches.
        return launch(executionPlanId, callWrapper, meta, batchThreads);
    }

    @Override
    public int launchWithoutDependencies(long executionPlanId, KernelStackFrame callWrapper, XPUBuffer atomicSpace, TaskDataContext meta, long batchThreads) {
        launch(executionPlanId, callWrapper, meta, batchThreads);
        return -1;
    }

    @Override
    public boolean isValid() {
        return valid;
    }

    @Override
    public void invalidate() {
        valid = false;
    }
}
