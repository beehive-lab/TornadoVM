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
package uk.ac.manchester.tornado.unittests.coreml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.coreml.CoreML;
import uk.ac.manchester.tornado.coreml.CoreMLModel;
import uk.ac.manchester.tornado.coreml.provider.CoreMLLibraryProvider;

/**
 * Unit tests for {@code CoreML::predictAsync} and {@code CoreML::await}: kernels that run while a
 * prediction does, several predictions in flight, outputs that are copied, and predictions that are
 * not awaited.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.coreml.TestCoreMLAsyncPredict
 * </code>
 */
public class TestCoreMLAsyncPredict extends CoreMLTestBase {

    /** {@code out[i] = 3 * in[i]}. */
    public static void triple(KernelContext context, FloatArray in, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            out.set(id, 3 * in.get(id));
        }
    }

    private static TaskGraph asyncGraph(CoreMLModel model, FloatArray x, FloatArray y, FloatArray prod, FloatArray sum) {
        return new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, y) //
                .libraryTask("addmul", CoreML::predictAsync, model, x, y, prod, sum);
    }

    @Test
    public void testKernelBetweenPredictAndAwait() throws TornadoExecutionPlanException {
        FloatArray x = new FloatArray(N);
        FloatArray y = new FloatArray(N);
        FloatArray prod = new FloatArray(N);
        FloatArray sum = new FloatArray(N);
        FloatArray in = values(N, -1, 1, 50);
        FloatArray tripled = new FloatArray(N);
        FloatArray out = new FloatArray(N);
        KernelContext context = new KernelContext();
        GridScheduler gridScheduler = new GridScheduler();
        for (String task : new String[] { "g.ramps", "g.triple", "g.combine" }) {
            WorkerGrid1D grid = new WorkerGrid1D(N);
            grid.setLocalWork(N, 1, 1);
            gridScheduler.addWorkerGrid(task, grid);
        }

        try (CoreMLModel model = CoreML.load(addMulModel())) {
            TaskGraph taskGraph = new TaskGraph("g") //
                    .transferToDevice(DataTransferMode.FIRST_EXECUTION, in) //
                    .task("ramps", CoreMLTestBase::ramps, context, x, y) //
                    .libraryTask("addmul", CoreML::predictAsync, model, x, y, prod, sum) //
                    .task("triple", TestCoreMLAsyncPredict::triple, context, in, tripled) //
                    .libraryTask("join", CoreML::await, sum) //
                    .task("combine", CoreMLTestBase::combine, context, prod, sum, out) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, tripled, out);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                plan.withGridScheduler(gridScheduler);
                for (int run = 0; run < 50; run++) {
                    out.init(0);
                    tripled.init(0);
                    plan.execute();
                    for (int i = 0; i < N; i++) {
                        double xi = i / 8.0 - 1.0;
                        double yi = 1.0 - i / 16.0;
                        assertClose("out", i, xi * yi + xi + yi, out.get(i));
                        assertClose("tripled", i, 3.0 * in.get(i), tripled.get(i));
                    }
                }
            }
        }
    }

    @Test
    public void testTwoModelsInFlight() throws TornadoExecutionPlanException {
        FloatArray x = values(N, -1, 1, 51);
        FloatArray y = values(N, -1, 1, 52);
        FloatArray prod1 = new FloatArray(N);
        FloatArray sum1 = new FloatArray(N);
        FloatArray prod2 = new FloatArray(N);
        FloatArray sum2 = new FloatArray(N);
        try (CoreMLModel first = CoreML.load(addMulModel()); CoreMLModel second = CoreML.load(addMulModel())) {
            // Both read x and y, which is allowed.
            TaskGraph taskGraph = new TaskGraph("g") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, y) //
                    .libraryTask("first", CoreML::predictAsync, first, x, y, prod1, sum1) //
                    .libraryTask("second", CoreML::predictAsync, second, y, x, prod2, sum2) //
                    .libraryTask("join", CoreML::await, prod1, prod2) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, prod1, sum1, prod2, sum2);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                for (int run = 0; run < 20; run++) {
                    plan.execute();
                    assertAddMul(x, y, prod1, sum1);
                    assertAddMul(x, y, prod2, sum2);
                }
            }
        }
    }

    @Test
    public void testRefusedBackingIsCopied() throws TornadoExecutionPlanException {
        FloatArray x = values(N, -1, 1, 53);
        FloatArray y = values(N, -1, 1, 54);
        HalfFloatArray prod = new HalfFloatArray(N);
        FloatArray sum = new FloatArray(N);
        try (CoreMLModel model = CoreML.load(addMulModel())) {
            TaskGraph taskGraph = new TaskGraph("g") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, y) //
                    .libraryTask("addmul", CoreML::predictAsync, model, x, y, prod, sum) //
                    .libraryTask("join", CoreML::await, prod) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, prod, sum);
            long copied = CoreMLLibraryProvider.copiedOutputs();
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                plan.execute();
                plan.execute();
            }
            assertEquals(copied + 4, CoreMLLibraryProvider.copiedOutputs(), "outputs copied");
        }
        for (int i = 0; i < N; i++) {
            assertClose("prod", i, (double) x.get(i) * y.get(i), prod.get(i).getFloat32());
            assertClose("sum", i, (double) x.get(i) + y.get(i), sum.get(i));
        }
    }

    @Test
    public void testMissingAwaitIsReported() {
        FloatArray x = values(N, -1, 1, 55);
        FloatArray y = values(N, -1, 1, 56);
        try (CoreMLModel model = CoreML.load(addMulModel())) {
            TaskGraph taskGraph = asyncGraph(model, x, y, new FloatArray(N), new FloatArray(N));
            RuntimeException e = assertThrows(RuntimeException.class, () -> {
                try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                    plan.execute();
                    plan.execute();
                }
            });
            assertTrue(rootMessage(e).contains("not awaited"), "message: " + rootMessage(e));
        }
    }

    @Test
    public void testAwaitWithoutPrediction() {
        FloatArray x = values(N, -1, 1, 57);
        FloatArray y = values(N, -1, 1, 58);
        FloatArray prod = new FloatArray(N);
        FloatArray sum = new FloatArray(N);
        try (CoreMLModel model = CoreML.load(addMulModel())) {
            TaskGraph taskGraph = new TaskGraph("g") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, y) //
                    .libraryTask("addmul", CoreML::predict, model, x, y, prod, sum) //
                    .libraryTask("join", CoreML::await, prod) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, prod, sum);
            RuntimeException e = assertThrows(RuntimeException.class, () -> {
                try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                    plan.execute();
                }
            });
            assertTrue(rootMessage(e).contains("not an output"), "message: " + rootMessage(e));
        }
    }

    @Test
    public void testCloseWaitsForPrediction() throws TornadoExecutionPlanException {
        // Closing the plan and then the model while predictions may still run must not crash.
        for (int run = 0; run < 50; run++) {
            FloatArray x = values(N, -1, 1, 60 + run);
            FloatArray y = values(N, -1, 1, 160 + run);
            try (CoreMLModel model = CoreML.load(addMulModel())) {
                try (TornadoExecutionPlan plan = new TornadoExecutionPlan(asyncGraph(model, x, y, new FloatArray(N), new FloatArray(N)).snapshot())) {
                    plan.execute();
                }
            }
        }
    }
}
