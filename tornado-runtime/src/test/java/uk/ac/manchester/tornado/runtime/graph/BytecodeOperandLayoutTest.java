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
package uk.ac.manchester.tornado.runtime.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.runtime.interpreter.InterpreterUtilities;

/**
 * Checks {@link InterpreterUtilities#skipOperands}, the interpreter's description of the operand
 * layout, against the layout {@link TornadoVMBytecodeBuilder} writes. A mismatch makes the
 * interpreter mis-parse every bytecode that follows a skipped one (transfers-only passes and
 * CUDA-graph capture regions skip bytecodes).
 *
 * <p>
 * Run with: {@code mvn -Pjdk21 -pl tornado-runtime test -DskipTests=false -Dtest=BytecodeOperandLayoutTest}
 */
public class BytecodeOperandLayoutTest {

    private static final int OBJECTS_IN_ALLOC = 3;
    private static final int LAUNCH_ARGUMENTS = 2;

    /**
     * Encodes one bytecode with the same operands, in the same order, as the bytecode
     * assembler, which is private to {@link TornadoVMBytecodeBuilder}.
     */
    private static void encode(ByteBuffer buffer, TornadoVMBytecodes bytecode) {
        buffer.put(bytecode.value());
        switch (bytecode) {
            case BEGIN, END -> {
            }
            case ADD_DEPENDENCY, BARRIER, CONTEXT, DEALLOC, PUSH_CONSTANT_ARGUMENT, PUSH_REFERENCE_ARGUMENT, //
                    CUDA_GRAPH_BEGIN_CAPTURE, CUDA_GRAPH_END_CAPTURE, CUDA_GRAPH_LAUNCH, CUDA_GRAPH_DESTROY -> buffer.putInt(5);
            case ON_DEVICE, PERSIST -> buffer.putInt(1).putInt(2);
            case INIT -> buffer.putInt(1).putInt(2).putInt(3);
            case TRANSFER_HOST_TO_DEVICE_ONCE, TRANSFER_HOST_TO_DEVICE_ALWAYS, TRANSFER_DEVICE_TO_HOST_ALWAYS, TRANSFER_DEVICE_TO_HOST_ALWAYS_BLOCKING -> //
                    buffer.putInt(1).putInt(2).putLong(3).putLong(4);
            case ALLOC -> {
                buffer.putLong(0).putInt(OBJECTS_IN_ALLOC);
                for (int i = 0; i < OBJECTS_IN_ALLOC; i++) {
                    buffer.putInt(i);
                }
            }
            case LAUNCH -> {
                buffer.putInt(0).putInt(1).putInt(LAUNCH_ARGUMENTS).putInt(2).putLong(3).putLong(4);
                buffer.put(TornadoVMBytecodes.PUSH_CONSTANT_ARGUMENT.value()).putInt(0);
                buffer.put(TornadoVMBytecodes.PUSH_REFERENCE_ARGUMENT.value()).putInt(1);
            }
        }
    }

    @Test
    public void skipOperandsConsumesExactlyTheOperandsOfEveryBytecode() {
        for (TornadoVMBytecodes bytecode : TornadoVMBytecodes.values()) {
            final ByteBuffer buffer = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
            buffer.put(TornadoVMBytecodes.INIT.value()); // read by the TornadoVMBytecodeResult constructor
            encode(buffer, bytecode);
            final int end = buffer.position();
            encode(buffer, TornadoVMBytecodes.END); // a sentinel after the bytecode under test

            final TornadoVMBytecodeResult code = new TornadoVMBytecodeResult(buffer.array(), buffer.position(), false);
            assertEquals(bytecode.value(), code.get());
            InterpreterUtilities.skipOperands(code, bytecode);
            assertEquals(end, code.position(), "operands of " + bytecode);
            assertEquals(TornadoVMBytecodes.END.value(), code.get(), "bytecode after " + bytecode);
        }
    }

    @Test
    public void skipOperandsWalksBytecodeWrittenByTheBuilder() {
        final TornadoVMBytecodeBuilder builder = new TornadoVMBytecodeBuilder(true, 1024);
        builder.begin(1, 2, 3);
        builder.emitAddDependency(0);
        builder.executionGraphBeginCapture(7);
        builder.barrier(0);
        builder.executionGraphEndCapture(7);
        builder.executionGraphLaunch(7);
        builder.executionGraphInvalidate(7);
        builder.end();

        final TornadoVMBytecodeResult code = new TornadoVMBytecodeResult(builder.getCode(), builder.getCodeSize(), false);
        InterpreterUtilities.skipOperands(code, TornadoVMBytecodes.INIT); // its opcode was read by the constructor

        final TornadoVMBytecodes[] expected = { TornadoVMBytecodes.CONTEXT, TornadoVMBytecodes.BEGIN, TornadoVMBytecodes.ADD_DEPENDENCY, TornadoVMBytecodes.CUDA_GRAPH_BEGIN_CAPTURE,
                TornadoVMBytecodes.BARRIER, TornadoVMBytecodes.CUDA_GRAPH_END_CAPTURE, TornadoVMBytecodes.CUDA_GRAPH_LAUNCH, TornadoVMBytecodes.CUDA_GRAPH_DESTROY, TornadoVMBytecodes.END };
        for (TornadoVMBytecodes bytecode : expected) {
            assertEquals(bytecode, TornadoVMBytecodes.fromValue(code.get()));
            InterpreterUtilities.skipOperands(code, bytecode);
        }
        assertEquals(builder.getCodeSize(), code.position());
    }
}
