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

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.coreai.ComputeUnit;
import uk.ac.manchester.tornado.coreai.CoreAI;
import uk.ac.manchester.tornado.coreai.CoreAIModel;
import uk.ac.manchester.tornado.coreai.CoreAIOptions;

/**
 * Tests the states of Core AI models: they keep their contents between runs, and are TornadoVM arrays
 * that the host and kernels read and write.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.coreai.TestCoreAIState
 * </code>
 */
public class TestCoreAIState extends CoreAITestBase {

    private static final int ROWS = 8;
    private static final int DIM = 16;

    /** {@code cache = -cache}. */
    public static void negate(KernelContext context, HalfFloatArray cache) {
        int id = context.globalIdx;
        if (id < cache.getSize()) {
            float value = cache.get(id).getFloat32();
            cache.set(id, new HalfFloat(-value));
        }
    }

    /** {@code position += 1}. */
    public static void next(KernelContext context, IntArray position) {
        int id = context.globalIdx;
        if (id < position.getSize()) {
            position.set(id, position.get(id) + 1);
        }
    }

    private static HalfFloatArray filled(int size, float value) {
        HalfFloatArray array = new HalfFloatArray(size);
        array.init(new HalfFloat(value));
        return array;
    }

    @Test
    public void testStateKeptBetweenRuns() throws TornadoExecutionPlanException {
        for (ComputeUnit unit : units()) {
            HalfFloatArray x = new HalfFloatArray(DIM);
            IntArray position = new IntArray(1);
            HalfFloatArray cache = filled(ROWS * DIM, 0);
            HalfFloatArray y = new HalfFloatArray(DIM);
            try (CoreAIModel model = CoreAI.load(cacheModel(), CoreAIOptions.prefer(unit))) {
                TaskGraph taskGraph = new TaskGraph("g") //
                        .transferToDevice(DataTransferMode.FIRST_EXECUTION, cache) //
                        .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, position) //
                        .libraryTask("cache", CoreAI::run, model, x, position, cache, y) //
                        .transferToHost(DataTransferMode.EVERY_EXECUTION, y, cache);
                try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                    for (int k = 1; k <= ROWS; k++) {
                        position.set(0, k - 1);
                        for (int i = 0; i < DIM; i++) {
                            x.set(i, new HalfFloat(k + i * 0.25f));
                        }
                        plan.execute();
                        for (int i = 0; i < DIM; i++) {
                            double sum = 0;
                            for (int r = 0; r < ROWS; r++) {
                                double value = r < k ? r + 1 + i * 0.25 : 0;
                                assertClose(unit + " cache row " + r, i, value, cache.get(r * DIM + i).getFloat32());
                                sum += value;
                            }
                            assertClose(unit + " y after " + k, i, sum, y.get(i).getFloat32());
                        }
                    }
                }
            }
        }
    }

    @Test
    public void testKernelWritesState() throws TornadoExecutionPlanException {
        for (ComputeUnit unit : units()) {
            HalfFloatArray x = filled(DIM, 1);
            HalfFloatArray cache = filled(ROWS * DIM, 0);
            HalfFloatArray y = new HalfFloatArray(DIM);
            IntArray position = new IntArray(1);
            position.set(0, 0);
            KernelContext context = new KernelContext();
            try (CoreAIModel model = CoreAI.load(cacheModel(), CoreAIOptions.prefer(unit))) {
                TaskGraph taskGraph = new TaskGraph("g") //
                        .transferToDevice(DataTransferMode.FIRST_EXECUTION, x, position, cache) //
                        .libraryTask("first", CoreAI::run, model, x, position, cache, y) //
                        .task("negate", TestCoreAIState::negate, context, cache) //
                        .task("next", TestCoreAIState::next, context, position) //
                        .libraryTask("second", CoreAI::run, model, x, position, cache, y) //
                        .task("negateAgain", TestCoreAIState::negate, context, cache) //
                        .task("nextAgain", TestCoreAIState::next, context, position) //
                        .libraryTask("third", CoreAI::run, model, x, position, cache, y) //
                        .transferToHost(DataTransferMode.EVERY_EXECUTION, y);
                try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                    plan.withGridScheduler(grid(ROWS * DIM, "g.negate", "g.next", "g.negateAgain", "g.nextAgain"));
                    plan.execute();
                    // 1; then -1 and 1; then 1, -1 and 1
                    for (int i = 0; i < DIM; i++) {
                        assertClose(unit + " y", i, 1, y.get(i).getFloat32());
                    }
                }
            }
        }
    }
}
