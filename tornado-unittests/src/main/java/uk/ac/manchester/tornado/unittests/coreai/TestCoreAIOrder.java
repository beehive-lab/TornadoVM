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
package uk.ac.manchester.tornado.unittests.coreai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.math.TornadoMath;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.coreai.ComputeUnit;
import uk.ac.manchester.tornado.coreai.CoreAI;
import uk.ac.manchester.tornado.coreai.CoreAIModel;
import uk.ac.manchester.tornado.coreai.CoreAIOptions;
import uk.ac.manchester.tornado.coreai.provider.CoreAILibraryProvider;

/**
 * Tests that a Core AI task runs after the kernels before it and before the kernels after it, on every
 * compute unit, with a kernel slow enough that a run which does not wait for it sees old inputs.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.coreai.TestCoreAIOrder
 * </code>
 */
public class TestCoreAIOrder extends CoreAITestBase {

    private static final int N = 16;

    /** {@code x = seed + i} and {@code y = 1}, after a long computation. */
    public static void slowInputs(KernelContext context, FloatArray seed, FloatArray x, FloatArray y) {
        int id = context.globalIdx;
        if (id < x.getSize()) {
            float value = 0.5f + id;
            for (int k = 0; k < 1_000_000; k++) {
                value = TornadoMath.sin(value) + 1.0f;
            }
            // value stays in [0, 2]
            float extra = value > 3.0f ? 1.0f : 0.0f;
            x.set(id, seed.get(0) + id + extra);
            y.set(id, 1.0f);
        }
    }

    /** {@code out = sum + 10 diff}. */
    public static void combine(KernelContext context, FloatArray sum, FloatArray diff, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            out.set(id, sum.get(id) + 10.0f * diff.get(id));
        }
    }

    private static void runBetweenKernels(CoreAIModel model) throws TornadoExecutionPlanException {
        FloatArray seed = new FloatArray(1);
        FloatArray x = new FloatArray(N);
        FloatArray y = new FloatArray(N);
        FloatArray sum = new FloatArray(N);
        FloatArray diff = new FloatArray(N);
        FloatArray out = new FloatArray(N);
        KernelContext context = new KernelContext();
        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, seed) //
                .task("inputs", TestCoreAIOrder::slowInputs, context, seed, x, y) //
                .libraryTask("linear", CoreAI::run, model, x, y, sum, diff) //
                .task("combine", TestCoreAIOrder::combine, context, sum, diff, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.withGridScheduler(grid(N, "g.inputs", "g.combine"));
            for (int k = 1; k <= 5; k++) {
                seed.set(0, 100.0f * k);
                plan.execute();
                for (int i = 0; i < N; i++) {
                    double xi = 100.0 * k + i;
                    assertClose(model.getOptions().getComputeUnit() + " run " + k, i, 2 * xi + 1 + 10 * (xi - 1), out.get(i));
                }
            }
        }
    }

    @Test
    public void testBetweenKernelsOnEveryUnit() throws TornadoExecutionPlanException {
        for (ComputeUnit unit : units()) {
            try (CoreAIModel model = CoreAI.load(linearModel(), CoreAIOptions.prefer(unit))) {
                runBetweenKernels(model);
            }
        }
    }

    @Test
    public void testQueuedOnGpu() throws TornadoExecutionPlanException {
        long queued = CoreAILibraryProvider.queuedRuns();
        long awaited = CoreAILibraryProvider.awaitedRuns();
        try (CoreAIModel model = CoreAI.load(linearModel(), CoreAIOptions.prefer(ComputeUnit.GPU))) {
            assertTrue(model.isQueued(), "a model on the GPU is queued");
            runBetweenKernels(model);
        }
        assertEquals(queued + 5, CoreAILibraryProvider.queuedRuns());
        assertEquals(awaited, CoreAILibraryProvider.awaitedRuns());
    }

    @Test
    public void testNotQueued() throws TornadoExecutionPlanException {
        long queued = CoreAILibraryProvider.queuedRuns();
        try (CoreAIModel gpu = CoreAI.load(linearModel(), CoreAIOptions.prefer(ComputeUnit.GPU).queued(false)); //
                CoreAIModel cpu = CoreAI.load(linearModel(), CoreAIOptions.prefer(ComputeUnit.CPU_ONLY))) {
            assertFalse(gpu.isQueued());
            assertFalse(cpu.isQueued());
            runBetweenKernels(gpu);
            runBetweenKernels(cpu);
        }
        assertEquals(queued, CoreAILibraryProvider.queuedRuns());
    }

    @Test
    public void testHostReadsQueuedOutput() throws TornadoExecutionPlanException {
        // The model is the last task: only the transfer waits for it.
        FloatArray seed = new FloatArray(1);
        FloatArray x = new FloatArray(N);
        FloatArray y = new FloatArray(N);
        FloatArray sum = new FloatArray(N);
        FloatArray diff = new FloatArray(N);
        KernelContext context = new KernelContext();
        try (CoreAIModel model = CoreAI.load(linearModel(), CoreAIOptions.prefer(ComputeUnit.GPU))) {
            TaskGraph taskGraph = new TaskGraph("g") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, seed) //
                    .task("inputs", TestCoreAIOrder::slowInputs, context, seed, x, y) //
                    .libraryTask("linear", CoreAI::run, model, x, y, sum, diff) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, sum, diff);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                plan.withGridScheduler(grid(N, "g.inputs"));
                for (int k = 1; k <= 5; k++) {
                    seed.set(0, 10.0f * k);
                    plan.execute();
                    for (int i = 0; i < N; i++) {
                        assertClose("sum", i, 2 * (10.0 * k + i) + 1, sum.get(i));
                        assertClose("diff", i, 10.0 * k + i - 1, diff.get(i));
                    }
                }
            }
        }
    }
}
