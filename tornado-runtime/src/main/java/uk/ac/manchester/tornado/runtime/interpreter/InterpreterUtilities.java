/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2023, APT Group, Department of Computer Science,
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

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.runtime.common.ColoursTerminal;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.graph.TornadoVMBytecodeResult;
import uk.ac.manchester.tornado.runtime.graph.TornadoVMBytecodes;

public class InterpreterUtilities {

    /** Bytes of one LAUNCH argument: its PUSH_*_ARGUMENT opcode and its index. */
    static final int ARGUMENT_BYTES = Byte.BYTES + Integer.BYTES;

    public InterpreterUtilities() {
    }

    /**
     * Moves past the operands of a bytecode whose opcode has just been read. This is the
     * interpreter's single description of the operand layout written by
     * {@code TornadoVMBytecodeBuilder}; the switch is exhaustive, so a new bytecode does not
     * compile until its layout is described here.
     *
     * @param code
     *     the bytecode, positioned just after the opcode
     * @param bytecode
     *     the opcode that was read
     */
    public static void skipOperands(TornadoVMBytecodeResult code, TornadoVMBytecodes bytecode) {
        final int operandBytes = switch (bytecode) {
            case BEGIN, END -> 0;
            case ADD_DEPENDENCY, BARRIER, CONTEXT, DEALLOC, PUSH_CONSTANT_ARGUMENT, PUSH_REFERENCE_ARGUMENT, //
                    CUDA_GRAPH_BEGIN_CAPTURE, CUDA_GRAPH_END_CAPTURE, CUDA_GRAPH_LAUNCH, CUDA_GRAPH_DESTROY -> Integer.BYTES;
            case ON_DEVICE, PERSIST -> 2 * Integer.BYTES; // object, dependency
            case INIT -> 3 * Integer.BYTES; // contexts, stacks, dependency lists
            // object, dependency, offset, size
            case TRANSFER_HOST_TO_DEVICE_ONCE, TRANSFER_HOST_TO_DEVICE_ALWAYS, TRANSFER_DEVICE_TO_HOST_ALWAYS, TRANSFER_DEVICE_TO_HOST_ALWAYS_BLOCKING -> 2 * Integer.BYTES + 2 * Long.BYTES;
            case ALLOC -> {
                code.getLong(); // batch size
                yield code.getInt() * Integer.BYTES; // the objects
            }
            case LAUNCH -> {
                code.getInt(); // stack frame index
                code.getInt(); // task index
                final int numArgs = code.getInt();
                // dependency, offset, batch threads, then the arguments
                yield Integer.BYTES + 2 * Long.BYTES + numArgs * ARGUMENT_BYTES;
            }
        };
        code.position(code.position() + operandBytes);
    }

    static String debugHighLightBC(String bc) {
        return ColoursTerminal.RED + " " + bc + " " + ColoursTerminal.RESET;
    }

    static String debugHighLightNonExecBC(String bc) {
        return ColoursTerminal.YELLOW + " " + bc + " " + ColoursTerminal.RESET;
    }

    static String debugHighLightHelper(String info) {
        return ColoursTerminal.BLUE + info + " " + ColoursTerminal.RESET;
    }

    static String debugDeviceBC(TornadoXPUDevice device) {
        TornadoVMBackendType tornadoVMBackend = device.getTornadoVMBackend();
        if (tornadoVMBackend == TornadoVMBackendType.OPENCL) {
            return ColoursTerminal.CYAN + " " + device + " " + ColoursTerminal.RESET;
        } else if (tornadoVMBackend == TornadoVMBackendType.CUDA || tornadoVMBackend == TornadoVMBackendType.HIP) {
            return ColoursTerminal.GREEN + " " + device + " " + ColoursTerminal.RESET;
        }
        return ColoursTerminal.YELLOW + " " + device + " " + ColoursTerminal.RESET;
    }
}
