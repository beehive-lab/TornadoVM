/*
 * Copyright (c) 2025, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.unittests.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Random;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * How to run?
 *
 * <p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.api.TestChainOfGridSchedulers
 * </code>
 * </p>
 */
public class TestChainOfGridSchedulers extends TornadoTestBase {
    /**
     * Task 1: Simple vector addition
     */
    public static void vectorAdd(KernelContext context, FloatArray a, FloatArray b, FloatArray c) {
        int idx = context.globalIdx;
        if (idx < c.getSize()) {
            c.set(idx, a.get(idx) + b.get(idx));
        }
    }

    /**
     * Task 2: Simple vector multiplication
     */
    public static void vectorMul(KernelContext context, FloatArray a, FloatArray b, FloatArray c) {
        int idx = context.globalIdx;
        if (idx < c.getSize()) {
            c.set(idx, a.get(idx) * b.get(idx));
        }
    }

    /**
     * Records the local work-group size each thread ran with, so a test can see which worker grid a graph used.
     */
    public static void writeLocalSize(KernelContext context, IntArray out) {
        int idx = context.globalIdx;
        if (idx < out.getSize()) {
            out.set(idx, context.localGroupSizeX);
        }
    }

    @Test
    public void testMultipleTaskGraphs() throws TornadoExecutionPlanException {
        final int size = 1024;

        // Allocate data arrays
        FloatArray a = new FloatArray(size);
        FloatArray b = new FloatArray(size);
        FloatArray c1 = new FloatArray(size); // Output for TaskGraph 1
        FloatArray c2 = new FloatArray(size); // Output for TaskGraph 2

        // Initialize input arrays
        Random r = new Random(71);
        for (int i = 0; i < size; i++) {
            a.set(i, r.nextFloat());
            b.set(i, r.nextFloat());
        }

        KernelContext context = new KernelContext();

        TaskGraph tg1 = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("vectorAdd", TestChainOfGridSchedulers::vectorAdd, context, a, b, c1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c1);

        TaskGraph tg2 = new TaskGraph("s1") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("vectorMul", TestChainOfGridSchedulers::vectorMul, context, a, b, c2) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c2); //

        // Create the worker grid for the task Graph 1: Vector Addition
        WorkerGrid worker1 = new WorkerGrid1D(size);
        worker1.setLocalWork(256, 1, 1); // 256 threads per work-group

        // Create the worker grid for the task Graph 2: Vector Multiplication
        WorkerGrid worker2 = new WorkerGrid1D(size);
        worker2.setLocalWork(128, 1, 1); // 128 threads per work-group (different from TaskGraph 1)

