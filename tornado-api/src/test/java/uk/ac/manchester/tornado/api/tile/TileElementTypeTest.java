/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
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
package uk.ac.manchester.tornado.api.tile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.Random;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/**
 * The JVM path of a tile kernel gives the values of the element type, as the device does. It used to keep every
 * intermediate value as a {@code double}: integers did not wrap, an integer division kept its fraction, and floats
 * were rounded only when they were stored.
 */
public class TileElementTypeTest {

    private static final TileContext TC = new TileContext();

    private static Tile ints(int value) {
        return TC.full(DType.S32, value, 4);
    }

    private static Tile floats(double value) {
        return TC.full(DType.F32, value, 4);
    }

    private static void check(double expected, Tile tile) {
        assertEquals(expected, tile.getElement(0));
    }

    @Test
    public void integersWrap() {
        check(Integer.MIN_VALUE, TC.add(ints(Integer.MAX_VALUE), ints(1)));
        check(Integer.MAX_VALUE, TC.sub(ints(Integer.MIN_VALUE), ints(1)));
        check(123456789 * 987654321, TC.mul(ints(123456789), ints(987654321)));
        check(123456789 * 987654321, TC.scale(ints(123456789), 987654321));
        check(Integer.MIN_VALUE, TC.abs(ints(Integer.MIN_VALUE)));
        check(123456789 * 987654321 + 5, TC.fma(ints(123456789), ints(987654321), ints(5)));
        check((byte) 200, TC.cast(ints(200), DType.S8));
    }

    @Test
    public void integerReductionsAndScansWrap() {
        Tile large = TC.full(DType.S32, 0x7000_0001, 1, 8);
        int sum = 0;
        int product = 1;
        for (int i = 0; i < 8; i++) {
            sum += 0x7000_0001;
            product *= 0x7000_0001;
        }
        check(sum, TC.sum(large, 1));
        check(product, TC.prod(large, 1));
        assertEquals(sum, TC.prefixSum(large, 1).getElement(7));
        assertEquals(product, TC.prefixProduct(large, 1).getElement(7));
    }

    @Test
    public void integerDivisionTruncates() {
        // (7 / 2) * 2 was 7.
        check(6, TC.mul(TC.div(ints(7), ints(2)), ints(2)));
        check(-3, TC.div(ints(-7), ints(2)));
        assertThrows(ArithmeticException.class, () -> TC.div(ints(7), ints(0)));
        assertThrows(ArithmeticException.class, () -> TC.remainder(ints(7), ints(0)));
    }

    @Test
    public void floatsRoundAfterEachOperation() {
        float third = 1.0f / 3.0f;
        check(third * 3.0f - 1.0f, TC.sub(TC.mul(floats(third), floats(3)), floats(1)));
        // 2^24 + 1 is not a float, so the sum was one too large after the subtraction.
        check(0.0, TC.sub(TC.add(floats(16777216), floats(1)), floats(16777216)));
        check((float) Math.sqrt(2.0f) * (float) Math.sqrt(2.0f), TC.mul(TC.sqrt(floats(2)), TC.sqrt(floats(2))));
        check(0.1f + 1.0f, TC.add(floats(1), 0.1));
    }

    @Test
    public void fmaRoundsOnce() {
        float x = 1.0f + 0x1p-12f;
        check(Math.fma(x, x, -1.0f), TC.fma(floats(x), floats(x), floats(-1)));
        float z = -(x * x);
        check(Math.fma(x, x, z), TC.fma(floats(x), floats(x), floats(z)));
    }

    @Test
    public void scalarsAreConvertedToTheElementType() {
        check(1, TC.equalTo(floats(0.1), 0.1));
        check(0, TC.greaterThan(TC.full(DType.F16, 0.1, 4), 0.1));
        check(1, TC.equalTo(ints(2), 2.5));
        check(0, TC.lessThan(ints(2), 2.5));
        // An 8-bit tile is compared with an int, which does not wrap.
        check(0, TC.equalTo(TC.full(DType.S8, 44, 4), 300));
        TensorView view = TC.view(FloatArray.fromElements(1, 2, 3, 4), 4);
        check((float) 0.1, TC.gatherMasked(view, ints(0), TC.equalTo(ints(0), 1), 0.1));
        TensorView integers = TC.view(IntArray.fromElements(1, 2, 3, 4), 4);
        check(2, TC.gatherMasked(integers, ints(0), TC.equalTo(ints(0), 1), 2.5));
    }

