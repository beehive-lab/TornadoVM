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
package uk.ac.manchester.tornado.unittests.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * A replayed CUDA graph that copies nothing back to the host, launched with
 * {@code -Dtornado.cuda.graph.asyncLaunch=true}, returns before it has run. Its host-to-device
 * copies read their host source when they execute on the device, not when the graph is launched.
 * The host must still be free to change an {@code EVERY_EXECUTION} input as soon as
 * {@code execute()} returns, as it is with a synchronous launch.
 *
 * <p>
 * The pattern is the one of an LLM's sequential prefill: one execution per prompt token, a
 * position scalar updated by the host before each one, and nothing read back until the end.
 * </p>
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V --jvm="-Dtornado.cuda.graph.asyncLaunch=true" uk.ac.manchester.tornado.unittests.runtime.TestCudaGraphAsyncLaunch
 * </code>
 */
public class TestCudaGraphAsyncLaunch extends TornadoTestBase {

    private static final int STEPS = 64;
    private static final int WORK = 1 << 16;
    private static final int SPIN = 4096;

    /** Keeps the stream busy, so that each replay runs well after the host has moved on. */
    public static void spin(FloatArray work) {
        for (@Parallel int i = 0; i < work.getSize(); i++) {
            float value = work.get(i);
            for (int k = 0; k < SPIN; k++) {
                value = value * 0.999f + 0.001f;
            }
            work.set(i, value);
        }
    }

    /** Records, at the position the host passed, the position and the token value it passed. */
    public static void record(IntArray position, FloatArray token, IntArray history) {
        int p = position.get(0);
        history.set(2 * p, p + 1);
        history.set(2 * p + 1, (int) token.get(0));
    }

    /** The same record, with Java-array inputs, which reach the device through a scratch buffer. */
    public static void recordArrays(int[] position, float[] token, IntArray history) {
        int p = position[0];
        history.set(2 * p, p + 1);
        history.set(2 * p + 1, (int) token[0]);
    }

    /** Writes {@code base + i} into a Java-array output, after keeping the stream busy. */
    public static void produce(FloatArray work, int[] base, float[] output) {
        for (@Parallel int i = 0; i < output.length; i++) {
            float value = work.get(i % work.getSize());
            for (int k = 0; k < SPIN; k++) {
                value = value * 0.999f + 0.001f;
            }
            output[i] = base[0] + i + value * 0.0f;
        }
    }

