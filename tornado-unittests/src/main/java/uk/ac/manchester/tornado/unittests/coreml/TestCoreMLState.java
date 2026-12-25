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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.coreml.ComputeUnits;
import uk.ac.manchester.tornado.coreml.CoreML;
import uk.ac.manchester.tornado.coreml.CoreMLDataType;
import uk.ac.manchester.tornado.coreml.CoreMLModel;
import uk.ac.manchester.tornado.coreml.CoreMLOptions;
import uk.ac.manchester.tornado.coreml.CoreMLState;
import uk.ac.manchester.tornado.coreml.provider.CoreMLLibraryProvider;

/**
 * Unit tests for stateful Core ML models (macOS 15 or newer): states kept between predictions,
 * independent states of one model, reset, host access to the state buffers, and asynchronous
 * predictions with a state.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.coreml.TestCoreMLState
 * </code>
 */
public class TestCoreMLState extends CoreMLTestBase {

    private static HalfFloatArray filled(float value) {
        HalfFloatArray array = new HalfFloatArray(N);
        array.init(new HalfFloat(value));
        return array;
    }

    private static TaskGraph step(CoreMLState state, HalfFloatArray x, TornadoNativeArray y) {
        return new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x) //
                .libraryTask("step", CoreML::predict, state, x, y) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, y);
    }

    private static void assertAll(float expected, HalfFloatArray actual) {
        for (int i = 0; i < N; i++) {
            assertEquals(expected, actual.get(i).getFloat32(), "element " + i);
        }
    }

    @Test
    public void testStateKeptBetweenPredictions() throws TornadoExecutionPlanException {
        String path = accumulatorModel();
        for (ComputeUnits units : ComputeUnits.values()) {
            HalfFloatArray x = filled(1.5f);
            HalfFloatArray y = new HalfFloatArray(N);
            try (CoreMLModel model = CoreML.load(path, CoreMLOptions.computeUnits(units)); CoreMLState state = model.newState()) {
                assertEquals(1, model.getStates().size());
                assertEquals("total", model.getStates().getFirst().name());
                assertEquals(CoreMLDataType.FLOAT16, model.getStates().getFirst().dataType());
                assertArrayEquals(new long[] { N }, model.getStates().getFirst().shape());
                try (TornadoExecutionPlan plan = new TornadoExecutionPlan(step(state, x, y).snapshot())) {
                    for (int run = 1; run <= 5; run++) {
                        plan.execute();
                        assertAll(1.5f * run, y);
                    }
                    state.reset();
                    plan.execute();
                    assertAll(1.5f, y);
                }
            }
        }
    }

    @Test
    public void testIndependentStates() throws TornadoExecutionPlanException {
        HalfFloatArray one = filled(1);
        HalfFloatArray ten = filled(10);
        HalfFloatArray y1 = new HalfFloatArray(N);
        HalfFloatArray y2 = new HalfFloatArray(N);
        try (CoreMLModel model = CoreML.load(accumulatorModel()); CoreMLState first = model.newState(); CoreMLState second = model.newState()) {
            TaskGraph taskGraph = new TaskGraph("g") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, one, ten) //
                    .libraryTask("first", CoreML::predict, first, one, y1) //
                    .libraryTask("second", CoreML::predict, second, ten, y2) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, y1, y2);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                for (int run = 1; run <= 3; run++) {
                    plan.execute();
                    assertAll(run, y1);
                    assertAll(10 * run, y2);
                }
            }
        }
    }

    @Test
    public void testReadAndWriteState() throws TornadoExecutionPlanException {
        HalfFloatArray x = filled(1);
        HalfFloatArray y = new HalfFloatArray(N);
        FloatArray total = new FloatArray(N);
        try (CoreMLModel model = CoreML.load(accumulatorModel()); CoreMLState state = model.newState()) {
            for (int i = 0; i < N; i++) {
                total.set(i, i);
            }
            state.write("total", total);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(step(state, x, y).snapshot())) {
                plan.execute();
            }
            total.init(0);
            state.read("total", total);
            for (int i = 0; i < N; i++) {
                assertEquals(i + 1f, y.get(i).getFloat32(), "output " + i);
                assertEquals(i + 1f, total.get(i), "state " + i);
            }
            assertThrows(IllegalArgumentException.class, () -> state.read("other", total));
            RuntimeException e = assertThrows(RuntimeException.class, () -> state.read("total", new FloatArray(N / 2)));
            assertTrue(e.getMessage().contains("has 16 elements"), "message: " + e.getMessage());
        }
    }

    @Test
    public void testConvertedOutputUpdatesStateOnce() throws TornadoExecutionPlanException {
        // Core ML cannot write its float16 output into a float32 array: the output is copied, without a
        // second prediction that would update the state again.
        HalfFloatArray x = filled(2);
        FloatArray y = new FloatArray(N);
        try (CoreMLModel model = CoreML.load(accumulatorModel()); CoreMLState state = model.newState()) {
            long copied = CoreMLLibraryProvider.copiedOutputs();
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(step(state, x, y).snapshot())) {
                for (int run = 1; run <= 3; run++) {
                    plan.execute();
                    for (int i = 0; i < N; i++) {
                        assertEquals(2f * run, y.get(i), "run " + run + " element " + i);
                    }
                }
            }
            assertEquals(copied + 3, CoreMLLibraryProvider.copiedOutputs(), "outputs copied");
        }
    }

    @Test
    public void testAsyncWithState() throws TornadoExecutionPlanException {
        HalfFloatArray x = filled(1);
        HalfFloatArray y1 = new HalfFloatArray(N);
        HalfFloatArray y2 = new HalfFloatArray(N);
        try (CoreMLModel model = CoreML.load(accumulatorModel()); CoreMLState state = model.newState()) {
            // Two predictions in flight on one state run one after the other.
            TaskGraph taskGraph = new TaskGraph("g") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, x) //
                    .libraryTask("one", CoreML::predictAsync, state, x, y1) //
                    .libraryTask("two", CoreML::predictAsync, state, x, y2) //
                    .libraryTask("join", CoreML::await, y1, y2) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, y1, y2);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                for (int run = 0; run < 20; run++) {
                    plan.execute();
                    assertAll(2 * run + 1, y1);
                    assertAll(2 * run + 2, y2);
                }
            }
        }
    }

    @Test
    public void testStatefulModelNeedsState() {
        HalfFloatArray x = filled(1);
        HalfFloatArray y = new HalfFloatArray(N);
        try (CoreMLModel model = CoreML.load(accumulatorModel())) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new TaskGraph("g").libraryTask("step", CoreML::predict, model, x, y));
            assertTrue(e.getMessage().contains("newState()"), "message: " + e.getMessage());
        }
    }

    @Test
    public void testClosedState() {
        HalfFloatArray x = filled(1);
        HalfFloatArray y = new HalfFloatArray(N);
        try (CoreMLModel model = CoreML.load(accumulatorModel())) {
            CoreMLState state = model.newState();
            TaskGraph taskGraph = step(state, x, y);
            state.close();
            RuntimeException e = assertThrows(RuntimeException.class, () -> {
                try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                    plan.execute();
                }
            });
            assertTrue(rootMessage(e).contains("is closed"), "message: " + rootMessage(e));
        }
    }
}
