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
package uk.ac.manchester.tornado.unittests.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoBackend;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.ProfilerMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.runtime.common.ProfilerActivation;
import uk.ac.manchester.tornado.runtime.tasks.TornadoTaskGraph;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * An execution plan of several task-graphs replayed as CUDA graphs waits for the device once, at
 * the end of {@code execute()}, instead of after every graph. The graphs must still see each other's
 * results, and {@code execute()} must still return only once the device has finished: the host
 * rewrites the inputs right after it returns.
 *
 * <p>
 * How to run?
 * </p>
 *
 * <p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.api.TestCudaGraphMultiGraphPlan
 * </code>
 * </p>
 */
public class TestCudaGraphMultiGraphPlan extends TornadoTestBase {

    private static final int SIZE = 256 * 1024;

    private static final int LOCAL = 256;

    private static final int ITERATIONS = 64;

    private static void scale(KernelContext context, FloatArray input, FloatArray output, float factor) {
        int i = context.globalIdx;
        if (i < input.getSize()) {
            output.set(i, input.get(i) * factor);
        }
    }

    private static void addOne(KernelContext context, FloatArray input, FloatArray output) {
        int i = context.globalIdx;
        if (i < input.getSize()) {
            output.set(i, input.get(i) + 1.0f);
        }
    }

    private static void accumulate(KernelContext context, FloatArray input, FloatArray sum) {
        int i = context.globalIdx;
        if (i < input.getSize()) {
            sum.set(i, sum.get(i) + input.get(i));
        }
    }

    /** Long enough on any GPU that a timer stopped before the device finishes would show it. */
    private static void spin(KernelContext context, FloatArray input, FloatArray output) {
        int i = context.globalIdx;
        if (i < input.getSize()) {
            float x = input.get(i);
            float y = 0.0f;
            for (int k = 0; k < 20000; k++) {
                y = y * 0.5f + x;
            }
            output.set(i, y);
        }
    }

    private static WorkerGrid grid() {
        WorkerGrid grid = new WorkerGrid1D(SIZE);
        grid.setLocalWork(LOCAL, 1, 1);
        return grid;
    }

    /**
     * Checks that every task-graph run of the plan left the device running for the plan's single
     * closing wait, when the plan can take that path: CUDA device, profiler and
     * {@code tornado.vm.deps} off.
     */
    private static void assertWaitedOnce(long runsBefore, long expectedRuns) {
        TornadoVMBackendType backend = TornadoRuntimeProvider.getTornadoRuntime().getDefaultDevice().getTornadoVMBackend();
        if (backend != TornadoVMBackendType.CUDA || ProfilerActivation.isEnabled()) {
            return;
        }
        assertEquals(expectedRuns, TornadoTaskGraph.getDeferredWaitRunCount() - runsBefore, "task-graph runs that deferred the wait for the device");
    }

    /** Checks that no task-graph run left the device running since {@code runsBefore}. */
    private static void assertWaitedPerGraph(long runsBefore) {
        assertEquals(0L, TornadoTaskGraph.getDeferredWaitRunCount() - runsBefore, "task-graph runs that deferred the wait for the device");
    }

    private static void assertAll(FloatArray array, float expected) {
        for (int i = 0; i < SIZE; i += 1021) {
            assertEquals(expected, array.get(i), 0.0f, "element " + i);
        }
    }

