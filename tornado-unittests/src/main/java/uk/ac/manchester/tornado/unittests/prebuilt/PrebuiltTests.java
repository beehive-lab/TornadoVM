/*
 * Copyright (c) 2013-2020, 2022, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.unittests.prebuilt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.AccessorParameters;
import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.unittests.common.PrebuiltKernels;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.prebuilt.PrebuiltTests
 * </code>
 */
public class PrebuiltTests extends TornadoTestBase {
    private TornadoDevice defaultDevice;
    private TornadoVMBackendType backendType;

    /**
     * Resolves the device and backend after {@link TornadoTestBase#before()} has applied
     * {@code tornado.unittests.device}, so the tests run on, and load kernels for, the selected
     * backend rather than whichever backend happens to be first.
     */
    @BeforeEach
    public void selectDevice() {
        backendType = TornadoRuntimeProvider.getTornadoRuntime().getBackendType(0);
        defaultDevice = TornadoRuntimeProvider.getTornadoRuntime().getDefaultDevice();
    }

    private String getPrebuiltKernelPath(String kernelName) {
        return PrebuiltKernels.path(kernelName, backendType);
    }

    @Test
    public void testPrebuilt01() throws TornadoExecutionPlanException {

        final int numElements = 8;
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);

        a.init(1);
        b.init(2);

        // Define accessors for each parameter
        AccessorParameters accessorParameters = new AccessorParameters(3);
        accessorParameters.set(0, a, Access.READ_ONLY);
        accessorParameters.set(1, b, Access.READ_ONLY);
        accessorParameters.set(2, c, Access.WRITE_ONLY);

        String kernelFile = getPrebuiltKernelPath("add");

        // Define the Task-Graph
        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .prebuiltTask("t0",      //task name
                        "add",              // name of the low-level kernel to invoke
                        kernelFile,          // file name
                        accessorParameters) // accessors
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

        // When using the prebuilt API, we need to define the WorkerGrid, otherwise it will launch 1 thread
        // on the target device
        WorkerGrid workerGrid = new WorkerGrid1D(numElements);
        GridScheduler gridScheduler = new GridScheduler("s0.t0", workerGrid);

        // Launch the application on the target device
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withGridScheduler(gridScheduler) //
                    .withDevice(defaultDevice) //
                    .execute();
        }
        for (int j = 0; j < c.getSize(); j++) {
            assertEquals(a.get(j) + b.get(j), c.get(j));
        }

    }

    /**
     * A pre-built CUDA kernel that launches kernels from the device (CUDA Dynamic Parallelism): one
     * parent thread launches a child grid that doubles every element and a tail-launched grid that
     * then adds one. Exercises the relocatable compile and the device-runtime link.
     */
    @Test
    public void testPrebuiltDynamicParallelism() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);
        assertNotBackend(TornadoVMBackendType.HIP, "HIP kernels cannot launch kernels");

        final int numElements = 1024;
        IntArray a = new IntArray(numElements);
        for (int i = 0; i < numElements; i++) {
            a.set(i, i);
        }

        AccessorParameters accessorParameters = new AccessorParameters(1);
        accessorParameters.set(0, a, Access.READ_WRITE);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a) //
                .prebuiltTask("t0", "dp", getPrebuiltKernelPath("dp"), accessorParameters) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a);

        GridScheduler gridScheduler = new GridScheduler("s0.t0", new WorkerGrid1D(numElements));
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withGridScheduler(gridScheduler) //
                    .withDevice(defaultDevice) //
                    .execute();
        }
        for (int i = 0; i < numElements; i++) {
            assertEquals(2 * i + 1, a.get(i));
        }
    }

    @Test
    public void testPrebuilt01MultiIterations() throws TornadoExecutionPlanException {

        final int numElements = 8;
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);

        a.init(1);
        b.init(2);

        // Define accessors for each parameter
        AccessorParameters accessorParameters = new AccessorParameters(3);
        accessorParameters.set(0, a, Access.READ_WRITE);
        accessorParameters.set(1, b, Access.READ_WRITE);
        accessorParameters.set(2, c, Access.WRITE_ONLY);

        String kernelFile = getPrebuiltKernelPath("add");

        // Define the Task-Graph
        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b) //
                .prebuiltTask("t0",      //task name
                        "add",              // name of the low-level kernel to invoke
                        kernelFile,          // file name
                        accessorParameters) // accessors
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

        // When using the prebuilt API, we need to define the WorkerGrid, otherwise it will launch 1 thread
        // on the target device
        WorkerGrid workerGrid = new WorkerGrid1D(numElements);
        GridScheduler gridScheduler = new GridScheduler("s0.t0", workerGrid);

        // Launch the application on the target device
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {

            executionPlan.withGridScheduler(gridScheduler) //
                    .withDevice(defaultDevice) //
                    .execute();

            // Run task multiple times
            for (int i = 0; i < 10; i++) {
                executionPlan.execute();
                for (int j = 0; j < c.getSize(); j++) {
                    assertEquals(a.get(j) + b.get(j), c.get(j));
                }
                IntStream.range(0, numElements).forEach(k -> a.set(k, c.get(k)));
            }
        }

    }

    /**
     * Two tasks of a plan read the global size from their stack frames, while the grids change with each execution
     * and are never equal. A frame that both tasks share can hold the size of the other task by the time a kernel
     * reads it.
     */
    @Test
    public void testEachTaskReadsItsOwnFrame() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.CUDA);
        assertNotBackend(TornadoVMBackendType.METAL);

        final int local = 64;
        IntArray busy = new IntArray(1 << 20);
        LongArray first = new LongArray(2);
        LongArray second = new LongArray(2);
        String kernelFile = getPrebuiltKernelPath("frameRead");

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, busy) //
                .task("busy", PrebuiltTests::triple, busy) // keeps the device busy while the others are launched
                .prebuiltTask("t0", "frameRead", kernelFile, writeOnly(first)) //
                .prebuiltTask("t1", "frameRead", kernelFile, writeOnly(second)) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, busy, first, second);

        WorkerGrid1D firstGrid = new WorkerGrid1D(local);
        WorkerGrid1D secondGrid = new WorkerGrid1D(local);
        firstGrid.setLocalWork(local, 1, 1);
        secondGrid.setLocalWork(local, 1, 1);
        GridScheduler gridScheduler = new GridScheduler("s0.t0", firstGrid);
        gridScheduler.addWorkerGrid("s0.t1", secondGrid);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withGridScheduler(gridScheduler).withDevice(defaultDevice);
            for (int i = 0; i < 30; i++) {
                long firstSize = local * (1 + i % 7);
                long secondSize = local * (8 + i % 5);
                firstGrid.setGlobalWork(firstSize, 1, 1);
                secondGrid.setGlobalWork(secondSize, 1, 1);
                busy.init(1);
                executionPlan.execute();
                assertEquals(3, busy.get(busy.getSize() - 1));
                assertEquals(firstSize, first.get(1), "launch size of t0");
                assertEquals(firstSize, first.get(0), "frame of t0");
                assertEquals(secondSize, second.get(1), "launch size of t1");
                assertEquals(secondSize, second.get(0), "frame of t1");
            }
        }
    }

    private static void triple(IntArray array) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, array.get(i) * 3);
        }
    }

    private static AccessorParameters writeOnly(LongArray array) {
        AccessorParameters accessors = new AccessorParameters(1);
        accessors.set(0, array, Access.WRITE_ONLY);
        return accessors;
    }
}
