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
 * Vector setters in kernels where several variables refer, or may refer, to one vector.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.tc.TestVectorAliases
 * </code>
 */
public class TestVectorAliases extends TornadoTestBase {

    private static final int N = 16;

    /** {@code set} copies: later setters on either vector leave the other alone. */
    public static void copyThenSet(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 b = new Float4();
            b.set(a);
            a.setX(9f);
            b.setY(20f);
            out.set(id, a.getX() * 1000f + a.getY() * 100f + b.getX() * 10f + b.getY());
        }
    }

    /** {@code duplicate} makes a new vector: later setters on either one leave the other alone. */
    public static void duplicateThenSet(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 b = a.duplicate();
            a.setX(9f);
            b.setY(20f);
            out.set(id, a.getX() * 1000f + a.getY() * 100f + b.getX() * 10f + b.getY());
        }
    }

    /** A second reference made before a loop sees the setters the loop runs on the first. */
    public static void aliasInLoop(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 w = a;
            for (int i = 0; i < id; i++) {
                w.setX(w.getX() + 1f);
            }
            out.set(id, a.getX());
        }
    }

    /** The vector of the previous iteration is not the one made in this iteration. */
    public static void previousInLoop(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 previous = new Float4(0f, 0f, 0f, 0f);
            float sum = 0f;
            for (int i = 0; i < id; i++) {
                Float4 current = new Float4(i, 1f, 2f, 3f);
                current.setX(i * 2f);
                sum += previous.getX();
                previous = current;
            }
            out.set(id, sum + previous.getX());
        }
    }

    /** A reference to one of two vectors, which are not read after it changes one. */
    public static void mergedReference(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 a = new Float4(1f, 2f, 3f, 4f);
            Float4 b = new Float4(5f, 6f, 7f, 8f);
            Float4 w = id > 3 ? a : b;
            w.setX(9f);
            out.set(id, w.getX() + w.getY());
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

    /** The sum of 2 i over all iterations of {@link #previousInLoop}. */
    private static float expectedPrevious(int n) {
        return n * (n - 1);
    }

    @Test
    public void testCopyThenSet() throws TornadoExecutionPlanException {
        FloatArray out = run(TestVectorAliases::copyThenSet);
        for (int i = 0; i < N; i++) {
            assertEquals(9000f + 200f + 10f + 20f, out.get(i), "index " + i);
        }
    }

    @Test
    public void testDuplicateThenSet() throws TornadoExecutionPlanException {
        FloatArray out = run(TestVectorAliases::duplicateThenSet);
        for (int i = 0; i < N; i++) {
            assertEquals(9000f + 200f + 10f + 20f, out.get(i), "index " + i);
        }
    }

    @Test
    public void testAliasInLoop() throws TornadoExecutionPlanException {
        FloatArray out = run(TestVectorAliases::aliasInLoop);
        for (int i = 0; i < N; i++) {
            assertEquals(1f + i, out.get(i), "index " + i);
        }
    }

    @Test
    public void testPreviousInLoop() throws TornadoExecutionPlanException {
        FloatArray out = run(TestVectorAliases::previousInLoop);
        for (int i = 0; i < N; i++) {
            assertEquals(expectedPrevious(i), out.get(i), "index " + i);
        }
    }

    @Test
    public void testMergedReference() throws TornadoExecutionPlanException {
        FloatArray out = run(TestVectorAliases::mergedReference);
        for (int i = 0; i < N; i++) {
            assertEquals(9f + (i > 3 ? 2f : 6f), out.get(i), "index " + i);
        }
    }
}
