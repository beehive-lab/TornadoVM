/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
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
package uk.ac.manchester.tornado.unittests.instances;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Objects allocated inside kernels that never leave them: escape analysis reduces them to their
 * fields, so they run on the device like scalar code.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.instances.TestKernelAllocations
 * </code>
 */
public class TestKernelAllocations extends TornadoTestBase {

    public record Complex(float re, float im) {
        Complex add(Complex o) {
            return new Complex(re + o.re, im + o.im);
        }

        Complex mul(Complex o) {
            return new Complex(re * o.re - im * o.im, re * o.im + im * o.re);
        }
    }

    public static final class Accumulator {
        float sum;
        int count;

        void add(float x) {
            sum += x;
            count++;
        }

        float mean() {
            return count == 0 ? 0f : sum / count;
        }
    }

    public static final class Point {
        float x;
        float y;
    }

    public static class Base {
        int a;
    }

    public static final class Derived extends Base {
        short b;

        Derived(int a, short b) {
            this.a = a;
            this.b = b;
        }
    }

    /** A record carried around a loop: each iteration makes new objects. */
    public static void complexIterate(FloatArray re, FloatArray im, FloatArray out, int steps) {
        for (@Parallel int i = 0; i < re.getSize(); i++) {
            Complex c = new Complex(re.get(i), im.get(i));
            Complex z = new Complex(0f, 0f);
            for (int k = 0; k < steps; k++) {
                z = z.mul(c).add(c);
            }
            out.set(i, z.re() + z.im());
        }
    }

    /** A mutable object changed in a loop. */
    public static void rowMeans(FloatArray in, FloatArray out, int n) {
        for (@Parallel int i = 0; i < out.getSize(); i++) {
            Accumulator a = new Accumulator();
            for (int j = 0; j < n; j++) {
                a.add(in.get(i * n + j));
            }
            out.set(i, a.mean());
        }
    }

    /** rowMeans as a KernelContext kernel: one thread per row. */
    public static void rowMeansContext(KernelContext context, FloatArray in, FloatArray out, int n) {
        int i = context.globalIdx;
        if (i < out.getSize()) {
            Accumulator a = new Accumulator();
            for (int j = 0; j < n; j++) {
                a.add(in.get(i * n + j));
            }
            out.set(i, a.mean());
        }
    }

    /** Fields written on different branches. */
    public static void branches(FloatArray in, FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            Point p = new Point();
            if (in.get(i) > 0f) {
                p.x = in.get(i);
            } else {
                p.y = -in.get(i);
            }
            out.set(i, p.x * 2f - p.y);
        }
    }

    /** Inherited and sub-int fields. */
    public static void inherited(IntArray in, IntArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            Derived d = new Derived(in.get(i), (short) in.get(i));
            out.set(i, d.a + d.b);
        }
    }

    private static FloatArray random(int n, long seed) {
        var random = new Random(seed);
        var array = new FloatArray(n);
        for (int i = 0; i < n; i++) {
            array.set(i, random.nextFloat() - 0.5f);
        }
        return array;
    }

    @Test
    public void testRecordCarriedAroundALoop() throws TornadoExecutionPlanException {
        int n = 4096;
        var re = random(n, 1);
        var im = random(n, 2);
        var out = new FloatArray(n);
        var expected = new FloatArray(n);
        var graph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, re, im) //
                .task("t0", TestKernelAllocations::complexIterate, re, im, out, 8) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.execute();
        }
        complexIterate(re, im, expected, 8);
        for (int i = 0; i < n; i++) {
            assertEquals(expected.get(i), out.get(i), 1e-3f);
        }
    }

    @Test
    public void testMutableObjectInALoop() throws TornadoExecutionPlanException {
        int rows = 512;
        int n = 64;
        var in = random(rows * n, 3);
        var out = new FloatArray(rows);
        var expected = new FloatArray(rows);
        var graph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, in) //
                .task("t0", TestKernelAllocations::rowMeans, in, out, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.execute();
        }
        rowMeans(in, expected, n);
        for (int i = 0; i < rows; i++) {
            assertEquals(expected.get(i), out.get(i), 1e-4f);
        }
    }

    @Test
    public void testFieldsWrittenOnBranches() throws TornadoExecutionPlanException {
        int n = 1024;
        var in = random(n, 4);
        var out = new FloatArray(n);
        var expected = new FloatArray(n);
        var graph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, in) //
                .task("t0", TestKernelAllocations::branches, in, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.execute();
        }
        branches(in, expected);
        for (int i = 0; i < n; i++) {
            assertEquals(expected.get(i), out.get(i), 1e-6f);
        }
    }

    @Test
    public void testInheritedFields() throws TornadoExecutionPlanException {
        int n = 1024;
        var in = new IntArray(n);
        for (int i = 0; i < n; i++) {
            in.set(i, i * 37 - 20000);
        }
        var out = new IntArray(n);
        var expected = new IntArray(n);
        var graph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, in) //
                .task("t0", TestKernelAllocations::inherited, in, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.execute();
        }
        inherited(in, expected);
        for (int i = 0; i < n; i++) {
            assertEquals(expected.get(i), out.get(i));
        }
    }

    @Test
    public void testMutableObjectInAKernelContextKernel() throws TornadoExecutionPlanException {
        int rows = 512;
        int n = 64;
        var in = random(rows * n, 5);
        var out = new FloatArray(rows);
        var expected = new FloatArray(rows);
        var worker = new WorkerGrid1D(rows);
        worker.setLocalWork(64, 1, 1);
        var grid = new GridScheduler("s0.t0", worker);
        var graph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, in) //
                .task("t0", TestKernelAllocations::rowMeansContext, new KernelContext(), in, out, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid).execute();
        }
        rowMeans(in, expected, n);
        for (int i = 0; i < rows; i++) {
            assertEquals(expected.get(i), out.get(i), 1e-4f);
        }
    }
}
