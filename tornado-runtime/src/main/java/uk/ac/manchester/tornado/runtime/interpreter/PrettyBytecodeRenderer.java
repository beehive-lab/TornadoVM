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
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.SequencedSet;
import java.util.stream.Collectors;

import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.interpreter.BytecodeTrace.Op;
import uk.ac.manchester.tornado.runtime.interpreter.BytecodeTrace.Row;
import uk.ac.manchester.tornado.runtime.interpreter.BytecodeTrace.Status;
import uk.ac.manchester.tornado.runtime.tasks.LibraryTask;

/**
 * The bytecodes of one execution as a table (the default style of {@code --printBytecodes}):
 *
 * <pre>
 * +- TornadoVM bytecodes . plan 0 . s0 . [NVIDIA CUDA] -- RTX 4090 . thread main -----+
 * | pc  bytecode             operand                 size  waits on  detail          |
 * |  0  + ALLOC              #0 FloatArray[1024]  4.0 KiB                            |
 * |  3  ^ COPY_IN_ONCE       #0 FloatArray[1024]  4.0 KiB                            |
 * |  5  > LAUNCH             s0.t0                         &lt;- 3 4    vectorAdd       |
 * |  7  v COPY_OUT_BLOCKING  #2 FloatArray[1024]  4.0 KiB  &lt;- 5                      |
 * +- 9 bytecodes . ^ 2 copies in, 8.0 KiB . v 1 copy out, 4.0 KiB . > 1 launch -----+
 * </pre>
 *
 * (drawn here in ASCII; the table uses box-drawing characters and arrows, as in
 * {@code BytecodeRenderingTest}).
 *
 * Objects are named by type, index in the plan and length instead of {@code toString()}, the device
 * and the task graphs are named once in the title, and the dependency slots are resolved: "waits on"
 * lists the program counters of the bytecodes whose events the row waited on. ADD_DEPENDENCY rows are
 * folded into that column, and the bytecodes captured into an execution graph hang off a vertical
 * guide. A LAUNCH names its task in the operand column and the Java method it runs in the detail
 * column, so that long kernel names do not push the sizes of the other rows to the right.
 */
final class PrettyBytecodeRenderer {

    private static final String[] HEADINGS = { "pc", "bytecode", "operand", "size", "batch", "offset", "waits on", "detail" };
    private static final int PC = 0;
    private static final int BYTECODE = 1;
    private static final int OPERAND = 2;
    private static final int SIZE = 3;
    private static final int BATCH = 4;
    private static final int OFFSET = 5;
    private static final int WAITS = 6;
    private static final int DETAIL = 7;

    private PrettyBytecodeRenderer() {
    }

    static String render(BytecodeTrace trace, TerminalText text, int terminalWidth) {
        final List<String[]> cells = new ArrayList<>();
        final List<Row> shown = new ArrayList<>();
        for (Row row : trace.rows()) {
            if (row.op() != Op.ADD_DEPENDENCY && row.op() != Op.END) {
                cells.add(cells(trace, row));
                shown.add(row);
            }
        }

        // Columns that are empty in every row are left out: batch and offset, in most plans.
        final boolean[] used = new boolean[HEADINGS.length];
        final int[] widths = new int[HEADINGS.length];
        for (int c = 0; c < HEADINGS.length; c++) {
            used[c] = c <= OPERAND;
        }
        for (String[] r : cells) {
            for (int c = OPERAND + 1; c < HEADINGS.length; c++) {
                used[c] |= !r[c].isEmpty();
            }
        }

        int fixed = 0;
        for (int c = 0; c < HEADINGS.length; c++) {
            if (!used[c]) {
                continue;
            }
            widths[c] = TerminalText.width(HEADINGS[c]);
            for (String[] r : cells) {
                widths[c] = Math.max(widths[c], TerminalText.width(r[c]));
            }
            if (c != OPERAND && c != DETAIL) {
                fixed += widths[c] + 2;
            }
        }
        // The detail column, then the operand column, give way when the table would be wider than the
        // terminal (box: 4 columns).
        final int room = terminalWidth - 4 - fixed - (used[DETAIL] ? 2 : 0);
        if (used[DETAIL]) {
            widths[DETAIL] = Math.min(widths[DETAIL], Math.max(16, room - widths[OPERAND]));
        }
        widths[OPERAND] = Math.min(widths[OPERAND], Math.max(16, room - widths[DETAIL]));

        final List<String> lines = new ArrayList<>();
        lines.add(line(text, HEADINGS, widths, used, null, true));
        for (int i = 0; i < cells.size(); i++) {
            lines.add(line(text, cells.get(i), widths, used, shown.get(i), false));
        }
        return text.box(title(text, trace), lines, footer(text, trace.rows()));
    }

