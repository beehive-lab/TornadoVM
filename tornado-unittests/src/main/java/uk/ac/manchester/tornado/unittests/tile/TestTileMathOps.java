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
package uk.ac.manchester.tornado.unittests.tile;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.tile.DType;
import uk.ac.manchester.tornado.api.tile.PartitionView;
import uk.ac.manchester.tornado.api.tile.Tile;
import uk.ac.manchester.tornado.api.tile.TileContext;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * The scalar math, predicate and bitwise operations added to close the remaining parity gaps
 * against CUDA Tile's builtin set.
 *
 * <p>
 * Each of these is a single registration over machinery that already existed, so what the tests
 * are really checking is that each one lowers to the right {@code ct::} spelling and computes
 * what its name says. Two are not plain function calls and are worth singling out: predicate
 * negation is {@code !mask} and bitwise complement is {@code ~tile}, prefix operators rather
 * than named functions, and the statement emits them as such.
 * </p>
 *
 * <pre>
 * tornado-test -V uk.ac.manchester.tornado.unittests.tile.TestTileMathOps
 * </pre>
 */
public class TestTileMathOps extends TornadoTestBase {

    private static final int WIDTH = 64;

    @BeforeEach
    public void tileMustBeAvailable() {
        TileSupport.requireTileSupport();
    }

    /** The unary additions: ceil, tan, sinh, cosh. */
    public static void unaryMath(TileContext tc, FloatArray in, FloatArray ceil, FloatArray tan, FloatArray sinh, FloatArray cosh, int rows) {
        PartitionView iv = tc.partition(tc.view(in, rows, WIDTH), 1, WIDTH);
        PartitionView cv = tc.partition(tc.view(ceil, rows, WIDTH), 1, WIDTH);
        PartitionView tv = tc.partition(tc.view(tan, rows, WIDTH), 1, WIDTH);
        PartitionView sv = tc.partition(tc.view(sinh, rows, WIDTH), 1, WIDTH);
        PartitionView hv = tc.partition(tc.view(cosh, rows, WIDTH), 1, WIDTH);

        int row = tc.bidX();
        Tile x = iv.load(row, 0);
        cv.store(tc.ceil(x), row, 0);
        tv.store(tc.tan(x), row, 0);
        sv.store(tc.sinh(x), row, 0);
        hv.store(tc.cosh(x), row, 0);
    }

    /** The binary additions: atan2, pow. */
    public static void binaryMath(TileContext tc, FloatArray a, FloatArray b, FloatArray atan2, FloatArray power, int rows) {
        PartitionView av = tc.partition(tc.view(a, rows, WIDTH), 1, WIDTH);
        PartitionView bv = tc.partition(tc.view(b, rows, WIDTH), 1, WIDTH);
        PartitionView atanView = tc.partition(tc.view(atan2, rows, WIDTH), 1, WIDTH);
        PartitionView powerView = tc.partition(tc.view(power, rows, WIDTH), 1, WIDTH);

        int row = tc.bidX();
        Tile x = av.load(row, 0);
        Tile y = bv.load(row, 0);
        atanView.store(tc.atan2(x, y), row, 0);
        powerView.store(tc.pow(x, y), row, 0);
    }

    /**
     * The predicate additions: {@code isNaN}, {@code isInfinite}, {@code logicalNot}, and the
     * reductions {@code allOf} / {@code anyOf}. Each result is encoded as 1 or 0 by selecting
     * between two tiles, since a predicate tile has no storage form.
     */
    public static void predicates(TileContext tc, FloatArray in, FloatArray notPositive, FloatArray special, IntArray anyPositive, IntArray allPositive, int rows) {
        PartitionView iv = tc.partition(tc.view(in, rows, WIDTH), 1, WIDTH);
        PartitionView nv = tc.partition(tc.view(notPositive, rows, WIDTH), 1, WIDTH);
        PartitionView sv = tc.partition(tc.view(special, rows, WIDTH), 1, WIDTH);
        PartitionView anyView = tc.partition(tc.view(anyPositive, rows, 1), 1, 1);
        PartitionView allView = tc.partition(tc.view(allPositive, rows, 1), 1, 1);

        int row = tc.bidX();
        Tile x = iv.load(row, 0);
        Tile ones = tc.ones(DType.F32, 1, WIDTH);
        Tile zeros = tc.zeros(DType.F32, 1, WIDTH);
        Tile oneInt = tc.ones(DType.S32, 1, 1);
        Tile zeroInt = tc.zeros(DType.S32, 1, 1);

        Tile positive = tc.greaterThan(x, 0.0);
        nv.store(tc.select(tc.logicalNot(positive), ones, zeros), row, 0);
        // Neither NaN nor infinite for ordinary inputs, so this stores zero everywhere.
        sv.store(tc.select(tc.logicalOr(tc.isNaN(x), tc.isInfinite(x)), ones, zeros), row, 0);
        anyView.store(tc.select(tc.anyOf(positive, 1), oneInt, zeroInt), row, 0);
        allView.store(tc.select(tc.allOf(positive, 1), oneInt, zeroInt), row, 0);
    }

