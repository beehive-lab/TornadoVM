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

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.common.TornadoFunctions;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.vectors.Float4;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Vectors that helper methods change or return.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.tc.TestVectorHelpers
 * </code>
 */
public class TestVectorHelpers extends TornadoTestBase {

    private static final int N = 16;

    private static Float4 bump(Float4 v) {
        v.setX(v.getX() + 9f);
        return v;
    }

    private static Float4 bumpTwice(Float4 v) {
        return bump(bump(v));
    }

    private static Float4 pick(Float4 a, Float4 b, int i) {
        return i > 3 ? a : b;
    }

    private static Float4 larger(Float4 a, Float4 b) {
        if (a.getX() > b.getX()) {
            return a;
        }
        return b;
    }

    /** A helper that changes its vector and returns it: the caller's vector changed too. */
    public static void returnsChanged(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 w = bump(a);
            out.set(id, a.getX() * 10f + w.getX());
        }
    }

    /** The same through a second helper, which calls the first twice. */
    public static void returnsChangedNested(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(id, 2f, 3f, 4f);
            a = bumpTwice(a);
            bump(a);
            out.set(id, a.getX() + a.getY());
        }
    }

    /** A helper returns one of two vectors, which are not read after it changes. */
    public static void picked(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 b = new Float4(5f, 6f, 7f, 8f);
            Float4 w = pick(a, b, id);
            w.setX(9f);
            out.set(id, w.getX() * 10f + w.getY());
        }
    }

    /** A helper keeps one of two vectors; the next iteration makes and changes a new one. */
    public static void largest(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 best = new Float4(-1f, 0f, 0f, 0f);
            for (int i = 0; i < 8; i++) {
                Float4 current = new Float4(0f, i, 0f, 0f);
                current.setX((i * 5 + id) % 8);
                best = larger(best, current);
            }
            out.set(id, best.getX() * 10f + best.getY());
        }
    }

    /** {@code Float4.add} makes a new vector: a setter on an operand leaves it alone. */
    public static void libraryCall(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 b = new Float4(5f, 6f, 7f, 8f);
            Float4 c = Float4.add(a, b);
            a.setX(9f);
            out.set(id, c.getX() * 10f + a.getX());
        }
    }

    private static FloatArray run(TornadoFunctions.Task2<KernelContext, FloatArray> kernel) throws TornadoExecutionPlanException {
        FloatArray out = new FloatArray(N);
        WorkerGrid worker = new WorkerGrid1D(N);
        worker.setLocalWork(N, 1, 1);
        TaskGraph graph = new TaskGraph("s0") //
                .task("t0", kernel, new KernelContext(), out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(new GridScheduler("s0.t0", worker)).execute();
        }
        return out;
    }

    /** 10 times the largest (5 i + id) % 8 for i below 8, which is 7, plus the i that gives it. */
    private static float expectedLargest(int id) {
        int i = 0;
        while ((i * 5 + id) % 8 != 7) {
            i++;
        }
        return 70f + i;
    }

    @Test
    public void testReturnsChanged() throws TornadoExecutionPlanException {
        FloatArray out = run(TestVectorHelpers::returnsChanged);
        for (int i = 0; i < N; i++) {
            assertEquals(10f * 10f + 10f, out.get(i), "index " + i);
        }
    }

    @Test
    public void testReturnsChangedNested() throws TornadoExecutionPlanException {
        FloatArray out = run(TestVectorHelpers::returnsChangedNested);
        for (int i = 0; i < N; i++) {
            assertEquals(i + 27f + 2f, out.get(i), "index " + i);
        }
    }

    @Test
    public void testPicked() throws TornadoExecutionPlanException {
        FloatArray out = run(TestVectorHelpers::picked);
        for (int i = 0; i < N; i++) {
            assertEquals(90f + (i > 3 ? 2f : 6f), out.get(i), "index " + i);
        }
    }

    @Test
    public void testLargest() throws TornadoExecutionPlanException {
        FloatArray out = run(TestVectorHelpers::largest);
        for (int i = 0; i < N; i++) {
            assertEquals(expectedLargest(i), out.get(i), "index " + i);
        }
    }

    @Test
    public void testLibraryCall() throws TornadoExecutionPlanException {
        FloatArray out = run(TestVectorHelpers::libraryCall);
        for (int i = 0; i < N; i++) {
            assertEquals(69f, out.get(i), "index " + i);
        }
    }
}