    @Test
    public void integerFloorAndCeilingDivision() {
        check(-4, TC.floorDiv(ints(-7), ints(2)));
        check(-3, TC.ceilDiv(ints(-7), ints(2)));
        check(Integer.MIN_VALUE, TC.floorDiv(ints(Integer.MIN_VALUE), ints(-1)));
        assertThrows(ArithmeticException.class, () -> TC.floorDiv(ints(7), ints(0)));
        assertThrows(ArithmeticException.class, () -> TC.ceilDiv(ints(7), ints(0)));
        check(-4.0, TC.floorDiv(floats(-7), floats(2)));
    }

    @Test
    public void bfloat16RoundsTiesToEven() {
        check(-5.8125, TC.add(TC.full(DType.BF16, -3.421875, 4), TC.full(DType.BF16, -2.40625, 4)));
        check(Double.POSITIVE_INFINITY, TC.full(DType.BF16, Float.MAX_VALUE, 4));
        check(Float.intBitsToFloat(0x10000), TC.full(DType.BF16, Float.intBitsToFloat(0x8001), 4));
        check(0, TC.full(DType.BF16, Float.intBitsToFloat(0x8000), 4));
    }

    @Test
    public void narrowFmaRoundsOnce() {
        var random = new Random(7);
        for (DType dtype : new DType[] { DType.F16, DType.BF16 }) {
            for (int i = 0; i < 20_000; i++) {
                double x = Tile.round(dtype, random.nextGaussian() * Math.scalb(1.0, random.nextInt(20) - 10));
                double y = Tile.round(dtype, random.nextGaussian() * Math.scalb(1.0, random.nextInt(20) - 10));
                double z = Tile.round(dtype, random.nextGaussian() * Math.scalb(1.0, random.nextInt(20) - 10));
                BigDecimal exact = new BigDecimal(x).multiply(new BigDecimal(y)).add(new BigDecimal(z));
                double result = TC.fma(TC.full(dtype, x, 1), TC.full(dtype, y, 1), TC.full(dtype, z, 1)).getElement(0);
                if (Double.isInfinite(result)) {
                    continue;
                }
                // No neighbour is closer to the exact value, and a tie goes to the even one.
                BigDecimal distance = exact.subtract(new BigDecimal(result)).abs();
                for (double neighbour : new double[] { neighbour(dtype, result, 1), neighbour(dtype, result, -1) }) {
                    if (Double.isInfinite(neighbour)) {
                        continue;
                    }
                    int order = distance.compareTo(exact.subtract(new BigDecimal(neighbour)).abs());
                    assertTrue(order < 0 || order == 0 && (bits(dtype, result) & 1) == 0, dtype + ": " + x + " * " + y + " + " + z + " = " + result);
                }
            }
        }
    }

    private static int bits(DType dtype, double value) {
        return dtype == DType.F16 ? Float.floatToFloat16((float) value) & 0xFFFF : Float.floatToRawIntBits((float) value) >>> 16;
    }

    /** The next value of a 16-bit type away from zero (1) or towards it (-1); 0 has the smallest values as neighbours. */
    private static double neighbour(DType dtype, double value, int step) {
        int bits = bits(dtype, value);
        int next = (bits & 0x7FFF) == 0 && step < 0 ? bits ^ 0x8001 : bits + step;
        return dtype == DType.F16 ? Float.float16ToFloat((short) next) : Float.intBitsToFloat(next << 16);
    }

    @Test
    public void atomicAddAndSubWrap() {
        IntArray array = IntArray.fromElements(Integer.MAX_VALUE, Integer.MIN_VALUE);
        PartitionView blocks = TC.partition(TC.view(array, 2), 1);
        blocks.atomicAdd(TC.full(DType.S32, 1, 1), 0);
        blocks.atomicSub(TC.full(DType.S32, 1, 1), 1);
        assertEquals(Integer.MIN_VALUE, array.get(0));
        assertEquals(Integer.MAX_VALUE, array.get(1));
    }

    @Test
    public void castToIntegerTruncates() {
        // The fraction used to survive until the store.
        check(4, TC.mul(TC.cast(floats(2.9), DType.S32), ints(2)));
        check(Integer.MAX_VALUE, TC.cast(floats(1e20), DType.S32));
        check(0, TC.cast(floats(Double.NaN), DType.S32));
    }

    @Test
    public void iotaNumbersTheWholeTile() {
        // Row-major, as documented; each row used to start again at zero.
        Tile tile = TC.iota(DType.S32, 4, 8);
        for (int i = 0; i < 32; i++) {
            assertEquals(i, tile.getElement(i));
        }
        assertEquals(3, TC.iota(DType.S32, 1, 8).getElement(3));
    }
}
