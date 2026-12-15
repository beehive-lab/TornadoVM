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
package uk.ac.manchester.tornado.unittests.kernelcontext.api;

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
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * {@link KernelContext#schedulingBarrier()} compiles on every backend and changes no result: a kernel that loads the
 * next step's value into a register, fences the scheduler, then uses the current one.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.kernelcontext.api.TestSchedulingBarrier
 * </code>
 */
public class TestSchedulingBarrier extends TornadoTestBase {

    private static final int STEPS = 16;
    private static final int LOCAL = 64;

    /** {@code out[i] = sum over s of in[s * n + i]}, with the next step's load issued before the current add. */
    private static void prefetchedSum(KernelContext context, FloatArray in, FloatArray out, int n) {
        int i = context.globalIdx;
        if (i < n) {
            float next = in.get(i);
            float sum = 0.0f;
            for (int s = 0; s < STEPS; s++) {
                float current = next;
                next = in.get((s + 1 < STEPS ? s + 1 : STEPS - 1) * n + i);
                context.schedulingBarrier();
                sum += current;
            }
            out.set(i, sum);
        }
    }

    @Test
    public void testPrefetchedSum() throws TornadoExecutionPlanException {
        final int n = 1000;
        FloatArray in = new FloatArray(STEPS * n);
        FloatArray out = new FloatArray(n);
        for (int j = 0; j < STEPS * n; j++) {
            in.set(j, (j % 7) * 0.5f);
        }

        KernelContext context = new KernelContext();
        WorkerGrid worker = new WorkerGrid1D(((n + LOCAL - 1) / LOCAL) * LOCAL);
        worker.setLocalWork(LOCAL, 1, 1);
        GridScheduler scheduler = new GridScheduler("s0.t0", worker);

        TaskGraph graph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, in) //
                .task("t0", TestSchedulingBarrier::prefetchedSum, context, in, out, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(scheduler).execute();
        }

        for (int i = 0; i < n; i++) {
            float expected = 0.0f;
            for (int s = 0; s < STEPS; s++) {
                expected += in.get(s * n + i);
            }
            assertEquals(expected, out.get(i), 1e-4f);
        }
    }
}
