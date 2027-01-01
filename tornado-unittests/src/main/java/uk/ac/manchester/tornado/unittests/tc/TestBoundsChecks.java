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
package uk.ac.manchester.tornado.unittests.tc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.options.TcFlags;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Java's array bounds checks in kernels ({@code -Dtornado.tc.bounds.check=true}, which {@code tornado-test}
 * passes to this class): an index outside an array makes the task throw {@link ArrayIndexOutOfBoundsException}
 * with the JVM's message, and kernels that stay in range run as before.
 *
 * <p>How to run: {@code tornado-test -V uk.ac.manchester.tornado.unittests.tc.TestBoundsChecks}. The tests are
 * skipped without the flag.</p>
 */
public class TestBoundsChecks extends TornadoTestBase {

    private static final int N = 1024;

    @BeforeEach
    public void requireFlag() {
        org.junit.jupiter.api.Assumptions.assumeTrue(TcFlags.BOUNDS_CHECK.get(), "run with -Dtornado.tc.bounds.check=true");
    }

    public static void add(FloatArray a, FloatArray b, FloatArray c) {
        for (@Parallel int i = 0; i < c.getSize(); i++) {
            c.set(i, a.get(i) + b.get(i));
        }
    }

    public static void shiftLeft(IntArray in, IntArray out) {
        for (@Parallel int i = 0; i < out.getSize(); i++) {
            out.set(i, in.get(i + 1));
        }
    }

    public static void shiftRight(IntArray in, IntArray out) {
        for (@Parallel int i = 0; i < out.getSize(); i++) {
            out.set(i, in.get(i - 1));
        }
    }

    public static void writePastEnd(IntArray out) {
        for (@Parallel int i = 0; i < out.getSize(); i++) {
            out.set(i + 1, i);
        }
    }

    public static void unguarded(KernelContext context, IntArray a) {
        int i = context.globalIdx;
        a.set(i, i);
    }

    public static void guarded(KernelContext context, IntArray a) {
        int i = context.globalIdx;
        if (i < a.getSize()) {
            a.set(i, i);
        }
    }

    private static ArrayIndexOutOfBoundsException outOfBounds(Throwable thrown) {
        for (var t = thrown; t != null; t = t.getCause()) {
            if (t instanceof ArrayIndexOutOfBoundsException e) {
                return e;
            }
        }
        return null;
    }

    private static ArrayIndexOutOfBoundsException expectOutOfBounds(TornadoExecutionPlan plan) {
        try {
            plan.execute();
        } catch (Throwable t) {
            var e = outOfBounds(t);
            assertNotNull(e, "expected ArrayIndexOutOfBoundsException, got " + t);
            return e;
        }
        fail("the kernel indexed outside an array, but no ArrayIndexOutOfBoundsException was thrown");
        return null;
    }