    /** The bitwise additions, elementwise and as reductions. */
    public static void bitwise(TileContext tc, IntArray in, IntArray and, IntArray or, IntArray xor, IntArray not, IntArray reduced, int rows) {
        PartitionView iv = tc.partition(tc.view(in, rows, WIDTH), 1, WIDTH);
        PartitionView andView = tc.partition(tc.view(and, rows, WIDTH), 1, WIDTH);
        PartitionView orView = tc.partition(tc.view(or, rows, WIDTH), 1, WIDTH);
        PartitionView xorView = tc.partition(tc.view(xor, rows, WIDTH), 1, WIDTH);
        PartitionView notView = tc.partition(tc.view(not, rows, WIDTH), 1, WIDTH);
        PartitionView reducedView = tc.partition(tc.view(reduced, rows, 1), 1, 1);

        int row = tc.bidX();
        Tile x = iv.load(row, 0);
        Tile mask = tc.full(DType.S32, 0x0F0F, 1, WIDTH);
        andView.store(tc.bitwiseAnd(x, mask), row, 0);
        orView.store(tc.bitwiseOr(x, mask), row, 0);
        xorView.store(tc.bitwiseXor(x, mask), row, 0);
        notView.store(tc.bitwiseNot(x), row, 0);
        reducedView.store(tc.reduceBitXor(x, 1), row, 0);
    }

    /** Shifts, the inclusive scans, a bitcast and a concatenation. */
    public static void scansAndBits(TileContext tc, IntArray in, IntArray shifted, FloatArray values, FloatArray prefix, FloatArray products, IntArray exponent, IntArray joined,
            int rows) {
        PartitionView iv = tc.partition(tc.view(in, rows, WIDTH), 1, WIDTH);
        PartitionView sv = tc.partition(tc.view(shifted, rows, WIDTH), 1, WIDTH);
        PartitionView vv = tc.partition(tc.view(values, rows, WIDTH), 1, WIDTH);
        PartitionView pv = tc.partition(tc.view(prefix, rows, WIDTH), 1, WIDTH);
        PartitionView productView = tc.partition(tc.view(products, rows, WIDTH), 1, WIDTH);
        PartitionView ev = tc.partition(tc.view(exponent, rows, WIDTH), 1, WIDTH);
        PartitionView jv = tc.partition(tc.view(joined, rows, 2 * WIDTH), 1, 2 * WIDTH);

        int row = tc.bidX();
        Tile integers = iv.load(row, 0);
        Tile three = tc.full(DType.S32, 3, 1, WIDTH);
        sv.store(tc.shiftRight(tc.shiftLeft(integers, three), three), row, 0);

        Tile x = vv.load(row, 0);
        pv.store(tc.prefixSum(x, 1), row, 0);
        productView.store(tc.prefixProduct(x, 1), row, 0);

        // The raw bits of a float, which is how a sign or an exponent is reached.
        ev.store(tc.bitcast(x, DType.S32), row, 0);

        jv.store(tc.concat(integers, tc.add(integers, three), 1), row, 0);
    }

