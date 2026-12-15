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

import uk.ac.manchester.tornado.runtime.graph.TornadoVMBytecodes;

/**
 * One decoded TornadoVM bytecode: what the interpreter runs. {@link BytecodeDecoder} turns a
 * task-graph's bytecode into an array of these once, when the interpreter is built, so the
 * operand layout is read in one place and an execution never parses bytes.
 *
 * <p>
 * The interface is sealed, so a {@code switch} over an instruction is checked for exhaustiveness
 * by the compiler: a new instruction does not compile until the interpreter runs it.
 *
 * <p>
 * Fields named {@code slot} are dependency slots ({@link EventLists}): the operation waits on the
 * slot's wait-list and then starts it over. {@link EventLists#NO_SLOT} means it waits on nothing.
 * Object indices index the task-graph's objects; task indices its tasks.
 */
sealed interface Instruction {

    /** ALLOC: allocates (or reuses) the device buffers of some objects, in chunks of {@code batchSize} bytes when non-zero. */
    record Alloc(long batchSize, int[] objects) implements Instruction {
    }

    /** DEALLOC: frees an object's device buffer, unless it is locked for reuse. */
    record Dealloc(int object) implements Instruction {
    }

    /** TRANSFER_HOST_TO_DEVICE_ONCE: uploads an object unless its device copy is already current. */
    record CopyInOnce(int object, int slot, long offset, long batchSize) implements Instruction {
    }

    /** TRANSFER_HOST_TO_DEVICE_ALWAYS: uploads an object on every execution. */
    record CopyInAlways(int object, int slot, long offset, long batchSize) implements Instruction {
    }

    /** TRANSFER_DEVICE_TO_HOST_ALWAYS: a copy-out that is not the last one, read asynchronously where possible. */
    record CopyOut(int object, int slot, long offset, long batchSize) implements Instruction {
    }

    /** TRANSFER_DEVICE_TO_HOST_ALWAYS_BLOCKING: the last copy-out, which waits for the data. */
    record CopyOutBlocking(int object, int slot, long offset, long batchSize) implements Instruction {
    }

    /**
     * LAUNCH: runs a task. Argument {@code i} is the constant {@code arguments[i]} or, where
     * {@code references[i]}, the object {@code arguments[i]}.
     */
    record Launch(int stackFrame, int task, int slot, long offset, long batchThreads, int[] arguments, boolean[] references) implements Instruction {
        int argumentCount() {
            return arguments.length;
        }
    }

    /** ADD_DEPENDENCY: appends the event of the operation just issued to a slot's wait-list. */
    record AddDependency(int slot) implements Instruction {
    }

    /** ON_DEVICE: an object that is already on the device; only logged. */
    record OnDevice(int object, int slot) implements Instruction {
    }

    /** PERSIST: an object kept on the device for a later task-graph; only logged. */
    record Persist(int object, int slot) implements Instruction {
    }

    /** BARRIER: a marker that completes once the work issued before it has. */
    record Barrier(int slot) implements Instruction {
    }

    /**
     * CUDA_GRAPH_BEGIN_CAPTURE: opens the capture of an execution graph, or, once the graph exists,
     * jumps to {@code end}: the index of the matching {@link EndCapture}.
     */
    record BeginCapture(int graphId, int end) implements Instruction {
    }

    /** CUDA_GRAPH_END_CAPTURE: closes a capture and instantiates the graph. */
    record EndCapture(int graphId) implements Instruction {
    }

    /** CUDA_GRAPH_LAUNCH: launches an instantiated execution graph. */
    record LaunchGraph(int graphId) implements Instruction {
    }

    /** CUDA_GRAPH_DESTROY: destroys an execution graph. */
    record DestroyGraph(int graphId) implements Instruction {
    }

    /** END: the end of the task-graph's bytecode. */
    record End() implements Instruction {
    }

    /** The bytecode an instruction was decoded from, for logs and messages. */
    static TornadoVMBytecodes bytecodeOf(Instruction instruction) {
        return switch (instruction) {
            case Alloc _alloc -> TornadoVMBytecodes.ALLOC;
            case Dealloc _dealloc -> TornadoVMBytecodes.DEALLOC;
            case CopyInOnce _copy -> TornadoVMBytecodes.TRANSFER_HOST_TO_DEVICE_ONCE;
            case CopyInAlways _copy -> TornadoVMBytecodes.TRANSFER_HOST_TO_DEVICE_ALWAYS;
            case CopyOut _copy -> TornadoVMBytecodes.TRANSFER_DEVICE_TO_HOST_ALWAYS;
            case CopyOutBlocking _copy -> TornadoVMBytecodes.TRANSFER_DEVICE_TO_HOST_ALWAYS_BLOCKING;
            case Launch _launch -> TornadoVMBytecodes.LAUNCH;
            case AddDependency _dependency -> TornadoVMBytecodes.ADD_DEPENDENCY;
            case OnDevice _onDevice -> TornadoVMBytecodes.ON_DEVICE;
            case Persist _persist -> TornadoVMBytecodes.PERSIST;
            case Barrier _barrier -> TornadoVMBytecodes.BARRIER;
            case BeginCapture _begin -> TornadoVMBytecodes.CUDA_GRAPH_BEGIN_CAPTURE;
            case EndCapture _end -> TornadoVMBytecodes.CUDA_GRAPH_END_CAPTURE;
            case LaunchGraph _launch -> TornadoVMBytecodes.CUDA_GRAPH_LAUNCH;
            case DestroyGraph _destroy -> TornadoVMBytecodes.CUDA_GRAPH_DESTROY;
            case End _end -> TornadoVMBytecodes.END;
        };
    }
}
