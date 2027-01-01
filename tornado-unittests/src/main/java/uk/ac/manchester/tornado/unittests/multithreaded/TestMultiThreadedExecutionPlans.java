/*
 * Copyright (c) 2024, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.unittests.multithreaded;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.ProfilerMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.math.TornadoMath;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Test to check the invocation of multiple execution plans from different Java threads.
 * The different execution plans are built using the same instance of the Task-Graph.
 *
 * How to run?
 *
 * <p>
 * <code>
 * $ tornado-test --jvm="-Dtornado.device.memory=2GB" -V uk.ac.manchester.tornado.unittests.multithreaded.TestMultiThreadedExecutionPlans
 * </code>
 * </p>
 */
public class TestMultiThreadedExecutionPlans extends TornadoTestBase {

    private static void computeForThread1(FloatArray input, FloatArray output, KernelContext context) {
        int idx = context.globalIdx;
        float value = input.get(idx) * 100 * TornadoMath.sqrt(input.get(idx));
        output.set(idx, value);
    }

    private static void computeForThread2(FloatArray input, FloatArray output) {
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            float value = input.get(i) * 100 * TornadoMath.sqrt(input.get(i));
            output.set(i, value);
        }
    }

    /** Runs long enough on the device that a close issued from another thread lands mid-execution. */
    private static void spin(IntArray input, IntArray output, int iterations) {
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            int value = input.get(i);
            for (int k = 0; k < iterations; k++) {
                value = (value * 3 + 7) & 0xFFFFF;
            }
            output.set(i, value);
        }
    }

    private static void add3(FloatArray a, FloatArray b, FloatArray c, FloatArray output) {
        for (@Parallel int i = 0; i < output.getSize(); i++) {
            output.set(i, a.get(i) + b.get(i) + c.get(i));
        }
    }

    private static void checkSpin(IntArray input, IntArray output, int iterations) {
        for (int i = 0; i < input.getSize(); i += 4099) {
            int value = input.get(i);
            for (int k = 0; k < iterations; k++) {
                value = (value * 3 + 7) & 0xFFFFF;
            }
            assertEquals(value, output.get(i), "element " + i);
        }
    }

    /** Threads that ask for device information at the same time must not see parts of each other's answers. */
    @Test
    public void testDeviceInformationFromManyThreads() throws InterruptedException {
        TornadoDevice device = TornadoExecutionPlan.getDevice(0, 0);
        String expected = device.getDescription();
        AtomicReference<String> wrong = new AtomicReference<>();
        Thread[] threads = new Thread[8];
        for (int i = 0; i < threads.length; i++) {
            threads[i] = new Thread(() -> {
                for (int k = 0; k < 20_000 && wrong.get() == null; k++) {
                    String description = device.getDescription();
                    if (!expected.equals(description)) {
                        wrong.set(description);
                    }
                }
            });
            threads[i].start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertEquals(expected, wrong.get() == null ? expected : wrong.get());
    }

    /**
     * Two execution plan instances coming from the same task-graph.
     *
     * <p>
     * In practice, each execution plan has its own instance of an Immutable Task Graph.
     * However, some internal data structure might be shared. This test checks that
     * TornadoVM can run with multiple execution plans using the same graph of computation.
     * </p>
     *
     * @throws InterruptedException
     */
    @Test
    public void test01() throws InterruptedException {

        Thread t0;
        Thread t1;

        KernelContext context = new KernelContext();

        final int size = 1024 * 1024 * 64;   // ~ 256MB per Float Array
        FloatArray input = new FloatArray(size);
        FloatArray output = new FloatArray(size);

        // Init data
        input.init(1.0f);

        TaskGraph taskGraph = new TaskGraph("check") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("compute01", TestMultiThreadedExecutionPlans::computeForThread1, input, output, context) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        WorkerGrid workerGrid = new WorkerGrid1D(size);
        GridScheduler gridScheduler = new GridScheduler("check.compute01", workerGrid);

        t0 = new Thread(() -> {
            System.out.print("Running thread t0");
            ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
            try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
                executionPlan.withGridScheduler(gridScheduler).execute();
            } catch (TornadoExecutionPlanException e) {
                throw new RuntimeException(e);
            }
        });

        t1 = new Thread(() -> {
            System.out.print("Running thread t1");
            ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
            try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
                executionPlan.withGridScheduler(gridScheduler).execute();
            } catch (TornadoExecutionPlanException e) {
                throw new RuntimeException(e);
            }
        });

        t0.start();
        t1.start();

        t0.join();
        t1.join();
    }

    @Test
    public void test02() throws InterruptedException {

        Thread t0;
        Thread t1;

        final int size = 1024 * 1024 * 32;
        FloatArray input = new FloatArray(size);
        input.init(1.0f);
        FloatArray output = new FloatArray(size);

        TaskGraph taskGraph = new TaskGraph("check") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("compute01", TestMultiThreadedExecutionPlans::computeForThread2, input, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        t0 = new Thread(() -> {
            ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
            try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
                executionPlan.execute();
            } catch (TornadoExecutionPlanException e) {
                throw new RuntimeException(e);
            }
        });

        t1 = new Thread(() -> {
            ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
            try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
                executionPlan.execute();
            } catch (TornadoExecutionPlanException e) {
                throw new RuntimeException(e);
            }
        });

        t0.start();
        t1.start();

        t0.join();
        t1.join();
    }

    /**
     * Freeing a plan's device memory from one thread while another thread executes the plan must
     * wait for that execution, instead of releasing the buffers and queues under it: a released
     * buffer's address is the -1 sentinel, which reached cuMemcpyHtoDAsync and crashed the JVM
     * (issue #1373). Buffers are released without the context-wide synchronise of
     * {@code tornado.deallocate.buffers}, so nothing but the plan itself can order the close after
     * the execution.
     */
    @Test
    public void test05FreeWaitsForInFlightExecution() throws Exception {
        final int size = 1 << 20;
        final int iterations = 20000;
        IntArray input = new IntArray(size);
        IntArray output = new IntArray(size);
        for (int i = 0; i < size; i++) {
            input.set(i, i);
        }

        TaskGraph taskGraph = new TaskGraph("freeWhileExecuting") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, input) //
                .task("spin", TestMultiThreadedExecutionPlans::spin, input, output, iterations) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        String deallocate = System.getProperty("tornado.deallocate.buffers");
        System.setProperty("tornado.deallocate.buffers", "False");
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            // compile and upload outside the window under test
            plan.execute();

            CountDownLatch started = new CountDownLatch(1);
            AtomicBoolean executeReturned = new AtomicBoolean();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread executor = new Thread(() -> {
                try {
                    started.countDown();
                    plan.execute();
                    executeReturned.set(true);
                } catch (Throwable t) {
                    failure.set(t);
                }
            }, "tornadovm-executor");
            executor.start();
            started.await();
            // the execution is now waiting on the kernel, which runs for far longer than this
            Thread.sleep(100);
            plan.freeDeviceMemory();
            boolean returnedFirst = executeReturned.get();
            executor.join();

            if (failure.get() != null) {
                throw new AssertionError("execution failed while its plan was being freed", failure.get());
            }
            assertTrue(returnedFirst, "freeDeviceMemory() returned while the plan was still executing on another thread");
            checkSpin(input, output, iterations);

            // the plan runs again after being freed: the FIRST_EXECUTION input is uploaded again
            plan.execute();
            checkSpin(input, output, iterations);
        } finally {
            if (deallocate == null) {
                System.clearProperty("tornado.deallocate.buffers");
            } else {
                System.setProperty("tornado.deallocate.buffers", deallocate);
            }
        }
    }

    /**
     * The pattern of issue #1373: large FIRST_EXECUTION uploads of a plan that another thread keeps
     * freeing. Before the fix this crashed the JVM in cuMemcpyHtoDAsync, or failed with a null or
     * released device buffer; every execution must now complete with the right result.
     */
    @Test
    public void test06FreeRepeatedlyDuringFirstExecutionUploads() throws Exception {
        final int size = 1024 * 1024 * 32; // 128 MB per array
        FloatArray a = new FloatArray(size);
        FloatArray b = new FloatArray(size);
        FloatArray c = new FloatArray(size);
        FloatArray output = new FloatArray(size);
        a.init(1.0f);
        b.init(2.0f);
        c.init(3.0f);

        TaskGraph taskGraph = new TaskGraph("freeDuringUploads") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b, c) //
                .task("add3", TestMultiThreadedExecutionPlans::add3, a, b, c, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            AtomicBoolean done = new AtomicBoolean();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread closer = new Thread(() -> {
                try {
                    while (!done.get()) {
                        plan.freeDeviceMemory();
                        Thread.sleep(ThreadLocalRandom.current().nextInt(1, 15));
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            }, "tornadovm-closer");
            closer.start();
            try {
                for (int i = 0; i < 40 && failure.get() == null; i++) {
                    output.init(0.0f);
                    plan.execute();
                    for (int j = 0; j < size; j += 65537) {
                        assertEquals(6.0f, output.get(j), 0.0f, "iteration " + i + ", element " + j);
                    }
                }
            } finally {
                done.set(true);
                closer.join();
            }
            if (failure.get() != null) {
                throw new AssertionError("freeing the plan failed", failure.get());
            }
        }
    }

    private static void twice(KernelContext context, FloatArray input, FloatArray output) {
        int idx = context.globalIdx;
        if (idx < output.getSize()) {
            output.set(idx, input.get(idx) * 2);
        }
    }

    /**
     * The pattern of issue #1428: threads that each create, run and close their own execution plans,
     * sharing no data. A closed plan's buffers go back to the device's pool, so another thread's next
     * plan binds buffers whose last use was on a queue that is being, or has been, released. Before
     * the fix, the Metal backend waited on that queue's released shared event and crashed the JVM.
     */
    @Test
    public void test07ClosePlansWhileOthersLaunch() throws Exception {
        final int numThreads = 6;
        final int plansPerThread = 300;
        final int size = 4096;
        final int localSize = 256;

        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread[] threads = new Thread[numThreads];
        for (int t = 0; t < numThreads; t++) {
            final int id = t;
            threads[t] = new Thread(() -> {
                try {
                    for (int p = 0; p < plansPerThread && failure.get() == null; p++) {
                        FloatArray input = new FloatArray(size);
                        FloatArray output = new FloatArray(size);
                        input.init(id);
                        KernelContext context = new KernelContext();
                        String name = "closeWhileLaunch" + id + "x" + p;
                        TaskGraph taskGraph = new TaskGraph(name) //
                                .transferToDevice(DataTransferMode.FIRST_EXECUTION, input) //
                                .task("twice", TestMultiThreadedExecutionPlans::twice, context, input, output) //
                                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);
                        WorkerGrid workerGrid = new WorkerGrid1D(size);
                        workerGrid.setLocalWork(localSize, 1, 1);
                        GridScheduler gridScheduler = new GridScheduler(name + ".twice", workerGrid);
                        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                            plan.withGridScheduler(gridScheduler).execute();
                            plan.withGridScheduler(gridScheduler).execute();
                        }
                        for (int i = 0; i < size; i += 511) {
                            assertEquals(id * 2.0f, output.get(i), 0.0f, "thread " + id + ", plan " + p + ", element " + i);
                        }
                    }
                } catch (Throwable e) {
                    failure.compareAndSet(null, e);
                }
            }, "tornadovm-plan-" + t);
            threads[t].start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        if (failure.get() != null) {
            throw new AssertionError("an execution plan failed while others were closing", failure.get());
        }
    }

    private void compute(int size, int id, boolean profiling) throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(size);
        input.init(1.0f);
        FloatArray output = new FloatArray(size);

        TaskGraph taskGraph = new TaskGraph("loop" + (id + 100)) //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("compute01", TestMultiThreadedExecutionPlans::computeForThread2, input, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            if (profiling) {
                executionPlan.withProfiler(ProfilerMode.SILENT);
            }
            executionPlan.execute();
        }
    }

    @Test
    public void test03() {
        for (int i = 0; i < 100; i++) {
            int finalI = i;
            Thread t1 = new Thread(() -> {
                try {
                    compute(1014 * 1024, finalI, false);
                } catch (TornadoExecutionPlanException e) {
                    throw new RuntimeException(e);
                }
            });
            Thread t2 = new Thread(() -> {
                try {
                    compute(1014 * 1024, finalI + 100, false);
                } catch (TornadoExecutionPlanException e) {
                    throw new RuntimeException(e);
                }
            });

            t1.start();
            t2.start();

            try {
                t1.join();
            } catch (InterruptedException e) {
                fail("Error");
            }

            try {
                t2.join();
            } catch (InterruptedException e) {
                fail("Error");
            }

        }
    }

    @Test
    public void test04() {
        for (int i = 0; i < 100; i++) {
            int finalI = i;
            Thread t1 = new Thread(() -> {
                try {
                    compute(1014 * 1024 * 64, finalI, true);
                } catch (TornadoExecutionPlanException e) {
                    throw new RuntimeException(e);
                }
            });
            Thread t2 = new Thread(() -> {
                try {
                    compute(1014 * 1024 * 64, finalI + 100, true);
                } catch (TornadoExecutionPlanException e) {
                    throw new RuntimeException(e);
                }
            });

            t1.start();
            t2.start();

            try {
                t1.join();
            } catch (InterruptedException e) {
                fail("Error");
            }

            try {
                t2.join();
            } catch (InterruptedException e) {
                fail("Error");
            }

        }
    }

    /**
     * {@code resetDevice()} resets the plan it is called on. It used to reset every plan on the device, and released the
     * command queue and the kernels of a plan that was running on another thread.
     */
    @Test
    public void test08ResetDeviceWhileAnotherPlanRuns() throws InterruptedException {
        final int size = 1024;
        final int iterations = 20_000;
        final int executions = 200;
        IntArray input = new IntArray(size);
        for (int i = 0; i < size; i++) {
            input.set(i, i);
        }
        AtomicBoolean finished = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        Thread running = new Thread(() -> {
            IntArray output = new IntArray(size);
            TaskGraph taskGraph = new TaskGraph("keepsRunning") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                    .task("t0", TestMultiThreadedExecutionPlans::spin, input, output, iterations) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, output);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                for (int i = 0; i < executions; i++) {
                    output.init(-1);
                    plan.execute();
                    checkSpin(input, output, iterations);
                }
            } catch (Throwable e) {
                failure.compareAndSet(null, e);
            } finally {
                finished.set(true);
            }
        });

        Thread resetting = new Thread(() -> {
            IntArray output = new IntArray(size);
            while (!finished.get()) {
                TaskGraph taskGraph = new TaskGraph("resets") //
                        .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                        .task("t0", TestMultiThreadedExecutionPlans::spin, input, output, 10) //
                        .transferToHost(DataTransferMode.EVERY_EXECUTION, output);
                try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                    plan.execute();
                    plan.resetDevice();
                    plan.execute();
                    checkSpin(input, output, 10);
                } catch (Throwable e) {
                    failure.compareAndSet(null, e);
                    return;
                }
            }
        });

        running.start();
        resetting.start();
        running.join();
        resetting.join();
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    /**
     * {@code resetDevice()} on one of two plans made from the same task-graph, while the other one runs. The reset
     * has to wait until the kernel of the task-graph has finished.
     */
    @Test
    public void test09ResetDeviceWhileAPlanOfTheSameTaskGraphRuns() throws Exception {
        final int size = 1024;
        final int iterations = 20_000;
        IntArray input = new IntArray(size);
        IntArray output = new IntArray(size);
        for (int i = 0; i < size; i++) {
            input.set(i, i);
        }
        ImmutableTaskGraph taskGraph = new TaskGraph("shared") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestMultiThreadedExecutionPlans::spin, input, output, iterations) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output) //
                .snapshot();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try (TornadoExecutionPlan resetting = new TornadoExecutionPlan(taskGraph); TornadoExecutionPlan running = new TornadoExecutionPlan(taskGraph)) {
            resetting.execute();
            Thread thread = new Thread(() -> {
                try {
                    for (int i = 0; i < 300; i++) {
                        running.execute();
                    }
                } catch (Throwable e) {
                    failure.set(e);
                }
            });
            thread.start();
            while (thread.isAlive()) {
                resetting.resetDevice();
                Thread.sleep(1);
            }
            thread.join();
        }
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
        checkSpin(input, output, iterations);
    }
}
