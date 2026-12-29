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
package uk.ac.manchester.tornado.unittests.profiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.TornadoProfilerResult;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.annotations.Reduce;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.ProfilerMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.TestHello;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;
import uk.ac.manchester.tornado.unittests.tools.Exceptions.UnsupportedConfigurationException;

/**
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.profiler.TestProfiler
 * </code>
 */
public class TestProfiler extends TornadoTestBase {

    /**
     * Asserts every counter a profiled execution is expected to populate, naming the counter and
     * the value it actually held when one of them does not.
     *
     * <p>
     * The same twelve assertions were written out at three call sites with no messages, so a zero
     * counter failed as {@code [REASON] null} -- identifying neither which assertion tripped nor
     * what it read. That matters here because the counters do not fail as a group: a backend can
     * report real compile and write times while a dispatch counter is stuck at zero.
     * </p>
     */
    private static void assertProfilerCountersPopulated(TornadoProfilerResult profiler) {
        assertPositive("getTotalTime()", profiler.getTotalTime());
        assertPositive("getTornadoCompilerTime()", profiler.getTornadoCompilerTime());
        assertPositive("getCompileTime()", profiler.getCompileTime());
        assertNotNegative("getDataTransfersTime()", profiler.getDataTransfersTime());
        assertNotNegative("getDeviceWriteTime()", profiler.getDeviceWriteTime());
        assertPositive("getDataTransferDispatchTime()", profiler.getDataTransferDispatchTime());
        assertPositive("getKernelDispatchTime()", profiler.getKernelDispatchTime());
        assertPositive("getDeviceReadTime()", profiler.getDeviceReadTime());

        assertEquals(profiler.getDeviceWriteTime() + profiler.getDeviceReadTime(), //
                profiler.getDataTransfersTime(), "getDeviceWriteTime() + getDeviceReadTime() should equal getDataTransfersTime()");
        assertEquals(profiler.getTornadoCompilerTime() + profiler.getDriverInstallTime(), //
                profiler.getCompileTime(), "getTornadoCompilerTime() + getDriverInstallTime() should equal getCompileTime()");
    }

    private static void assertPositive(String counter, long value) {
        assertTrue(value > 0, counter + " should be > 0, was " + value);
    }

    private static void assertNotNegative(String counter, long value) {
        assertTrue(value >= 0, counter + " should be >= 0, was " + value);
    }

    private static void reduction(float[] input, @Reduce float[] output) {
        for (@Parallel int i = 0; i < input.length; i++) {
            output[0] += input[i];
        }
    }

    @Test
    public void testProfilerEnabled() throws TornadoExecutionPlanException {
        int numElements = 16;
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);

        a.init(1);
        b.init(2);

