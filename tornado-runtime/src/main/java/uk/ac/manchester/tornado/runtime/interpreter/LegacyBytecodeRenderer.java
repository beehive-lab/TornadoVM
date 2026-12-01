/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2025, APT Group, Department of Computer Science,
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

import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.interpreter.BytecodeTrace.Row;

/**
 * The bytecode log as it was before the table: one {@code bc:} line per bytecode
 * ({@code -Dtornado.print.bytecodes.style=legacy}). The format strings are the old ones, unchanged.
 */
final class LegacyBytecodeRenderer {

    private LegacyBytecodeRenderer() {
    }

    static String render(BytecodeTrace trace) {
        final StringBuilder log = new StringBuilder();
        log.append(InterpreterUtilities.debugHighLightHelper("Interpreter instance running bytecodes for: ")).append(trace.device()).append(InterpreterUtilities.debugHighLightHelper(
                " Running in thread: ")).append(trace.thread()).append("\n");
        for (Row row : trace.rows()) {
            if (row.inCapture() && isIndentedInCapture(row.op())) {
                log.append("\t");
            }
            log.append(line(row, trace.device())).append("\n");
        }
        return log.toString();
    }

    /** The bytecodes the old log indented with a tab inside an execution-graph capture. */
    private static boolean isIndentedInCapture(BytecodeTrace.Op op) {
        return switch (op) {
            case ALLOC, COPY_IN_ONCE, COPY_IN_ALWAYS, COPY_OUT, COPY_OUT_BLOCKING, STREAM_IN_ATOMIC, LAUNCH, DEVICE_LAUNCH -> true;
            default -> false;
        };
    }

