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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.List;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.runtime.common.ColoursTerminal;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;

/**
 * The bytecode table and the legacy {@code bc:} lines, rendered without a
 * device: the device and the tasks are proxies that answer the few calls the renderers make.
 */
class BytecodeRenderingTest {

    private static final TerminalText PLAIN = new TerminalText(false);

    private static TornadoXPUDevice device() {
        return (TornadoXPUDevice) Proxy.newProxyInstance(TornadoXPUDevice.class.getClassLoader(), new Class<?>[] { TornadoXPUDevice.class }, (proxy, method, args) -> switch (method.getName()) {
            case "toString" -> "[CUDA] -- Test GPU";
            case "getTornadoVMBackend" -> TornadoVMBackendType.CUDA;
            case "hashCode" -> 1;
            case "equals" -> proxy == args[0];
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    private static SchedulableTask task(String id, String name, Access... accesses) {
        return (SchedulableTask) Proxy.newProxyInstance(SchedulableTask.class.getClassLoader(), new Class<?>[] { SchedulableTask.class }, (proxy, method, args) -> switch (method.getName()) {
            case "getId" -> id;
            case "getTaskName" -> name;
            case "getFullName" -> "task " + id + " - " + name;
            case "getArgumentsAccess" -> accesses;
            case "toString" -> id;
            case "hashCode" -> id.hashCode();
            case "equals" -> proxy == args[0];
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    /** a + b = c: two copy-ins, a launch that waits on both, a blocking copy-out. */
    private static BytecodeTrace vectorAddTrace(List<Object> objects) {
        final BytecodeTrace trace = new BytecodeTrace(device(), "main", 0, objects);
        trace.at(0);
        trace.alloc(objects.get(0), 4120, 0);
        trace.alloc(objects.get(1), 4120, 0);
        trace.alloc(objects.get(2), 4120, 0);
        trace.at(1);
        trace.copyInOnce(objects.get(0), 4120, 0, 0, 0, true);
        trace.at(2);
        trace.addDependency(7, 1);
        trace.at(3);
        trace.copyInOnce(objects.get(1), 4120, 0, 0, 0, false);
        trace.at(4);
        trace.addDependency(8, 1);
        trace.at(5);
        trace.launch(task("s0.t0", "vectorAdd"), 0, 0, 1);
        trace.at(6);
        trace.addDependency(9, 2);
        trace.at(7);
        trace.copyOutBlocking(objects.get(2), 4120, 0, 0, 2);
        trace.at(8);
        trace.dealloc(objects.get(0), false);
        trace.at(9);
        trace.end();
        return trace;
    }

    private static List<Object> vectorAddObjects() {
        return List.of(new FloatArray(1024), new FloatArray(1024), new FloatArray(1024));
    }

    @Test
    void tableNamesObjectsAndResolvesWhatEachBytecodeWaitsOn() {
        final String table = PrettyBytecodeRenderer.render(vectorAddTrace(vectorAddObjects()), PLAIN, 140);
        final String expected = """
                ╭─ TornadoVM bytecodes · plan 0 · s0 · [CUDA] -- Test GPU · thread main ──────────────────╮
                │ pc  bytecode             operand                 size  waits on  detail                 │
                │  0  + ALLOC              #0 FloatArray[1024]  4.0 KiB                                   │
                │  0  + ALLOC              #1 FloatArray[1024]  4.0 KiB                                   │
                │  0  + ALLOC              #2 FloatArray[1024]  4.0 KiB                                   │
                │  1  ⇡ COPY_IN_ONCE       #0 FloatArray[1024]  4.0 KiB                                   │
                │  3  ⇡ COPY_IN_ONCE       #1 FloatArray[1024]  4.0 KiB            present, not copied    │
                │  5  ▶ LAUNCH             s0.t0                         ← 1 3     vectorAdd              │
                │  7  ⇣ COPY_OUT_BLOCKING  #2 FloatArray[1024]  4.0 KiB  ← 5                              │
                │  8  − DEALLOC            #0 FloatArray[1024]                     kept for reuse         │
                ╰─ 10 bytecodes · ⇡ 1 copy in, 4.0 KiB (1 present) · ⇣ 1 copy out, 4.0 KiB · ▶ 1 launch ──╯""";
        assertEquals(expected, table);
    }

    @Test
    void aDependencyAfterAnUnloggedBytecodeWaitsOnThatBytecode() {
        final List<Object> objects = vectorAddObjects();
        final BytecodeTrace trace = new BytecodeTrace(device(), "main", 0, objects);
        trace.at(0);
        trace.copyInOnce(objects.get(0), 4120, 0, 0, 0, true);
        // pc 1 runs but logs nothing, as the copy of an atomics object does
        trace.at(1);
        trace.at(2);
        trace.addDependency(7, 1);
        trace.at(3);
        trace.launch(task("s0.t0", "vectorAdd"), 0, 0, 1);
        final BytecodeTrace.Row launch = trace.rows().get(trace.rows().size() - 1);
        assertArrayEquals(new int[] { 1 }, launch.waitsOn());
    }

    @Test
    void anUnknownStyleIsReported() {
        assertThrows(TornadoRuntimeException.class, () -> BytecodeStyle.parse("fancy"));
        assertEquals(BytecodeStyle.LEGACY, BytecodeStyle.parse(" Legacy "));
    }

    @Test
    void tableHasNoColourCodesWhenColourIsOff() {
        assertFalse(PrettyBytecodeRenderer.render(vectorAddTrace(vectorAddObjects()), PLAIN, 140).contains("\u001B["));
        assertTrue(PrettyBytecodeRenderer.render(vectorAddTrace(vectorAddObjects()), new TerminalText(true), 140).contains("\u001B["));
    }

    @Test
    void operandColumnIsCutToFitTheTerminal() {
        final String table = PrettyBytecodeRenderer.render(vectorAddTrace(vectorAddObjects()), PLAIN, 60);
        assertTrue(table.contains("│  5  ▶ LAUNCH             s0.t0 "), table);
        assertTrue(table.contains("#0 FloatArray[1…"), table);
    }

    @Test
    void longKernelNamesAreCutBeforeTheOperands() {
        final List<Object> objects = vectorAddObjects();
        final BytecodeTrace trace = new BytecodeTrace(device(), "main", 0, objects);
        trace.at(0);
        trace.alloc(objects.get(0), 4120, 0);
        trace.at(1);
        trace.launch(task("s0.t0", "aKernelWithAVeryLongNameThatWouldNotFitInTheTerminalOnItsOwnAndPushesTheTableOut"), 0, 0, 0);
        final String table = PrettyBytecodeRenderer.render(trace, PLAIN, 80);
        assertTrue(table.lines().allMatch(line -> TerminalText.width(line) <= 80), table);
        assertTrue(table.contains("│  0  + ALLOC   #0 FloatArray[1024]  4.0 KiB "), table);
        assertTrue(table.contains("│  1  ▶ LAUNCH  s0.t0                         aKernelWithAVeryLongName"), table);
        assertTrue(table.contains("…"), table);
    }

    @Test
    void titleNamesTheTaskGraphsThatRan() {
        final BytecodeTrace trace = new BytecodeTrace(device(), "main", 0, vectorAddObjects());
        for (int i = 0; i < 28; i++) {
            trace.at(i);
            trace.launch(task("layer_" + i + ".attention", "attention"), 0, 0, 0);
            trace.launch(task("layer_" + i + ".ffn", "ffn"), 0, 0, 0);
        }
        assertEquals("layer_0 … layer_27 (28 task graphs)", PrettyBytecodeRenderer.taskGraphs(trace));
        assertEquals("s0", PrettyBytecodeRenderer.taskGraphs(vectorAddTrace(vectorAddObjects())));
        final BytecodeTrace two = new BytecodeTrace(device(), "main", 0, vectorAddObjects());
        two.launch(task("s0.t0", "a"), 0, 0, 0);
        two.launch(task("s1.t0", "b"), 0, 0, 0);
        two.launch(task("s0.t1", "c"), 0, 0, 0);
        assertEquals("s0, s1", PrettyBytecodeRenderer.taskGraphs(two));
    }

    @Test
    void anExecutionGraphReplayIsNamedByTheProgramsTasks() {
        final BytecodeTrace replay = new BytecodeTrace(device(), "main", 1, vectorAddObjects(), List.of(task("layer_0.attention", "attention"), task("logits.projection", "projection")));
        replay.at(200);
        replay.graph(BytecodeTrace.Op.GRAPH_LAUNCH, 32);
        replay.at(201);
        replay.barrier(-1);
        final String table = PrettyBytecodeRenderer.render(replay, PLAIN, 140);
        assertTrue(table.startsWith("╭─ TornadoVM bytecodes · plan 1 · layer_0, logits · [CUDA] -- Test GPU · thread main "), table);
    }

    @Test
    void legacyLinesAreTheOldFormat() {
        final List<Object> objects = vectorAddObjects();
        final String log = LegacyBytecodeRenderer.render(vectorAddTrace(objects));
        final String[] lines = log.split("\n");
        assertEquals(ColoursTerminal.BLUE + "Interpreter instance running bytecodes for:  " + ColoursTerminal.RESET + "[CUDA] -- Test GPU" + ColoursTerminal.BLUE + " Running in thread:  "
                + ColoursTerminal.RESET + "main", lines[0]);
        assertEquals("bc: " + ColoursTerminal.RED + " ALLOC " + ColoursTerminal.RESET + objects.get(0) + " on " + ColoursTerminal.GREEN + " [CUDA] -- Test GPU " + ColoursTerminal.RESET
                + ", size=4120, batchSize=0", lines[1]);
        assertEquals("bc: " + ColoursTerminal.RED + " ADD_DEPENDENCY " + ColoursTerminal.RESET + " 7 to event list 1", lines[5]);
        assertEquals("bc: " + ColoursTerminal.RED + " LAUNCH " + ColoursTerminal.RESET + " task s0.t0 - vectorAdd on [CUDA] -- Test GPU, numThreadBatch=0, offset=0 [event list=1]", lines[8]);
        assertTrue(log.endsWith("bc: " + ColoursTerminal.RED + " END\n " + ColoursTerminal.RESET + "\n"), log);
    }

    @Test
    void captureIsIndentedInBothStyles() {
        final List<Object> objects = vectorAddObjects();
        final BytecodeTrace trace = new BytecodeTrace(device(), "main", 3, objects);
        trace.at(0);
        trace.graph(BytecodeTrace.Op.GRAPH_BEGIN_CAPTURE, 0);
        trace.capturing(true);
        trace.at(1);
        trace.launch(task("s0.t0", "k"), 0, 0, 0);
        trace.at(2);
        trace.graph(BytecodeTrace.Op.GRAPH_END_CAPTURE, 0);
        trace.capturing(false);
        final String table = PrettyBytecodeRenderer.render(trace, PLAIN, 140);
        assertTrue(table.contains("┌ GRAPH_CAPTURE"), table);
        assertTrue(table.contains("│ ▶ LAUNCH"), table);
        assertTrue(table.contains("└ GRAPH_END_CAPTURE"), table);
        final String[] legacy = LegacyBytecodeRenderer.render(trace).split("\n");
        assertTrue(legacy[2].startsWith("\tbc: "), legacy[2]);
        assertTrue(legacy[3].startsWith("bc: "), legacy[3]);
    }
}