        // testProfilerDisabled might execute first. We must make sure that the code
        // cache is reset.
        // Otherwise, we get 0 compile time.
        TornadoRuntimeProvider.getTornadoRuntime().getDefaultDevice().clean();

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b)//
                .task("t0", TestHello::add, a, b, c)//
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

        // Build ImmutableTaskGraph
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();

        // Build executionPlan
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(immutableTaskGraph)) {

            // Execute the plan (default TornadoVM optimization choices)
            TornadoExecutionResult executionResult = plan.withProfiler(ProfilerMode.SILENT).execute();

            assertProfilerCountersPopulated(executionResult.getProfilerResult());

            // Disable profiler
            plan.withoutProfiler();
        }
    }

    /** A launch without the profiler has no event to time; the launches of the same plan that are profiled need one. */
    @Test
    public void testProfilerSwitchedBetweenExecutions() throws TornadoExecutionPlanException {
        int numElements = 4096;
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);
        a.init(1);
        b.init(2);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b) //
                .task("t0", TestHello::add, a, b, c) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            for (int i = 0; i < 6; i++) {
                a.init(i);
                c.init(0);
                boolean profiled = i % 2 == 1;
                TornadoExecutionResult result = (profiled ? plan.withProfiler(ProfilerMode.SILENT) : plan.withoutProfiler()).execute();
                assertEquals(i + 2, c.get(numElements - 1));
                if (profiled) {
                    assertTrue(result.getProfilerResult().getDeviceKernelTime() > 0);
                } else {
                    assertEquals(0, result.getProfilerResult().getDeviceKernelTime());
                }
            }
            plan.withoutProfiler();
        }
    }

    @Test
    public void testProfilerDisabled() throws TornadoExecutionPlanException {
        int numElements = 16;
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);

        a.init(1);
        b.init(2);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("t0", TestHello::add, a, b, c) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

        // Build ImmutableTaskGraph
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();

        // Build executionPlan
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {

            // Execute the plan (default TornadoVM optimization choices)
            TornadoExecutionResult executionResult = executionPlan.withoutProfiler().execute();

            assertEquals(0, executionResult.getProfilerResult().getTotalTime());
            assertEquals(0, executionResult.getProfilerResult().getTornadoCompilerTime());
            assertEquals(0, executionResult.getProfilerResult().getCompileTime());
            assertEquals(0, executionResult.getProfilerResult().getDataTransfersTime());
            assertEquals(0, executionResult.getProfilerResult().getDeviceReadTime());
            assertEquals(0, executionResult.getProfilerResult().getDeviceWriteTime());
            assertEquals(0, executionResult.getProfilerResult().getDataTransferDispatchTime());
            assertEquals(0, executionResult.getProfilerResult().getKernelDispatchTime());
            assertEquals(0, executionResult.getProfilerResult().getDeviceKernelTime());
            assertEquals(0, executionResult.getProfilerResult().getDeviceKernelTime());
        }
    }

    @Test
    public void testProfilerFromExecutionPlan() throws TornadoExecutionPlanException {
        int numElements = 16;
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);

        a.init(1);
        b.init(2);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("t0", TestHello::add, a, b, c) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

        // Build ImmutableTaskGraph
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();

        // Build executionPlan
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {

            executionPlan.withProfiler(ProfilerMode.CONSOLE);

            // Execute the plan (default TornadoVM optimization choices)
            TornadoExecutionResult executionResult = executionPlan.execute();

                TornadoProfilerResult profilerResult = executionResult.getProfilerResult();

            assertProfilerCountersPopulated(profilerResult);
        }
    }

    @Test
    public void testProfilerOnAndOff() throws TornadoExecutionPlanException {
        int numElements = 16;
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);

        a.init(1);
        b.init(2);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("t0", TestHello::add, a, b, c) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

        // Build ImmutableTaskGraph
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();

        // Build executionPlan
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {

            executionPlan.withProfiler(ProfilerMode.SILENT);

            // Execute the plan (default TornadoVM optimization choices)
            TornadoExecutionResult executionResult = executionPlan.execute();

            assertProfilerCountersPopulated(executionResult.getProfilerResult());

            executionPlan.withoutProfiler().execute();
        }

    }

    /**
     * {@code -Dtornado.profiler=true} keeps profiling on whatever the plan says, so {@code withoutProfiler()} does
     * not turn it off.
     */
    private static boolean isProfilerPropertySet() {
        return Boolean.parseBoolean(System.getProperty("tornado.profiler", "False"));
    }

    private static TaskGraph addTaskGraph(IntArray a, IntArray b, IntArray c) {
        return new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("t0", TestHello::add, a, b, c) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);
    }

    /**
     * Profiling off, then on, then off again on one plan. Turning profiling on must give the host timer and the
     * task's method name, and turning it off again must not leave profiler state behind. The kernel dispatch time is
     * not checked: with event profiling off ({@code tornado.opencl.profiling.enable=false}) a correct CUDA run can
     * report zero. The runtime probe {@code TornadoTaskGraphProfilerTest} checks the profiler reuse itself.
     */
    @Test
    public void testProfilerOffOnOff() throws TornadoExecutionPlanException {
        if (isProfilerPropertySet()) {
            throw new UnsupportedConfigurationException("-Dtornado.profiler=true keeps profiling on; see testProfilerPropertyEnabled");
        }
        int numElements = 16;
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);

        a.init(1);
        b.init(2);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(addTaskGraph(a, b, c).snapshot())) {

            // Off: twice, so the second execute runs with the reused no-op profiler.
            executionPlan.withoutProfiler().execute();
            TornadoExecutionResult offResult = executionPlan.execute();
            assertEquals(0, offResult.getProfilerResult().getTotalTime());
            String logBefore = offResult.getProfilerResult().getProfileLog();

            // On: the host timer is populated and the log names the task's method.
            TornadoExecutionResult onResult = executionPlan.withProfiler(ProfilerMode.SILENT).execute();
            assertPositive("getTotalTime()", onResult.getProfilerResult().getTotalTime());
            String onLog = onResult.getProfilerResult().getProfileLog();
            assertTrue(onLog.length() > logBefore.length(), "profiling on should append to the profile log");
            String newEntry = onLog.substring(logBefore.length());
            assertTrue(newEntry.contains("\"METHOD\": \"TestHello.add\""), "profile log should name the task's method: " + newEntry);

            // Off again: no timers, and the profile log does not grow.
            TornadoExecutionResult offAgain = executionPlan.withoutProfiler().execute();
            assertEquals(0, offAgain.getProfilerResult().getTotalTime());
            assertEquals(onLog, offAgain.getProfilerResult().getProfileLog());
        }

        for (int i = 0; i < numElements; i++) {
            assertEquals(3, c.get(i));
        }
    }

    /**
     * With {@code -Dtornado.profiler=true}, a plan that never asks for the profiler is still profiled on every
     * execute. Runs only when that property is set.
     */
    @Test
    public void testProfilerPropertyEnabled() throws TornadoExecutionPlanException {
        if (!isProfilerPropertySet()) {
            throw new UnsupportedConfigurationException("runs only with -Dtornado.profiler=true");
        }
        int numElements = 16;
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);

        a.init(1);
        b.init(2);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(addTaskGraph(a, b, c).snapshot())) {
            for (int run = 0; run < 2; run++) {
                TornadoExecutionResult result = executionPlan.execute();
                assertPositive("getTotalTime()", result.getProfilerResult().getTotalTime());
            }
            // withoutProfiler() does not override the property.
            TornadoExecutionResult result = executionPlan.withoutProfiler().execute();
            assertPositive("getTotalTime()", result.getProfilerResult().getTotalTime());
        }

        for (int i = 0; i < numElements; i++) {
            assertEquals(3, c.get(i));
        }
    }

    @Test
    public void testProfilerReduction() throws TornadoExecutionPlanException {

        final int size = 1024;
        float[] inputArray = new float[size];
        float[] outputArray = new float[1];

        Random r = new Random();
        IntStream.range(0, size).forEach(i -> inputArray[i] = r.nextFloat());

        TaskGraph taskGraph = new TaskGraph("compute");
        taskGraph.transferToDevice(DataTransferMode.FIRST_EXECUTION, inputArray) //
                .task("reduce", TestProfiler::reduction, inputArray, outputArray) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, outputArray);

        ImmutableTaskGraph itg = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(itg)) {
            executionPlan.withProfiler(ProfilerMode.CONSOLE);
            TornadoExecutionResult executionResult = executionPlan.execute();
            long kernelTime = executionResult.getProfilerResult().getDeviceKernelTime();
            assertTrue(kernelTime > 0);
        }
    }

    @Test
    public void testProfilerReductionOnAndOff() throws TornadoExecutionPlanException {

        final int size = 1024;
        float[] inputArray = new float[size];
        float[] outputArray = new float[1];

        Random r = new Random();
        IntStream.range(0, size).forEach(i -> inputArray[i] = r.nextFloat());

        TaskGraph taskGraph = new TaskGraph("compute");
        taskGraph.transferToDevice(DataTransferMode.FIRST_EXECUTION, inputArray) //
                .task("reduce", TestProfiler::reduction, inputArray, outputArray) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, outputArray);

        ImmutableTaskGraph itg = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(itg)) {
            executionPlan.withProfiler(ProfilerMode.CONSOLE);
            TornadoExecutionResult executionResult = executionPlan.execute();
            long kernelTime = executionResult.getProfilerResult().getDeviceKernelTime();
            assertTrue(kernelTime > 0);

            executionPlan.withoutProfiler();

            executionPlan.execute();
            executionPlan.execute();
        }
    }

    @Test
    public void testProfilerReductionOffAndOn() throws TornadoExecutionPlanException {

        final int size = 1024;
        float[] inputArray = new float[size];
        float[] outputArray = new float[1];

        Random r = new Random(71);
        IntStream.range(0, size).forEach(i -> inputArray[i] = r.nextFloat());

        TaskGraph taskGraph = new TaskGraph("compute");
        taskGraph.transferToDevice(DataTransferMode.FIRST_EXECUTION, inputArray) //
                .task("reduce", TestProfiler::reduction, inputArray, outputArray) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, outputArray);

        ImmutableTaskGraph itg = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(itg)) {

            TornadoExecutionResult executionResult = executionPlan.execute();

            long kernelTime = executionResult.getProfilerResult().getDeviceKernelTime();
            assertEquals(0, kernelTime);

            executionResult = executionPlan.withProfiler(ProfilerMode.SILENT) //
                    .execute();

            kernelTime = executionResult.getProfilerResult().getDeviceKernelTime();
            assertTrue(kernelTime > 0);
        }
    }

    @Test
    public void testKernelOnAndOff() throws TornadoExecutionPlanException {

        final int size = 1024;
        float[] inputArray = new float[size];
        float[] outputArray = new float[1];

        Random r = new Random(71);
        IntStream.range(0, size).forEach(i -> inputArray[i] = r.nextFloat());

        TaskGraph taskGraph = new TaskGraph("compute");
        taskGraph.transferToDevice(DataTransferMode.FIRST_EXECUTION, inputArray) //
                .task("reduce", TestProfiler::reduction, inputArray, outputArray) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, outputArray);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {

            // Enable print kernel
            executionPlan.withPrintKernel().execute();

            // disable print kernel
            executionPlan.withoutPrintKernel().execute();
        }
    }

    @Test
    public void testThreadInfoOnAndOff() throws TornadoExecutionPlanException {

        final int size = 1024;
        float[] inputArray = new float[size];
        float[] outputArray = new float[1];

        Random r = new Random(71);
        IntStream.range(0, size).forEach(i -> inputArray[i] = r.nextFloat());

        TaskGraph taskGraph = new TaskGraph("compute");
        taskGraph.transferToDevice(DataTransferMode.FIRST_EXECUTION, inputArray) //
                .task("reduce", TestProfiler::reduction, inputArray, outputArray) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, outputArray);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            // Enable print kernel
            executionPlan.withThreadInfo().execute();

            // disable print kernel
            executionPlan.withoutThreadInfo().execute();
        }
    }
}
