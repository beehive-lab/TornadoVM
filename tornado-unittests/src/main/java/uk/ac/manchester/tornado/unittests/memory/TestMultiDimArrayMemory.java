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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid2D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.exceptions.TornadoInternalError;
import uk.ac.manchester.tornado.api.exceptions.TornadoOutOfMemoryException;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Two-dimensional Java arrays take one device buffer per row plus a table of row addresses. Running
 * out of memory part-way through the rows must raise an exception and give back the rows already
 * allocated; it used to end the JVM. Freeing the array must give back every row as well.
 *
 * <p>
 * How to run (the budget is what makes the test meaningful):
 *
 * <code>
 * tornado-test -V -J"-Dtornado.device.memory=64MB" uk.ac.manchester.tornado.unittests.memory.TestMultiDimArrayMemory
 * </code>
 */
public class TestMultiDimArrayMemory extends TornadoTestBase {

    private static final int COLUMNS = 1 << 20; // 4 MB a row
    private static final int ROWS_THAT_FIT = 4; // 16 MB an array, 32 MB a plan
    private static final int ROWS_TOO_MANY = 32; // 128 MB an array

    public static void copy(KernelContext context, int[][] input, int[][] output) {
        int column = context.globalIdx;
        int row = context.globalIdy;
        output[row][column] = input[row][column];
    }

    private static int[][] filled(int rows, int value) {
        int[][] array = new int[rows][COLUMNS];
        for (int[] row : array) {
            Arrays.fill(row, value);
        }
        return array;
    }

    private static TaskGraph graph(int[][] input, int[][] output) {
        return new TaskGraph("multidim") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, new int[][][] { input }) //
                .task("copy", TestMultiDimArrayMemory::copy, new KernelContext(), input, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, new int[][][] { output });
    }

    private static GridScheduler grid(int rows) {
        return new GridScheduler("multidim.copy", new WorkerGrid2D(COLUMNS, rows));
    }

    /**
     * Runs a plan whose buffers fit. The compiler does not support arrays of arrays yet, so the plan
     * may stop there: the buffers are allocated before that, which is what this test is about.
     */
    private static void runPlanThatFits(int value) throws TornadoExecutionPlanException {
        int[][] input = filled(ROWS_THAT_FIT, value);
        int[][] output = new int[ROWS_THAT_FIT][COLUMNS];
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph(input, output).snapshot())) {
            plan.withGridScheduler(grid(ROWS_THAT_FIT)).execute();
        } catch (RuntimeException | TornadoInternalError e) {
            assertFalse(isOutOfMemory(e), "plan " + value + " ran out of memory: " + e);
        }
    }

    private static boolean isOutOfMemory(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof TornadoOutOfMemoryException) {
                return true;
            }
        }
        return false;
    }

    /** Running out of memory is an exception, and the rows it had allocated are available again. */
    @Test
    public void testOutOfMemoryIsAnExceptionAndReleasesRows() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "The WebGPU backend has no arrays of arrays");
        int[][] input = filled(ROWS_TOO_MANY, 1);
        int[][] output = new int[ROWS_TOO_MANY][COLUMNS];
        for (int attempt = 0; attempt < 3; attempt++) {
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph(input, output).snapshot())) {
                RuntimeException failure = assertThrows(RuntimeException.class, () -> plan.withGridScheduler(grid(ROWS_TOO_MANY)).execute());
                assertTrue(isOutOfMemory(failure), "attempt " + attempt + ": expected an out-of-memory failure, got " + failure);
            }
        }
        runPlanThatFits(7);
    }

    /** Closing a plan gives back every row: 8 plans of 32 MB run one after another in a 64 MB budget. */
    @Test
    public void testClosedPlansReleaseRows() throws TornadoExecutionPlanException {
        for (int i = 0; i < 8; i++) {
            runPlanThatFits(i);
        }
    }
}