    private static String title(TerminalText text, BytecodeTrace trace) {
        final String graphs = taskGraphs(trace);
        return text.paint(TerminalText.BOLD, "TornadoVM bytecodes") + text.paint(TerminalText.DIM, " \u00b7 plan " + trace.planId() + " \u00b7 ") //
                + (graphs.isEmpty() ? "" : graphs + text.paint(TerminalText.DIM, " \u00b7 ")) //
                + text.paint(deviceColour(trace.device()), String.valueOf(trace.device()).strip()) + text.paint(TerminalText.DIM, " \u00b7 thread " + trace.thread());
    }

    /**
     * The task graphs of the tasks the program launches, in program order, and of any other task the
     * execution launched: {@code s0}, {@code s0, s1}, or, when there are more than three, the first and
     * the last with the count, {@code layer_0 ... layer_27 (28 task graphs)}. The program's tasks count
     * even when their LAUNCH did not run, so that an execution-graph replay is named too. A task's id is
     * its graph's name and its own, joined by a dot.
     */
    static String taskGraphs(BytecodeTrace trace) {
        final SequencedSet<String> graphs = new LinkedHashSet<>();
        for (SchedulableTask task : trace.tasks()) {
            graphs.add(taskGraph(task));
        }
        for (Row row : trace.rows()) {
            if (row.op() == Op.LAUNCH) {
                graphs.add(taskGraph(row.task()));
            }
        }
        if (graphs.size() <= 3) {
            return String.join(", ", graphs);
        }
        return graphs.getFirst() + " \u2026 " + graphs.getLast() + " (" + graphs.size() + " task graphs)";
    }

    private static String taskGraph(SchedulableTask task) {
        final String id = task.getId();
        final int dot = id.lastIndexOf('.');
        return dot > 0 ? id.substring(0, dot) : id;
    }

    private static String deviceColour(TornadoXPUDevice device) {
        final TornadoVMBackendType backend = device == null ? null : device.getTornadoVMBackend();
        if (backend == TornadoVMBackendType.OPENCL) {
            return TerminalText.CYAN;
        }
        if (backend == TornadoVMBackendType.CUDA || backend == TornadoVMBackendType.HIP) {
            return TerminalText.GREEN;
        }
        return TerminalText.YELLOW;
    }

    private static String line(TerminalText text, String[] cells, int[] widths, boolean[] used, Row row, boolean heading) {
        final StringBuilder line = new StringBuilder();
        for (int c = 0; c < cells.length; c++) {
            if (!used[c]) {
                continue;
            }
            if (!line.isEmpty()) {
                line.append("  ");
            }
            final String cell = (c == OPERAND || c == DETAIL) ? TerminalText.truncate(cells[c], widths[c]) : cells[c];
            final String painted = heading ? text.paint(TerminalText.DIM, cell) : text.paint(style(row, c), cell);
            line.append((c == PC || c == SIZE || c == BATCH || c == OFFSET) ? TerminalText.padLeft(painted, widths[c]) : TerminalText.padRight(painted, widths[c]));
        }
        return line.toString().stripTrailing();
    }

    private static String style(Row row, int column) {
        return switch (column) {
            case PC -> TerminalText.DIM;
            case BYTECODE -> switch (row.op()) {
                case COPY_IN_ONCE -> row.status() == Status.PRESENT ? TerminalText.YELLOW : TerminalText.CYAN;
                case COPY_IN_ALWAYS, COPY_OUT, COPY_OUT_BLOCKING, STREAM_IN_ATOMIC -> TerminalText.CYAN;
                case LAUNCH -> TerminalText.BOLD + TerminalText.GREEN;
                case DEVICE_LAUNCH -> TerminalText.GREEN;
                case BARRIER -> TerminalText.MAGENTA;
                case GRAPH_BEGIN_CAPTURE, GRAPH_END_CAPTURE, GRAPH_LAUNCH, GRAPH_DESTROY -> TerminalText.BLUE;
                default -> TerminalText.DIM;
            };
            case WAITS -> TerminalText.MAGENTA;
            case DETAIL -> row.op() == Op.LAUNCH ? "" : TerminalText.YELLOW;
            default -> "";
        };
    }

    private static String[] cells(BytecodeTrace trace, Row row) {
        final String[] cells = new String[HEADINGS.length];
        Arrays.fill(cells, "");
        cells[PC] = row.op() == Op.DEVICE_LAUNCH ? "" : String.valueOf(row.pc());
        final boolean guide = row.inCapture() && row.op() != Op.GRAPH_END_CAPTURE;
        cells[BYTECODE] = (guide ? "\u2502 " : "") + bytecode(row);
        cells[OPERAND] = operand(trace, row);
        if (row.size() > 0) {
            cells[SIZE] = TerminalText.bytes(row.size());
        }
        if (row.batchSize() > 0) {
            cells[BATCH] = row.op() == Op.LAUNCH ? row.batchSize() + " threads" : TerminalText.bytes(row.batchSize());
        }
        if (row.offset() > 0) {
            cells[OFFSET] = String.valueOf(row.offset());
        }
        if (row.waitsOn().length > 0) {
            cells[WAITS] = "\u2190 " + Arrays.stream(row.waitsOn()).mapToObj(String::valueOf).collect(Collectors.joining(" "));
        }
        cells[DETAIL] = detail(row);
        return cells;
    }

