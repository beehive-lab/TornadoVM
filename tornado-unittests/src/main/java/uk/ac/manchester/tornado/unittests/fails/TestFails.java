/*
 * Copyright (c) 2013-2020, 2022, 2024, APT Group, Department of Computer Science,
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

package uk.ac.manchester.tornado.unittests.fails;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoBackend;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.exceptions.TornadoFailureException;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Test bad uses of the TornadoVM API. It should throw exceptions when possible
 * with the concrete problem.
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.fails.TestFails
 * </code>
 */
public class TestFails extends TornadoTestBase {

    private void reset() {
        for (int backendIndex = 0; backendIndex < TornadoRuntimeProvider.getTornadoRuntime().getNumBackends(); backendIndex++) {
            final TornadoBackend driver = TornadoRuntimeProvider.getTornadoRuntime().getBackend(backendIndex);
            for (int deviceIndex = 0; deviceIndex < driver.getNumDevices(); deviceIndex++) {
                driver.getDevice(deviceIndex).clean();
            }
        }
    }

    @Test
    public void test01() {
        assertThrows(TornadoFailureException.class, () -> {
            // =============================================================================
            // Call reset after warm-up. This is not legal in TornadoVM. WarmUP will
            // initialize the heap and the code cache. If reset is called, it will clean all
            // state.
            // This is a different case of calling reset and then execute, because it will
            // reset the internal state of variables if needed, meanwhile warmup skip many
            // of those steps.
            // =============================================================================
            FloatArray x = new FloatArray(100);
            FloatArray y = new FloatArray(100);

            TaskGraph taskGraph = new TaskGraph("s0") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, x) //
                    .task("s0", (a, b) -> {
                        for (int i = 0; i < 100; i++) {

                        }
                    }, x, y) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, y);

            ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
            TornadoExecutionPlan executionPlanPlan = new TornadoExecutionPlan(immutableTaskGraph);

            // How to provoke the failure
            executionPlanPlan.withPreCompilation().execute();
            reset();
            executionPlanPlan.execute();
        });
    }

    private static void kernel(FloatArray a, FloatArray b) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            b.set(i, a.get(i));
        }
    }

    @Test
    public void test02() {
        // The method's name is an OpenCL keyword: the generated kernel gets a qualified name, so it
        // must compile and run.

        FloatArray x = new FloatArray(100);
        FloatArray y = new FloatArray(100);
        for (int i = 0; i < x.getSize(); i++) {
            x.set(i, i + 0.5f);
        }

            TaskGraph taskGraph = new TaskGraph("s0") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, x) //
                    .task("s0", TestFails::kernel, x, y) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, y);

        // How to provoke the failure
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        TornadoExecutionPlan executionPlanPlan = new TornadoExecutionPlan(immutableTaskGraph);
        executionPlanPlan.execute();
        for (int i = 0; i < x.getSize(); i++) {
            assertEquals(x.get(i), y.get(i), 0.0f);
        }
    }

    private static void addOne(KernelContext context, IntArray input, IntArray output) {
        output.set(context.globalIdx, input.get(context.globalIdx) + 1);
    }

    /**
     * 1000 threads do not divide into groups of 7. A driver may refuse such a launch, which has to be reported: the
     * status of the launch used to be ignored on OpenCL, and execute() returned without having run the kernel.
     */
    @Test
    public void testRefusedLaunchIsReported() throws TornadoExecutionPlanException {
        final int size = 1000;
        IntArray input = new IntArray(size);
        IntArray output = new IntArray(size);
        input.init(1);

        TaskGraph taskGraph = new TaskGraph("refused") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestFails::addOne, new KernelContext(), input, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);
        WorkerGrid1D grid = new WorkerGrid1D(size);
        grid.setLocalWork(7, 1, 1);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.withGridScheduler(new GridScheduler("refused.t0", grid)).execute();
        } catch (TornadoBailoutRuntimeException e) {
            assertTrue(e.getMessage().contains("refused.t0"), e.getMessage());
            return;
        }
        // The driver accepted the launch.
        for (int i = 0; i < size; i++) {
            assertEquals(2, output.get(i), "element " + i);
        }
    }
}
