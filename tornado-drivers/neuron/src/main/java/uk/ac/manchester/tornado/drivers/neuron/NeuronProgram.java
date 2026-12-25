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
package uk.ac.manchester.tornado.drivers.neuron;

import java.lang.foreign.Arena;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Stream;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.drivers.neuron.ffm.NeuronRuntimeAPI;
import uk.ac.manchester.tornado.drivers.neuron.ffm.NeuronRuntimeAPI.TensorInfo;
import uk.ac.manchester.tornado.runtime.common.KernelStackFrame.CallArgument;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloKernel;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloType;

/** A kernel compiled for one launch grid and loaded on a NeuronCore. */
final class NeuronProgram {

    private final HloKernel kernel;
    private final int core;
    private final long model;
    /** The executable's names for the kernel's inputs and outputs, in order. */
    private final String[] inputNames;
    private final String[] outputNames;
    /** A small tensor for each scalar input, or 0. */
    private final long[] scalars;

    /** {@code executable} is null for a kernel that writes nothing. */
    NeuronProgram(HloKernel kernel, byte[] executable, int core) {
        this.kernel = kernel;
        this.core = core;
        if (executable == null) {
            this.model = 0;
            this.scalars = new long[0];
            this.inputNames = this.outputNames = new String[0];
            return;
        }
        this.model = NeuronRuntimeAPI.load(executable, core);
        this.scalars = new long[kernel.inputs().size()];
        try {
            var tensors = NeuronRuntimeAPI.tensorInfo(model);
            this.inputNames = names(tensors, "input", kernel.inputs());
            this.outputNames = names(tensors, "output", kernel.outputs());
        } catch (RuntimeException e) {
            NeuronRuntimeAPI.unload(model);
            throw e;
        }
    }

    /** The compiler numbers its tensors: {@code input0}, {@code input1}, ..., {@code output0}, ... */
    private String[] names(List<TensorInfo> tensors, String prefix, List<HloKernel.Argument> arguments) {
        var sizes = new HashMap<String, Long>();
        for (var tensor : tensors) {
            if (tensor.input() == prefix.equals("input")) {
                sizes.put(tensor.name(), tensor.bytes());
            }
        }
        var names = new String[arguments.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = prefix + i;
            var bytes = sizes.get(names[i]);
            if (bytes == null || bytes != arguments.get(i).bytes()) {
                throw new NeuronException("[ERROR] The Neuron executable of " + kernel.name() + " does not match the kernel: expected " + names[i] + " of " + arguments.get(i).bytes()
                        + " bytes, found " + tensors);
            }
        }
        return names;
    }

    void run(List<CallArgument> arguments) {
        if (model == 0) {
            return;
        }
        checkAliases(arguments);
        var inputs = new long[inputNames.length];
        var read = new HashSet<NeuronBuffer>();
        for (int i = 0; i < inputs.length; i++) {
            var input = kernel.inputs().get(i);
            var value = arguments.get(input.parameter()).value();
            if (input.scalar()) {
                inputs[i] = scalar(i, input.type(), value);
            } else {
                var buffer = buffer(value, input);
                read.add(buffer);
                inputs[i] = buffer.input();
            }
        }
        var outputs = new long[outputNames.length];
        for (int i = 0; i < outputs.length; i++) {
            var output = kernel.outputs().get(i);
            var buffer = buffer(arguments.get(output.parameter()).value(), output);
            outputs[i] = read.contains(buffer) ? buffer.spare() : buffer.tensor();
        }
        NeuronRuntimeAPI.execute(model, inputNames, inputs, outputNames, outputs);
        for (var output : kernel.outputs()) {
            var buffer = buffer(arguments.get(output.parameter()).value(), output);
            if (read.contains(buffer)) {
                buffer.swap();
            }
            buffer.written();
        }
    }

    private NeuronBuffer buffer(Object value, HloKernel.Argument argument) {
        var array = value instanceof NeuronObjectBuffer object ? object.field(argument.field()) : value;
        if (!(array instanceof NeuronBuffer buffer)) {
            throw new TornadoRuntimeException("[ERROR] Argument " + argument.parameter() + " of " + kernel.name() + " is not an array on this device");
        }
        if (buffer.size() != argument.bytes()) {
            throw new TornadoRuntimeException("[ERROR] Argument " + argument.parameter() + " of " + kernel.name() + " has " + buffer.size() + " bytes, but the kernel was compiled for "
                    + argument.bytes());
        }
        return buffer;
    }

    /** The kernel was compiled for the arrays its task was given twice: a store through one other parameter would not be seen. */
    private void checkAliases(List<CallArgument> arguments) {
        for (var output : kernel.outputs()) {
            var written = buffer(arguments.get(output.parameter()).value(), output);
            for (var other : Stream.concat(kernel.inputs().stream(), kernel.outputs().stream()).toList()) {
                boolean same = other.parameter() == output.parameter() && other.field().equals(output.field());
                if (!same && !other.scalar() && buffer(arguments.get(other.parameter()).value(), other).overlaps(written)) {
                    throw new TornadoRuntimeException("[ERROR] " + kernel.name() + " was compiled for different arrays as arguments " + output.parameter() + " and " + other.parameter()
                            + ", and is given one array for both");
                }
            }
        }
    }

    private long scalar(int index, HloType type, Object value) {
        if (scalars[index] == 0) {
            scalars[index] = NeuronRuntimeAPI.allocateTensor(core, type.bytes());
        }
        try (var arena = Arena.ofConfined()) {
            var host = arena.allocate(Long.BYTES, Long.BYTES);
            switch (value) {
                case HalfFloat number when type == HloType.F16 -> host.set(ValueLayout.JAVA_SHORT, 0, number.getHalfFloatValue());
                case Float number when type == HloType.F32 -> host.set(ValueLayout.JAVA_FLOAT, 0, number);
                case Number number when !type.isFloat() -> host.set(ValueLayout.JAVA_LONG, 0, number.longValue());
                case Character character when !type.isFloat() -> host.set(ValueLayout.JAVA_LONG, 0, character);
                case Boolean bool when !type.isFloat() -> host.set(ValueLayout.JAVA_LONG, 0, bool ? 1 : 0);
                default -> throw new TornadoRuntimeException("[ERROR] " + kernel.name() + ": cannot pass a " + value.getClass().getSimpleName() + " as " + type.text());
            }
            NeuronRuntimeAPI.writeTensor(scalars[index], host, 0, type.bytes());
        }
        return scalars[index];
    }

    void close() {
        Arrays.stream(scalars).filter(tensor -> tensor != 0).forEach(NeuronRuntimeAPI::freeTensor);
        if (model != 0) {
            NeuronRuntimeAPI.unload(model);
        }
    }
}