        GridScheduler grid = new GridScheduler();
        grid.addWorkerGrid("s0.vectorAdd", worker1);
        grid.addWorkerGrid("s1.vectorMul", worker2);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(tg1.snapshot(), tg2.snapshot())) {

            // The order in which we specify the GridSchedulers and the graph selection should not matter.
            // Using the witGridScheduler().withGraph(x) and the reverse withGraph(x).witGridScheduler()
            // are equivalent.
            // A Grid-scheduler must be shared across all graphs within an execution plan.

            // Execute TaskGraph 0
            executionPlan.withGridScheduler(grid).withGraph(0).execute();

            // Execute TaskGraph 1
            executionPlan.withGridScheduler(grid).withGraph(1).execute();
        }

        // Verify results 
        for (int i = 0; i < size; i++) {
            float expected = a.get(i) + b.get(i);
            float actual = c1.get(i);
            assertEquals(expected, actual, 1e-6f);

            expected = a.get(i) * b.get(i);
            actual = c2.get(i);
            assertEquals(expected, actual, 1e-6f);
        }

    }

    /**
     * Same test as {@link #testMultipleTaskGraphs()} but with reverse order when selecting the graph and the grid scheduler.
     * 
     * @throws TornadoExecutionPlanException
     */
    @Test
    public void testMultipleTaskGraphsSchedulerReverse() throws TornadoExecutionPlanException {
        final int size = 1024;

        // Allocate data arrays
        FloatArray a = new FloatArray(size);
        FloatArray b = new FloatArray(size);
        FloatArray c1 = new FloatArray(size); // Output for TaskGraph 1
        FloatArray c2 = new FloatArray(size); // Output for TaskGraph 2

        c1.init(0.0f);
        c2.init(0.0f);

        // Initialize input arrays
        Random r = new Random();
        for (int i = 0; i < size; i++) {
            a.set(i, r.nextFloat());
            b.set(i, r.nextFloat());
        }

        KernelContext context = new KernelContext();

        TaskGraph tg1 = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("vectorAdd", TestChainOfGridSchedulers::vectorAdd, context, a, b, c1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c1);

        TaskGraph tg2 = new TaskGraph("s1") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("vectorMul", TestChainOfGridSchedulers::vectorMul, context, a, b, c2) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c2); //

        // Create the worker grid for the task Graph 1: Vector Addition
        WorkerGrid worker1 = new WorkerGrid1D(size);
        worker1.setLocalWork(256, 1, 1); // 256 threads per work-group

        // Create the worker grid for the task Graph 2: Vector Multiplication
        WorkerGrid worker2 = new WorkerGrid1D(size);
        worker2.setLocalWork(128, 1, 1); // 128 threads per work-group (different from TaskGraph 1)

        GridScheduler grid = new GridScheduler();
        grid.addWorkerGrid("s0.vectorAdd", worker1);
        grid.addWorkerGrid("s1.vectorMul", worker2);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(tg1.snapshot(), tg2.snapshot())) {

            // The order in which we specify the GridSchedulers and the graph selection should not matter.
            // Using the witGridScheduler().withGraph(x) and the reverse withGraph(x).witGridScheduler()
            // are equivalent.
            // A Grid-scheduler must be shared across all graphs within an execution plan.

            // Execute TaskGraph 0
            executionPlan.withGraph(0).withGridScheduler(grid).execute();

            // Execute TaskGraph 1
            executionPlan.withGridScheduler(grid).withGraph(1).execute();
        }

        // Verify results 
        for (int i = 0; i < size; i++) {
            float expected = a.get(i) + b.get(i);
            float actual = c1.get(i);
            assertEquals(expected, actual, DELTA);

            expected = a.get(i) * b.get(i);
            actual = c2.get(i);
            assertEquals(expected, actual, DELTA);
        }
    }

    /**
     * A grid scheduler that names no task of the plan must still be rejected, before and after a graph is selected.
     */
    @Test
    public void testUnknownGridTaskNameThrows() throws TornadoExecutionPlanException {
        final int size = 256;
        FloatArray a = new FloatArray(size);
        FloatArray b = new FloatArray(size);
        FloatArray c1 = new FloatArray(size);
        FloatArray c2 = new FloatArray(size);
        KernelContext context = new KernelContext();

        TaskGraph tg1 = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("vectorAdd", TestChainOfGridSchedulers::vectorAdd, context, a, b, c1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c1);

        TaskGraph tg2 = new TaskGraph("s1") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("vectorMul", TestChainOfGridSchedulers::vectorMul, context, a, b, c2) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c2);

        GridScheduler unknown = new GridScheduler("s9.missing", new WorkerGrid1D(size));

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(tg1.snapshot(), tg2.snapshot())) {
            TornadoRuntimeException beforeSelection = assertThrows(TornadoRuntimeException.class, () -> executionPlan.withGridScheduler(unknown));
            assertEquals("[ERROR] GridScheduler Name not registered in any task-graph", beforeSelection.getMessage());

            executionPlan.withGraph(0);
            TornadoRuntimeException afterSelection = assertThrows(TornadoRuntimeException.class, () -> executionPlan.withGridScheduler(unknown));
            assertEquals("[ERROR] GridScheduler Name not registered in any task-graph", afterSelection.getMessage());
        }
    }

    private static TaskGraph localSizeGraph(String name, KernelContext context, IntArray out) {
        return new TaskGraph(name) //
                .task("local", TestChainOfGridSchedulers::writeLocalSize, context, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
    }

    private static WorkerGrid localWorker(int size, int localSize) {
        WorkerGrid worker = new WorkerGrid1D(size);
        worker.setLocalWork(localSize, 1, 1);
        return worker;
    }

    private static void assertLocalSize(int expected, IntArray out) {
        for (int i = 0; i < out.getSize(); i++) {
            assertEquals(expected, out.get(i));
        }
    }

    /**
     * A grid scheduler registered while only graph 0 is selected must reach graph 1 when {@code withGraph(1)} selects it.
     * Graph 1 still holds the older scheduler A, so it runs with B's local size only if {@code withGraph} attaches B.
     */
    @Test
    public void testWithGraphAppliesRegisteredScheduler() throws TornadoExecutionPlanException {
        final int size = 1024;
        IntArray out0 = new IntArray(size);
        IntArray out1 = new IntArray(size);
        KernelContext context = new KernelContext();

        GridScheduler gridA = new GridScheduler();
        gridA.addWorkerGrid("g0.local", localWorker(size, 64));
        gridA.addWorkerGrid("g1.local", localWorker(size, 64));

        GridScheduler gridB = new GridScheduler();
        gridB.addWorkerGrid("g1.local", localWorker(size, 32));

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(localSizeGraph("g0", context, out0).snapshot(), localSizeGraph("g1", context, out1).snapshot())) {
            // Both graphs are selected: A reaches both.
            executionPlan.withGridScheduler(gridA);

            executionPlan.withGraph(0).execute();
            assertLocalSize(64, out0);

            // Only graph 0 is selected: B is set on graph 0 only; graph 1 keeps A.
            executionPlan.withGridScheduler(gridB);

            // Selecting graph 1 must attach B, the scheduler the plan registered last.
            executionPlan.withGraph(1).execute();
            assertLocalSize(32, out1);
        }
    }

    /**
     * A grid scheduler that names a task of a non-selected graph only is accepted through the sibling-graph check,
     * and reaches that graph once {@code withGraph} selects it.
     */
    @Test
    public void testGridNamingOnlyNonSelectedGraph() throws TornadoExecutionPlanException {
        final int size = 1024;
        IntArray out0 = new IntArray(size);
        IntArray out1 = new IntArray(size);
        KernelContext context = new KernelContext();

        GridScheduler grid = new GridScheduler();
        grid.addWorkerGrid("g1.local", localWorker(size, 32));

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(localSizeGraph("g0", context, out0).snapshot(), localSizeGraph("g1", context, out1).snapshot())) {
            // Both graphs are selected: graph 1 has the named task.
            executionPlan.withGridScheduler(grid);

            // Only graph 0 is selected: its own names do not match, the check falls back to graph 1.
            executionPlan.withGraph(0);
            executionPlan.withGridScheduler(grid);

            executionPlan.withGraph(1).execute();
            assertLocalSize(32, out1);
        }
    }
}
