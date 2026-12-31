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

import org.junit.jupiter.api.Test;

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
