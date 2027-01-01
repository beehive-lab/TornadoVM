/*
 * Copyright (c) 2020, 2022, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.unittests.reductions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.WorkerGrid2D;
import uk.ac.manchester.tornado.api.WorkerGrid3D;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.annotations.Reduce;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task3;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task4;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task7;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.math.TornadoMath;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.reductions.TestReductionsFloats
 * </code>
 */
public class TestReductionsFloats extends TornadoTestBase {

    private static final int LARGE_SIZE = 65536;
    private static final int PI_SIZE = 32768;
    private static final int SIZE = 8192;
    private static final int SIZE2 = 32;

    private static void conditionalRows(FloatArray input, @Reduce FloatArray output, int mode) {
        if (mode == 1) {
            for (@Parallel int t = 0; t < 2; t++) {
                output.set(t, 0f);
                for (@Parallel int i = 0; i < 4; i++) {
                    output.set(t, output.get(t) + input.get(t * 4 + i));
                }
            }
        } else {
            for (@Parallel int t = 0; t < 2; t++) {
                output.set(t, 1f);
                for (@Parallel int i = 0; i < 4; i++) {
                    output.set(t, output.get(t) * input.get(t * 4 + i));
                }
            }
        }
    }

    @Test
    public void testConditionalRowsRejectLateClassification() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(8);
        for (int i = 0; i < input.getSize(); i++) {
            input.set(i, i + 1);
        }
        for (int mode : new int[] { 1, 0 }) {
            FloatArray output = new FloatArray(2);
            TaskGraph graph = new TaskGraph("conditionalRows" + mode)
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, input)
                    .task("rows", TestReductionsFloats::conditionalRows, input, output, mode)
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, output);
            try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
                var failure = assertThrows(RuntimeException.class, plan::execute);
                assertTrue(failure.getMessage().contains("TC-E3204 row reduction classification changed"), failure.toString());
            }
        }
    }

    private static void sumRowsDirect(FloatArray input, @Reduce FloatArray output) {
        for (@Parallel int t = 0; t < 1024; t++) {
            int base = t * 256;
            output.set(t, 0f);
            for (@Parallel int n = 0; n < 256; n++) {
                output.set(t, output.get(t) + input.get(base + n));
            }
        }
    }

    @Test
    public void testDirectSumRows() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(1024 * 256);
        FloatArray output = new FloatArray(1024);
        TaskGraph graph = new TaskGraph("directSum").transferToDevice(DataTransferMode.EVERY_EXECUTION, input)
                .task("sum", TestReductionsFloats::sumRowsDirect, input, output)
                .transferToHost(DataTransferMode.UNDER_DEMAND, output);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < input.getSize(); i++) {
                    input.set(i, i / 256 + i % 256 + pass);
                }
                plan.execute().transferToHost(output);
                for (int row = 0; row < output.getSize(); row++) {
                    assertEquals(256f * (row + pass) + 32640f, output.get(row));
                }
            }
        }
    }

    private static void sumExpRows(FloatArray input, @Reduce FloatArray output, int width) {
        for (@Parallel int row = 0; row < output.getSize(); row++) {
            output.set(row, 0f);
            for (@Parallel int col = 0; col < width; col++) {
                output.set(row, output.get(row) + TornadoMath.exp(input.get(row * width + col)));
            }
        }
    }

    private static void sumAbsRows(FloatArray input, @Reduce FloatArray output, int width) {
        for (@Parallel int row = 0; row < output.getSize(); row++) {
            output.set(row, 0f);
            for (@Parallel int col = 0; col < width; col++) {
                output.set(row, output.get(row) + TornadoMath.abs(input.get(row * width + col)));
            }
        }
    }

    private static void sumSqrtRows(FloatArray input, @Reduce FloatArray output, int width) {
        for (@Parallel int row = 0; row < output.getSize(); row++) {
            output.set(row, 0f);
            for (@Parallel int col = 0; col < width; col++) {
                output.set(row, output.get(row) + TornadoMath.sqrt(input.get(row * width + col)));
            }
        }
    }

    @Test
    public void testSumExpRows() throws TornadoExecutionPlanException {
        // OpenCL fast math can approximate exp even before the parallel sum.
        checkMathRows(TestReductionsFloats::sumExpRows, -2f, 1e-4f);
    }

    @Test
    public void testSumAbsRows() throws TornadoExecutionPlanException {
        checkMathRows(TestReductionsFloats::sumAbsRows, -2f, 0f);
    }

    @Test
    public void testSumSqrtRows() throws TornadoExecutionPlanException {
        checkMathRows(TestReductionsFloats::sumSqrtRows, 0f, 1e-5f);
    }

    private static void checkMathRows(Task3<FloatArray, FloatArray, Integer> kernel, float offset, float relativeTolerance) throws TornadoExecutionPlanException {
        int rows = 37;
        int width = 257;
        FloatArray input = new FloatArray(rows * width);
        FloatArray output = new FloatArray(rows);
        FloatArray expected = new FloatArray(rows);
        for (int i = 0; i < input.getSize(); i++) {
            input.set(i, offset + (i % 61) / 16f);
        }
        kernel.apply(input, expected, width);
        TaskGraph graph = new TaskGraph("mathRows").transferToDevice(DataTransferMode.EVERY_EXECUTION, input)
                .task("sum", kernel, input, output, width)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.execute();
            for (int row = 0; row < rows; row++) {
                // The device combines partial sums in a different order from the sequential loop.
                assertEquals(expected.get(row), output.get(row), relativeTolerance * expected.get(row), "row " + row);
            }
        }
    }

    private static void directAdd(FloatArray input, @Reduce FloatArray output, float seed, int width) {
        for (@Parallel int t = 0; t < output.getSize(); t++) {
            output.set(t, seed);
            for (@Parallel int n = 0; n < width; n++) {
                output.set(t, output.get(t) + input.get(t * width + n));
            }
        }
    }

    @Test
    public void testDirectRowsAdd() throws TornadoExecutionPlanException {
        checkDirectRows(TestReductionsFloats::directAdd, 3f);
    }

    private static void directMul(FloatArray input, @Reduce FloatArray output, float seed, int width) {
        for (@Parallel int t = 0; t < output.getSize(); t++) {
            output.set(t, seed);
            for (@Parallel int n = 0; n < width; n++) {
                output.set(t, output.get(t) * input.get(t * width + n));
            }
        }
    }

    @Test
    public void testDirectRowsMul() throws TornadoExecutionPlanException {
        checkDirectRows(TestReductionsFloats::directMul, -2f);
    }

    private static void directMax(FloatArray input, @Reduce FloatArray output, float seed, int width) {
        for (@Parallel int t = 0; t < output.getSize(); t++) {
            output.set(t, seed);
            for (@Parallel int n = 0; n < width; n++) {
                output.set(t, TornadoMath.max(output.get(t), input.get(t * width + n)));
            }
        }
    }

    @Test
    public void testDirectRowsMax() throws TornadoExecutionPlanException {
        checkDirectRows(TestReductionsFloats::directMax, -4f);
    }

    private static void directMin(FloatArray input, @Reduce FloatArray output, float seed, int width) {
        for (@Parallel int t = 0; t < output.getSize(); t++) {
            output.set(t, seed);
            for (@Parallel int n = 0; n < width; n++) {
                output.set(t, TornadoMath.min(output.get(t), input.get(t * width + n)));
            }
        }
    }

    @Test
    public void testDirectRowsMin() throws TornadoExecutionPlanException {
        checkDirectRows(TestReductionsFloats::directMin, 4f);
    }

    private static void checkDirectRows(Task4<FloatArray, FloatArray, Float, Integer> kernel, float seed) throws TornadoExecutionPlanException {
        for (int width : new int[] { 3, 257 }) {
            FloatArray input = new FloatArray(37 * width);
            FloatArray output = new FloatArray(37);
            FloatArray expected = new FloatArray(37);
            TaskGraph graph = new TaskGraph("directRows").transferToDevice(DataTransferMode.EVERY_EXECUTION, input)
                    .task("reduce", kernel, input, output, seed, width)
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, output);
            try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
                WorkerGrid1D grid = new WorkerGrid1D(128);
                grid.setLocalWork(64, 1, 1);
                plan.withGridScheduler(new GridScheduler("directRows.reduce", grid));
                for (int pass = 0; pass < 2; pass++) {
                    input.init(1f);
                    for (int row = 0; row < output.getSize(); row++) {
                        input.set(row * width, -row - pass);
                        input.set((row + 1) * width - 1, row + 2 * pass);
                    }
                    if (pass == 1) {
                        setSpecialRows(input, width);
                    }
                    kernel.apply(input, expected, seed, width);
                    plan.execute();
                    for (int row = 0; row < output.getSize(); row++) {
                        assertEquals(Float.floatToIntBits(expected.get(row)), Float.floatToIntBits(output.get(row)), "row " + row + ", width " + width);
                    }
                }
            }
        }
    }

    @Test
    public void testRowGridRejectsInvalidWorkSizes() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(1024 * 256);
        FloatArray output = new FloatArray(1024);
        input.init(1f);
        var graph = new TaskGraph("rowGrid").transferToDevice(DataTransferMode.EVERY_EXECUTION, input)
                .task("rows", TestReductionsFloats::sumRowsDirect, input, output).transferToHost(DataTransferMode.EVERY_EXECUTION, output);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            var grid = new WorkerGrid1D(0);
            grid.setLocalWork(64, 1, 1);
            plan.withGridScheduler(new GridScheduler("rowGrid.rows", grid));
            for (long size : new long[] { 0, -1, 1L + Integer.MAX_VALUE }) {
                grid.setGlobalWork(size, 1, 1);
                assertInvalidRowGrid(plan);
            }
            grid.setGlobalWork(128, 1, 1);
            grid.setLocalWork(Integer.MAX_VALUE, 1, 1);
            var failure = assertThrows(RuntimeException.class, plan::execute);
            assertTrue(failure.getMessage().contains("Invalid local work size"), failure.toString());
            grid.setLocalWork(64, 1, 1);
            plan.execute();
            for (int i = 0; i < output.getSize(); i++) {
                assertEquals(256f, output.get(i));
            }
        }
    }

    @Test
    public void testRowGridsRejectExtraDimensions() throws TornadoExecutionPlanException {
        checkRowGrids(TestReductionsFloats::directAdd, TestReductionsFloats::addRows);
        checkRowGrids(TestReductionsFloats::directMul, TestReductionsFloats::mulRows);
        checkRowGrids(TestReductionsFloats::directMax, TestReductionsFloats::maxRows);
        checkRowGrids(TestReductionsFloats::directMin, TestReductionsFloats::minRows);
    }

    private static void checkRowGrids(Task4<FloatArray, FloatArray, Float, Integer> direct,
            Task7<FloatArray, FloatArray, FloatArray, Float, Integer, Integer, Integer> legacy) throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(37 * 257);
        FloatArray output = new FloatArray(37);
        for (boolean scratch : new boolean[] { false, true }) {
            TaskGraph graph = new TaskGraph("rowGrid").transferToDevice(DataTransferMode.EVERY_EXECUTION, input);
            if (scratch) {
                graph.task("rows", legacy, input, output, new FloatArray(1), 0f, 0, 1, 257);
            } else {
                graph.task("rows", direct, input, output, 0f, 257);
            }
            graph.transferToHost(DataTransferMode.EVERY_EXECUTION, output);
            try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
                var empty = new WorkerGrid1D(0);
                plan.withGridScheduler(new GridScheduler("rowGrid.rows", empty));
                assertInvalidRowGrid(plan);
                var xy = new WorkerGrid2D(128, 4);
                xy.setLocalWork(64, 4, 1);
                plan.withGridScheduler(new GridScheduler("rowGrid.rows", xy));
                assertInvalidRowGrid(plan);
                var xz = new WorkerGrid3D(128, 1, 2);
                xz.setLocalWork(64, 1, 1);
                plan.withGridScheduler(new GridScheduler("rowGrid.rows", xz));
                assertInvalidRowGrid(plan);
            }
        }
    }

    private static void assertInvalidRowGrid(TornadoExecutionPlan plan) {
        var failure = assertThrows(RuntimeException.class, plan::execute);
        assertTrue(failure.getMessage().contains("one-dimensional grid for rowGrid.rows"), failure.toString());
    }

    @Test
    public void testRowReductionAliases() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(1024 * 256);
        FloatArray output = new FloatArray(1024);
        FloatArray scratch = new FloatArray(1);
        for (int variant = 0; variant < 4; variant++) {
            TaskGraph graph = new TaskGraph("aliasRows").transferToDevice(DataTransferMode.EVERY_EXECUTION, input);
            switch (variant) {
                case 0 -> graph.task("reduce", TestReductionsFloats::sumRows, input, output, input);
                case 1 -> graph.task("reduce", TestReductionsFloats::sumRows, input, input, scratch);
                case 2 -> graph.task("reduce", TestReductionsFloats::sumRows, input, output, output);
                case 3 -> graph.task("reduce", TestReductionsFloats::sumRowsDirect, input, input);
            }
            try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
                var failure = assertThrows(RuntimeException.class, plan::execute);
                assertTrue(failure.getMessage().contains("aliases"), failure.toString());
            }
        }
    }

    private static void sumRows(FloatArray input, FloatArray output, @Reduce FloatArray scratch) {
        for (@Parallel int t = 0; t < 1024; t++) {
            int base = t * 256;
            scratch.set(0, 0f);
            for (@Parallel int n = 0; n < 256; n++) {
                scratch.set(0, scratch.get(0) + input.get(base + n));
            }
            output.set(t, scratch.get(0));
        }
    }

    @Test
    public void testRowReduction() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(1024 * 256);
        FloatArray output = new FloatArray(1024);
        FloatArray scratch = new FloatArray(1);
        TaskGraph graph = new TaskGraph("rows")
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input)
                .task("sum", TestReductionsFloats::sumRows, input, output, scratch)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output, scratch);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < input.getSize(); i++) {
                    input.set(i, i / 256 + i % 256 + pass);
                }
                plan.execute();
                assertEquals(256f * (1023 + pass) + 32640f, scratch.get(0), 0f);
                for (int t = 0; t < 1024; t++) {
                    assertEquals(256f * (t + pass) + 32640f, output.get(t), 0f);
                }
            }
        }
    }

    private static void sumWideRows(FloatArray input, FloatArray output, @Reduce FloatArray scratch, float seed) {
        for (@Parallel int t = 0; t < output.getSize(); t++) {
            scratch.set(0, seed);
            for (@Parallel int n = 0; n < 257; n++) {
                scratch.set(0, scratch.get(0) + input.get(t * 257 + n));
            }
            output.set(t, scratch.get(0));
        }
    }

    private static void sumShortRows(FloatArray input, FloatArray output, @Reduce FloatArray scratch) {
        for (@Parallel int t = 0; t < output.getSize(); t++) {
            scratch.set(0, 0f);
            for (@Parallel int n = 0; n < 3; n++) {
                scratch.set(0, scratch.get(0) + input.get(t * 3 + n));
            }
            output.set(t, scratch.get(0));
        }
    }

    @Test
    public void testRowReductionDynamicBound() throws TornadoExecutionPlanException {
        checkWideRows(37, 5f);
    }

    @Test
    public void testRowReductionScalarZeroSeed() throws TornadoExecutionPlanException {
        // A scalar rewrite would fold extra partial slots initialised to 42 into scratch[0].
        checkWideRows(4096, 0f);
    }

    private static void checkWideRows(int rows, float seed) throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(rows * 257);
        FloatArray output = new FloatArray(rows);
        FloatArray scratch = new FloatArray(1);
        scratch.set(0, 42f);
        for (int i = 0; i < input.getSize(); i++) {
            input.set(i, i / 257 + 1);
        }
        TaskGraph graph = new TaskGraph("wideRows")
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input)
                .task("sum", TestReductionsFloats::sumWideRows, input, output, scratch, seed)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output, scratch);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.execute();
            for (int t = 0; t < output.getSize(); t++) {
                assertEquals(seed + 257f * (t + 1), output.get(t), 0f);
            }
            assertEquals(seed + 257f * rows, scratch.get(0), 0f);
        }
    }

    @Test
    public void testRowReductionGridStrideAndSignedZero() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(1024 * 3);
        FloatArray output = new FloatArray(1024);
        FloatArray scratch = new FloatArray(1);
        for (int i = 0; i < input.getSize(); i++) {
            input.set(i, i / 3 + 1);
        }
        TaskGraph graph = new TaskGraph("shortRows")
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input)
                .task("sum", TestReductionsFloats::sumShortRows, input, output, scratch)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output, scratch);
        // Two groups must revisit the shared reduction buffer for 512 rows each.
        WorkerGrid1D grid = new WorkerGrid1D(128);
        grid.setLocalWork(64, 1, 1);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(new GridScheduler("shortRows.sum", grid)).execute();
            for (int t = 0; t < output.getSize(); t++) {
                assertEquals(3f * (t + 1), output.get(t), 0f);
            }
            assertEquals(3072f, scratch.get(0), 0f);
            input.init(-0.0f);
            plan.execute();
            for (int t = 0; t < output.getSize(); t++) {
                assertEquals(0, Float.floatToRawIntBits(output.get(t)));
            }
            assertEquals(0, Float.floatToRawIntBits(scratch.get(0)));
        }
    }

    private static void addRows(FloatArray input, FloatArray output, @Reduce FloatArray scratch, float seed, int start, int step, int width) {
        for (@Parallel int t = start; t < output.getSize(); t += step) {
            scratch.set(start, seed);
            for (@Parallel int n = start; n < width; n += step) {
                scratch.set(0, scratch.get(0) + input.get(t * width + n));
            }
            output.set(t, scratch.get(0));
        }
    }

    private static void mulRows(FloatArray input, FloatArray output, @Reduce FloatArray scratch, float seed, int start, int step, int width) {
        for (@Parallel int t = start; t < output.getSize(); t += step) {
            scratch.set(start, seed);
            for (@Parallel int n = start; n < width; n += step) {
                scratch.set(0, scratch.get(0) * input.get(t * width + n));
            }
            output.set(t, scratch.get(0));
        }
    }

    private static void maxRows(FloatArray input, FloatArray output, @Reduce FloatArray scratch, float seed, int start, int step, int width) {
        for (@Parallel int t = start; t < output.getSize(); t += step) {
            scratch.set(start, seed);
            for (@Parallel int n = start; n < width; n += step) {
                scratch.set(0, TornadoMath.max(scratch.get(0), input.get(t * width + n)));
            }
            output.set(t, scratch.get(0));
        }
    }

    private static void minRows(FloatArray input, FloatArray output, @Reduce FloatArray scratch, float seed, int start, int step, int width) {
        for (@Parallel int t = start; t < output.getSize(); t += step) {
            scratch.set(start, seed);
            for (@Parallel int n = start; n < width; n += step) {
                scratch.set(0, TornadoMath.min(scratch.get(0), input.get(t * width + n)));
            }
            output.set(t, scratch.get(0));
        }
    }

    private static void checkShortRows(Task7<FloatArray, FloatArray, FloatArray, Float, Integer, Integer, Integer> kernel, float seed, float sign) throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(37 * 3);
        FloatArray output = new FloatArray(37);
        FloatArray scratch = new FloatArray(1);
        FloatArray expected = new FloatArray(37);
        FloatArray expectedScratch = new FloatArray(1);
        for (int t = 0; t < output.getSize(); t++) {
            input.set(3 * t, sign * (t + 3));
            input.set(3 * t + 1, sign * (t + 1));
            input.set(3 * t + 2, sign * (t + 2));
        }
        kernel.apply(input, expected, expectedScratch, seed, 0, 1, 3);
        scratch.set(0, 42f);
        TaskGraph graph = new TaskGraph("seededRows")
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input)
                .task("reduce", kernel, input, output, scratch, seed, 0, 1, 3)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output, scratch);
        WorkerGrid1D grid = new WorkerGrid1D(128);
        grid.setLocalWork(64, 1, 1);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(new GridScheduler("seededRows.reduce", grid)).execute();
            for (int t = 0; t < output.getSize(); t++) {
                assertEquals(expected.get(t), output.get(t), 0f, "row " + t);
            }
            assertEquals(expectedScratch.get(0), scratch.get(0), 0f);
        }
    }

    @Test
    public void testRowReductionMul() throws TornadoExecutionPlanException {
        checkShortRows(TestReductionsFloats::mulRows, 2f, -1f);
    }

    @Test
    public void testRowReductionMax() throws TornadoExecutionPlanException {
        checkShortRows(TestReductionsFloats::maxRows, -20f, -1f);
    }

    @Test
    public void testRowReductionMin() throws TornadoExecutionPlanException {
        checkShortRows(TestReductionsFloats::minRows, 20f, 1f);
    }

    private static void checkParametricRows(Task7<FloatArray, FloatArray, FloatArray, Float, Integer, Integer, Integer> kernel, float seed, float initialScratch, int rows, int width)
            throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(rows * width);
        FloatArray output = new FloatArray(rows);
        FloatArray scratch = new FloatArray(1);
        FloatArray expected = new FloatArray(rows);
        FloatArray expectedScratch = new FloatArray(1);
        // An erroneous scalar fold combines the last row with copies of this value.
        scratch.set(0, initialScratch);
        TaskGraph graph = new TaskGraph("paramRows")
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input)
                .task("reduce", kernel, input, output, scratch, seed, 0, 1, width)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output, scratch);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            if (width > 64) {
                WorkerGrid1D grid = new WorkerGrid1D(128);
                grid.setLocalWork(64, 1, 1);
                plan.withGridScheduler(new GridScheduler("paramRows.reduce", grid));
            }
            for (int pass = 0; pass < 2; pass++) {
                // Keep products and sums exactly representable even when the tree reorders them.
                input.init(1f);
                for (int row = 0; row < rows; row++) {
                    int base = row * width;
                    input.set(base, pass == 0 ? 2f : -2f);
                    input.set(base + 1, 2f);
                    input.set(base + width - 1, pass == 0 ? 2f : row % 7 + 3f);
                }
                if (pass == 1) {
                    setSpecialRows(input, width);
                }
                kernel.apply(input, expected, expectedScratch, seed, 0, 1, width);
                plan.execute();
                for (int row = 0; row < rows; row++) {
                    // Canonicalise NaNs but distinguish positive and negative zero.
                    assertEquals(Float.floatToIntBits(expected.get(row)), Float.floatToIntBits(output.get(row)), "pass " + pass + ", row " + row);
                }
                assertEquals(Float.floatToIntBits(expectedScratch.get(0)), Float.floatToIntBits(scratch.get(0)), "scratch, pass " + pass);
            }
        }
    }

    private static void setSpecialRows(FloatArray input, int width) {
        input.set(0, Float.NaN);
        input.set(width + 1, Float.NaN);
        input.set(3 * width - 1, Float.NaN);
        input.set(3 * width, Float.POSITIVE_INFINITY);
        input.set(4 * width, Float.NEGATIVE_INFINITY);
        input.set(5 * width, Float.POSITIVE_INFINITY);
        input.set(5 * width + 1, Float.NEGATIVE_INFINITY);
        for (int i = 0; i < width; i++) {
            input.set(6 * width + i, -0.0f);
            input.set(7 * width + i, i == 0 ? 0.0f : -0.0f);
            input.set(8 * width + i, i == 0 ? -0.0f : 0.0f);
        }
    }

    @Test
    public void testParametricRowsAdd() throws TornadoExecutionPlanException {
        checkParametricRows(TestReductionsFloats::addRows, 0f, 42f, 4096, 3);
        checkParametricRows(TestReductionsFloats::addRows, 0f, 42f, 37, 257);
    }

    @Test
    public void testParametricRowsMul() throws TornadoExecutionPlanException {
        checkParametricRows(TestReductionsFloats::mulRows, 1f, 42f, 4096, 3);
        checkParametricRows(TestReductionsFloats::mulRows, 2f, 42f, 37, 257);
    }

    @Test
    public void testParametricRowsMax() throws TornadoExecutionPlanException {
        checkParametricRows(TestReductionsFloats::maxRows, -20f, 42f, 4096, 3);
        checkParametricRows(TestReductionsFloats::maxRows, -20f, 42f, 37, 257);
    }

    @Test
    public void testParametricRowsMin() throws TornadoExecutionPlanException {
        checkParametricRows(TestReductionsFloats::minRows, 20f, -42f, 4096, 3);
        checkParametricRows(TestReductionsFloats::minRows, 20f, -42f, 37, 257);
    }

    @Test
    public void testRowsThenScalarReduction() throws TornadoExecutionPlanException {
        checkMixedReductions(true);
    }

    @Test
    public void testScalarReductionThenRows() throws TornadoExecutionPlanException {
        checkMixedReductions(false);
    }

    private static void checkMixedReductions(boolean rowsFirst) throws TornadoExecutionPlanException {
        FloatArray output = new FloatArray(4096);
        FloatArray input = new FloatArray(output.getSize() * 3);
        FloatArray scratch = new FloatArray(1);
        FloatArray total = new FloatArray(1);
        scratch.init(42f);
        TaskGraph graph = new TaskGraph(rowsFirst ? "rowsFirst" : "scalarFirst")
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input);
        if (rowsFirst) {
            graph.task("rows", TestReductionsFloats::sumShortRows, input, output, scratch)
                    .task("sum", TestReductionsFloats::reductionAddFloats, output, total);
        } else {
            graph.task("sum", TestReductionsFloats::reductionAddFloats, input, total)
                    .task("rows", TestReductionsFloats::sumShortRows, input, output, scratch);
        }
        graph.transferToHost(DataTransferMode.EVERY_EXECUTION, output, scratch, total);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            for (int pass = 1; pass <= 2; pass++) {
                input.init(pass);
                plan.execute();
                for (int row = 0; row < output.getSize(); row++) {
                    assertEquals(3f * pass, output.get(row), 0f, "row " + row);
                }
                assertEquals(3f * pass, scratch.get(0), 0f);
                assertEquals((float) input.getSize() * pass, total.get(0), 0f);
            }
        }
    }

    private static void reductionAddFloats(FloatArray input, @Reduce FloatArray result) {
        result.set(0, 0.0f);
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            result.set(0, result.get(0) + input.get(i));
        }
    }

    @Test
    public void testSumFloats() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(SIZE);
        FloatArray result = new FloatArray(1);
        final int neutral = 0;
        result.init(neutral);

        Random r = new Random();
        IntStream.range(0, input.getSize()).sequential().forEach(i ->
            input.set(i, r.nextFloat()));

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestReductionsFloats::reductionAddFloats, input, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        FloatArray sequential = new FloatArray(1);
        reductionAddFloats(input, sequential);

        // Check result
        assertEquals(sequential.get(0), result.get(0), 0.1f);
    }

    private static void reductionAddFloatsConstant(FloatArray input, @Reduce FloatArray result) {
        result.set(0, 0.0f);
        for (@Parallel int i = 0; i < SIZE; i++) {
            result.set(0, result.get(0) + input.get(i));
        }
    }

    @Test
    public void testSumFloatsConstant() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(SIZE);
        FloatArray result = new FloatArray(1);
        final int neutral = 0;
        result.init(neutral);

        Random r = new Random();
        IntStream.range(0, input.getSize()).sequential().forEach(i ->
            input.set(i, r.nextFloat()));

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestReductionsFloats::reductionAddFloatsConstant, input, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        FloatArray sequential = new FloatArray(1);
        reductionAddFloatsConstant(input, sequential);

        // Check result
        assertEquals(sequential.get(0), result.get(0), 0.1f);
    }

    private static void reductionAddFloatsLarge(FloatArray input, @Reduce FloatArray result) {
        result.set(0, 0.0f);
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            result.set(0, result.get(0) + input.get(i));
        }
    }

    @Test
    public void testSumFloatsLarge() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(LARGE_SIZE);
        FloatArray result = new FloatArray(1024);
        final int neutral = 0;
        result.init(neutral);

        Random r = new Random();
        IntStream.range(0, input.getSize()).sequential().forEach(i ->
            input.set(i, r.nextFloat()));

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestReductionsFloats::reductionAddFloatsLarge, input, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        FloatArray sequential = new FloatArray(1);
        reductionAddFloatsLarge(input, sequential);

        // Check result
        assertEquals(sequential.get(0), result.get(0), 1.f);
    }

    private static void reductionAddFloats2(FloatArray input, @Reduce FloatArray result) {
        float error = 2f;
        result.set(0, 0.0f);
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            float v = (error * input.get(i));
            result.set(0, result.get(0) + v);
        }
    }

    private static void reductionAddFloats3(FloatArray input, @Reduce FloatArray result) {
        float error = 2f;
        result.set(0, 0.0f);
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            float v = (error * input.get(i));
            result.set(0, result.get(0) + v);
        }
    }

    private static void reductionAddFloats4(FloatArray inputA, FloatArray inputB, @Reduce FloatArray result) {
        float error = 2f;
        result.set(0, 0.0f);
        for (@Parallel int i = 0; i < inputA.getSize(); i++) {
            result.set(0, result.get(0) + (error * (inputA.get(i) + inputB.get(i))));
        }
    }

    @Test
    public void testSumFloats2() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(SIZE);
        FloatArray result = new FloatArray(1);

        Random r = new Random();
        IntStream.range(0, SIZE).sequential().forEach(i ->
            input.set(i, r.nextFloat()));

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestReductionsFloats::reductionAddFloats3, input, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        FloatArray sequential = new FloatArray(1);
        reductionAddFloats3(input, sequential);

        // Check result
        assertEquals(sequential.get(0), result.get(0), 0.1f);
    }

    @Test
    public void testSumFloats3() throws TornadoExecutionPlanException {
        FloatArray inputA = new FloatArray(SIZE);
        FloatArray inputB = new FloatArray(SIZE);
        FloatArray result = new FloatArray(1);

        Random r = new Random();
        IntStream.range(0, SIZE).sequential().forEach(i -> {
            inputA.set(i, r.nextFloat());
            inputB.set(i, r.nextFloat());
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, inputA, inputB) //
                .task("t0", TestReductionsFloats::reductionAddFloats4, inputA, inputB, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        FloatArray sequential = new FloatArray(1);
        reductionAddFloats4(inputA, inputB, sequential);

        // Check result
        assertEquals(sequential.get(0), result.get(0), 0.1f);
    }

    private static void multiplyFloats(FloatArray input, @Reduce FloatArray result) {
        result.set(0, 1.0f);
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            result.set(0, result.get(0) * input.get(i));
        }
    }

    private static void computeSum(final FloatArray values, @Reduce FloatArray result) {
        result.set(0, 0.0f);
        for (@Parallel int i = 0; i < values.getSize(); i++) {
            result.set(0, result.get(0) + values.get(i));
        }
    }

    private static void computeAvg(final int length, FloatArray result) {
        result.set(0, result.get(0) / length);
    }

    @Test
    public void testComputeAverage() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(SIZE);
        FloatArray result = new FloatArray(1);

        Random r = new Random();
        IntStream.range(0, SIZE).sequential().forEach(i ->
            input.set(i, r.nextFloat()));

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("tSum", TestReductionsFloats::computeSum, input, result) //
                .task("tAverage", TestReductionsFloats::computeAvg, input.getSize(), result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        FloatArray sequential = new FloatArray(1);
        computeSum(input, sequential);
        computeAvg(input.getSize(), sequential);

        // Check result
        assertEquals(sequential.get(0), result.get(0), 0.01f);
    }

    @Test
    public void testMultFloats() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(SIZE);
        FloatArray result = new FloatArray(1);
        final int neutral = 1;
        result.init(neutral);

        Random r = new Random();
        IntStream.range(0, SIZE).sequential().forEach(i ->
            input.set(i, 1.0f));

        input.set(10, r.nextFloat());
        input.set(12, r.nextFloat());

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestReductionsFloats::multiplyFloats, input, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        FloatArray sequential = new FloatArray(1);
        sequential.init(1.0f);
        multiplyFloats(input, sequential);

        // Check result
        assertEquals(sequential.get(0), result.get(0), 0.1f);
    }

    private static void reductionAddFloatsConditionally(FloatArray input, @Reduce FloatArray result) {
        result.set(0, 0.0f);
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            float v = 0.0f;
            if (input.get(0) == -1) {
                v = 1.0f;
            }
            result.set(0, result.get(0) + v);
        }
    }

    // This is currently not supported
    @Disabled
    public void testSumFloatsCondition() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(SIZE2);
        FloatArray result = new FloatArray(1);

        Random r = new Random();
        IntStream.range(0, SIZE2).sequential().forEach(i ->
            input.set(i, r.nextFloat()));

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestReductionsFloats::reductionAddFloatsConditionally, input, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        FloatArray sequential = new FloatArray(1);
        reductionAddFloatsConditionally(input, sequential);

        // Check result
        assertEquals(sequential.get(0), result.get(0), 0.01f);
    }

    private static void computePi(FloatArray input, @Reduce FloatArray result) {
        result.set(0, 0.0f);
        for (@Parallel int i = 1; i < input.getSize(); i++) {
            float value = input.get(i) + (float) (TornadoMath.pow(-1, i + 1) / (2 * i - 1));
            result.set(0, result.get(0) + value);
        }
    }

    @Test
    public void testComputePi() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(PI_SIZE);
        FloatArray result = new FloatArray(1);

        IntStream.range(0, PI_SIZE).sequential().forEach(i ->
            input.set(i, 0));

        result.init(0.0f);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, input) //
                .task("t0", TestReductionsFloats::computePi, input, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        final float piValue = result.get(0) * 4;

        assertEquals(3.14, piValue, 0.01f);
    }

    private static void maxReductionAnnotation(FloatArray input, @Reduce FloatArray result) {
        result.set(0, 0.0f);
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            result.set(0, TornadoMath.max(result.get(0), input.get(i)));
        }
    }

    @Test
    public void testMaxReduction() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(SIZE);
        FloatArray result = new FloatArray(1);
        IntStream.range(0, SIZE).forEach(idx ->
            input.set(idx, idx));

        result.init(Float.MIN_VALUE);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestReductionsFloats::maxReductionAnnotation, input, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        FloatArray sequential = new FloatArray(1);
        sequential.init(Float.MIN_VALUE);

        maxReductionAnnotation(input, sequential);

        assertEquals(sequential.get(0), result.get(0), 0.01f);
    }

    private static void maxReductionAnnotation2(FloatArray input, @Reduce FloatArray result) {
        result.set(0, 0.0f);
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            result.set(0, TornadoMath.max(result.get(0), input.get(i) * 100));
        }
    }

    @Test
    public void testMaxReduction2() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(SIZE);
        FloatArray result = new FloatArray(1);
        IntStream.range(0, SIZE).forEach(idx ->
            input.set(idx, idx));

        result.init(Float.MIN_VALUE);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestReductionsFloats::maxReductionAnnotation2, input, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        FloatArray sequential = new FloatArray(1);
        sequential.init(Float.MIN_VALUE);

        maxReductionAnnotation2(input, sequential);

        assertEquals(sequential.get(0), result.get(0), 0.01f);
    }

    private static void minReductionAnnotation(FloatArray input, @Reduce FloatArray result, float neutral) {
        result.set(0, neutral);
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            result.set(0, TornadoMath.min(result.get(0), input.get(i)));
        }
    }

    @Test
    public void testMinReduction() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(SIZE);
        FloatArray result = new FloatArray(1);

        IntStream.range(0, SIZE).parallel().forEach(idx ->
            input.set(idx, idx));

        result.init(Float.MAX_VALUE);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestReductionsFloats::minReductionAnnotation, input, result, Float.MAX_VALUE) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        FloatArray sequential = new FloatArray(1);
        minReductionAnnotation(input, sequential, Float.MAX_VALUE);

        assertEquals(sequential.get(0), result.get(0), 0.01f);
    }

    private static void minReductionAnnotation2(FloatArray input, @Reduce FloatArray result, float neutral) {
        result.set(0, neutral);
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            result.set(0, TornadoMath.min(result.get(0), input.get(i) * 50));
        }
    }

    @Test
    public void testMinReduction2() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(SIZE);
        FloatArray result = new FloatArray(1);

        IntStream.range(0, SIZE).parallel().forEach(idx ->
            input.set(idx, 100));

        result.init(Float.MAX_VALUE);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestReductionsFloats::minReductionAnnotation2, input, result, Float.MAX_VALUE)//
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        FloatArray sequential = new FloatArray(1);
        minReductionAnnotation2(input, sequential, Float.MAX_VALUE);

        assertEquals(sequential.get(0), result.get(0), 0.01f);
    }

    public static float f(float x) {
        return (1 / ((x + 1) * TornadoMath.sqrt(x * TornadoMath.exp(x))));
    }

    public static void integrationTornado(FloatArray input, @Reduce FloatArray sum, final float a, final float b) {
        final int size = input.getSize();
        sum.set(0, 0.0f);
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            float value = f(a + (((i + 1)) * ((b - a) / size)));
            sum.set(0, sum.get(0) + (input.get(i) + value));
        }
    }

    @Test
    public void testIntegrate() throws TornadoExecutionPlanException {
        int size = 8192;
        FloatArray input = new FloatArray(size);
        FloatArray result = new FloatArray(1);
        FloatArray resultSeq = new FloatArray(1);
        result.init(0.0f);

        final float a = -1;
        final float b = 1;

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input)//
                .task("t0", TestReductionsFloats::integrationTornado, input, result, a, b) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);

        IntStream.range(0, size).sequential().forEach(idx ->
            input.set(idx, 0));

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            // We run for 10 times
            for (int i = 0; i < 10; i++) {
                executionPlan.execute();
            }
        }
        integrationTornado(input, resultSeq, a, b);

        float finalValueTornado = ((b - a) / size) * result.get(0);
        float finalValueSeq = ((b - a) / size) * resultSeq.get(0);

        assertEquals(finalValueSeq, finalValueTornado, 0.01f);
    }

    private static void reductionAddSignedZeros(FloatArray input, @Reduce FloatArray result) {
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            result.set(0, result.get(0) + input.get(i));
        }
    }

    /**
     * A sum of -0.0 values is -0.0 in Java. Lanes with no element (padding, the tail of the last group)
     * must add an element that leaves -0.0 unchanged: -0.0, not +0.0 (-0.0 + +0.0 is +0.0).
     */
    @Test
    public void testSumFloatsSignedZero() throws TornadoExecutionPlanException {
        // Not a multiple of any work-group size: the last group has idle lanes.
        FloatArray input = new FloatArray(1000);
        input.init(-0.0f);
        FloatArray result = new FloatArray(1);
        result.init(-0.0f);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestReductionsFloats::reductionAddSignedZeros, input, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.execute();
        }

        FloatArray sequential = new FloatArray(1);
        sequential.init(-0.0f);
        reductionAddSignedZeros(input, sequential);

        assertEquals(Float.floatToRawIntBits(sequential.get(0)), Float.floatToRawIntBits(result.get(0)));
    }

}
