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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.graph.TornadoVMBytecodeResult;
import uk.ac.manchester.tornado.runtime.graph.TornadoVMBytecodes;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.AddDependency;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.Alloc;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.Barrier;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.BeginCapture;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.CopyInAlways;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.CopyInOnce;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.CopyOut;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.CopyOutBlocking;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.Dealloc;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.DestroyGraph;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.End;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.EndCapture;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.Launch;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.LaunchGraph;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.OnDevice;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.Persist;

/**
 * Decodes a task-graph's TornadoVM bytecode into {@link Instruction}s. This is the interpreter's
 * only description of the operand layout written by {@code TornadoVMBytecodeBuilder}.
 */
final class BytecodeDecoder {

    private BytecodeDecoder() {
    }

    /**
     * Decodes from the current position, just after BEGIN, up to and including END.
     *
     * @param code
     *     the bytecode, positioned just after BEGIN
     * @param where
     *     the device and plan, for error messages
     * @return the instructions; the last one is {@link End}
     * @throws TornadoRuntimeException
     *     on an opcode that is unknown or out of place, a LAUNCH argument that is neither a
     *     constant nor a reference, a capture that is never closed, or a missing END
     */
    static Instruction[] decode(TornadoVMBytecodeResult code, String where) {
        final List<Instruction> program = new ArrayList<>();
        // Open captures: graph id to the index of their BeginCapture, patched with the end index on EndCapture.
        final Map<Integer, Integer> openCaptures = new HashMap<>();

        while (code.hasRemaining()) {
            final int offset = code.position();
            final byte op = code.get();
            final Instruction instruction = switch (TornadoVMBytecodes.fromValue(op)) {
                case ALLOC -> {
                    final long batchSize = code.getLong();
                    final int[] objects = new int[code.getInt()];
                    for (int i = 0; i < objects.length; i++) {
                        objects[i] = code.getInt();
                    }
                    yield new Alloc(batchSize, objects);
                }
                case DEALLOC -> new Dealloc(code.getInt());
                case TRANSFER_HOST_TO_DEVICE_ONCE -> new CopyInOnce(code.getInt(), code.getInt(), code.getLong(), code.getLong());
                case TRANSFER_HOST_TO_DEVICE_ALWAYS -> new CopyInAlways(code.getInt(), code.getInt(), code.getLong(), code.getLong());
                case TRANSFER_DEVICE_TO_HOST_ALWAYS -> new CopyOut(code.getInt(), code.getInt(), code.getLong(), code.getLong());
                case TRANSFER_DEVICE_TO_HOST_ALWAYS_BLOCKING -> new CopyOutBlocking(code.getInt(), code.getInt(), code.getLong(), code.getLong());
                case LAUNCH -> decodeLaunch(code, where);
                case ADD_DEPENDENCY -> new AddDependency(code.getInt());
                case ON_DEVICE -> new OnDevice(code.getInt(), code.getInt());
                case PERSIST -> new Persist(code.getInt(), code.getInt());
                case BARRIER -> new Barrier(code.getInt());
                case CUDA_GRAPH_BEGIN_CAPTURE -> {
                    final int graphId = code.getInt();
                    openCaptures.put(graphId, program.size());
                    yield new BeginCapture(graphId, -1); // the end is patched in on END_CAPTURE
                }
                case CUDA_GRAPH_END_CAPTURE -> {
                    final int graphId = code.getInt();
                    final Integer begin = openCaptures.remove(graphId);
                    if (begin == null) {
                        throw malformed("CUDA_GRAPH_END_CAPTURE of graph %d without a matching CUDA_GRAPH_BEGIN_CAPTURE".formatted(graphId), offset, where);
                    }
                    program.set(begin, new BeginCapture(graphId, program.size()));
                    yield new EndCapture(graphId);
                }
                case CUDA_GRAPH_LAUNCH -> new LaunchGraph(code.getInt());
                case CUDA_GRAPH_DESTROY -> new DestroyGraph(code.getInt());
                case END -> new End();
                case INIT, BEGIN, CONTEXT, PUSH_CONSTANT_ARGUMENT, PUSH_REFERENCE_ARGUMENT -> throw malformed("Unexpected TornadoVM bytecode %s (0x%02x)".formatted(TornadoVMBytecodes.fromValue(op),
                        op), offset, where);
                case null -> throw malformed("Unknown TornadoVM bytecode 0x%02x".formatted(op), offset, where);
            };
            program.add(instruction);
            if (instruction instanceof End) {
                if (!openCaptures.isEmpty()) {
                    throw malformed("CUDA_GRAPH_BEGIN_CAPTURE of graph(s) %s never closed".formatted(openCaptures.keySet()), offset, where);
                }
                return program.toArray(Instruction[]::new);
            }
        }
        throw malformed("the bytecode has no END", code.position(), where);
    }

    private static Launch decodeLaunch(TornadoVMBytecodeResult code, String where) {
        final int stackFrame = code.getInt();
        final int task = code.getInt();
        final int argumentCount = code.getInt();
        final int slot = code.getInt();
        final long offset = code.getLong();
        final long batchThreads = code.getLong();
        final int[] arguments = new int[argumentCount];
        final boolean[] references = new boolean[argumentCount];
        for (int i = 0; i < argumentCount; i++) {
            final int argumentOffset = code.position();
            final byte kind = code.get();
            arguments[i] = code.getInt();
            if (kind == TornadoVMBytecodes.PUSH_REFERENCE_ARGUMENT.value()) {
                references[i] = true;
            } else if (kind != TornadoVMBytecodes.PUSH_CONSTANT_ARGUMENT.value()) {
                throw malformed("argument %d of the LAUNCH of task %d has opcode 0x%02x; expected PUSH_CONSTANT_ARGUMENT (0x%02x) or PUSH_REFERENCE_ARGUMENT (0x%02x)".formatted(i, task, kind,
                        TornadoVMBytecodes.PUSH_CONSTANT_ARGUMENT.value(), TornadoVMBytecodes.PUSH_REFERENCE_ARGUMENT.value()), argumentOffset, where);
            }
        }
        return new Launch(stackFrame, task, slot, offset, batchThreads, arguments, references);
    }

    private static TornadoRuntimeException malformed(String what, int offset, String where) {
        return new TornadoRuntimeException("%s at offset %d (%s)".formatted(what, offset, where));
    }
}
