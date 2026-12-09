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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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
 * With {@code -Dtornado.cuda.graph.asyncLaunch=true}, a replayed CUDA graph that reads host memory
 * (a host-to-device copy) must finish before {@code execute()} returns, because the copy reads its
 * host source when it runs on the device and the caller may change that memory right away. A graph
 * that neither reads nor writes host memory stays asynchronous.
 *
 * <p>
 * The first test follows the pattern of an LLM's sequential prefill: one execution per prompt
 * token, a position scalar updated by the host before each one, and nothing read back until the
 * end.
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

    private void requireCudaGraphs() {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);
        assumeTrue(Boolean.getBoolean("tornado.cuda.graph.asyncLaunch"), "needs -Dtornado.cuda.graph.asyncLaunch=true");
    }

    @Test
    public void testHostInputsChangedAfterReplay() throws TornadoExecutionPlanException {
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
     * A graph with no host copy is launched without waiting: the host returns from the executions
     * long before the device finishes them, so draining the stream afterwards takes longer than
     * the executions did.
     */
    @Test
    public void testDeviceOnlyGraphStaysAsynchronous() throws TornadoExecutionPlanException {
        requireCudaGraphs();

        FloatArray work = new FloatArray(WORK);
        work.init(1.0f);

        TaskGraph taskGraph = new TaskGraph("asyncDeviceOnly") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, work) //
                .task("spin", TestCudaGraphAsyncLaunch::spin, work) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, work);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withCUDAGraph();
            TornadoExecutionResult result = null;
            for (int warmUp = 0; warmUp < 3; warmUp++) {
                result = executionPlan.execute();
            }
            result.transferToHost(work);

            long start = System.nanoTime();
            for (int step = 0; step < STEPS; step++) {
                result = executionPlan.execute();
            }
            long launched = System.nanoTime();
            result.transferToHost(work);
            long drained = System.nanoTime();

            long launchTime = launched - start;
            long drainTime = drained - launched;
            assertTrue(drainTime > launchTime, "executions took " + launchTime + " ns and the drain " + drainTime + " ns: the graph was launched synchronously");
        }
    }
}