    /** No false positive: a kernel in range runs and gives the JVM's result. */
    @Test
    public void testInRangeRunsUnchanged() throws Exception {
        FloatArray a = new FloatArray(N);
        FloatArray b = new FloatArray(N);
        FloatArray c = new FloatArray(N);
        for (int i = 0; i < N; i++) {
            a.set(i, i);
            b.set(i, 2 * i);
        }
        TaskGraph graph = new TaskGraph("s0").transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b) //
                .task("t0", TestBoundsChecks::add, a, b, c).transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.execute();
            plan.execute();
        }
        for (int i = 0; i < N; i++) {
            assertEquals(3.0f * i, c.get(i), 0.0f);
        }
    }

    /** in.get(i + 1) for the last i reads one past the end: Java's message, with the index and the length. */
    @Test
    public void testReadPastTheEnd() {
        IntArray in = new IntArray(N);
        IntArray out = new IntArray(N);
        TaskGraph graph = new TaskGraph("s0").transferToDevice(DataTransferMode.EVERY_EXECUTION, in) //
                .task("t0", TestBoundsChecks::shiftLeft, in, out).transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            var e = expectOutOfBounds(plan);
            assertTrue(e.getMessage().startsWith("Index " + N + " out of bounds for length " + N), e.getMessage());
            assertTrue(e.getMessage().contains("TestBoundsChecks.java:"), e.getMessage());
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /** in.get(i - 1) for i = 0: a negative index. */
    @Test
    public void testNegativeIndex() {
        IntArray in = new IntArray(N);
        IntArray out = new IntArray(N);
        TaskGraph graph = new TaskGraph("s0").transferToDevice(DataTransferMode.EVERY_EXECUTION, in) //
                .task("t0", TestBoundsChecks::shiftRight, in, out).transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            var e = expectOutOfBounds(plan);
            assertTrue(e.getMessage().startsWith("Index -1 out of bounds for length " + N), e.getMessage());
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /** A store one past the end is caught too, and the store does not happen. */
    @Test
    public void testWritePastTheEnd() {
        IntArray out = new IntArray(N);
        TaskGraph graph = new TaskGraph("s0").task("t0", TestBoundsChecks::writePastEnd, out).transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            var e = expectOutOfBounds(plan);
            assertTrue(e.getMessage().startsWith("Index " + N + " out of bounds for length " + N), e.getMessage());
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /** A KernelContext kernel launched on more threads than the array has elements. */
    @Test
    public void testKernelContextBeyondTheArray() {
        IntArray a = new IntArray(N - 3);
        WorkerGrid1D grid = new WorkerGrid1D(N);
        grid.setLocalWork(64, 1, 1);
        GridScheduler scheduler = new GridScheduler("s0.t0", grid);
        TaskGraph graph = new TaskGraph("s0").task("t0", TestBoundsChecks::unguarded, new KernelContext(), a).transferToHost(DataTransferMode.EVERY_EXECUTION, a);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(scheduler);
            var e = expectOutOfBounds(plan);
            assertTrue(e.getMessage().contains("out of bounds for length " + (N - 3)), e.getMessage());
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /** The same kernel with Java's guard: no check is left and nothing is thrown. */
    @Test
    public void testKernelContextGuarded() throws Exception {
        IntArray a = new IntArray(N - 3);
        WorkerGrid1D grid = new WorkerGrid1D(N);
        grid.setLocalWork(64, 1, 1);
        GridScheduler scheduler = new GridScheduler("s0.t0", grid);
        TaskGraph graph = new TaskGraph("s0").task("t0", TestBoundsChecks::guarded, new KernelContext(), a).transferToHost(DataTransferMode.EVERY_EXECUTION, a);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(scheduler).execute();
        }
        for (int i = 0; i < N - 3; i++) {
            assertEquals(i, a.get(i));
        }
    }

    /** With dynamic shapes, each array is checked against its own length, not that of the first task. */
    @Test
    public void testDynamicShapes() throws Exception {
        for (int size : new int[] { 128, N, 61 }) {
            IntArray a = new IntArray(size);
            WorkerGrid1D grid = new WorkerGrid1D(size < 64 ? 64 : size);
            grid.setLocalWork(64, 1, 1);
            TaskGraph graph = new TaskGraph("s0").task("t0", TestBoundsChecks::unguarded, new KernelContext(), a).transferToHost(DataTransferMode.EVERY_EXECUTION, a);
            try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
                plan.withDynamicShapes().withGridScheduler(new GridScheduler("s0.t0", grid));
                if (size < 64) {
                    var e = expectOutOfBounds(plan);
                    assertTrue(e.getMessage().contains("out of bounds for length " + size), e.getMessage());
                } else {
                    plan.execute();
                    for (int i = 0; i < size; i++) {
                        assertEquals(i, a.get(i));
                    }
                }
            }
        }
    }

    private static void guardedByConstant(KernelContext context, IntArray a) {
        int i = context.globalIdx;
        if (i < 128) {
            a.set(i, i);
        }
    }

    /** The guard proves the index in range for an array of 128 elements, but not for a smaller one. */
    @Test
    public void testDynamicShapesWithConstantGuard() throws Exception {
        for (int size : new int[] { 128, 61 }) {
            IntArray a = new IntArray(size);
            WorkerGrid1D grid = new WorkerGrid1D(128);
            grid.setLocalWork(64, 1, 1);
            TaskGraph graph = new TaskGraph("s0").task("t0", TestBoundsChecks::guardedByConstant, new KernelContext(), a).transferToHost(DataTransferMode.EVERY_EXECUTION, a);
            try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
                plan.withDynamicShapes().withGridScheduler(new GridScheduler("s0.t0", grid));
                if (size < 128) {
                    var e = expectOutOfBounds(plan);
                    assertTrue(e.getMessage().contains("out of bounds for length " + size), e.getMessage());
                } else {
                    plan.execute();
                    assertEquals(127, a.get(127));
                }
            }
        }
    }
}
