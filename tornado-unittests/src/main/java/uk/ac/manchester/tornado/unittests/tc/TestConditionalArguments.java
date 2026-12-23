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
package uk.ac.manchester.tornado.unittests.tc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.vectors.Float4;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Conditional expressions as arguments of the constructors and setters of value types, and setters next to
 * locals that not every path assigns.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.tc.TestConditionalArguments
 * </code>
 */
public class TestConditionalArguments extends TornadoTestBase {

    private static final int N = 16;

    public static void halfConstructor(KernelContext context, HalfFloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            out.set(id, new HalfFloat(id == 3 ? 1f : 0f));
        }
    }

    public static void nestedHalfConstructor(KernelContext context, HalfFloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            out.set(id, HalfFloat.add(new HalfFloat(id > 7 ? new HalfFloat(id == 9 ? 1f : 2f).getFloat32() : 3f), new HalfFloat(id == 3 ? 4f : 5f)));
        }
    }

    public static void vectorConstructor(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 v = new Float4(id, id == 3 ? 100f : 200f, id > 5 && id < 9 ? 1000f : 2000f, 0.5f);
            out.set(id, v.getX() + v.getY() + v.getZ() + v.getW());
        }
    }

    public static void vectorSetter(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 v = new Float4(1f, 2f, 3f, 4f);
            v.setX(id == 3 ? 10f : 20f);
            out.set(id, v.getX() + v.getY());
        }
    }

    public static void vectorSetterInArgument(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 v = new Float4(1f, 2f, 3f, 4f);
            v.setX(switch (id % 3) {
                case 0 -> {
                    v.setY(50f);
                    yield 10f;
                }
                default -> 20f;
            });
            out.set(id, v.getX() + v.getY());
        }
    }

    public static void vectorSetterInLoop(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 v = new Float4(1f, 2f, 3f, 4f);
            for (int i = 0; i < id; i++) {
                v.setX(v.getX() + (i % 2 == 0 ? 10f : 20f));
            }
            out.set(id, v.getX());
        }
    }

    /** A setter in a kernel with another vector that only one path assigns. */
    public static void assignedOnOnePath(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            Float4 t;
            float x = 0f;
            if (id > 3) {
                t = new Float4(1f, 2f, 3f, 4f);
                x = t.getY();
            }
            Float4 v = new Float4(5f, 6f, 7f, 8f);
            v.setX(9f);
            out.set(id, v.getX() + x);
        }
    }

    /** A setter after two branches that left different types in the local slots. */
    public static void reusedSlot(KernelContext context, FloatArray out) {
        int id = context.globalIdx;
        if (id < out.getSize()) {
            if (id > 3) {
                FloatArray o = out;
                o.set(id, 1f);
            } else {
                Float4 t = new Float4(id, 2f, 3f, 4f);
                out.set(id, t.getX());
            }
            Float4 v = new Float4(5f, 6f, 7f, 8f);
            v.setX(9f);
            out.set(id, out.get(id) + v.getX());
        }
    }

    private static GridScheduler grid() {
        WorkerGrid worker = new WorkerGrid1D(N);
        worker.setLocalWork(N, 1, 1);
        return new GridScheduler("s0.t0", worker);
    }

    private static void run(TaskGraph graph) throws TornadoExecutionPlanException {
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid()).execute();
        }
    }

    @Test
    public void testHalfFloatConstructor() throws TornadoExecutionPlanException {
        HalfFloatArray out = new HalfFloatArray(N);
        out.init(new HalfFloat(-1f));
        run(new TaskGraph("s0") //
                .task("t0", TestConditionalArguments::halfConstructor, new KernelContext(), out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out));
        for (int i = 0; i < N; i++) {
            assertEquals(i == 3 ? 1f : 0f, out.get(i).getFloat32(), "index " + i);
        }
    }

    @Test
    public void testNestedHalfFloatConstructor() throws TornadoExecutionPlanException {
        HalfFloatArray out = new HalfFloatArray(N);
        run(new TaskGraph("s0") //
                .task("t0", TestConditionalArguments::nestedHalfConstructor, new KernelContext(), out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out));
        for (int i = 0; i < N; i++) {
            float first = i <= 7 ? 3f : i == 9 ? 1f : 2f;
            assertEquals(first + (i == 3 ? 4f : 5f), out.get(i).getFloat32(), "index " + i);
        }
    }

    @Test
    public void testVectorConstructor() throws TornadoExecutionPlanException {
        FloatArray out = new FloatArray(N);
        run(new TaskGraph("s0") //
                .task("t0", TestConditionalArguments::vectorConstructor, new KernelContext(), out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out));
        for (int i = 0; i < N; i++) {
            assertEquals(i + (i == 3 ? 100f : 200f) + (i > 5 && i < 9 ? 1000f : 2000f) + 0.5f, out.get(i), "index " + i);
        }
    }

    @Test
    public void testVectorSetter() throws TornadoExecutionPlanException {
        FloatArray out = new FloatArray(N);
        run(new TaskGraph("s0") //
                .task("t0", TestConditionalArguments::vectorSetter, new KernelContext(), out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out));
        for (int i = 0; i < N; i++) {
            assertEquals(i == 3 ? 12f : 22f, out.get(i), "index " + i);
        }
    }

    @Test
    public void testVectorSetterInArgument() throws TornadoExecutionPlanException {
        FloatArray out = new FloatArray(N);
        run(new TaskGraph("s0") //
                .task("t0", TestConditionalArguments::vectorSetterInArgument, new KernelContext(), out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out));
        for (int i = 0; i < N; i++) {
            assertEquals(i % 3 == 0 ? 60f : 22f, out.get(i), "index " + i);
        }
    }

    @Test
    public void testVectorSetterInLoop() throws TornadoExecutionPlanException {
        FloatArray out = new FloatArray(N);
        run(new TaskGraph("s0") //
                .task("t0", TestConditionalArguments::vectorSetterInLoop, new KernelContext(), out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out));
        for (int i = 0; i < N; i++) {
            assertEquals(1f + ((i + 1) / 2) * 10f + (i / 2) * 20f, out.get(i), "index " + i);
        }
    }

    @Test
    public void testAssignedOnOnePath() throws TornadoExecutionPlanException {
        FloatArray out = new FloatArray(N);
        run(new TaskGraph("s0") //
                .task("t0", TestConditionalArguments::assignedOnOnePath, new KernelContext(), out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out));
        for (int i = 0; i < N; i++) {
            assertEquals(i > 3 ? 11f : 9f, out.get(i), "index " + i);
        }
    }

    @Test
    public void testReusedSlot() throws TornadoExecutionPlanException {
        FloatArray out = new FloatArray(N);
        run(new TaskGraph("s0") //
                .task("t0", TestConditionalArguments::reusedSlot, new KernelContext(), out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out));
        for (int i = 0; i < N; i++) {
            assertEquals((i > 3 ? 1f : i) + 9f, out.get(i), "index " + i);
        }
    }
}