    /** Three graphs chained through device buffers, the last one copying its result to the host. */
    @Test
    public void testChainedGraphs() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);
        assertNotBackend(TornadoVMBackendType.NEURON);

        FloatArray input = new FloatArray(SIZE);
        FloatArray first = new FloatArray(SIZE);
        FloatArray second = new FloatArray(SIZE);
        FloatArray output = new FloatArray(SIZE);

        TaskGraph g0 = new TaskGraph("g0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("scale", TestCudaGraphMultiGraphPlan::scale, new KernelContext(), input, first, 2.0f) //
                .persistOnDevice(first);
        TaskGraph g1 = new TaskGraph("g1") //
                .consumeFromDevice("g0", first) //
                .task("addOne", TestCudaGraphMultiGraphPlan::addOne, new KernelContext(), first, second) //
                .persistOnDevice(second);
        TaskGraph g2 = new TaskGraph("g2") //
                .consumeFromDevice("g1", second) //
                .task("scale", TestCudaGraphMultiGraphPlan::scale, new KernelContext(), second, output, 3.0f) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        GridScheduler scheduler = new GridScheduler();
        scheduler.addWorkerGrid("g0.scale", grid());
        scheduler.addWorkerGrid("g1.addOne", grid());
        scheduler.addWorkerGrid("g2.scale", grid());

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g0.snapshot(), g1.snapshot(), g2.snapshot())) {
            plan.withCUDAGraph().withGridScheduler(scheduler);
            long runsBefore = TornadoTaskGraph.getDeferredWaitRunCount();
            for (int it = 0; it < ITERATIONS; it++) {
                float value = it % 7;
                input.init(value);
                output.init(-1.0f);
                plan.execute();
                assertAll(output, (value * 2.0f + 1.0f) * 3.0f);
            }
            // every run of all three graphs but the first, which compiles and captures them and waits
            assertWaitedOnce(runsBefore, 3L * (ITERATIONS - 1));
        }
    }

    /**
     * No graph copies to the host while the plan runs, so nothing but the plan's closing wait keeps
     * the host from rewriting an input before a queued graph has read it: the device-side sum would
     * then miss or repeat values.
     */
    @Test
    public void testExecuteWaitsForTheDevice() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);
        assertNotBackend(TornadoVMBackendType.NEURON);

        FloatArray input = new FloatArray(SIZE);
        FloatArray scaled = new FloatArray(SIZE);
        FloatArray sum = new FloatArray(SIZE);
        sum.init(0.0f);

        TaskGraph g0 = new TaskGraph("w0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("scale", TestCudaGraphMultiGraphPlan::scale, new KernelContext(), input, scaled, 2.0f) //
                .persistOnDevice(scaled);
        TaskGraph g1 = new TaskGraph("w1") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, sum) //
                .consumeFromDevice("w0", scaled) //
                .task("accumulate", TestCudaGraphMultiGraphPlan::accumulate, new KernelContext(), scaled, sum) //
                .persistOnDevice(sum);

        GridScheduler scheduler = new GridScheduler();
        scheduler.addWorkerGrid("w0.scale", grid());
        scheduler.addWorkerGrid("w1.accumulate", grid());

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g0.snapshot(), g1.snapshot())) {
            plan.withCUDAGraph().withGridScheduler(scheduler);
            long runsBefore = TornadoTaskGraph.getDeferredWaitRunCount();
            float expected = 0.0f;
            TornadoExecutionResult result = null;
            for (int it = 1; it <= ITERATIONS; it++) {
                input.init(it);
                result = plan.execute();
                expected += it * 2.0f;
            }
            assertWaitedOnce(runsBefore, 2L * (ITERATIONS - 1));
            result.transferToHost(sum);
            assertAll(sum, expected);
        }
    }

    /**
     * With the profiler on, every task-graph waits for the device, so the plan's total time covers
     * the device work and not only the time to enqueue it.
     */
    @Test
    public void testProfilerTotalsCoverTheDevice() throws TornadoExecutionPlanException {
        runProfiledSpin(true);
    }

    /** As {@link #testProfilerTotalsCoverTheDevice()}, with the profiler enabled by {@code -Dtornado.profiler} instead of on the plan. */
    @Test
    public void testPropertyProfilerTotalsCoverTheDevice() throws TornadoExecutionPlanException {
        String previous = System.getProperty("tornado.profiler");
        System.setProperty("tornado.profiler", "True");
        try {
            runProfiledSpin(false);
        } finally {
            if (previous == null) {
                System.clearProperty("tornado.profiler");
            } else {
                System.setProperty("tornado.profiler", previous);
            }
        }
    }

    private void runProfiledSpin(boolean planProfiler) throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);
        assertNotBackend(TornadoVMBackendType.NEURON);

        FloatArray input = new FloatArray(SIZE);
        FloatArray first = new FloatArray(SIZE);
        FloatArray output = new FloatArray(SIZE);
        input.init(2.0f);

        TaskGraph g0 = new TaskGraph("p0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("spin", TestCudaGraphMultiGraphPlan::spin, new KernelContext(), input, first) //
                .persistOnDevice(first);
        TaskGraph g1 = new TaskGraph("p1") //
                .consumeFromDevice("p0", first) //
                .task("spin", TestCudaGraphMultiGraphPlan::spin, new KernelContext(), first, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        GridScheduler scheduler = new GridScheduler();
        scheduler.addWorkerGrid("p0.spin", grid());
        scheduler.addWorkerGrid("p1.spin", grid());

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g0.snapshot(), g1.snapshot())) {
            plan.withCUDAGraph().withGridScheduler(scheduler);
            if (planProfiler) {
                plan.withProfiler(ProfilerMode.SILENT);
            }
            long runsBefore = TornadoTaskGraph.getDeferredWaitRunCount();
            plan.execute();
            for (int it = 0; it < 4; it++) {
                long start = System.nanoTime();
                TornadoExecutionResult result = plan.execute();
                long wall = System.nanoTime() - start;
                long total = result.getProfilerResult().getTotalTime();
                assertTrue(total >= wall / 2, "total time " + total + " ns for " + wall + " ns of execute()");
            }
            assertAll(output, 8.0f);
            assertWaitedPerGraph(runsBefore);
        }
    }

    /**
     * Graphs on two devices: the second device reads the first device's result only once it is
     * complete. The result crosses devices through the host, and a graph that copies to the host is
     * always waited for, so the results alone cannot tell which wait strategy ran: the counter of
     * deferred runs checks that the plan waited after every graph.
     */
    @Test
    public void testGraphsOnTwoDevices() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);
        assertNotBackend(TornadoVMBackendType.NEURON);
        TornadoBackend backend = TornadoRuntimeProvider.getTornadoRuntime().getBackend(0);
        assumeTrue(backend.getNumDevices() > 1, "needs two devices");

        FloatArray input = new FloatArray(SIZE);
        FloatArray first = new FloatArray(SIZE);
        FloatArray output = new FloatArray(SIZE);

        TaskGraph g0 = new TaskGraph("d0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("scale", TestCudaGraphMultiGraphPlan::scale, new KernelContext(), input, first, 2.0f) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, first);
        TaskGraph g1 = new TaskGraph("d1") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, first) //
                .task("addOne", TestCudaGraphMultiGraphPlan::addOne, new KernelContext(), first, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        GridScheduler scheduler = new GridScheduler();
        scheduler.addWorkerGrid("d0.scale", grid());
        scheduler.addWorkerGrid("d1.addOne", grid());

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g0.snapshot(), g1.snapshot())) {
            plan.withCUDAGraph().withGridScheduler(scheduler) //
                    .withDevice("d0.scale", backend.getDevice(0)) //
                    .withDevice("d1.addOne", backend.getDevice(1));
            long runsBefore = TornadoTaskGraph.getDeferredWaitRunCount();
            for (int it = 0; it < ITERATIONS; it++) {
                float value = it % 5;
                input.init(value);
                output.init(-1.0f);
                plan.execute();
                assertAll(output, value * 2.0f + 1.0f);
            }
            assertWaitedPerGraph(runsBefore);
        }
    }
}