    /**
     * An atomic store from one block and an atomic load from the next. Both stages are in one
     * kernel over a row each, so this checks the spelling and the round trip rather than
     * inter-block visibility, which the ordering of two tile tasks would be needed to test.
     */
    public static void atomicAccess(TileContext tc, FloatArray in, FloatArray out, int rows) {
        PartitionView iv = tc.partition(tc.view(in, rows, WIDTH), 1, WIDTH);
        PartitionView ov = tc.partition(tc.view(out, rows, WIDTH), 1, WIDTH);
        int row = tc.bidX();
        ov.atomicStore(tc.scale(iv.atomicLoad(row, 0), 2.0), row, 0);
    }

    /** Maximum and minimum of two tiles, of a tile and a scalar, and along an axis. */
    public static void maximaOfNaN(TileContext tc, FloatArray a, FloatArray b, FloatArray out, int rows) {
        PartitionView av = tc.partition(tc.view(a, rows, WIDTH), 1, WIDTH);
        PartitionView bv = tc.partition(tc.view(b, rows, WIDTH), 1, WIDTH);
        PartitionView ov = tc.partition(tc.view(out, 6 * rows, WIDTH), 1, WIDTH);
        int row = tc.bidX();
        Tile x = av.load(row, 0);
        Tile y = bv.load(row, 0);
        ov.store(tc.maximum(x, y), 6 * row, 0);
        ov.store(tc.minimum(x, y), 6 * row + 1, 0);
        ov.store(tc.maximum(x, 0.5), 6 * row + 2, 0);
        ov.store(tc.minimum(x, 0.5), 6 * row + 3, 0);
        ov.store(tc.broadcast(tc.max(x, 1), 1, WIDTH), 6 * row + 4, 0);
        ov.store(tc.broadcast(tc.min(x, 1), 1, WIDTH), 6 * row + 5, 0);
    }

    /** Integer operations whose Java meaning differs from the CUDA Tile default, or that ct:: lacks for the type. */
    public static void javaIntegers(TileContext tc, IntArray a, IntArray b, IntArray out, FloatArray indices, int rows) {
        PartitionView av = tc.partition(tc.view(a, rows, WIDTH), 1, WIDTH);
        PartitionView bv = tc.partition(tc.view(b, rows, WIDTH), 1, WIDTH);
        PartitionView ov = tc.partition(tc.view(out, 7 * rows, WIDTH), 1, WIDTH);
        PartitionView iv = tc.partition(tc.view(indices, rows, WIDTH), 1, WIDTH);
        int row = tc.bidX();
        Tile x = av.load(row, 0);
        Tile y = bv.load(row, 0);
        ov.store(tc.shiftLeft(x, y), 7 * row, 0);
        ov.store(tc.shiftRight(x, y), 7 * row + 1, 0);
        ov.store(tc.fma(x, y, x), 7 * row + 2, 0);
        // A square, an absolute value and x - 2 against x: a compiler that assumes no overflow decides each of these.
        ov.store(tc.shiftRight(tc.mul(x, x), tc.full(DType.S32, 3, 1, WIDTH)), 7 * row + 3, 0);
        ov.store(tc.shiftRight(tc.abs(x), tc.full(DType.S32, 1, 1, WIDTH)), 7 * row + 4, 0);
        ov.store(tc.minimum(tc.sub(x, 2), x), 7 * row + 5, 0);
        ov.store(tc.abs(tc.prefixSum(x, 1)), 7 * row + 6, 0);
        iv.store(tc.iota(DType.F32, 1, WIDTH), row, 0);
    }

    // -------------------------------------------------------------------------------------
    // Tests
    // -------------------------------------------------------------------------------------