    private void requireCudaGraphs() {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);
    }

    @Test
    public void testHostInputsChangedAfterAsyncReplay() throws TornadoExecutionPlanException {
        requireCudaGraphs();

        IntArray position = new IntArray(1);
        FloatArray token = new FloatArray(1);
        FloatArray work = new FloatArray(WORK);
        work.init(1.0f);
        IntArray history = new IntArray(2 * STEPS);
        history.init(0);

        TaskGraph taskGraph = new TaskGraph("asyncLaunch") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, position, token) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, work, history) //
                .task("spin", TestCudaGraphAsyncLaunch::spin, work) //
                .task("record", TestCudaGraphAsyncLaunch::record, position, token, history) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, history);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withCUDAGraph();
            TornadoExecutionResult result = null;
            for (int step = 0; step < STEPS; step++) {
                position.set(0, step);
                token.set(0, 1000 + step);
                result = executionPlan.execute();
            }
            result.transferToHost(history);
        }

        for (int step = 0; step < STEPS; step++) {
            assertEquals(step + 1, history.get(2 * step), "position recorded at step " + step);
            assertEquals(1000 + step, history.get(2 * step + 1), "token recorded at step " + step);
        }
    }

    /**
     * Java-array inputs go to the device through a per-thread scratch buffer that each transfer
     * reuses. Two of them in one graph, and many launches: each must read its own array's current
     * contents, not whatever the scratch buffer last held.
     */
    @Test
    public void testJavaArrayInputsChangedAfterReplay() throws TornadoExecutionPlanException {
        requireCudaGraphs();

        int[] position = new int[1];
        float[] token = new float[1];
        FloatArray work = new FloatArray(WORK);
        work.init(1.0f);
        IntArray history = new IntArray(2 * STEPS);
        history.init(0);

        TaskGraph taskGraph = new TaskGraph("asyncLaunchArrays") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, position, token) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, work, history) //
                .task("spin", TestCudaGraphAsyncLaunch::spin, work) //
                .task("record", TestCudaGraphAsyncLaunch::recordArrays, position, token, history) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, history);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withCUDAGraph();
            TornadoExecutionResult result = null;
            for (int step = 0; step < STEPS; step++) {
                position[0] = step;
                token[0] = 1000 + step;
                result = executionPlan.execute();
            }
            result.transferToHost(history);
        }

        for (int step = 0; step < STEPS; step++) {
            assertEquals(step + 1, history.get(2 * step), "position recorded at step " + step);
            assertEquals(1000 + step, history.get(2 * step + 1), "token recorded at step " + step);
        }
    }

    /**
     * A Java-array output copied back on every execution of a captured graph: each execution must
     * return its own result in the array, from the first replay on.
     */
    @Test
    public void testJavaArrayOutputOfAReplayedGraph() throws TornadoExecutionPlanException {
        requireCudaGraphs();

        int[] base = new int[1];
        FloatArray work = new FloatArray(WORK);
        work.init(1.0f);
        float[] output = new float[1024];

        TaskGraph taskGraph = new TaskGraph("asyncLaunchArrayOutput") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, base) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, work) //
                .task("produce", TestCudaGraphAsyncLaunch::produce, work, base, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withCUDAGraph();
            for (int step = 0; step < 8; step++) {
                base[0] = 100 * step;
                executionPlan.execute();
                for (int i = 0; i < output.length; i++) {
                    assertEquals(100 * step + i, output[i], 0.0f, "execution " + step + ", element " + i);
                }
            }
        }
    }

    /**
     * A graph that copies to the host, captured on one thread and launched from another: the
     * launch must still wait for the copy, whichever thread's queue it runs on.
     */
    @Test
    public void testHostCopyGraphLaunchedFromAnotherThread() throws Exception {
        requireCudaGraphs();

        IntArray base = new IntArray(1);
        FloatArray work = new FloatArray(WORK);
        work.init(1.0f);
        FloatArray output = new FloatArray(WORK);

        TaskGraph taskGraph = new TaskGraph("asyncLaunchOtherThread") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, base) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, work) //
                .task("spin", TestCudaGraphAsyncLaunch::spin, work) //
                .task("fill", TestCudaGraphAsyncLaunch::fill, base, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withCUDAGraph();
            base.set(0, 1);
            executionPlan.execute(); // captures on this thread
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread other = new Thread(() -> {
                try {
                    for (int step = 2; step < 10; step++) {
                        output.init(-1.0f);
                        base.set(0, step);
                        executionPlan.execute();
                        for (int i = 0; i < WORK; i++) {
                            assertEquals(step, output.get(i), 0.0f, "execution " + step + ", element " + i);
                        }
                    }
                } catch (Throwable t) {
                    failure.set(t);
                }
            });
            other.start();
            other.join();
            assertNull(failure.get(), () -> "launch from a second thread: " + failure.get());
        }
    }

    public static void fill(IntArray base, FloatArray output) {
        for (@Parallel int i = 0; i < output.getSize(); i++) {
            output.set(i, base.get(0));
        }
    }

    /**
     * A device reset while a plan's graphs are live, with launches possibly still running, then
     * the plan is closed. The reset retires the graphs and their host memory before it tears the
     * queues down; the close must then find nothing left to release, and a new plan must work.
     */
    @Test
    public void testDeviceResetWithLiveGraphThenClose() throws TornadoExecutionPlanException {
        requireCudaGraphs();

        IntArray position = new IntArray(1);
        FloatArray token = new FloatArray(1);
        FloatArray work = new FloatArray(WORK);
        work.init(1.0f);
        IntArray history = new IntArray(2 * STEPS);

        for (int round = 0; round < 2; round++) {
            history.init(0);
            TaskGraph taskGraph = new TaskGraph("asyncLaunchReset" + round) //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, position, token) //
                    .transferToDevice(DataTransferMode.FIRST_EXECUTION, work, history) //
                    .task("spin", TestCudaGraphAsyncLaunch::spin, work) //
                    .task("record", TestCudaGraphAsyncLaunch::record, position, token, history) //
                    .transferToHost(DataTransferMode.UNDER_DEMAND, history);
            try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                executionPlan.withCUDAGraph();
                TornadoExecutionResult result = null;
                for (int step = 0; step < 8; step++) {
                    position.set(0, step);
                    token.set(0, 1000 + step);
                    result = executionPlan.execute();
                }
                if (round == 1) {
                    // The second plan is not reset: its results must be complete and correct.
                    result.transferToHost(history);
                    for (int step = 0; step < 8; step++) {
                        assertEquals(step + 1, history.get(2 * step), "position recorded at step " + step);
                    }
                } else {
                    executionPlan.resetDevice();
                }
            }
        }
    }

    /** Failure-injection properties read by the CUDA driver (CUDAGraphTestHooks). */
    private static final String FAIL_RETIRE_WAITS = "tornado.cuda.graph.test.failRetireWaits";
    private static final String BEGIN_CAPTURE_TWICE = "tornado.cuda.graph.test.beginCaptureTwice";
    private static final String REFUSED_CAPTURE_BEGINS = "tornado.cuda.graph.test.refusedCaptureBegins";
    private static final String RETIRED = "tornado.cuda.graph.test.retired";

    private static TaskGraph javaArrayRecordGraph(String name, int[] position, float[] token, FloatArray work, IntArray history) {
        return new TaskGraph(name) //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, position, token) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, work, history) //
                .task("spin", TestCudaGraphAsyncLaunch::spin, work) //
                .task("record", TestCudaGraphAsyncLaunch::recordArrays, position, token, history) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, history);
    }

    /**
     * A device reset whose wait for a graph's last launch fails (both the event and the stream
     * wait, injected) must not free or forget the graph: the reset reports the failure, and the
     * plan's own release later retries and retires it. Java-array inputs make the graph own host
     * memory whatever the asyncLaunch setting.
     */
    @Test
    public void testFailedRetirementIsRetriedByRelease() throws TornadoExecutionPlanException {
        requireCudaGraphs();

        int[] position = new int[1];
        float[] token = new float[1];
        FloatArray work = new FloatArray(WORK);
        work.init(1.0f);
        IntArray history = new IntArray(2 * STEPS);
        history.init(0);

        try {
            System.setProperty(RETIRED, "0");
            try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(javaArrayRecordGraph("asyncLaunchFailedRetire", position, token, work, history).snapshot())) {
                executionPlan.withCUDAGraph();
                for (int step = 0; step < 4; step++) {
                    position[0] = step;
                    token[0] = 1000 + step;
                    executionPlan.execute();
                }
                System.setProperty(FAIL_RETIRE_WAITS, "1");
                assertThrows(RuntimeException.class, executionPlan::resetDevice, "reset with a failed completion wait");
                assertEquals("0", System.getProperty(FAIL_RETIRE_WAITS), "the injected failure was used");
                assertEquals("0", System.getProperty(RETIRED), "a graph whose completion was not confirmed was retired");
            }
            assertNotEquals("0", System.getProperty(RETIRED), "the plan's release did not retry the graph kept by the failed reset");
        } finally {
            System.clearProperty(FAIL_RETIRE_WAITS);
            System.clearProperty(RETIRED);
        }
    }

    /**
     * A second capture begin on a thread whose capture is open (injected right after the first
     * begin) must be refused without touching the open capture: the graph's Java-array inputs are
     * staged in that capture's memory, and every replay must still read the current values.
     */
    @Test
    public void testRefusedSecondCaptureBeginKeepsOpenCapture() throws TornadoExecutionPlanException {
        requireCudaGraphs();

        int[] position = new int[1];
        float[] token = new float[1];
        FloatArray work = new FloatArray(WORK);
        work.init(1.0f);
        IntArray history = new IntArray(2 * STEPS);
        history.init(0);

        try {
            System.setProperty(BEGIN_CAPTURE_TWICE, "1");
            System.setProperty(REFUSED_CAPTURE_BEGINS, "0");
            try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(javaArrayRecordGraph("asyncLaunchBeginTwice", position, token, work, history).snapshot())) {
                executionPlan.withCUDAGraph();
                TornadoExecutionResult result = null;
                for (int step = 0; step < STEPS; step++) {
                    position[0] = step;
                    token[0] = 1000 + step;
                    result = executionPlan.execute();
                }
                result.transferToHost(history);
            }
            assertEquals("0", System.getProperty(BEGIN_CAPTURE_TWICE), "the injected second begin was attempted");
            assertEquals("1", System.getProperty(REFUSED_CAPTURE_BEGINS), "the second begin was refused");
        } finally {
            System.clearProperty(BEGIN_CAPTURE_TWICE);
            System.clearProperty(REFUSED_CAPTURE_BEGINS);
        }

        for (int step = 0; step < STEPS; step++) {
            assertEquals(step + 1, history.get(2 * step), "position recorded at step " + step);
            assertEquals(1000 + step, history.get(2 * step + 1), "token recorded at step " + step);
        }
    }
}
