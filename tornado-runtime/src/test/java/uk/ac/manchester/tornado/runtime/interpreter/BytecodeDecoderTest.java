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
package uk.ac.manchester.tornado.runtime.interpreter;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.graph.TornadoVMBytecodeBuilder;
import uk.ac.manchester.tornado.runtime.graph.TornadoVMBytecodeResult;
import uk.ac.manchester.tornado.runtime.graph.TornadoVMBytecodes;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.Alloc;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.BeginCapture;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.CopyInOnce;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.CopyOutBlocking;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.End;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.Launch;

/**
 * Checks {@link BytecodeDecoder}, the interpreter's only description of the operand layout,
 * against the bytecode {@link TornadoVMBytecodeBuilder} writes.
 *
 * <p>
 * Run with: {@code mvn -Pjdk21 -pl tornado-runtime test-compile org.apache.maven.plugins:maven-surefire-plugin:3.5.4:test -DskipTests=false
 * -DuseModulePath=false '-DargLine=--enable-preview --add-modules=jdk.incubator.vector' -Dtest=BytecodeDecoderTest}
 */
public class BytecodeDecoderTest {

    private static final String WHERE = "test";

    /** TornadoVMBytecodeResult's constructor is package-private to the graph compiler. */
    private static TornadoVMBytecodeResult result(byte[] code, int size) {
        try {
            Constructor<TornadoVMBytecodeResult> constructor = TornadoVMBytecodeResult.class.getDeclaredConstructor(byte[].class, int.class, boolean.class);
            constructor.setAccessible(true);
            return constructor.newInstance(code, size, false);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * Bytecode written by hand in the assembler's layout (the assembler is private to the builder,
     * and the builder emits transfers and launches only from graph nodes), positioned after BEGIN.
     */
    private static TornadoVMBytecodeResult handWritten(Consumer<ByteBuffer> body) {
        final ByteBuffer buffer = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put(TornadoVMBytecodes.INIT.value()); // read by the TornadoVMBytecodeResult constructor
        body.accept(buffer);
        return result(buffer.array(), buffer.position());
    }

    @Test
    public void decodesEveryInstructionWithItsOperands() {
        final TornadoVMBytecodeResult code = handWritten(buffer -> {
            buffer.put(TornadoVMBytecodes.ALLOC.value()).putLong(64).putInt(3).putInt(0).putInt(1).putInt(2);
            buffer.put(TornadoVMBytecodes.TRANSFER_HOST_TO_DEVICE_ONCE.value()).putInt(1).putInt(2).putLong(3).putLong(4);
            buffer.put(TornadoVMBytecodes.TRANSFER_HOST_TO_DEVICE_ALWAYS.value()).putInt(1).putInt(2).putLong(3).putLong(4);
            buffer.put(TornadoVMBytecodes.LAUNCH.value()).putInt(5).putInt(6).putInt(2).putInt(7).putLong(8).putLong(9);
            buffer.put(TornadoVMBytecodes.PUSH_CONSTANT_ARGUMENT.value()).putInt(10);
            buffer.put(TornadoVMBytecodes.PUSH_REFERENCE_ARGUMENT.value()).putInt(11);
            buffer.put(TornadoVMBytecodes.ADD_DEPENDENCY.value()).putInt(7);
            buffer.put(TornadoVMBytecodes.ON_DEVICE.value()).putInt(1).putInt(2);
            buffer.put(TornadoVMBytecodes.PERSIST.value()).putInt(1).putInt(2);
            buffer.put(TornadoVMBytecodes.TRANSFER_DEVICE_TO_HOST_ALWAYS.value()).putInt(1).putInt(2).putLong(3).putLong(4);
            buffer.put(TornadoVMBytecodes.TRANSFER_DEVICE_TO_HOST_ALWAYS_BLOCKING.value()).putInt(12).putInt(13).putLong(14).putLong(15);
            buffer.put(TornadoVMBytecodes.BARRIER.value()).putInt(0);
            buffer.put(TornadoVMBytecodes.DEALLOC.value()).putInt(1);
            buffer.put(TornadoVMBytecodes.END.value());
        });

        final Instruction[] program = BytecodeDecoder.decode(code, WHERE);

        assertEquals(List.of(TornadoVMBytecodes.ALLOC, TornadoVMBytecodes.TRANSFER_HOST_TO_DEVICE_ONCE, TornadoVMBytecodes.TRANSFER_HOST_TO_DEVICE_ALWAYS, TornadoVMBytecodes.LAUNCH,
                TornadoVMBytecodes.ADD_DEPENDENCY, TornadoVMBytecodes.ON_DEVICE, TornadoVMBytecodes.PERSIST, TornadoVMBytecodes.TRANSFER_DEVICE_TO_HOST_ALWAYS,
                TornadoVMBytecodes.TRANSFER_DEVICE_TO_HOST_ALWAYS_BLOCKING, TornadoVMBytecodes.BARRIER, TornadoVMBytecodes.DEALLOC, TornadoVMBytecodes.END), Arrays.stream(program).map(
                        Instruction::bytecodeOf).toList());

        final Alloc alloc = assertInstanceOf(Alloc.class, program[0]);
        assertEquals(64, alloc.batchSize());
        assertArrayEquals(new int[] { 0, 1, 2 }, alloc.objects());
        assertEquals(new CopyInOnce(1, 2, 3, 4), program[1]);

        final Launch launch = assertInstanceOf(Launch.class, program[3]);
        assertEquals(5, launch.stackFrame());
        assertEquals(6, launch.task());
        assertEquals(7, launch.slot());
        assertEquals(8, launch.offset());
        assertEquals(9, launch.batchThreads());
        assertArrayEquals(new int[] { 10, 11 }, launch.arguments());
        assertArrayEquals(new boolean[] { false, true }, launch.references());

        assertEquals(new CopyOutBlocking(12, 13, 14, 15), program[8]);
    }

    @Test
    public void decodesTheBytecodeOfTheBuilderAndPairsItsCaptures() {
        final TornadoVMBytecodeBuilder builder = new TornadoVMBytecodeBuilder(true, 1024);
        builder.begin(1, 2, 3);
        builder.emitAddDependency(0);
        builder.executionGraphBeginCapture(7);
        builder.barrier(0);
        builder.executionGraphEndCapture(7);
        builder.executionGraphLaunch(7);
        builder.executionGraphInvalidate(7);
        builder.end();

        final TornadoVMBytecodeResult code = result(builder.getCode(), builder.getCodeSize());
        // What the interpreter's constructor reads before decoding: the rest of INIT, CONTEXT 0, BEGIN.
        code.getLong();
        code.getInt();
        assertEquals(TornadoVMBytecodes.CONTEXT.value(), code.get());
        code.getInt();
        assertEquals(TornadoVMBytecodes.BEGIN.value(), code.get());

        final Instruction[] program = BytecodeDecoder.decode(code, WHERE);

        assertEquals(List.of(TornadoVMBytecodes.ADD_DEPENDENCY, TornadoVMBytecodes.CUDA_GRAPH_BEGIN_CAPTURE, TornadoVMBytecodes.BARRIER, TornadoVMBytecodes.CUDA_GRAPH_END_CAPTURE,
                TornadoVMBytecodes.CUDA_GRAPH_LAUNCH, TornadoVMBytecodes.CUDA_GRAPH_DESTROY, TornadoVMBytecodes.END), Arrays.stream(program).map(Instruction::bytecodeOf).toList());
        assertEquals(new BeginCapture(7, 3), program[1]);
        assertInstanceOf(End.class, program[program.length - 1]);
        assertEquals(builder.getCodeSize(), code.position());
    }

    @Test
    public void rejectsAnUnknownOpcodeWithItsOffset() {
        final TornadoVMBytecodeResult code = handWritten(buffer -> buffer.put(TornadoVMBytecodes.BARRIER.value()).putInt(0).put((byte) 99));
        final TornadoRuntimeException e = assertThrows(TornadoRuntimeException.class, () -> BytecodeDecoder.decode(code, WHERE));
        assertTrue(e.getMessage().contains("Unknown TornadoVM bytecode 0x63 at offset 6 (test)"), e.getMessage());
    }

    @Test
    public void rejectsAnArgumentOpcodeOutsideALaunch() {
        final TornadoVMBytecodeResult code = handWritten(buffer -> buffer.put(TornadoVMBytecodes.PUSH_CONSTANT_ARGUMENT.value()).putInt(0));
        final TornadoRuntimeException e = assertThrows(TornadoRuntimeException.class, () -> BytecodeDecoder.decode(code, WHERE));
        assertTrue(e.getMessage().contains("Unexpected TornadoVM bytecode PUSH_CONSTANT_ARGUMENT"), e.getMessage());
    }

    @Test
    public void rejectsALaunchArgumentThatIsNeitherConstantNorReference() {
        final TornadoVMBytecodeResult code = handWritten(buffer -> {
            buffer.put(TornadoVMBytecodes.LAUNCH.value()).putInt(0).putInt(4).putInt(1).putInt(-1).putLong(0).putLong(0);
            buffer.put(TornadoVMBytecodes.BARRIER.value()).putInt(0);
            buffer.put(TornadoVMBytecodes.END.value());
        });
        final TornadoRuntimeException e = assertThrows(TornadoRuntimeException.class, () -> BytecodeDecoder.decode(code, WHERE));
        assertTrue(e.getMessage().contains("argument 0 of the LAUNCH of task 4 has opcode 0x10"), e.getMessage());
    }

    @Test
    public void rejectsACaptureThatIsNeverClosed() {
        final TornadoVMBytecodeResult code = handWritten(buffer -> {
            buffer.put(TornadoVMBytecodes.CUDA_GRAPH_BEGIN_CAPTURE.value()).putInt(3);
            buffer.put(TornadoVMBytecodes.END.value());
        });
        final TornadoRuntimeException e = assertThrows(TornadoRuntimeException.class, () -> BytecodeDecoder.decode(code, WHERE));
        assertTrue(e.getMessage().contains("graph(s) [3] never closed"), e.getMessage());
    }

    @Test
    public void rejectsBytecodeWithoutEnd() {
        final TornadoVMBytecodeResult code = handWritten(buffer -> buffer.put(TornadoVMBytecodes.BARRIER.value()).putInt(0));
        final TornadoRuntimeException e = assertThrows(TornadoRuntimeException.class, () -> BytecodeDecoder.decode(code, WHERE));
        assertTrue(e.getMessage().contains("the bytecode has no END"), e.getMessage());
    }
}
