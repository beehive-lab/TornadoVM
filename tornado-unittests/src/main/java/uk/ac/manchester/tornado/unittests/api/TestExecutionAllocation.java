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
package uk.ac.manchester.tornado.unittests.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;

import com.sun.management.ThreadMXBean;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * The Java heap that a repeated execution allocates.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.api.TestExecutionAllocation
 * </code>
 */
public class TestExecutionAllocation extends TornadoTestBase {

    private static final int SIZE = 256;
    private static final int TASKS = 8;

    /** About 9 KB with OpenCL and 14 KB with CUDA, once the JIT compiler has seen the code. It was 34 KB. */
    private static final long MAXIMUM_BYTES = 20_000;

    private static final long MAXIMUM_NANOSECONDS = 20_000_000_000L;

    public static void addOne(KernelContext context, IntArray a, IntArray b) {
        b.set(context.globalIdx, a.get(context.globalIdx) + 1);
    }

    @Test
    public void testBytesPerExecution() throws TornadoExecutionPlanException {
        var arrays = new IntArray[TASKS + 1];
        for (int i = 0; i <= TASKS; i++) {
            arrays[i] = new IntArray(SIZE);
        }
        arrays[0].init(1);
        var grid = new GridScheduler();
        var graph = new TaskGraph("s0").transferToDevice(DataTransferMode.EVERY_EXECUTION, arrays[0]);
        for (int i = 0; i < TASKS; i++) {
            graph.task("t" + i, TestExecutionAllocation::addOne, new KernelContext(), arrays[i], arrays[i + 1]);
            var worker = new WorkerGrid1D(SIZE);
            worker.setLocalWork(64, 1, 1);
            grid.addWorkerGrid("s0.t" + i, worker);
        }
        graph.transferToHost(DataTransferMode.EVERY_EXECUTION, arrays[TASKS]);

        var threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid);
            long bytes = Long.MAX_VALUE;
            long end = System.nanoTime() + MAXIMUM_NANOSECONDS;
            // The interpreter and the first compilations allocate more: repeat until the code is warm.
            while (bytes > MAXIMUM_BYTES && System.nanoTime() < end) {
                int executions = 500;
                long before = threads.getCurrentThreadAllocatedBytes();
                for (int i = 0; i < executions; i++) {
                    plan.execute();
                }
                bytes = Math.min(bytes, (threads.getCurrentThreadAllocatedBytes() - before) / executions);
            }
            assertEquals(1 + TASKS, arrays[TASKS].get(SIZE - 1));
            assertTrue(bytes <= MAXIMUM_BYTES, bytes + " bytes per execution");
        }
    }
}
