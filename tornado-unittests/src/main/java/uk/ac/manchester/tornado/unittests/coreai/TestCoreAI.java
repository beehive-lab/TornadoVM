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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.coreai.ComputeUnit;
import uk.ac.manchester.tornado.coreai.CoreAI;
import uk.ac.manchester.tornado.coreai.CoreAIDataType;
import uk.ac.manchester.tornado.coreai.CoreAIModel;
import uk.ac.manchester.tornado.coreai.CoreAIOptions;

/**
 * Unit tests for Core AI library tasks: the description of a model, runs on every compute unit,
 * integer arrays, the order of the arrays, argument checks and models shared by threads. Skipped
 * unless the default device is on the Metal backend and Core AI is available.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.coreai.TestCoreAI
 * </code>
 */
public class TestCoreAI extends CoreAITestBase {

    private static final int N = 16;

    private static FloatArray ramp(float start, float step) {
        FloatArray array = new FloatArray(N);
        for (int i = 0; i < N; i++) {
            array.set(i, start + i * step);
        }
        return array;
    }

    private static void runLinear(CoreAIModel model, FloatArray x, FloatArray y, FloatArray sum, FloatArray diff) throws TornadoExecutionPlanException {
        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, y) //
                .libraryTask("linear", CoreAI::run, model, x, y, sum, diff) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, sum, diff);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }
    }

    private static void assertLinear(FloatArray x, FloatArray y, FloatArray sum, FloatArray diff) {
        for (int i = 0; i < N; i++) {
            assertClose("sum", i, 2.0 * x.get(i) + y.get(i), sum.get(i));
            assertClose("diff", i, (double) x.get(i) - y.get(i), diff.get(i));
        }
    }

    @Test
    public void testLoadDescribesModel() {
        try (CoreAIModel model = CoreAI.load(cacheModel())) {
            assertEquals(List.of("x", "position", "cache", "y"), model.getFeatures().stream().map(CoreAIModel.Feature::name).toList());
            assertEquals("cache", model.getStates().getFirst().name());
            assertArrayEquals(new long[] { 1, 1, 8, 16 }, model.getStates().getFirst().shape());
            assertEquals(CoreAIDataType.FLOAT16, model.getInputs().getFirst().dataType());
            assertEquals(1, model.getOutputs().size());
        }
    }

    @Test
    public void testRunOnEveryUnit() throws TornadoExecutionPlanException {
        FloatArray x = ramp(-1, 0.125f);
        FloatArray y = ramp(2, -0.25f);
        for (ComputeUnit unit : units()) {
            FloatArray sum = new FloatArray(N);
            FloatArray diff = new FloatArray(N);
            try (CoreAIModel model = CoreAI.load(linearModel(), CoreAIOptions.prefer(unit))) {
                runLinear(model, x, y, sum, diff);
            }
            assertLinear(x, y, sum, diff);
        }
    }

    @Test
    public void testMlpOnEveryUnit() throws TornadoExecutionPlanException {
        final int rows = 64;
        final int dim = 256;
        HalfFloatArray x = new HalfFloatArray(rows * dim);
        for (int i = 0; i < rows * dim; i++) {
            x.set(i, new uk.ac.manchester.tornado.api.types.HalfFloat((float) Math.sin(i * 0.013)));
        }
        double[] expected = new double[dim];
        double[] hidden = new double[dim];
        final int row = 37;
        for (int o = 0; o < dim; o++) {
            for (int i = 0; i < dim; i++) {
                hidden[o] += x.get(row * dim + i).getFloat32() * half(0.0625 * Math.sin(0.37 * o + 0.11 * i));
            }
            hidden[o] = Math.max(0, hidden[o]);
        }
        for (int o = 0; o < dim; o++) {
            for (int i = 0; i < dim; i++) {
                expected[o] += hidden[i] * half(0.0625 * Math.cos(0.23 * o - 0.17 * i));
            }
        }
        for (ComputeUnit unit : units()) {
            HalfFloatArray y = new HalfFloatArray(rows * dim);
            try (CoreAIModel model = CoreAI.load(mlpModel(), CoreAIOptions.prefer(unit))) {
                TaskGraph taskGraph = new TaskGraph("g") //
                        .transferToDevice(DataTransferMode.EVERY_EXECUTION, x) //
                        .libraryTask("mlp", CoreAI::run, model, x, y) //
                        .transferToHost(DataTransferMode.EVERY_EXECUTION, y);
                try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                    plan.execute();
                }
            }
            for (int o = 0; o < dim; o++) {
                assertEquals(expected[o], y.get(row * dim + o).getFloat32(), 0.05, unit + " element " + o);
            }
        }
    }

    private static float half(double value) {
        return Float.float16ToFloat(Float.floatToFloat16((float) value));
    }

    @Test
    public void testIntegers() throws TornadoExecutionPlanException {
        IntArray a = new IntArray(N);
        IntArray b = new IntArray(N);
        ByteArray c = new ByteArray(N);
        for (int i = 0; i < N; i++) {
            a.set(i, 100_000_000 + i);
            b.set(i, -3 * i);
            c.set(i, (byte) (i - 8));
        }
        IntArray sum = new IntArray(N);
        ByteArray negated = new ByteArray(N);
        try (CoreAIModel model = CoreAI.load(integersModel(), CoreAIOptions.prefer(ComputeUnit.CPU_ONLY))) {
            TaskGraph taskGraph = new TaskGraph("g") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b, c) //
                    .libraryTask("integers", CoreAI::run, model, a, b, c, sum, negated) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, sum, negated);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                plan.execute();
            }
        }
        for (int i = 0; i < N; i++) {
            assertEquals(a.get(i) + b.get(i), sum.get(i));
            assertEquals(-c.get(i), negated.get(i));
        }
    }

    @Test
    public void testOrderOfArrays() throws TornadoExecutionPlanException {
        FloatArray x = ramp(0, 1);
        FloatArray y = ramp(5, 0.5f);
        FloatArray sum = new FloatArray(N);
        FloatArray diff = new FloatArray(N);
        try (CoreAIModel model = CoreAI.load(linearModel(), CoreAIOptions.defaults().inputs("y", "x").outputs("diff", "sum"))) {
            runLinear(model, y, x, diff, sum);
        }
        assertLinear(x, y, sum, diff);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> CoreAI.load(linearModel(), CoreAIOptions.defaults().inputs("x", "z")));
        assertTrue(e.getMessage().contains("[x, y]"), e.getMessage());
    }

    @Test
    public void testArgumentChecks() {
        FloatArray x = ramp(0, 1);
        try (CoreAIModel model = CoreAI.load(linearModel(), CoreAIOptions.prefer(ComputeUnit.CPU_ONLY))) {
            assertThrows(IllegalArgumentException.class, () -> CoreAI.run(model, x, x));
            Throwable type = assertThrows(Throwable.class, () -> runWith(model, new HalfFloatArray(N), new FloatArray(N)));
            assertTrue(rootMessage(type).contains("takes a FloatArray, not a HalfFloatArray"), rootMessage(type));
            Throwable size = assertThrows(Throwable.class, () -> runWith(model, x, new FloatArray(N - 1)));
            assertTrue(rootMessage(size).contains("has 16 elements; its array has 15"), rootMessage(size));
        }
    }

    private static void runWith(CoreAIModel model, uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray y, FloatArray sum) throws TornadoExecutionPlanException {
        FloatArray x = ramp(0, 1);
        FloatArray diff = new FloatArray(N);
        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, y) //
                .libraryTask("linear", CoreAI::run, model, x, y, sum, diff) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, diff);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }
    }

    @Test
    public void testLoadErrors() {
        assertTrue(rootMessage(assertThrows(RuntimeException.class, () -> CoreAI.load("/no/such.aimodel"))).contains("not found"));
        String message = rootMessage(assertThrows(RuntimeException.class, () -> CoreAI.load(linearModel(), CoreAIOptions.defaults().function("other"))));
        assertTrue(message.contains("no function other, only main"), message);
    }

    @Test
    public void testClosedModel() {
        CoreAIModel model = CoreAI.load(linearModel(), CoreAIOptions.prefer(ComputeUnit.CPU_ONLY));
        model.close();
        model.close();
        assertTrue(model.isClosed());
        Throwable e = assertThrows(Throwable.class, () -> runWith(model, new FloatArray(N), new FloatArray(N)));
        assertTrue(rootMessage(e).contains("is closed"), rootMessage(e));
    }

    @Test
    public void testModelSharedByThreads() throws Exception {
        for (ComputeUnit unit : units()) {
            ExecutorService threads = Executors.newFixedThreadPool(4);
            try (CoreAIModel model = CoreAI.load(linearModel(), CoreAIOptions.prefer(unit))) {
                List<Future<?>> runs = new ArrayList<>();
                for (int t = 0; t < 4; t++) {
                    final int id = t;
                    runs.add(threads.submit(() -> {
                        for (int k = 0; k < 10; k++) {
                            FloatArray x = ramp(id, 0.5f);
                            FloatArray y = ramp(k, -0.5f);
                            FloatArray sum = new FloatArray(N);
                            FloatArray diff = new FloatArray(N);
                            runLinear(model, x, y, sum, diff);
                            assertLinear(x, y, sum, diff);
                        }
                        return null;
                    }));
                }
                for (Future<?> run : runs) {
                    run.get();
                }
            } finally {
                threads.shutdown();
            }
        }
    }

    /** Models loaded separately, on different compute units, are encoded at the same time. */
    @Test
    public void testModelPerThread() throws Exception {
        ComputeUnit[] units = units();
        ExecutorService threads = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> runs = new ArrayList<>();
            for (int t = 0; t < 4; t++) {
                final int id = t;
                runs.add(threads.submit(() -> {
                    try (CoreAIModel model = CoreAI.load(linearModel(), CoreAIOptions.prefer(units[id % units.length]))) {
                        for (int k = 0; k < 25; k++) {
                            FloatArray x = ramp(id, 0.5f);
                            FloatArray y = ramp(k, -0.5f);
                            FloatArray sum = new FloatArray(N);
                            FloatArray diff = new FloatArray(N);
                            runLinear(model, x, y, sum, diff);
                            assertLinear(x, y, sum, diff);
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> run : runs) {
                run.get();
            }
        } finally {
            threads.shutdown();
        }
    }
}
