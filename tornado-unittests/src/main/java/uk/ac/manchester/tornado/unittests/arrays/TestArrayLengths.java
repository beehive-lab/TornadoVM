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
package uk.ac.manchester.tornado.unittests.arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.DeviceKernel;
import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Array lengths a kernel reads where the compiler cannot fold them to constants: an array chosen
 * on the device, an array reached through a nested object, and an array handed to a kernel launched
 * from the device. Each length must be the array's own, whatever the device layout of the array.
 *
 * <p>How to run:</p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.arrays.TestArrayLengths
 * </code>
 */
public class TestArrayLengths extends TornadoTestBase {

    private static final DeviceKernel LENGTH_CHILD = DeviceKernel.of(TestArrayLengths::lengthChild);

    /** Which array reaches {@code getSize()} depends on a value only the device sees. */
    public static void lengthOfChosenArray(FloatArray a, FloatArray b, IntArray pick, IntArray out) {
        for (@Parallel int i = 0; i < out.getSize(); i++) {
            FloatArray chosen = pick.get(i) == 0 ? a : b;
            out.set(i, chosen.getSize());
        }
    }

    /** Reads every element of the array it picks, so the loop bound is the picked array's length. */
    public static void sumOfChosenArray(FloatArray a, FloatArray b, IntArray pick, FloatArray out) {
        for (@Parallel int i = 0; i < out.getSize(); i++) {
            FloatArray chosen = pick.get(i) == 0 ? a : b;
            float sum = 0;
            for (int k = 0; k < chosen.getSize(); k++) {
                sum += chosen.get(k);
            }
            out.set(i, sum);
        }
    }

    private static void lengthChild(KernelContext context, IntArray a, IntArray out) {
        if (context.globalIdx == 0) {
            out.set(0, a.getSize());
        }
    }

    private static void launchLengthChild(KernelContext context, IntArray a, IntArray out) {
        if (context.globalIdx == 0) {
            context.launch(LENGTH_CHILD, 1, 1, a, out);
        }
    }

    @Test
    public void testLengthOfArrayChosenOnTheDevice() throws TornadoExecutionPlanException {
        FloatArray a = new FloatArray(7);
        FloatArray b = new FloatArray(13);
        IntArray pick = new IntArray(64);
        for (int i = 0; i < pick.getSize(); i++) {
            pick.set(i, i % 2);
        }
        IntArray out = new IntArray(64);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b, pick) //
                .task("t0", TestArrayLengths::lengthOfChosenArray, a, b, pick, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.execute();
        }

        for (int i = 0; i < out.getSize(); i++) {
            assertEquals(i % 2 == 0 ? 7 : 13, out.get(i), "element " + i);
        }
    }

    @Test
    public void testLoopOverArrayChosenOnTheDevice() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WGSL has no references to arrays");
        FloatArray a = new FloatArray(5);
        FloatArray b = new FloatArray(300);
        a.init(1.0f);
        b.init(2.0f);
        IntArray pick = new IntArray(32);
        for (int i = 0; i < pick.getSize(); i++) {
            pick.set(i, i % 3 == 0 ? 0 : 1);
        }
        FloatArray out = new FloatArray(32);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b, pick) //
                .task("t0", TestArrayLengths::sumOfChosenArray, a, b, pick, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.execute();
        }

        for (int i = 0; i < out.getSize(); i++) {
            assertEquals(i % 3 == 0 ? 5.0f : 600.0f, out.get(i), 0.0f, "element " + i);
        }
    }

    @Test
    public void testLengthOfArraysInNestedObject() throws TornadoExecutionPlanException {
        Outer outer = new Outer(new Inner(37, 11), 4);

        TaskGraph taskGraph = new TaskGraph("s0").task("t0", outer::lengths);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            TornadoExecutionResult executionResult = executionPlan.execute();
            executionResult.transferToHost(outer.out);
        }

        assertEquals(37, outer.out.get(0));
        assertEquals(11, outer.out.get(1));
        assertEquals(4, outer.out.get(2));
    }

    @Test
    public void testLengthInKernelLaunchedFromTheDevice() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);
        IntArray a = new IntArray(1234);
        IntArray out = new IntArray(1);

        TaskGraph taskGraph = new TaskGraph("dp") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a) //
                .task("t0", TestArrayLengths::launchLengthChild, new KernelContext(), a, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        WorkerGrid worker = new WorkerGrid1D(32);
        worker.setLocalWork(32, 1, 1);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withGridScheduler(new GridScheduler("dp.t0", worker)).execute();
        }

        assertEquals(1234, out.get(0));
    }

    @Test
    public void testLengthInKernelLaunchedFromTheDeviceWithDynamicShapes() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);
        for (int size : new int[] { 1024, 4096 }) {
            IntArray a = new IntArray(size);
            IntArray out = new IntArray(1);

            TaskGraph taskGraph = new TaskGraph("dps") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, a) //
                    .task("t0", TestArrayLengths::launchLengthChild, new KernelContext(), a, out) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
            WorkerGrid worker = new WorkerGrid1D(32);
            worker.setLocalWork(32, 1, 1);
            try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                executionPlan.withDynamicShapes().withGridScheduler(new GridScheduler("dps.t0", worker)).execute();
            }

            assertEquals(size, out.get(0));
        }
    }

    // CHECKSTYLE:OFF
    private static class Inner {
        final FloatArray data;
        final int[] values;

        Inner(int dataLength, int valuesLength) {
            data = new FloatArray(dataLength);
            values = new int[valuesLength];
        }
    }

    private static class Outer {
        final Inner inner;
        final IntArray out;

        Outer(Inner inner, int outLength) {
            this.inner = inner;
            out = new IntArray(outLength);
        }

        public void lengths() {
            out.set(0, inner.data.getSize());
            out.set(1, inner.values.length);
            out.set(2, out.getSize());
        }
    }
    // CHECKSTYLE:ON
}
