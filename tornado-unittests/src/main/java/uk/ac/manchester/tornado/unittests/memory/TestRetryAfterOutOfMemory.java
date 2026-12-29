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
package uk.ac.manchester.tornado.unittests.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.exceptions.TornadoOutOfMemoryException;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * An execution that runs out of device memory leaves the plan usable: once memory is freed, the
 * same plan runs again. A failed allocation used to leave the object's state holding a buffer that
 * was never allocated nor locked, so the next execution of the plan stopped at
 * {@code "A device memory leak might be occurring."} instead of allocating.
 *
 * <p>
 * How to run (the budget is what makes the test meaningful):
 *
 * <code>
 * tornado-test -V -J"-Dtornado.device.memory=1GB" uk.ac.manchester.tornado.unittests.memory.TestRetryAfterOutOfMemory
 * </code>
 */
public class TestRetryAfterOutOfMemory extends TornadoTestBase {

    private static final int ELEMENTS = 150_000_000; // 600 MB a buffer: two do not fit a 1 GB budget

    public static void copy(KernelContext context, IntArray input, IntArray samples) {
        int j = context.globalIdx;
        if (j < samples.getSize()) {
            samples.set(j, input.get(j * 1000) + 1);
        }
    }

    private static GridScheduler grid(String graphName) {
        WorkerGrid worker = new WorkerGrid1D(1024);
        worker.setGlobalWork(1024, 1, 1);
        worker.setLocalWork(256, 1, 1);
        return new GridScheduler(graphName + ".copy", worker);
    }

    private static TaskGraph graph(String name, IntArray input, IntArray samples) {
        return new TaskGraph(name) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, input) //
                .task("copy", TestRetryAfterOutOfMemory::copy, new KernelContext(), input, samples) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, samples);
    }

    private static boolean isOutOfMemory(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof TornadoOutOfMemoryException) {
                return true;
            }
        }
        return false;
    }

    private static void check(IntArray input, IntArray samples) {
        for (int j = 0; j < samples.getSize(); j++) {
            assertEquals(input.get(j * 1000) + 1, samples.get(j), "sample " + j);
        }
    }

    /** A plan that ran out of memory runs once another plan has given its memory back. */
    @Test
    public void testSamePlanRunsAfterMemoryIsFreed() throws TornadoExecutionPlanException {
        IntArray first = new IntArray(ELEMENTS);
        IntArray second = new IntArray(ELEMENTS);
        first.init(3);
        second.init(5);
        IntArray firstSamples = new IntArray(1024);
        IntArray secondSamples = new IntArray(1024);

        TornadoExecutionPlan holder = new TornadoExecutionPlan(graph("holder", first, firstSamples).snapshot());
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph("retry", second, secondSamples).snapshot())) {
            holder.withGridScheduler(grid("holder")).execute(); // 600 MB stays on the device
            check(first, firstSamples);

            RuntimeException failure =
                    assertThrows(
                            RuntimeException.class,
                            () -> plan.withGridScheduler(grid("retry")).execute());
            assertTrue(isOutOfMemory(failure), "expected an out-of-memory failure, got " + failure);

            holder.freeDeviceMemory(); // the memory the second plan needs
            plan.withGridScheduler(grid("retry")).execute(); // the same plan, again
            check(second, secondSamples);
        } finally {
            holder.close();
        }
    }

    /** Without freeing anything, a retry fails the same way, out of memory, not as an internal error. */
    @Test
    public void testRetryWithoutMemoryFailsAsOutOfMemoryAgain() throws TornadoExecutionPlanException {
        IntArray first = new IntArray(ELEMENTS);
        IntArray second = new IntArray(ELEMENTS);
        first.init(7);
        second.init(9);
        IntArray firstSamples = new IntArray(1024);
        IntArray secondSamples = new IntArray(1024);

        try (TornadoExecutionPlan holder = new TornadoExecutionPlan(graph("holder2", first, firstSamples).snapshot());
                TornadoExecutionPlan plan = new TornadoExecutionPlan(graph("retry2", second, secondSamples).snapshot())) {
            holder.withGridScheduler(grid("holder2")).execute();
            for (int attempt = 0; attempt < 3; attempt++) {
                RuntimeException failure =
                        assertThrows(
                                RuntimeException.class,
                                () -> plan.withGridScheduler(grid("retry2")).execute());
                assertTrue(isOutOfMemory(failure), "attempt " + attempt + ": expected an out-of-memory failure, got " + failure);
            }
        }
    }
}
