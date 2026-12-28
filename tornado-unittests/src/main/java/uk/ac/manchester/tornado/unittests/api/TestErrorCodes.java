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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoError;
import uk.ac.manchester.tornado.api.exceptions.TornadoErrorCode;
import uk.ac.manchester.tornado.api.exceptions.TornadoErrorContext;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * The codes that failures of real executions carry.
 *
 * <p>How to run:</p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.api.TestErrorCodes
 * </code>
 */
public class TestErrorCodes extends TornadoTestBase {

    private static void increment(KernelContext context, IntArray data) {
        int i = context.globalIdx;
        data.set(i, data.get(i) + 1);
    }

    private static void arrayOfArrays(KernelContext context, int[][] data) {
        int i = context.globalIdx;
        data[i][0] = i;
    }

    private static GridScheduler grid(String task, int size) {
        return new GridScheduler(task, new WorkerGrid1D(size));
    }

    /** A kernel the compiler refuses carries the compiler's own code. */
    @Test
    public void testCompilerDiagnostic() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "The WebGPU backend refuses an array of arrays before it compiles the kernel");
        int[][] data = new int[4][4];
        TaskGraph taskGraph = new TaskGraph("codes") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, new int[][][] { data }) //
                .task("refused", TestErrorCodes::arrayOfArrays, new KernelContext(), data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, new int[][][] { data });
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            Throwable failure = assertThrows(Throwable.class, () -> plan.withGridScheduler(grid("codes.refused", 4)).execute());
            assertEquals("TC-E1002", TornadoError.find(failure).orElseThrow().getErrorCode());
        }
    }

    /** A plan over its memory limit says so with a code. */
    @Test
    public void testMemoryLimit() throws TornadoExecutionPlanException {
        IntArray data = new IntArray(1 << 20);
        TaskGraph taskGraph = new TaskGraph("codes") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, data) //
                .task("increment", TestErrorCodes::increment, new KernelContext(), data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            RuntimeException failure = assertThrows(RuntimeException.class, () -> plan.withGridScheduler(grid("codes.increment", data.getSize())).withMemoryLimit("1MB").execute());
            assertEquals(TornadoErrorCode.MEMORY_ERROR.code(), TornadoError.find(failure).orElseThrow().getErrorCode());
        }
    }

    /** A failed launch names its task and device, and keeps the cause. */
    @Test
    public void testBailoutKeepsCauseAndContext() throws TornadoExecutionPlanException {
        IntArray data = new IntArray(16);
        TaskGraph taskGraph = new TaskGraph("codes") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, data) //
                .task("refused", TestErrorCodes::recursive, new KernelContext(), data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            RuntimeException failure = assertThrows(RuntimeException.class, () -> plan.withGridScheduler(grid("codes.refused", data.getSize())).execute());
            assertTrue(TornadoError.find(failure).orElseThrow().getErrorCode().startsWith("TC-E"), failure.toString());
            assertNotNull(failure.getCause());
            TornadoErrorContext context = TornadoError.findContext(failure);
            assertEquals("codes.refused", context.task());
            assertNotNull(context.device());
        }
    }

    private static int factorial(int n) {
        return n <= 1 ? 1 : n * factorial(n - 1);
    }

    private static void recursive(KernelContext context, IntArray data) {
        int i = context.globalIdx;
        data.set(i, factorial(data.get(i)));
    }
}
