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
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Kernels declare arrays that do not overlap as {@code restrict}, so the device compiler may keep their
 * elements in registers. These tests cover the cases where that would change the result: one array
 * passed twice, and threads that read each other's writes after a barrier.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.tasks.TestKernelAliasing
 * </code>
 */
public class TestKernelAliasing extends TornadoTestBase {

    private static final int GROUP = 64;
    private static final int ROW = 16;

    /** Reads {@code weight[i * n]} again after each store to {@code row}, which may be the same array. */
    private static void addWeighted(KernelContext context, FloatArray weight, FloatArray row, int n) {
        int i = context.globalIdx;
        for (int k = 0; k < n; k++) {
            row.set(i * n + k, row.get(i * n + k) + weight.get(i * n));
        }
    }

    /** Each thread reads its neighbour's element before and after the neighbour writes it. */
    private static void rotate(KernelContext context, FloatArray input, FloatArray shared, FloatArray output) {
        int i = context.globalIdx;
        int start = context.groupIdx * GROUP;
        int next = start + (context.localIdx + 1) % GROUP;
        float before = shared.get(next);
        context.globalBarrier();
        shared.set(i, input.get(i));
        context.globalBarrier();
        output.set(i, shared.get(next) + before);
    }

    private static TornadoExecutionPlan plan(TaskGraph graph, int threads, int group) {
        var grid = new WorkerGrid1D(threads);
        grid.setLocalWork(group, 1, 1);
        return new TornadoExecutionPlan(graph.snapshot()).withGridScheduler(new GridScheduler("aliasing.t0", grid));
    }

    private static void fill(FloatArray array) {
        for (int i = 0; i < array.getSize(); i++) {
            array.set(i, i % 31 + 1);
        }
    }

    private static void runAddWeighted(boolean sameArray) throws TornadoExecutionPlanException {
        var weight = new FloatArray(GROUP * ROW);
        fill(weight);
        var row = sameArray ? weight : new FloatArray(GROUP * ROW);
        if (!sameArray) {
            fill(row);
        }
        var expected = new float[GROUP * ROW];
        for (int i = 0; i < GROUP; i++) {
            float w = weight.get(i * ROW);
            for (int k = 0; k < ROW; k++) {
                expected[i * ROW + k] = row.get(i * ROW + k) + w;
                if (sameArray && k == 0) {
                    w = expected[i * ROW];
                }
            }
        }
        var graph = new TaskGraph("aliasing").transferToDevice(DataTransferMode.EVERY_EXECUTION, weight, row) //
                .task("t0", TestKernelAliasing::addWeighted, new KernelContext(), weight, row, ROW) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, row);
        try (var plan = plan(graph, GROUP, GROUP)) {
            plan.execute();
        }
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], row.get(i), 0f, "element " + i);
        }
    }

    @Test
    public void testTwoArrays() throws TornadoExecutionPlanException {
        runAddWeighted(false);
    }

    @Test
    public void testOneArrayPassedTwice() throws TornadoExecutionPlanException {
        // The Metal compiler assumes that buffers do not overlap, whatever TornadoVM declares.
        assertNotBackend(TornadoVMBackendType.METAL);
        runAddWeighted(true);
    }

    @Test
    public void testThreadsExchangeThroughGlobalMemory() throws TornadoExecutionPlanException {
        int size = 4 * GROUP;
        var input = new FloatArray(size);
        var shared = new FloatArray(size);
        var output = new FloatArray(size);
        fill(input);
        shared.init(0f);
        var graph = new TaskGraph("aliasing").transferToDevice(DataTransferMode.EVERY_EXECUTION, input, shared) //
                .task("t0", TestKernelAliasing::rotate, new KernelContext(), input, shared, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);
        try (var plan = plan(graph, size, GROUP)) {
            plan.execute();
        }
        for (int i = 0; i < size; i++) {
            int group = i / GROUP * GROUP;
            assertEquals(input.get(group + (i - group + 1) % GROUP), output.get(i), 0f, "element " + i);
        }
    }

    private static void increment(KernelContext context, FloatArray array) {
        array.set(context.globalIdx, array.get(context.globalIdx) + 1);
    }

    /** A kernel that has already run with two separate arrays runs again after one is mapped onto the other. */
    @Test
    public void testArraysMappedAfterTheFirstRun() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.METAL);
        var weight = new FloatArray(GROUP * ROW);
        var row = new FloatArray(GROUP * ROW);
        fill(weight);
        fill(row);
        var first = new TaskGraph("first").transferToDevice(DataTransferMode.FIRST_EXECUTION, weight) //
                .task("t0", TestKernelAliasing::increment, new KernelContext(), weight) //
                .persistOnDevice(weight);
        var second = new TaskGraph("second").consumeFromDevice("first", weight).transferToDevice(DataTransferMode.FIRST_EXECUTION, row) //
                .task("t0", TestKernelAliasing::addWeighted, new KernelContext(), weight, row, ROW) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, row);
        var grid = new GridScheduler("first.t0", new WorkerGrid1D(GROUP * ROW));
        grid.addWorkerGrid("second.t0", new WorkerGrid1D(GROUP));
        try (var plan = new TornadoExecutionPlan(first.snapshot(), second.snapshot())) {
            plan.withGridScheduler(grid);
            plan.withGraph(0).execute();
            plan.withGraph(1).execute();
            plan.mapOnDeviceMemoryRegion(row, weight, 0, 0, 1);
            plan.withGraph(0).execute();
            plan.withGraph(1).execute();
        }
        for (int i = 0; i < GROUP; i++) {
            // The first graph has added 1 twice.
            float w = (i * ROW) % 31 + 3;
            for (int k = 0; k < ROW; k++) {
                float expected = (i * ROW + k) % 31 + 3 + w;
                if (k == 0) {
                    w = expected;
                }
                assertEquals(expected, row.get(i * ROW + k), 0f, "element " + (i * ROW + k));
            }
        }
    }
}
