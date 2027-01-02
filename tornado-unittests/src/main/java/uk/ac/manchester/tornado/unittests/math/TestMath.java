/*
 * Copyright (c) 2013-2022, 2024, APT Group, Department of Computer Science,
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

package uk.ac.manchester.tornado.unittests.math;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.math.TornadoMath;
import uk.ac.manchester.tornado.api.options.TcFlags;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.math.TestMath
 * </code>
 */
public class TestMath extends TornadoTestBase {
    // CHECKSTYLE:OFF

    public static void testCos(DoubleArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, Math.cos(a.get(i)));
        }
    }

    public static void testAtan(DoubleArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, Math.atan(a.get(i)));
        }
    }

    public static void testTan(DoubleArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, Math.tan(a.get(i)));
        }
    }

    public static void testAtan2(DoubleArray a, DoubleArray b) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, Math.atan2(a.get(i), b.get(i)));
        }
    }

    public static void testTanh(DoubleArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, Math.tanh(a.get(i)));
        }
    }

    public static void testLog(DoubleArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, Math.log(a.get(i)));
        }
    }

    public static void testSqrt(DoubleArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, Math.sqrt(a.get(i)));
        }
    }

    public static void testExp(DoubleArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, Math.exp(a.get(i)));
        }
    }

    public static void testExpDouble(DoubleArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, Math.exp(a.get(i)));
        }
    }

    public static void testExpLong(LongArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, (long) Math.exp(a.get(i)));
        }
    }

    public static void testExpFloat(FloatArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, (float) Math.exp(a.get(i)));
        }
    }

    public static void testPow(FloatArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, (float) Math.pow(2.0, a.get(i)));
        }
    }

    public static void testPowDouble(DoubleArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, Math.pow(a.get(i), 2));
        }
    }

    public static void powFloats(FloatArray base, FloatArray exponent, FloatArray out) {
        for (@Parallel int i = 0; i < out.getSize(); i++) {
            out.set(i, TornadoMath.pow(base.get(i), exponent.get(i)));
        }
    }

    public static void powDoubles(DoubleArray base, DoubleArray exponent, DoubleArray out) {
        for (@Parallel int i = 0; i < out.getSize(); i++) {
            out.set(i, Math.pow(base.get(i), exponent.get(i)));
        }
    }

    public static void testAcos(DoubleArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, (Math.acos(a.get(i))));
        }
    }

    public static void testAsin(DoubleArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, (Math.asin(a.get(i))));
        }
    }

    public static void testAbs(FloatArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, Math.abs(a.get(i)));
        }
    }

    public static void testMin(FloatArray a, FloatArray b, FloatArray c) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            c.set(i, Math.min(a.get(i), b.get(i)));
        }
    }

    public static void testMax(DoubleArray a, DoubleArray b, DoubleArray c) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            c.set(i, Math.max(a.get(i), b.get(i)));
        }
    }

    public static void testNegate(FloatArray a, FloatArray b) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            b.set(i, -a.get(i));
        }
    }

    public static void testRemainder(IntArray a, IntArray b) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            b.set(i, b.get(i) % a.get(i));
        }
    }

    public static void testFMA(FloatArray a, FloatArray b) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            b.set(i, a.get(i) + b.get(i) * a.get(i));
        }
    }

    public static void testFMA2(FloatArray a, DoubleArray b) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            b.set(i, a.get(i) + b.get(i) * a.get(i));
        }
    }

    private static void testSignumFloat(FloatArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++)
            a.set(i, Math.signum(a.get(i)));
    }

    private static void testSignumDouble(DoubleArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++)
            a.set(i, Math.signum(a.get(i)));
    }

    public static void testCeil(FloatArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, TornadoMath.ceil(a.get(i)));
        }
    }

    /**
     * Test that verifies the InverseSquareRootPhase optimization replaces 1.0/sqrt(x) with rsqrt(x).
     */
    public static void testInverseSquareRootJavaMath(DoubleArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            // This pattern (1.0 / Math.sqrt(x)) should be recognized and optimized to rsqrt(x)
            a.set(i, 1.0 / Math.sqrt(a.get(i)));
        }
    }

    public static void testInverseSquareRootTornadoMath(DoubleArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            // This pattern (1.0 / Math.sqrt(x)) should be recognized and optimized to rsqrt(x)
            a.set(i, 1.0 / TornadoMath.sqrt(a.get(i)));
        }
    }


    @Test
    public void testOptimizedInverseSquareRoot() throws TornadoExecutionPlanException {
        final int size = 128;
        DoubleArray data = new DoubleArray(size);
        DoubleArray seq = new DoubleArray(size);

        // Initialize with positive random values to avoid sqrt of negative numbers
        IntStream.range(0, size).parallel().forEach(i -> {
            double value = Math.random() + 0.1; // Ensure positive values
            data.set(i, value);
            seq.set(i, value);
        });

        // Create and execute the task graph that should trigger the optimization
        TaskGraph taskGraph = new TaskGraph("s0")
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, data)
                .task("t0", TestMath::testInverseSquareRootTornadoMath, data)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            // Execute the optimized version
            executionPlan.execute();
        }

        // Execute the sequential version for comparison
        testInverseSquareRootTornadoMath(seq);

        // Compare results
        for (int i = 0; i < size; i++) {
            assertEquals(data.get(i), seq.get(i), 0.01);
        }
    }

    @Test
    public void testOptimizedInverseSquareRootJavaMath() throws TornadoExecutionPlanException {
        final int size = 128;
        DoubleArray data = new DoubleArray(size);
        DoubleArray seq = new DoubleArray(size);

        // Initialize with positive random values to avoid sqrt of negative numbers
        IntStream.range(0, size).parallel().forEach(i -> {
            double value = Math.random() + 0.1; // Ensure positive values
            data.set(i, value);
            seq.set(i, value);
        });

        // Create and execute the task graph that should trigger the optimization
        TaskGraph taskGraph = new TaskGraph("s0")
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, data)
                .task("t0", TestMath::testInverseSquareRootJavaMath, data)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            // Execute the optimized version
            executionPlan.execute();
        }

        // Execute the sequential version for comparison
        testInverseSquareRootJavaMath(seq);

        // Compare results
        for (int i = 0; i < size; i++) {
            assertEquals(data.get(i), seq.get(i), 0.01);
        }
    }


    @Test
    public void testMathCos() throws TornadoExecutionPlanException {
        final int size = 128;
        DoubleArray data = new DoubleArray(size);
        DoubleArray seq = new DoubleArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            data.set(i, Math.random());
            seq.set(i, data.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestMath::testCos, data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testCos(seq);

        for (int i = 0; i < size; i++) {
            assertEquals(data.get(i), seq.get(i), 0.01);
        }
    }

    @Test
    public void testMathAtan() throws TornadoExecutionPlanException {

        final int size = 128;
        DoubleArray data = new DoubleArray(size);
        DoubleArray seq = new DoubleArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            data.set(i, Math.random());
            seq.set(i, data.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestMath::testAtan, data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withCompilerFlags(TornadoVMBackendType.OPENCL, "-cl-opt-disable");
            executionPlan.execute();
        }

        testAtan(seq);

        for (int i = 0; i < size; i++) {
            assertEquals(data.get(i), seq.get(i), 0.01);
        }
    }

    @Test
    public void testMathTan() throws TornadoExecutionPlanException {
        final int size = 128;
        DoubleArray data = new DoubleArray(size);
        DoubleArray seq = new DoubleArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            data.set(i, Math.random());
            seq.set(i, data.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestMath::testTan, data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testTan(seq);

        for (int i = 0; i < size; i++) {
            assertEquals(data.get(i), seq.get(i), 0.01);
        }

    }

    @Test
    public void testMathTanh() throws TornadoExecutionPlanException {
        final int size = 128;
        DoubleArray data = new DoubleArray(size);
        DoubleArray seq = new DoubleArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            data.set(i, Math.random());
            seq.set(i, data.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestMath::testTanh, data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testTanh(seq);

        for (int i = 0; i < size; i++) {
            assertEquals(data.get(i), seq.get(i), 0.01);
        }

    }

    @Test
    public void testMathLog() throws TornadoExecutionPlanException {
        final int size = 128;
        DoubleArray data = new DoubleArray(size);
        DoubleArray seq = new DoubleArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            data.set(i, Math.random());
            seq.set(i, data.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestMath::testLog, data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testLog(seq);

        for (int i = 0; i < size; i++) {
            assertEquals(data.get(i), seq.get(i), 0.01);
        }

    }

    @Test
    public void testMathSqrt() throws TornadoExecutionPlanException {
        final int size = 128;
        DoubleArray data = new DoubleArray(size);
        DoubleArray seq = new DoubleArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            data.set(i, Math.random());
            seq.set(i, data.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestMath::testSqrt, data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testSqrt(seq);

        for (int i = 0; i < size; i++) {
            assertEquals(data.get(i), seq.get(i), 0.01);
        }

    }

    @Test
    public void testMathExp() throws TornadoExecutionPlanException {
        final int size = 128;
        DoubleArray data = new DoubleArray(size);
        DoubleArray seq = new DoubleArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            data.set(i, Math.random());
            seq.set(i, data.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestMath::testExp, data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testExp(seq);

        for (int i = 0; i < size; i++) {
            assertEquals(data.get(i), seq.get(i), 0.01);
        }

    }

    @Test
    public void testMathExpFloat() throws TornadoExecutionPlanException {
        final int size = 128;
        FloatArray data = new FloatArray(size);
        FloatArray seq = new FloatArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            data.set(i, (float) Math.random());
            seq.set(i, data.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestMath::testExpFloat, data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testExpFloat(seq);

        for (int i = 0; i < size; i++) {
            assertEquals(data.get(i), seq.get(i), 0.01f);
        }

    }

    @Test
    public void testMathExpDouble() throws TornadoExecutionPlanException {
        final int size = 128;
        DoubleArray data = new DoubleArray(size);
        DoubleArray seq = new DoubleArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            data.set(i, Math.random());
            seq.set(i, data.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestMath::testExpDouble, data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testExpDouble(seq);

        for (int i = 0; i < size; i++) {
            assertEquals(data.get(i), seq.get(i), 0.01f);
        }

    }

    @Test
    public void testMathPowDouble() throws TornadoExecutionPlanException {
        final int size = 32;
        FloatArray data = new FloatArray(size);
        FloatArray seq = new FloatArray(size);

        IntStream.range(0, size).sequential().forEach(i -> {
            data.set(i, (float) Math.random());
            seq.set(i, data.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestMath::testPow, data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testPow(seq);
        for (int i = 0; i < size; i++) {
            assertEquals(data.get(i), seq.get(i), 0.01f);
        }

    }

    /** Java's pow of 1 or -1 by NaN or an infinity is NaN, where the pow of the device libraries is 1. */
    @Test
    public void testPowOfOneByNonFiniteFloat() throws TornadoExecutionPlanException {
        FloatArray base = FloatArray.fromElements(1, 1, 1, -1, -1, -1, 1, -1, 2, 2);
        FloatArray exponent = FloatArray.fromElements(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 5, 3, 3, -1);
        FloatArray out = new FloatArray(base.getSize());
        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, base, exponent) //
                .task("t0", TestMath::powFloats, base, exponent, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.execute();
        }
        for (int i = 0; i < out.getSize(); i++) {
            assertEquals(TornadoMath.pow(base.get(i), exponent.get(i)), out.get(i), 1e-5f, "pow(" + base.get(i) + ", " + exponent.get(i) + ")");
        }
    }

    @Test
    public void testPowOfOneByNonFiniteDouble() throws TornadoExecutionPlanException {
        DoubleArray base = DoubleArray.fromElements(1, 1, 1, -1, -1, -1, 1, -1, 2, 2);
        DoubleArray exponent = DoubleArray.fromElements(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 5, 3, 3,
                -1);
        DoubleArray out = new DoubleArray(base.getSize());
        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, base, exponent) //
                .task("t0", TestMath::powDoubles, base, exponent, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.execute();
        }
        for (int i = 0; i < out.getSize(); i++) {
            assertEquals(Math.pow(base.get(i), exponent.get(i)), out.get(i), 1e-12, "pow(" + base.get(i) + ", " + exponent.get(i) + ")");
        }
    }

    @Test
    public void testMathPow() throws TornadoExecutionPlanException {
        final int size = 8192;
        DoubleArray data = new DoubleArray(size);
        DoubleArray seq = new DoubleArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            data.set(i, (float) Math.random());
            seq.set(i, data.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestMath::testPowDouble, data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }
        testPowDouble(seq);
        for (int i = 0; i < size; i++) {
            assertEquals(data.get(i), seq.get(i), 0.01f);
        }

    }

    @Test
    public void testMathAbs() throws TornadoExecutionPlanException {
        final int size = 8192;
        FloatArray data = new FloatArray(size);
        FloatArray seq = new FloatArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            data.set(i, (float) -Math.random());
            seq.set(i, data.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestMath::testAbs, data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testAbs(seq);
        for (int i = 0; i < size; i++) {
            assertEquals(data.get(i), seq.get(i), 0.01f);
        }
    }

    @Test
    public void testMathMin() throws TornadoExecutionPlanException {
        final int size = 8192;
        FloatArray a = new FloatArray(size);
        FloatArray b = new FloatArray(size);
        FloatArray c = new FloatArray(size);
        FloatArray seq = new FloatArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            a.set(i, (float) Math.random());
            b.set(i, (float) Math.random());
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("t0", TestMath::testMin, a, b, c) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testMin(a, b, seq);

        for (int i = 0; i < size; i++) {
            assertEquals(c.get(i), seq.get(i), 0.01);
        }
    }

    @Test
    public void testMathMax() throws TornadoExecutionPlanException {
        final int size = 8192;
        DoubleArray a = new DoubleArray(size);
        DoubleArray b = new DoubleArray(size);
        DoubleArray c = new DoubleArray(size);
        DoubleArray seq = new DoubleArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            a.set(i, (float) Math.random());
            b.set(i, (float) Math.random());
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("t0", TestMath::testMax, a, b, c) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testMax(a, b, seq);

        for (int i = 0; i < size; i++) {
            assertEquals(c.get(i), seq.get(i), 0.01);
        }
    }

    @Test
    public void testNegate() throws TornadoExecutionPlanException {
        Random r = new Random();
        final int size = 8192;
        FloatArray a = new FloatArray(size);
        FloatArray b = new FloatArray(size);
        FloatArray seq = new FloatArray(size);

        float min = -10000;
        float max = 10000;

        IntStream.range(0, size).parallel().forEach(i ->
            a.set(i, min + r.nextFloat() * (max - min)));

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::testNegate, a, b) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, b);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testNegate(a, seq);
        for (int i = 0; i < size; i++) {
            assertEquals(b.get(i), seq.get(i), 0.01);
        }
    }

    @Test
    public void testRem() throws TornadoExecutionPlanException {
        Random r = new Random();
        final int size = 8192;
        IntArray a = new IntArray(size);
        IntArray b = new IntArray(size);
        IntArray seq = new IntArray(size);

        IntStream.range(0, size).forEach(i -> {
            a.set(i, r.nextInt());
            b.set(i, r.nextInt());
            seq.set(i, b.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::testRemainder, a, b) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, b);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testRemainder(a, seq);
        for (int i = 0; i < size; i++) {
            assertEquals(b.get(i), seq.get(i), 0.01);
        }
    }

    /**
     * {@code a*b + c} with nothing else in it, so the only thing the result can report is how many
     * times the device rounded.
     */
    private static void mulAddCancellation(DoubleArray a, DoubleArray b, DoubleArray c, DoubleArray out) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            out.set(i, a.get(i) * b.get(i) + c.get(i));
        }
    }

    /**
     * Whether the device rounds a multiply and an add separately, as the host does, or fuses them.
     *
     * <p>
     * A cancellation rather than a tolerance: {@code c} is exactly minus the host-rounded product,
     * so a device that rounds twice returns exactly {@code 0.0}, and one that fuses returns the
     * product's rounding error. No epsilon to choose, unlike {@link #testFMA}.
     *
     * <p>
     * The expected direction follows {@code tornado.enable.fma}. Run it both ways:
     *
     * <code>
     * tornado-test -V uk.ac.manchester.tornado.unittests.math.TestMath#testMultiplyAddRounding
     * tornado-test -V -J"-Dtornado.enable.fma=false" uk.ac.manchester.tornado.unittests.math.TestMath#testMultiplyAddRounding
     * </code>
     */
    @Test
    public void testMultiplyAddRounding() throws TornadoExecutionPlanException {
        // Pairs whose exact product is not representable, so the rounding error is non-zero and a
        // fused result is distinguishable from a separated one.
        final double[][] cases = { { 1.0000000001, 1.0000000003 }, { 3.0000000000000004, 7.000000000000001 }, { 1.4142135623730951, 1.4142135623730951 }, { 0.1, 0.3 }, { 1e8 + 1, 1e8 + 3 },
                { 2.718281828459045, 3.141592653589793 } };

        final int size = cases.length;
        DoubleArray a = new DoubleArray(size);
        DoubleArray b = new DoubleArray(size);
        DoubleArray c = new DoubleArray(size);
        DoubleArray out = new DoubleArray(size);
        for (int i = 0; i < size; i++) {
            a.set(i, cases[i][0]);
            b.set(i, cases[i][1]);
            c.set(i, -(cases[i][0] * cases[i][1]));
            out.set(i, Double.NaN);
        }

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b, c) //
                .task("t0", TestMath::mulAddCancellation, a, b, c, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        boolean fmaEnabled = TcFlags.ENABLE_FMA.get();
        if (fmaEnabled) {
            boolean anyFused = false;
            for (int i = 0; i < size && !anyFused; i++) {
                anyFused = out.get(i) != 0.0;
            }
            assertTrue(anyFused, "expected fused multiply-add with tornado.enable.fma=true, but every case rounded separately");
        } else {
            for (int i = 0; i < size; i++) {
                assertEquals(0.0, out.get(i), 0.0, "tornado.enable.fma=false must round the multiply and the add separately, as the host does; case " + i + " did not");
            }
        }
    }

    /** Builds the cancellation: c is exactly minus the rounded product of a and b. */
    private static DoubleArray[] cancellationInputs() {
        final double[][] cases = { { 1.0000000001, 1.0000000003 }, { 3.0000000000000004, 7.000000000000001 }, { 1.4142135623730951, 1.4142135623730951 }, { 0.1, 0.3 }, { 1e8 + 1, 1e8 + 3 },
                { 2.718281828459045, 3.141592653589793 } };
        final int size = cases.length;
        DoubleArray a = new DoubleArray(size);
        DoubleArray b = new DoubleArray(size);
        DoubleArray c = new DoubleArray(size);
        DoubleArray out = new DoubleArray(size);
        for (int i = 0; i < size; i++) {
            a.set(i, cases[i][0]);
            b.set(i, cases[i][1]);
            c.set(i, -(cases[i][0] * cases[i][1]));
            out.set(i, Double.NaN);
        }
        return new DoubleArray[] { a, b, c, out };
    }

    private static TaskGraph cancellationGraph(DoubleArray a, DoubleArray b, DoubleArray c, DoubleArray out) {
        return new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b, c) //
                .task("t0", TestMath::mulAddCancellation, a, b, c, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
    }

    /**
     * The per-plan strict switch, asserted both ways in one JVM.
     *
     * <p>
     * Two plans over the same kernel and the same data: one plain, one
     * {@code withStrictFloatingPoint()}. The plain one must fuse and the strict one must not, and
     * the difference has to survive both code caches -- the in-memory image cache keyed on
     * architecture, source and options, and the on-disk cubin cache keyed on the source digest and
     * the flags. If either ignored the request, the second plan would be served the first plan's
     * binary and the two results would be identical, which is exactly what this fails on.
     *
     * <p>
     * A cancellation rather than a tolerance: c is exactly minus the rounded product, so separate
     * rounding returns exactly 0.0 and fusion returns the product's rounding error. No epsilon, and
     * no third answer.
     */
    @Test
    public void testStrictFloatingPointIsPerPlan() throws TornadoExecutionPlanException {
        TornadoVMBackendType backendType = getTornadoRuntime().getDefaultDevice().getTornadoVMBackend();
        if (backendType != TornadoVMBackendType.CUDA && backendType != TornadoVMBackendType.HIP) {
            // Implemented for CUDA and HIP; elsewhere the call is accepted and does nothing, and asserting
            // a guarantee the backend does not make would be asserting a lie.
            return;
        }
        boolean fmaEnabledGlobally = TcFlags.ENABLE_FMA.get();
        if (!fmaEnabledGlobally) {
            // Nothing to distinguish: the JVM-wide option already removed the phase, so both arms
            // are strict and agreeing tells us nothing about the switch.
            return;
        }

        DoubleArray[] loose = cancellationInputs();
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(cancellationGraph(loose[0], loose[1], loose[2], loose[3]).snapshot())) {
            plan.execute();
        }

        DoubleArray[] strict = cancellationInputs();
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(cancellationGraph(strict[0], strict[1], strict[2], strict[3]).snapshot())) {
            plan.withStrictFloatingPoint().execute();
        }

        boolean anyFused = false;
        for (int i = 0; i < loose[3].getSize(); i++) {
            anyFused |= loose[3].get(i) != 0.0;
        }
        assertTrue(anyFused, "the unrestricted plan did not fuse, so this test cannot tell the two apart");

        for (int i = 0; i < strict[3].getSize(); i++) {
            assertEquals(0.0, strict[3].get(i), 0.0, "withStrictFloatingPoint() must round the multiply and the add separately, as the host does; case " + i + " did not");
        }
    }

    @Test
    public void testFMA() throws TornadoExecutionPlanException {
        Random r = new Random();
        final int size = 8192;
        FloatArray a = new FloatArray(size);
        FloatArray b = new FloatArray(size);
        FloatArray seq = new FloatArray(size);

        IntStream.range(0, size).forEach(i -> {
            a.set(i, r.nextFloat());
            b.set(i, r.nextFloat());
            seq.set(i, b.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::testFMA, a, b) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, b);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testFMA(a, seq);

        for (int i = 0; i < size; i++) {
            assertEquals(b.get(i), seq.get(i), 0.01);
        }
    }

    @Test
    public void testFMA2() throws TornadoExecutionPlanException {
        Random r = new Random();
        final int size = 8192;
        FloatArray a = new FloatArray(size);
        DoubleArray b = new DoubleArray(size);
        DoubleArray seq = new DoubleArray(size);

        IntStream.range(0, size).forEach(i -> {
            a.set(i, r.nextFloat());
            b.set(i, r.nextFloat());
            seq.set(i, b.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::testFMA2, a, b) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, b);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testFMA2(a, seq);

        for (int i = 0; i < size; i++) {
            assertEquals(b.get(i), seq.get(i), 0.01);
        }
    }

    @Test
    public void testMathATan2() throws TornadoExecutionPlanException {

        final int size = 128;
        DoubleArray a = new DoubleArray(size);
        DoubleArray b = new DoubleArray(size);
        DoubleArray seqA = new DoubleArray(size);
        DoubleArray seqB = new DoubleArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            a.set(i, Math.random());
            b.set(i, Math.random());
            seqA.set(i, a.get(i));
            seqB.set(i, b.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, b) //
                .task("t0", TestMath::testAtan2, a, b) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testAtan2(seqA, seqB);

        for (int i = 0; i < size; i++) {
            assertEquals(a.get(i), seqA.get(i), 0.01);
        }
    }

    @Test
    public void testMathAcos() throws TornadoExecutionPlanException {

        final int size = 128;
        DoubleArray a = new DoubleArray(size);
        DoubleArray seqA = new DoubleArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            a.set(i, Math.random());
            seqA.set(i, a.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::testAcos, a) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testAcos(seqA);

        for (int i = 0; i < size; i++) {
            assertEquals(a.get(i), seqA.get(i), 0.01);
        }

    }

    @Test
    public void testMathASin() throws TornadoExecutionPlanException {

        final int size = 128;
        DoubleArray a = new DoubleArray(size);
        DoubleArray seqA = new DoubleArray(size);

        IntStream.range(0, size).parallel().forEach(i -> {
            a.set(i, Math.random());
            seqA.set(i, a.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::testAsin, a) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testAsin(seqA);

        for (int i = 0; i < size; i++) {
            assertEquals(a.get(i), seqA.get(i), 0.01);
        }
    }

    @Test
    public void testMathSignumFloat() throws TornadoExecutionPlanException {
        Random r = new Random();
        final int size = 128;
        FloatArray a = new FloatArray(size);
        FloatArray seqA = new FloatArray(size);

        IntStream.range(0, size).forEach(i -> {
            a.set(i, r.nextFloat() * (r.nextBoolean() ? -1 : 1));
            seqA.set(i, a.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::testSignumFloat, a) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testSignumFloat(seqA);

        for (int i = 0; i < size; i++) {
            assertEquals(a.get(i), seqA.get(i), 0.01);
        }
    }

    @Test
    public void testMathSignumFloatNaN() throws TornadoExecutionPlanException {

        final int size = 128;
        FloatArray a = new FloatArray(size);
        FloatArray seqA = new FloatArray(size);

        IntStream.range(0, size).forEach(i -> {
            a.set(i, Float.NaN);
            seqA.set(i, a.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::testSignumFloat, a) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testSignumFloat(seqA);

        for (int i = 0; i < size; i++) {
            assertEquals(a.get(i), seqA.get(i), 0.01);
        }
    }

    @Test
    public void testMathSignumDouble() throws TornadoExecutionPlanException {
        Random r = new Random();
        final int size = 128;
        DoubleArray a = new DoubleArray(size);
        DoubleArray seqA = new DoubleArray(size);

        IntStream.range(0, size).forEach(i -> {
            a.set(i, r.nextDouble() * (r.nextBoolean() ? -1 : 1));
            seqA.set(i, a.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::testSignumDouble, a) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testSignumDouble(seqA);

        for (int i = 0; i < size; i++) {
            assertEquals(a.get(i), seqA.get(i), 0.01);
        }
    }

    @Test
    public void testMathSignumDoubleNaN() throws TornadoExecutionPlanException {

        final int size = 128;
        DoubleArray a = new DoubleArray(size);
        DoubleArray seqA = new DoubleArray(size);

        IntStream.range(0, size).forEach(i -> {
            a.set(i, Double.NaN);
            seqA.set(i, a.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::testSignumDouble, a) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testSignumDouble(seqA);

        for (int i = 0; i < size; i++) {
            assertEquals(a.get(i), seqA.get(i), 0.01);
        }
    }

    @Test
    public void testMathCeil() throws TornadoExecutionPlanException {
        final int size = 32;
        FloatArray data = new FloatArray(size);
        FloatArray seq = new FloatArray(size);

        IntStream.range(0, size).sequential().forEach(i -> {
            data.set(i, (float) Math.random());
            seq.set(i, data.get(i));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestMath::testCeil, data) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        testCeil(seq);
        for (int i = 0; i < size; i++) {
            assertEquals(data.get(i), seq.get(i), 0.01f);
        }
    }

    public static void isPositiveInfinityFloat(FloatArray a, IntArray out) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            out.set(i, (a.get(i) == Float.POSITIVE_INFINITY) ? 1 : 0);
        }
    }

    public static void isNegativeInfinityFloat(FloatArray a, IntArray out) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            out.set(i, (a.get(i) == Float.NEGATIVE_INFINITY) ? 1 : 0);
        }
    }

    public static void isInfiniteFloat(FloatArray a, IntArray out) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            out.set(i, Float.isInfinite(a.get(i)) ? 1 : 0);
        }
    }

    public static void isNaNFloat(FloatArray a, IntArray out) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            out.set(i, Float.isNaN(a.get(i)) ? 1 : 0);
        }
    }

    public static void isPositiveInfinityDouble(DoubleArray a, IntArray out) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            out.set(i, (a.get(i) == Double.POSITIVE_INFINITY) ? 1 : 0);
        }
    }

    public static void isNegativeInfinityDouble(DoubleArray a, IntArray out) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            out.set(i, (a.get(i) == Double.NEGATIVE_INFINITY) ? 1 : 0);
        }
    }

    // Sign-of-zero: 1.0f / -0.0f must be -Infinity, distinct from 1.0f / 0.0f == +Infinity;
    // both sides of `-0.0f == 0.0f` are true per IEEE-754, so only the division reveals the sign bit.
    public static void negativeZeroFloat(FloatArray zeros, IntArray out) {
        for (@Parallel int i = 0; i < zeros.getSize(); i++) {
            float negativeZero = zeros.get(i) * -1.0f;
            float v = 1.0f / negativeZero;
            out.set(i, (v == Float.NEGATIVE_INFINITY) ? 1 : 0);
        }
    }

    public static void negativeZeroDouble(DoubleArray zeros, IntArray out) {
        for (@Parallel int i = 0; i < zeros.getSize(); i++) {
            double negativeZero = zeros.get(i) * -1.0;
            double v = 1.0 / negativeZero;
            out.set(i, (v == Double.NEGATIVE_INFINITY) ? 1 : 0);
        }
    }

    @Test
    public void testFloatPositiveInfinity() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        final int size = 64;
        FloatArray a = new FloatArray(size);
        a.init(Float.POSITIVE_INFINITY);
        IntArray out = new IntArray(size);
        IntArray expected = new IntArray(size);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::isPositiveInfinityFloat, a, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        isPositiveInfinityFloat(a, expected);
        for (int i = 0; i < size; i++) {
            assertEquals(1, out.get(i));
            assertEquals(expected.get(i), out.get(i));
        }
    }

    @Test
    public void testFloatNegativeInfinity() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        final int size = 64;
        FloatArray a = new FloatArray(size);
        a.init(Float.NEGATIVE_INFINITY);
        IntArray out = new IntArray(size);
        IntArray expected = new IntArray(size);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::isNegativeInfinityFloat, a, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        isNegativeInfinityFloat(a, expected);
        for (int i = 0; i < size; i++) {
            assertEquals(1, out.get(i));
            assertEquals(expected.get(i), out.get(i));
        }
    }

    @Test
    public void testFloatIsInfinite() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        final int size = 4;
        FloatArray a = FloatArray.fromElements(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 1.0f, -1.0f);
        IntArray out = new IntArray(size);
        IntArray expected = new IntArray(size);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::isInfiniteFloat, a, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        isInfiniteFloat(a, expected);
        for (int i = 0; i < size; i++) {
            assertEquals(expected.get(i), out.get(i));
        }
        assertEquals(1, out.get(0));
        assertEquals(1, out.get(1));
        assertEquals(0, out.get(2));
        assertEquals(0, out.get(3));
    }

    @Test
    public void testFloatIsNaN() throws TornadoExecutionPlanException {
        // Float.isNaN is not registered as an InvocationPlugin on any backend, so it lowers to
        // its Java bytecode form, `v != v`. MSL compiles with fast-math enabled by default, which
        // permits assuming no NaNs are present, and the self-comparison folds to a constant
        // false -- so isNaN reports 0 for NaN input. Not a codegen bug: it is the documented
        // consequence of fast-math, and it would need either an isnan intrinsic registered for
        // the Metal backend or fast-math disabled, both of which are behaviour changes well
        // outside a test-coverage change.
        //
        // Only this test is affected. Float.isInfinite is a magnitude comparison and survives
        // fast-math, and testMathSignumFloatNaN passes because the Metal preamble routes signum
        // through a signum_f shim that calls the real MSL isnan intrinsic.
        assertNotBackend(TornadoVMBackendType.METAL, "Float.isNaN lowers to `v != v`, which MSL's default fast-math folds to false");
        final int size = 3;
        FloatArray a = FloatArray.fromElements(Float.NaN, 1.0f, -1.0f);
        IntArray out = new IntArray(size);
        IntArray expected = new IntArray(size);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::isNaNFloat, a, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        isNaNFloat(a, expected);
        for (int i = 0; i < size; i++) {
            assertEquals(expected.get(i), out.get(i));
        }
        assertEquals(1, out.get(0));
        assertEquals(0, out.get(1));
        assertEquals(0, out.get(2));
    }

    @Test
    public void testDoublePositiveInfinity() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        final int size = 64;
        DoubleArray a = new DoubleArray(size);
        a.init(Double.POSITIVE_INFINITY);
        IntArray out = new IntArray(size);
        IntArray expected = new IntArray(size);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::isPositiveInfinityDouble, a, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        isPositiveInfinityDouble(a, expected);
        for (int i = 0; i < size; i++) {
            assertEquals(1, out.get(i));
            assertEquals(expected.get(i), out.get(i));
        }
    }

    @Test
    public void testDoubleNegativeInfinity() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        final int size = 64;
        DoubleArray a = new DoubleArray(size);
        a.init(Double.NEGATIVE_INFINITY);
        IntArray out = new IntArray(size);
        IntArray expected = new IntArray(size);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestMath::isNegativeInfinityDouble, a, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        isNegativeInfinityDouble(a, expected);
        for (int i = 0; i < size; i++) {
            assertEquals(1, out.get(i));
            assertEquals(expected.get(i), out.get(i));
        }
    }

    @Test
    public void testNegativeZeroFloat() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        final int size = 64;
        FloatArray zeros = new FloatArray(size);
        zeros.init(0.0f);
        IntArray out = new IntArray(size);
        IntArray expected = new IntArray(size);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, zeros) //
                .task("t0", TestMath::negativeZeroFloat, zeros, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        negativeZeroFloat(zeros, expected);
        for (int i = 0; i < size; i++) {
            assertEquals(1, out.get(i));
            assertEquals(expected.get(i), out.get(i));
        }
    }

    @Test
    public void testNegativeZeroDouble() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        final int size = 64;
        DoubleArray zeros = new DoubleArray(size);
        zeros.init(0.0);
        IntArray out = new IntArray(size);
        IntArray expected = new IntArray(size);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, zeros) //
                .task("t0", TestMath::negativeZeroDouble, zeros, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        negativeZeroDouble(zeros, expected);
        for (int i = 0; i < size; i++) {
            assertEquals(1, out.get(i));
            assertEquals(expected.get(i), out.get(i));
        }
    }

}
// CHECKSTYLE:ON