    private static String bytecode(Row row) {
        return switch (row.op()) {
            case ALLOC -> "+ ALLOC";
            case DEALLOC, DEALLOC_SKIPPED -> "\u2212 DEALLOC";
            case ON_DEVICE -> "\u25c7 ON_DEVICE";
            case PERSIST -> "\u25c7 PERSIST";
            case COPY_IN_ONCE -> "\u21e1 COPY_IN_ONCE";
            case COPY_IN_ALWAYS -> "\u21e1 COPY_IN_ALWAYS";
            case COPY_OUT -> "\u21e3 COPY_OUT";
            case COPY_OUT_BLOCKING -> "\u21e3 COPY_OUT_BLOCKING";
            case STREAM_IN_ATOMIC -> "\u21e1 ATOMICS_IN";
            case LAUNCH -> "\u25b6 LAUNCH";
            case DEVICE_LAUNCH -> "  ".repeat(Math.max(0, row.value() - 1)) + "  \u21b3 DEVICE_LAUNCH";
            case ADD_DEPENDENCY -> "ADD_DEPENDENCY";
            case BARRIER -> "\u25a0 BARRIER";
            case GRAPH_BEGIN_CAPTURE -> "\u250c GRAPH_CAPTURE";
            case GRAPH_END_CAPTURE -> "\u2514 GRAPH_END_CAPTURE";
            case GRAPH_LAUNCH -> "\u25c6 GRAPH_LAUNCH";
            case GRAPH_DESTROY -> "\u25c6 GRAPH_DESTROY";
            case END -> "END";
        };
    }

    private static String operand(BytecodeTrace trace, Row row) {
        return switch (row.op()) {
            case LAUNCH -> row.task().getId();
            case DEVICE_LAUNCH -> row.text();
            case GRAPH_BEGIN_CAPTURE, GRAPH_END_CAPTURE, GRAPH_LAUNCH, GRAPH_DESTROY -> "graph " + row.value();
            case STREAM_IN_ATOMIC -> "atomics buffer";
            default -> trace.describe(row.object());
        };
    }

    private static String detail(Row row) {
        return switch (row.op()) {
            case COPY_IN_ONCE -> row.status() == Status.PRESENT ? "present, not copied" : "";
            case DEALLOC -> row.status() == Status.FREED ? "freed" : "kept for reuse";
            case DEALLOC_SKIPPED -> "kept, a graph holds it";
            case ON_DEVICE -> "already on the device";
            case PERSIST -> "stays on the device";
            case LAUNCH -> row.task().getTaskName() + (row.task() instanceof LibraryTask ? " (library call)" : "");
            case DEVICE_LAUNCH -> "depth " + row.value() + ", grid set on the device";
            default -> "";
        };
    }

    private static String footer(TerminalText text, List<Row> rows) {
        int bytecodes = 0;
        int copiesIn = 0;
        int present = 0;
        int copiesOut = 0;
        int launches = 0;
        long bytesIn = 0;
        long bytesOut = 0;
        int lastPc = -1;
        for (Row row : rows) {
            if (row.pc() != lastPc && row.op() != Op.DEVICE_LAUNCH) {
                bytecodes++;
                lastPc = row.pc();
            }
            switch (row.op()) {
                case COPY_IN_ONCE, COPY_IN_ALWAYS -> {
                    if (row.status() == Status.PRESENT) {
                        present++;
                    } else {
                        copiesIn++;
                        bytesIn += row.batchSize() > 0 ? row.batchSize() : row.size();
                    }
                }
                case COPY_OUT, COPY_OUT_BLOCKING -> {
                    copiesOut++;
                    bytesOut += row.batchSize() > 0 ? row.batchSize() : row.size();
                }
                case LAUNCH -> launches++;
                default -> {
                }
            }
        }
        final List<String> parts = new ArrayList<>();
        parts.add(plural(bytecodes, "bytecode", "bytecodes"));
        if (copiesIn > 0 || present > 0) {
            parts.add(text.paint(TerminalText.CYAN, "\u21e1 " + plural(copiesIn, "copy", "copies") + " in, " + TerminalText.bytes(bytesIn)) //
                    + (present > 0 ? text.paint(TerminalText.YELLOW, " (" + present + " present)") : ""));
        }
        if (copiesOut > 0) {
            parts.add(text.paint(TerminalText.CYAN, "\u21e3 " + plural(copiesOut, "copy", "copies") + " out, " + TerminalText.bytes(bytesOut)));
        }
        if (launches > 0) {
            parts.add(text.paint(TerminalText.GREEN, "\u25b6 " + plural(launches, "launch", "launches")));
        }
        return String.join(text.paint(TerminalText.DIM, " \u00b7 "), parts);
    }

    private static String plural(int count, String one, String many) {
        return count + " " + (count == 1 ? one : many);
    }
}
