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

    @Test
    public void testHostInputsChangedAfterAsyncReplay() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);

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
}
