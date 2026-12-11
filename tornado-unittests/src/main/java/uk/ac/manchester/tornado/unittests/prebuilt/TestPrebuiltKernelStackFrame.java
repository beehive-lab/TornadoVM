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
package uk.ac.manchester.tornado.unittests.prebuilt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.AccessorParameters;
import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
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
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Each task of an execution plan has its own kernel stack frame. Two prebuilt CUDA kernels on the same device read
 * their frame (slot 0 holds the global size the runtime uploaded) and the grid changes on every execution. With one
 * frame shared by both tasks, the first kernel can read the global size written for the second one.
 *
 * <p>
 * How to test?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.prebuilt.TestPrebuiltKernelStackFrame
 * </code>
 */
public class TestPrebuiltKernelStackFrame extends TornadoTestBase {

    private static final int LOCAL = 128;
    private static final int PAD_SIZE = 1 << 20;
    private static final int ITERATIONS = 30;

    /** Delays the frame-reading tasks behind a large transfer and a kernel. */
    public static void scale(IntArray pad) {
        for (@Parallel int i = 0; i < pad.getSize(); i++) {
            pad.set(i, pad.get(i) * 3);
        }
    }

    private static String frameReadKernelPath() {
        String fileStem = TornadoNativeArray.ARRAY_HEADER == 16 ? "frameRead" : "frameRead_uncompressed";
        return System.getenv("TORNADOVM_HOME") + "/examples/generated/" + fileStem + ".cu";
    }

    private static AccessorParameters frameAccessors(LongArray out) {
        AccessorParameters accessorParameters = new AccessorParameters(1);
        accessorParameters.set(0, out, Access.WRITE_ONLY);
        return accessorParameters;
    }

    @Test
    public void testTwoFrameReadersSeeTheirOwnGlobalSize() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);
        assertNotBackend(TornadoVMBackendType.HIP);

        TornadoDevice device = TornadoRuntimeProvider.getTornadoRuntime().getBackend(0).getDevice(0);
        String kernelPath = frameReadKernelPath();

        IntArray pad = new IntArray(PAD_SIZE);
        LongArray f1 = new LongArray(2);
        LongArray f2 = new LongArray(2);

        TaskGraph taskGraph = new TaskGraph("frame") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, pad) //
                .task("pad", TestPrebuiltKernelStackFrame::scale, pad) //
                .prebuiltTask("f1", "frameRead", kernelPath, frameAccessors(f1)) //
                .prebuiltTask("f2", "frameRead", kernelPath, frameAccessors(f2)) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, pad, f1, f2);

        WorkerGrid1D padGrid = new WorkerGrid1D(PAD_SIZE);
        WorkerGrid1D grid1 = new WorkerGrid1D(LOCAL);
        WorkerGrid1D grid2 = new WorkerGrid1D(LOCAL);
        grid1.setLocalWork(LOCAL, 1, 1);
        grid2.setLocalWork(LOCAL, 1, 1);
        GridScheduler gridScheduler = new GridScheduler("frame.pad", padGrid);
        gridScheduler.addWorkerGrid("frame.f1", grid1);
        gridScheduler.addWorkerGrid("frame.f2", grid2);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.withGridScheduler(gridScheduler).withDevice(device);
            for (int iteration = 0; iteration < ITERATIONS; iteration++) {
                // Distinct per execution, and never equal between the two tasks.
                long global1 = (long) LOCAL * (1 + (iteration % 7));
                long global2 = (long) LOCAL * (8 + (iteration % 5));
                grid1.setGlobalWork(global1, 1, 1);
                grid2.setGlobalWork(global2, 1, 1);
                pad.init(1);
                f1.init(-1);
                f2.init(-1);

                plan.execute();

                assertEquals(global1, f1.get(1), "f1 launch size, iteration " + iteration);
                assertEquals(global1, f1.get(0), "f1 frame slot 0, iteration " + iteration);
                assertEquals(global2, f2.get(1), "f2 launch size, iteration " + iteration);
                assertEquals(global2, f2.get(0), "f2 frame slot 0, iteration " + iteration);
                assertEquals(3, pad.get(PAD_SIZE - 1), "pad task, iteration " + iteration);
            }
        }
    }
}
