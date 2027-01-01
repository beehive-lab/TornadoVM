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
package uk.ac.manchester.tornado.unittests.reductions;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.annotations.Reduce;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Graphs with a reduction are rewritten into a new graph, transfers included. The rewrite used to
 * drop every transfer when there were more than 15 inputs or outputs.
 *
 * <p>How to run:</p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.reductions.TestReductionsManyTransfers
 * </code>
 */
public class TestReductionsManyTransfers extends TornadoTestBase {

    private static final int SIZE = 1024;
    private static final int GRAPH_OUTPUTS = 16;

    private static void sum(int[] input, @Reduce int[] result) {
        for (@Parallel int i = 0; i < input.length; i++) {
            result[0] += input[i];
        }
    }

    private static void increment(int[] input, int[] output) {
        for (@Parallel int i = 0; i < output.length; i++) {
            output[i] = input[i] + 1;
        }
    }

    /** One reduction plus 16 maps: 17 inputs and 17 outputs. */
    @Test
    public void testMoreThanFifteenTransfers() throws TornadoExecutionPlanException {
        int[] reduceInput = new int[SIZE];
        Arrays.fill(reduceInput, 2);
        int[] result = new int[1];
        int[][] inputs = new int[GRAPH_OUTPUTS][SIZE];
        int[][] outputs = new int[GRAPH_OUTPUTS][SIZE];

        TaskGraph taskGraph = new TaskGraph("many").transferToDevice(DataTransferMode.EVERY_EXECUTION, reduceInput);
        for (int i = 0; i < GRAPH_OUTPUTS; i++) {
            Arrays.fill(inputs[i], i);
            taskGraph.transferToDevice(DataTransferMode.EVERY_EXECUTION, inputs[i]);
        }
        taskGraph.task("sum", TestReductionsManyTransfers::sum, reduceInput, result);
        for (int i = 0; i < GRAPH_OUTPUTS; i++) {
            taskGraph.task("map" + i, TestReductionsManyTransfers::increment, inputs[i], outputs[i]);
        }
        taskGraph.transferToHost(DataTransferMode.EVERY_EXECUTION, result);
        for (int i = 0; i < GRAPH_OUTPUTS; i++) {
            taskGraph.transferToHost(DataTransferMode.EVERY_EXECUTION, outputs[i]);
        }

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.execute();
        }

        assertEquals(2 * SIZE, result[0]);
        for (int i = 0; i < GRAPH_OUTPUTS; i++) {
            for (int value : outputs[i]) {
                assertEquals(i + 1, value, "output " + i);
            }
        }
    }
}