    static String line(Row row, TornadoXPUDevice device) {
        final Object object = row.object();
        return switch (row.op()) {
            case ALLOC -> String.format("bc: %s%s on %s, size=%d, batchSize=%d", //
                    InterpreterUtilities.debugHighLightBC("ALLOC"), //
                    object, //
                    InterpreterUtilities.debugDeviceBC(device), //
                    row.size(), //
                    row.batchSize());
            case DEALLOC -> {
                final boolean freed = row.status() == BytecodeTrace.Status.FREED;
                yield String.format("bc: %s[0x%x] %s [Status:%s] on %s", //
                        freed ? InterpreterUtilities.debugHighLightBC("DEALLOC") : InterpreterUtilities.debugHighLightNonExecBC("DEALLOC"), //
                        object.hashCode(), //
                        object, //
                        InterpreterUtilities.debugHighLightNonExecBC(freed ? "Freed" : "Persisted"), //
                        InterpreterUtilities.debugDeviceBC(device));
            }
            case DEALLOC_SKIPPED -> "bc: " + InterpreterUtilities.debugHighLightNonExecBC("DEALLOC") + " [SKIPPED - execution graph active] " + object;
            case ON_DEVICE -> String.format("bc: %s[0x%x] %s on %s", //
                    InterpreterUtilities.debugHighLightBC("ON_DEVICE"), //
                    object.hashCode(), //
                    object, //
                    InterpreterUtilities.debugDeviceBC(device));
            case PERSIST -> String.format("bc: %s[0x%x] %s on %s", //
                    InterpreterUtilities.debugHighLightBC("PERSIST"), //
                    object.hashCode(), //
                    object, //
                    InterpreterUtilities.debugDeviceBC(device));
            case COPY_IN_ONCE -> {
                final boolean transferred = row.status() == BytecodeTrace.Status.TRANSFERRED;
                yield String.format("bc: %s [Object Hash Code=0x%x] %s on %s, size=%d, batchSize=%d, offset=%d [event list=%d], [Status:%s] ", //
                        transferred ? InterpreterUtilities.debugHighLightBC("TRANSFER_HOST_TO_DEVICE_ONCE") : InterpreterUtilities.debugHighLightNonExecBC("TRANSFER_HOST_TO_DEVICE_ONCE"), //
                        object.hashCode(), //
                        object, //
                        InterpreterUtilities.debugDeviceBC(device), //
                        row.size(), //
                        row.batchSize(), //
                        row.offset(), //
                        row.slot(), //
                        InterpreterUtilities.debugHighLightNonExecBC(transferred ? "Transferred" : "Present"));
            }
            case COPY_IN_ALWAYS -> String.format("bc: %s [0x%x] %s on %s, size=%d, batchSize=%d, offset=%d [event list=%d]", //
                    InterpreterUtilities.debugHighLightBC("TRANSFER_HOST_TO_DEVICE_ALWAYS"), //
                    object.hashCode(), //
                    object, //
                    InterpreterUtilities.debugDeviceBC(device), //
                    row.size(), //
                    row.batchSize(), //
                    row.offset(), //
                    row.slot());
            case COPY_OUT -> String.format("bc: " //
                    + InterpreterUtilities.debugHighLightBC("TRANSFER_DEVICE_TO_HOST_ALWAYS") //
                    + "[0x%x] %s on %s, size=%d, batchSize=%d, offset=%d [event list=%d]", //
                    object.hashCode(), //
                    object, //
                    InterpreterUtilities.debugDeviceBC(device), //
                    row.size(), //
                    row.batchSize(), //
                    row.offset(), //
                    row.slot());
            case COPY_OUT_BLOCKING -> String.format("bc: " //
                    + InterpreterUtilities.debugHighLightBC("TRANSFER_DEVICE_TO_HOST_ALWAYS_BLOCKING") //
                    + " [0x%x] %s on %s, size=%d, sizeBatch=%d, offset=%d [event list=%d]", //
                    object.hashCode(), //
                    object, //
                    InterpreterUtilities.debugDeviceBC(device), //
                    row.size(), //
                    row.batchSize(), //
                    row.offset(), //
                    row.slot());
            case STREAM_IN_ATOMIC -> String.format("bc: " //
                    + InterpreterUtilities.debugHighLightBC("STREAM_IN") //
                    + "  ATOMIC [0x%x] %s on %s, batchSize=%d, offset=%d [event list=%d]", //
                    object.hashCode(), //
                    object, //
                    device, //
                    0, //
                    0, //
                    row.slot());
            case LAUNCH -> String.format("bc: " + InterpreterUtilities.debugHighLightBC("LAUNCH") //
                    + " %s on %s, numThreadBatch=%d, offset=%d [event list=%d]", //
                    row.task().getFullName(), //
                    device, //
                    row.batchSize(), //
                    row.offset(), //
                    row.slot());
            case DEVICE_LAUNCH -> "bc: " + InterpreterUtilities.debugHighLightBC("  DEVICE_LAUNCH") + row.text() + "  (depth " + row.value() + ", grid set on the device)";
            case ADD_DEPENDENCY -> String.format("bc: " //
                    + InterpreterUtilities.debugHighLightBC("ADD_DEPENDENCY") //
                    + " %s to event list %d", //
                    row.value(), //
                    row.slot());
            case BARRIER -> String.format("bc: " //
                    + InterpreterUtilities.debugHighLightBC("BARRIER") //
                    + " event-list %d", //
                    row.slot());
            case GRAPH_BEGIN_CAPTURE -> graphLine("EXECUTION_GRAPH_BEGIN_CAPTURE", row);
            case GRAPH_END_CAPTURE -> graphLine("EXECUTION_GRAPH_END_CAPTURE", row);
            case GRAPH_LAUNCH -> graphLine("EXECUTION_GRAPH_LAUNCH", row);
            case GRAPH_DESTROY -> graphLine("EXECUTION_GRAPH_DESTROY", row);
            case END -> "bc: " + InterpreterUtilities.debugHighLightBC("END\n");
        };
    }

    private static String graphLine(String bytecode, Row row) {
        return "bc: " + InterpreterUtilities.debugHighLightBC(bytecode) + " graphId=" + row.value();
    }
}
