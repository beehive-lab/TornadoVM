/*
 * Copyright (c) 2013-2020, APT Group, Department of Computer Science,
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

package uk.ac.manchester.tornado.unittests.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Tasks of one plan that run the same method get the same kernel source, which a backend may build
 * once. Each task must still run with its own arguments, and closing a plan must not take the kernel
 * away from another one.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.tasks.TestTasksSharingAKernel
 * </code>
 */
public class TestTasksSharingAKernel extends TornadoTestBase {

    private static final int SIZE = 256;
    private static final int TASKS = 8;

    private static void scaleAndAdd(KernelContext context, IntArray input, IntArray output, int factor, int offset) {
        int i = context.globalIdx;
        output.set(i, input.get(i) * factor + offset);
    }

    /** {@code TASKS} tasks in a row, each reading what the one before it wrote. */
    private static TornadoExecutionPlan chain(String name, IntArray[] arrays, int factor) {
        WorkerGrid grid = new WorkerGrid1D(SIZE);
        grid.setLocalWork(64, 1, 1);
        var scheduler = new GridScheduler();
        var graph = new TaskGraph(name).transferToDevice(DataTransferMode.EVERY_EXECUTION, arrays[0]);
        for (int t = 0; t < TASKS; t++) {
            graph.task("t" + t, TestTasksSharingAKernel::scaleAndAdd, new KernelContext(), arrays[t], arrays[t + 1], factor, t);
            scheduler.addWorkerGrid(name + ".t" + t, grid);
        }
        graph.transferToHost(DataTransferMode.EVERY_EXECUTION, (Object[]) arrays);
        return new TornadoExecutionPlan(graph.snapshot()).withGridScheduler(scheduler);
    }

    private static IntArray[] arrays() {
        var arrays = new IntArray[TASKS + 1];
        for (int t = 0; t < arrays.length; t++) {
            arrays[t] = new IntArray(SIZE);
        }
        for (int i = 0; i < SIZE; i++) {
            arrays[0].set(i, i);
        }
        return arrays;
    }

    private static void check(IntArray[] arrays, int factor) {
        for (int i = 0; i < SIZE; i++) {
            int expected = i;
            for (int t = 0; t < TASKS; t++) {
                expected = expected * factor + t;
                assertEquals(expected, arrays[t + 1].get(i), "task " + t + ", element " + i);
            }
        }
    }

    @Test
    public void testEachTaskKeepsItsArguments() throws TornadoExecutionPlanException {
        var arrays = arrays();
        try (var plan = chain("sharing", arrays, 3)) {
            plan.execute();
            check(arrays, 3);
            plan.execute();
            check(arrays, 3);
        }
    }

    @Test
    public void testClosingAPlanLeavesTheOtherRunning() throws TornadoExecutionPlanException {
        var first = arrays();
        var second = arrays();
        try (var kept = chain("kept", first, 3)) {
            kept.execute();
            try (var closed = chain("closed", second, 5)) {
                closed.execute();
                check(second, 5);
            }
            kept.execute();
            check(first, 3);
        }
    }
}
