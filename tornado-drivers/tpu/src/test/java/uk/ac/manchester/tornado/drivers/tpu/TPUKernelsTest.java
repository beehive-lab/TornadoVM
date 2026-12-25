/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.drivers.tpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import uk.ac.manchester.tornado.api.DataRange;
import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.WorkerGrid2D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.ProfilerMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.matrix.Matrix2DFloat;

/** Kernels run through an execution plan on the TPU backend, compared with the same kernels run on the JVM. */
class TPUKernelsTest {

    private static WorkerGrid grid(long[] global, long[] local) {
        var grid = global.length == 1 ? new WorkerGrid1D((int) global[0]) : new WorkerGrid2D((int) global[0], (int) global[1]);
        if (local != null) {
            grid.setLocalWork(local[0], local.length > 1 ? local[1] : 1, 1);
        }
        return grid;
    }

    private static Object[] arrays(Object[] arguments) {
        return Arrays.stream(arguments).filter(a -> !(a instanceof Number)).toArray();
    }

    private static Object[] runOnDevice(KernelCase test, int device) throws TornadoExecutionPlanException {
        var arguments = test.arguments().get();
        var context = new KernelContext();
        var graph = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, arrays(arguments));
        test.task().addTo(graph, context, arguments);
        graph.transferToHost(DataTransferMode.EVERY_EXECUTION, arrays(arguments));
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withDevice(TestDevices.get(device)).withGridScheduler(new GridScheduler("s.t", grid(test.global(), test.local()))).execute();
        }
        return arguments;
    }

    @TestFactory
    Stream<DynamicTest> likeOnTheJvm() {
        return KernelCase.all().stream().map(test -> DynamicTest.dynamicTest(test.kernel() + Arrays.toString(test.global()), () -> assertNull(test.compare(test.runOnJvm(), runOnDevice(test, 0)))));
    }

    @Test
    void anotherDevice() throws TornadoExecutionPlanException {
        var test = KernelCase.all().get(2);
        assertNull(test.compare(test.runOnJvm(), runOnDevice(test, 1)));
    }

    /** Whatever the order, no value is lost: each is taken by one work-item or stays. */
    @Test
    void exchangesLoseNoValue() throws TornadoExecutionPlanException {
        int n = 60;
        var slots = new int[] { -1, -2, -3 };
        var taken = new int[n];
        var graph = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, slots) //
                .task("t", TestKernels::exchange, new KernelContext(), slots, taken, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, slots, taken);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withDevice(TestDevices.get(0)).withGridScheduler(new GridScheduler("s.t", grid(64, 16))).execute();
        }
        assertArrayEquals(IntStream.concat(IntStream.of(-3, -2, -1), IntStream.rangeClosed(1, n)).toArray(), IntStream.concat(IntStream.of(slots), IntStream.of(taken)).sorted().toArray());
    }

    public static void add(KernelContext context, IntArray a, int value, IntArray b, int n) {
        int id = context.globalIdx;
        if (id < n) {
            b.set(id, a.get(id) + value);
        }
    }

    public static void addNext(KernelContext context, IntArray a, IntArray b, int n) {
        int id = context.globalIdx;
        if (id < n) {
            b.set(id, a.get(id) + a.get((id + 1) % n));
        }
    }

    private static IntArray range(int n) {
        var array = new IntArray(n);
        for (int i = 0; i < n; i++) {
            array.set(i, i);
        }
        return array;
    }

    private static WorkerGrid1D grid(int global, int local) {
        var grid = new WorkerGrid1D(global);
        grid.setLocalWork(local, 1, 1);
        return grid;
    }

    /** Tasks that hand arrays on, over several executions, with an input that changes and state that stays on the device. */
    @Test
    void severalTasksAndExecutions() throws TornadoExecutionPlanException {
        int n = 100;
        var input = range(n);
        var state = new IntArray(n);
        var output = new IntArray(n);
        var context = new KernelContext();
        var graph = new TaskGraph("s") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, state) //
                .task("a", TPUKernelsTest::addNext, context, input, output, n) //
                .task("b", TPUKernelsTest::accumulate, context, output, state, n) //
                .task("c", TPUKernelsTest::add, context, state, 7, output, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);
        var scheduler = new GridScheduler();
        for (var task : List.of("s.a", "s.b", "s.c")) {
            scheduler.addWorkerGrid(task, grid(128, 32));
        }
        var expectedState = new int[n];
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withDevice(TestDevices.get(0)).withGridScheduler(scheduler);
            for (int run = 0; run < 5; run++) {
                input.set(3, 1000 * run);
                plan.execute();
                for (int i = 0; i < n; i++) {
                    expectedState[i] += input.get(i) + input.get((i + 1) % n);
                    assertEquals(expectedState[i] + 7, output.get(i), "run " + run + ", element " + i);
                }
            }
        }
    }

    public static void accumulate(KernelContext context, IntArray a, IntArray sums, int n) {
        int id = context.globalIdx;
        if (id < n) {
            sums.set(id, sums.get(id) + a.get(id));
        }
    }

    /** One plan with one grid after the other: each has a module of its own. */
    @Test
    void anotherGrid() throws TornadoExecutionPlanException {
        int n = 256;
        var a = range(n);
        var b = new IntArray(n);
        var graph = new TaskGraph("s").transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t", TPUKernelsTest::add, new KernelContext(), a, 5, b, n).transferToHost(DataTransferMode.EVERY_EXECUTION, b);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withDevice(TestDevices.get(0));
            for (int global : new int[] { 64, 256, 128 }) {
                b.init(-1);
                plan.withGridScheduler(new GridScheduler("s.t", grid(global, 16))).execute();
                assertEquals(global + 4, b.get(global - 1));
            }
        }
    }

    /** Results that stay on the device until the host asks for them, whole or in part. */
    @Test
    void resultsOnDemand() throws TornadoExecutionPlanException {
        int n = 128;
        var a = range(n);
        var b = new IntArray(n);
        var graph = new TaskGraph("s").transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t", TPUKernelsTest::add, new KernelContext(), a, 5, b, n).transferToHost(DataTransferMode.UNDER_DEMAND, b);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            var result = plan.withDevice(TestDevices.get(0)).withGridScheduler(new GridScheduler("s.t", grid(n, 16))).execute();
            assertEquals(0, b.get(1));
            result.transferToHost(new DataRange(b).withOffset(10).withSize(20));
            assertEquals(0, b.get(9));
            assertEquals(15, b.get(10));
            assertEquals(34, b.get(29));
            assertEquals(0, b.get(30));
            result.transferToHost(b);
            assertEquals(n + 4, b.get(n - 1));
        }
    }

    @Test
    void profiler() throws TornadoExecutionPlanException {
        int n = 128;
        var a = range(n);
        var b = new IntArray(n);
        var graph = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, a) //
                .task("t", TPUKernelsTest::add, new KernelContext(), a, 5, b, n).transferToHost(DataTransferMode.EVERY_EXECUTION, b);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            TornadoExecutionResult result = plan.withDevice(TestDevices.get(0)).withGridScheduler(new GridScheduler("s.t", grid(n, 16))).withProfiler(ProfilerMode.SILENT).execute();
            assertTrue(result.getProfilerResult().getDeviceKernelTime() > 0);
            assertTrue(result.getProfilerResult().getTotalTime() > 0);
        }
    }

    @Test
    void plansOfSeveralThreads() throws Exception {
        TestDevices.get(0);
        var cases = KernelCase.all();
        try (var threads = Executors.newFixedThreadPool(4)) {
            var runs = new ArrayList<Callable<String>>();
            for (int i = 0; i < 8; i++) {
                var test = cases.get(i);
                runs.add(() -> test.compare(test.runOnJvm(), runOnDevice(test, 0)));
            }
            for (var run : threads.invokeAll(runs)) {
                assertNull(run.get());
            }
        }
    }

    private static String failure(TaskGraph graph, WorkerGrid grid) {
        var scheduler = new GridScheduler("s.t", grid);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            Throwable thrown = assertThrows(RuntimeException.class, () -> plan.withDevice(TestDevices.get(0)).withGridScheduler(scheduler).execute());
            while (thrown.getCause() != null) {
                thrown = thrown.getCause();
            }
            return thrown.getMessage();
        } catch (TornadoExecutionPlanException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void arrayPassedTwice() throws TornadoExecutionPlanException {
        var a = range(64);
        var graph = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, a) //
                .task("t", TPUKernelsTest::add, new KernelContext(), a, 5, a, 64).transferToHost(DataTransferMode.EVERY_EXECUTION, a);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withDevice(TestDevices.get(0)).withGridScheduler(new GridScheduler("s.t", grid(64, 16))).execute();
            assertEquals(5, a.get(0));
            assertEquals(68, a.get(63));
        }
    }

    /** An object with arrays, values and another object. */
    public static class Signal {
        IntArray samples;
        double[] weights;
        float gain;
        boolean scaled;
        long runs;
        Window window = new Window();

        Signal(int n) {
            samples = range(n);
            weights = new double[n];
        }
    }

    public static class Window {
        int start = 8;
        int length = 40;
    }

    public static void scale(KernelContext context, Signal signal, FloatArray result, int n) {
        int id = context.globalIdx;
        if (id < n) {
            boolean inside = id >= signal.window.start && id < signal.window.start + signal.window.length;
            result.set(id, inside ? signal.samples.get(id) * signal.gain : -1);
            signal.weights[id] = signal.weights[id] + id;
            signal.samples.set(id, signal.samples.get(id) + 1);
        }
        if (id == 0) {
            signal.scaled = true;
            signal.runs = signal.runs + 1;
        }
    }

    /** The fields of an object are copied to the device and back, those of the objects it holds too. */
    @Test
    void objects() throws TornadoExecutionPlanException {
        int n = 60;
        var signal = new Signal(n);
        signal.gain = 0.5f;
        var result = new FloatArray(n);
        var graph = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, signal) //
                .task("t", TPUKernelsTest::scale, new KernelContext(), signal, result, n).transferToHost(DataTransferMode.EVERY_EXECUTION, signal, result);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withDevice(TestDevices.get(0)).withGridScheduler(new GridScheduler("s.t", grid(64, 16)));
            for (int run = 1; run <= 3; run++) {
                signal.window.start = 8 * run;
                plan.execute();
                assertTrue(signal.scaled);
                assertEquals(run, signal.runs);
                for (int i = 0; i < n; i++) {
                    boolean inside = i >= 8 * run && i < 8 * run + 40;
                    assertEquals(inside ? (i + run - 1) * 0.5f : -1, result.get(i), "run " + run + ", element " + i);
                    assertEquals(i + run, signal.samples.get(i));
                    assertEquals((double) run * i, signal.weights[i]);
                }
            }
        }
    }

    public static void count(KernelContext context, IntArray a, AtomicInteger even, IntArray tickets, int n) {
        int id = context.globalIdx;
        if (id < n && a.get(id) % 2 == 0) {
            tickets.set(id, even.incrementAndGet());
        }
    }

    @Test
    void atomicIntegers() throws TornadoExecutionPlanException {
        int n = 100;
        var even = new AtomicInteger(7);
        var tickets = new IntArray(n);
        var a = range(n);
        var graph = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, a, even, tickets) //
                .task("t", TPUKernelsTest::count, new KernelContext(), a, even, tickets, n).transferToHost(DataTransferMode.EVERY_EXECUTION, even, tickets);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withDevice(TestDevices.get(0)).withGridScheduler(new GridScheduler("s.t", grid(128, 32))).execute();
            assertEquals(57, even.get());
            var given = IntStream.range(0, n).filter(i -> i % 2 == 0).map(tickets::get).sorted().toArray();
            assertArrayEquals(IntStream.rangeClosed(8, 57).toArray(), given);
            assertEquals(0, tickets.get(1));
        }
    }

    public static void rowSums(KernelContext context, Matrix2DFloat matrix, Signal signal, FloatArray sums) {
        int row = context.globalIdx;
        if (row < matrix.getNumRows()) {
            float sum = 0;
            for (int column = 0; column < matrix.getNumColumns(); column++) {
                sum += matrix.get(row, column);
            }
            sums.set(row, sum * signal.gain);
        }
    }

    @Test
    void aMatrixNextToAnObject() throws TornadoExecutionPlanException {
        var matrix = new Matrix2DFloat(12, 5);
        for (int i = 0; i < 12; i++) {
            for (int j = 0; j < 5; j++) {
                matrix.set(i, j, i + j);
            }
        }
        var signal = new Signal(4);
        signal.gain = 2;
        var sums = new FloatArray(16);
        var graph = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, matrix, signal, sums) //
                .task("t", TPUKernelsTest::rowSums, new KernelContext(), matrix, signal, sums).transferToHost(DataTransferMode.EVERY_EXECUTION, sums);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withDevice(TestDevices.get(0)).withGridScheduler(new GridScheduler("s.t", grid(16, 4))).execute();
            for (int i = 0; i < 16; i++) {
                assertEquals(i < 12 ? 2 * (5 * i + 10) : 0, sums.get(i));
            }
        }
    }

    public static void shift(KernelContext context, Signal signal, IntArray given, IntArray out, int n, boolean write) {
        int id = context.globalIdx;
        if (id < n) {
            if (write) {
                signal.samples.set(id, given.get(id) + 1);
            } else {
                out.set(id, given.get(id) + signal.samples.get(id));
            }
        }
    }

    public static void fill(KernelContext context, Signal unused, IntArray out, int n) {
        int id = context.globalIdx;
        if (id < n) {
            out.set(id, 2 * id);
        }
    }

    /** A field is an array of its own on the device: a kernel can write the array it holds as an argument only if it leaves the object alone. */
    @Test
    void aFieldAndAnArgumentThatAreOneArray() throws TornadoExecutionPlanException {
        var signal = new Signal(64);
        var out = new IntArray(64);
        var read = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, signal, signal.samples) //
                .task("t", TPUKernelsTest::shift, new KernelContext(), signal, signal.samples, out, 64, false).transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (var plan = new TornadoExecutionPlan(read.snapshot())) {
            plan.withDevice(TestDevices.get(0)).withGridScheduler(new GridScheduler("s.t", grid(64, 16))).execute();
            assertEquals(126, out.get(63));
        }
        var unused = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, signal) //
                .task("t", TPUKernelsTest::fill, new KernelContext(), signal, signal.samples, 64).transferToHost(DataTransferMode.EVERY_EXECUTION, signal.samples);
        try (var plan = new TornadoExecutionPlan(unused.snapshot())) {
            plan.withDevice(TestDevices.get(0)).withGridScheduler(new GridScheduler("s.t", grid(64, 16))).execute();
            assertEquals(126, signal.samples.get(63));
        }
        var written = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, signal, signal.samples) //
                .task("t", TPUKernelsTest::shift, new KernelContext(), signal, signal.samples, out, 64, true).transferToHost(DataTransferMode.EVERY_EXECUTION, signal);
        var message = failure(written, grid(64, 16));
        assertTrue(message.contains("given twice"), message);
    }

    public static void never(KernelContext context, IntArray a, int n) {
        int id = context.globalIdx;
        if (id < n && id >= 1000) {
            a.set(id, 1);
        }
    }

    /** No work-item reaches the store: the launch does nothing. */
    @Test
    void aKernelThatWritesNothing() throws TornadoExecutionPlanException {
        var a = range(64);
        var graph = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, a) //
                .task("t", TPUKernelsTest::never, new KernelContext(), a, 64).transferToHost(DataTransferMode.EVERY_EXECUTION, a);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withDevice(TestDevices.get(0)).withGridScheduler(new GridScheduler("s.t", grid(64, 16)));
            plan.execute();
            plan.execute();
            assertArrayEquals(range(64).toHeapArray(), a.toHeapArray());
        }
    }

    /** The device has the arrays of the first execution: another length needs another plan. */
    @Test
    void anArrayFieldCannotChangeItsLength() throws TornadoExecutionPlanException {
        var signal = new Signal(64);
        var result = new FloatArray(64);
        var graph = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, signal) //
                .task("t", TPUKernelsTest::scale, new KernelContext(), signal, result, 64).transferToHost(DataTransferMode.EVERY_EXECUTION, result);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withDevice(TestDevices.get(0)).withGridScheduler(new GridScheduler("s.t", grid(64, 16))).execute();
            signal.samples = range(32);
            Throwable thrown = assertThrows(RuntimeException.class, plan::execute);
            while (thrown.getCause() != null) {
                thrown = thrown.getCause();
            }
            assertTrue(thrown.getMessage().contains("samples"), thrown.getMessage());
        }
    }

    @Test
    void refusesWhatItCannotRun() {
        TestDevices.get(0); // Skips the test here where there is no device.
        var a = range(64);
        var b = new IntArray(64);
        var shifted = grid(64, 16);
        shifted.setGlobalOffset(16, 0, 0);
        var offset = failure(new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, a) //
                .task("t", TPUKernelsTest::addNext, new KernelContext(), a, b, 64).transferToHost(DataTransferMode.EVERY_EXECUTION, b), shifted);
        assertTrue(offset.contains("global offset"), offset);
    }

    private static String printedKernel(KernelCase test) throws TornadoExecutionPlanException {
        var arguments = test.arguments().get();
        var graph = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, arrays(arguments));
        test.task().addTo(graph, new KernelContext(), arguments);
        graph.transferToHost(DataTransferMode.EVERY_EXECUTION, arrays(arguments));
        var stdout = System.out;
        var printed = new ByteArrayOutputStream();
        System.setOut(new PrintStream(printed));
        // A strict plan, as the modules of the other tests are not compiled again, and so not printed.
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withDevice(TestDevices.get(0)).withGridScheduler(new GridScheduler("s.t", grid(test.global(), test.local()))).withStrictFloatingPoint().withPrintKernel().execute();
        } finally {
            System.setOut(stdout);
        }
        return printed.toString();
    }

    @Test
    void loops() throws TornadoExecutionPlanException {
        var mandelbrot = printedKernel(KernelCase.all().stream().filter(c -> c.kernel().equals("mandelbrot")).findFirst().orElseThrow());
        assertTrue(mandelbrot.contains("HloModule") && mandelbrot.contains(" while("), mandelbrot);
    }

    @Test
    void device() {
        var device = TestDevices.get(0);
        assertEquals(TornadoVMBackendType.TPU, device.getTornadoVMBackend());
        assertTrue(device.getMaxGlobalMemory() > 0);
        assertTrue(!device.getPhysicalDevice().getDeviceName().isEmpty());
    }
}