    private static void run(String taskId, TaskGraph graph, int blocks) throws TornadoExecutionPlanException {
        GridScheduler grid = new GridScheduler(taskId, new WorkerGrid1D(blocks));
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid).execute();
        }
    }

    @Test
    public void testScansShiftsBitcastAndConcat() throws TornadoExecutionPlanException {
        final int rows = 16;
        IntArray in = new IntArray(rows * WIDTH);
        FloatArray values = new FloatArray(rows * WIDTH);
        Random random = new Random(1619);
        for (int i = 0; i < rows * WIDTH; i++) {
            in.set(i, random.nextInt(1 << 20));
            // Near one, so a 64-element prefix product stays in range.
            values.set(i, 0.9f + 0.2f * random.nextFloat());
        }
        IntArray shifted = new IntArray(rows * WIDTH);
        FloatArray prefix = new FloatArray(rows * WIDTH);
        FloatArray products = new FloatArray(rows * WIDTH);
        IntArray exponent = new IntArray(rows * WIDTH);
        IntArray joined = new IntArray(rows * 2 * WIDTH);

        run("scan.k", new TaskGraph("scan") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, in, values) //
                .task("k", TestTileMathOps::scansAndBits, new TileContext(), in, shifted, values, prefix, products, exponent, joined, rows) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, shifted, prefix, products, exponent, joined), rows);

        for (int row = 0; row < rows; row++) {
            double runningSum = 0.0;
            double runningProduct = 1.0;
            for (int i = 0; i < WIDTH; i++) {
                int index = row * WIDTH + i;
                assertEquals((in.get(index) << 3) >> 3, shifted.get(index), "shift " + index);
                runningSum += values.get(index);
                runningProduct *= values.get(index);
                assertEquals(runningSum, prefix.get(index), 1e-3, "prefixSum " + index);
                assertEquals(runningProduct, products.get(index), 1e-3, "prefixProduct " + index);
                assertEquals(Float.floatToRawIntBits(values.get(index)), exponent.get(index), "bitcast " + index);
                assertEquals(in.get(index), joined.get(row * 2 * WIDTH + i), "concat left " + index);
                assertEquals(in.get(index) + 3, joined.get(row * 2 * WIDTH + WIDTH + i), "concat right " + index);
            }
        }
    }

    @Test
    public void testMaximumOfNaN() throws TornadoExecutionPlanException {
        final int rows = 4;
        float[] special = { 0.0f, 1.0f, -1.0f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.25f, 3.0f };
        FloatArray a = new FloatArray(rows * WIDTH);
        FloatArray b = new FloatArray(rows * WIDTH);
        FloatArray out = new FloatArray(6 * rows * WIDTH);
        for (int row = 0; row < rows; row++) {
            for (int i = 0; i < WIDTH; i++) {
                // Odd rows have no NaN in the first operand, so a reduction is a number there.
                float x = special[i % 8];
                a.set(row * WIDTH + i, row % 2 == 1 && Float.isNaN(x) ? 2.0f : x);
                b.set(row * WIDTH + i, special[i / 8]);
            }
        }

        run("nan.k", new TaskGraph("nan") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b) //
                .task("k", TestTileMathOps::maximaOfNaN, new TileContext(), a, b, out, rows) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out), rows);

        for (int row = 0; row < rows; row++) {
            float max = Float.NEGATIVE_INFINITY;
            float min = Float.POSITIVE_INFINITY;
            for (int i = 0; i < WIDTH; i++) {
                max = Math.max(max, a.get(row * WIDTH + i));
                min = Math.min(min, a.get(row * WIDTH + i));
            }
            for (int i = 0; i < WIDTH; i++) {
                float x = a.get(row * WIDTH + i);
                float y = b.get(row * WIDTH + i);
                assertEquals(Math.max(x, y), out.get(6 * row * WIDTH + i), "maximum of " + x + " and " + y);
                assertEquals(Math.min(x, y), out.get((6 * row + 1) * WIDTH + i), "minimum of " + x + " and " + y);
                assertEquals(Math.max(x, 0.5f), out.get((6 * row + 2) * WIDTH + i), "maximum of " + x + " and 0.5");
                assertEquals(Math.min(x, 0.5f), out.get((6 * row + 3) * WIDTH + i), "minimum of " + x + " and 0.5");
                assertEquals(max, out.get((6 * row + 4) * WIDTH + i), "max of row " + row);
                assertEquals(min, out.get((6 * row + 5) * WIDTH + i), "min of row " + row);
            }
        }
    }

    @Test
    public void testJavaIntegers() throws TornadoExecutionPlanException {
        final int rows = 8;
        IntArray a = new IntArray(rows * WIDTH);
        IntArray b = new IntArray(rows * WIDTH);
        IntArray out = new IntArray(7 * rows * WIDTH);
        FloatArray indices = new FloatArray(rows * WIDTH);
        Random random = new Random(1623);
        for (int i = 0; i < rows * WIDTH; i++) {
            a.set(i, random.nextInt());
            // Shift counts below 0 and above 31 too.
            b.set(i, i % 2 == 0 ? random.nextInt(100) - 40 : random.nextInt());
            if (i % 8 == 0) {
                a.set(i, Integer.MIN_VALUE + i % 3);
            }
        }

        run("ints.k", new TaskGraph("ints") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b) //
                .task("k", TestTileMathOps::javaIntegers, new TileContext(), a, b, out, indices, rows) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out, indices), rows);

        for (int row = 0; row < rows; row++) {
            int prefix = 0;
            for (int i = 0; i < WIDTH; i++) {
                int x = a.get(row * WIDTH + i);
                int y = b.get(row * WIDTH + i);
                assertEquals(x << y, out.get(7 * row * WIDTH + i), x + " << " + y);
                assertEquals(x >> y, out.get((7 * row + 1) * WIDTH + i), x + " >> " + y);
                assertEquals(x * y + x, out.get((7 * row + 2) * WIDTH + i), "fma of " + x + " and " + y);
                assertEquals((x * x) >> 3, out.get((7 * row + 3) * WIDTH + i), "square of " + x);
                assertEquals(Math.abs(x) >> 1, out.get((7 * row + 4) * WIDTH + i), "absolute value of " + x);
                assertEquals(Math.min(x - 2, x), out.get((7 * row + 5) * WIDTH + i), "minimum of " + x + " - 2 and " + x);
                prefix += x;
                assertEquals(Math.abs(prefix), out.get((7 * row + 6) * WIDTH + i), "absolute prefix sum " + i);
                assertEquals(i, indices.get(row * WIDTH + i), "iota " + i);
            }
        }
    }

    @Test
    public void testAtomicLoadAndStore() throws TornadoExecutionPlanException {
        final int rows = 16;
        FloatArray in = new FloatArray(rows * WIDTH);
        FloatArray out = new FloatArray(rows * WIDTH);
        Random random = new Random(1621);
        for (int i = 0; i < rows * WIDTH; i++) {
            in.set(i, random.nextFloat());
        }

        run("atomic.k", new TaskGraph("atomic") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, in) //
                .task("k", TestTileMathOps::atomicAccess, new TileContext(), in, out, rows) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out), rows);

        for (int i = 0; i < rows * WIDTH; i++) {
            assertEquals(in.get(i) * 2.0f, out.get(i), 1e-6, "element " + i);
        }
    }

    @Test
    public void testUnaryMath() throws TornadoExecutionPlanException {
        final int rows = 32;
        FloatArray in = new FloatArray(rows * WIDTH);
        Random random = new Random(1601);
        for (int i = 0; i < rows * WIDTH; i++) {
            // Kept inside (-1, 1) so tan stays far from its poles and cosh stays small.
            in.set(i, 1.6f * random.nextFloat() - 0.8f);
        }
        FloatArray ceil = new FloatArray(rows * WIDTH);
        FloatArray tan = new FloatArray(rows * WIDTH);
        FloatArray sinh = new FloatArray(rows * WIDTH);
        FloatArray cosh = new FloatArray(rows * WIDTH);

        run("u.k", new TaskGraph("u") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, in) //
                .task("k", TestTileMathOps::unaryMath, new TileContext(), in, ceil, tan, sinh, cosh, rows) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, ceil, tan, sinh, cosh), rows);

        for (int i = 0; i < rows * WIDTH; i++) {
            double x = in.get(i);
            assertEquals(Math.ceil(x), ceil.get(i), 1e-6, "ceil " + i);
            assertEquals(Math.tan(x), tan.get(i), 1e-4, "tan " + i);
            assertEquals(Math.sinh(x), sinh.get(i), 1e-4, "sinh " + i);
            assertEquals(Math.cosh(x), cosh.get(i), 1e-4, "cosh " + i);
        }
    }

    @Test
    public void testBinaryMath() throws TornadoExecutionPlanException {
        final int rows = 32;
        FloatArray a = new FloatArray(rows * WIDTH);
        FloatArray b = new FloatArray(rows * WIDTH);
        Random random = new Random(1607);
        for (int i = 0; i < rows * WIDTH; i++) {
            // Positive bases only: pow of a negative base with a fractional exponent is NaN.
            a.set(i, 0.25f + random.nextFloat());
            b.set(i, 0.25f + random.nextFloat());
        }
        FloatArray atan2 = new FloatArray(rows * WIDTH);
        FloatArray power = new FloatArray(rows * WIDTH);

        run("b.k", new TaskGraph("b") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b) //
                .task("k", TestTileMathOps::binaryMath, new TileContext(), a, b, atan2, power, rows) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, atan2, power), rows);

        for (int i = 0; i < rows * WIDTH; i++) {
            assertEquals(Math.atan2(a.get(i), b.get(i)), atan2.get(i), 1e-5, "atan2 " + i);
            assertEquals(Math.pow(a.get(i), b.get(i)), power.get(i), 1e-4, "pow " + i);
        }
    }

    @Test
    public void testPredicates() throws TornadoExecutionPlanException {
        final int rows = 32;
        FloatArray in = new FloatArray(rows * WIDTH);
        Random random = new Random(1609);
        for (int i = 0; i < rows * WIDTH; i++) {
            in.set(i, 2.0f * random.nextFloat() - 1.0f);
        }
        // Make one row entirely positive and one entirely negative, so allOf and anyOf each
        // have a row that exercises both answers.
        for (int i = 0; i < WIDTH; i++) {
            in.set(i, 1.0f + i);
            in.set(WIDTH + i, -1.0f - i);
        }
        FloatArray notPositive = new FloatArray(rows * WIDTH);
        FloatArray special = new FloatArray(rows * WIDTH);
        IntArray anyPositive = new IntArray(rows);
        IntArray allPositive = new IntArray(rows);

        run("p.k", new TaskGraph("p") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, in) //
                .task("k", TestTileMathOps::predicates, new TileContext(), in, notPositive, special, anyPositive, allPositive, rows) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, notPositive, special, anyPositive, allPositive), rows);

        for (int row = 0; row < rows; row++) {
            boolean any = false;
            boolean all = true;
            for (int i = 0; i < WIDTH; i++) {
                float value = in.get(row * WIDTH + i);
                any |= value > 0.0f;
                all &= value > 0.0f;
                assertEquals(value > 0.0f ? 0.0f : 1.0f, notPositive.get(row * WIDTH + i), 1e-6, "not " + row + "," + i);
                assertEquals(0.0f, special.get(row * WIDTH + i), 1e-6, "special " + row + "," + i);
            }
            assertEquals(any ? 1 : 0, anyPositive.get(row), "anyOf row " + row);
            assertEquals(all ? 1 : 0, allPositive.get(row), "allOf row " + row);
        }
    }

    @Test
    public void testBitwise() throws TornadoExecutionPlanException {
        final int rows = 32;
        final int mask = 0x0F0F;
        IntArray in = new IntArray(rows * WIDTH);
        Random random = new Random(1613);
        for (int i = 0; i < rows * WIDTH; i++) {
            in.set(i, random.nextInt());
        }
        IntArray and = new IntArray(rows * WIDTH);
        IntArray or = new IntArray(rows * WIDTH);
        IntArray xor = new IntArray(rows * WIDTH);
        IntArray not = new IntArray(rows * WIDTH);
        IntArray reduced = new IntArray(rows);

        run("bit.k", new TaskGraph("bit") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, in) //
                .task("k", TestTileMathOps::bitwise, new TileContext(), in, and, or, xor, not, reduced, rows) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, and, or, xor, not, reduced), rows);

        for (int row = 0; row < rows; row++) {
            int expectedReduction = 0;
            for (int i = 0; i < WIDTH; i++) {
                int value = in.get(row * WIDTH + i);
                expectedReduction ^= value;
                assertEquals(value & mask, and.get(row * WIDTH + i), "and " + i);
                assertEquals(value | mask, or.get(row * WIDTH + i), "or " + i);
                assertEquals(value ^ mask, xor.get(row * WIDTH + i), "xor " + i);
                assertEquals(~value, not.get(row * WIDTH + i), "not " + i);
            }
            assertEquals(expectedReduction, reduced.get(row), "reduceBitXor row " + row);
        }
    }
}
