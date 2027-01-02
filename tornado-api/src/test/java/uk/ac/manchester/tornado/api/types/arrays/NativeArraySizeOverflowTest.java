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
package uk.ac.manchester.tornado.api.types.arrays;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.function.LongFunction;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

class NativeArraySizeOverflowTest {

    @TestFactory
    Stream<DynamicTest> validAndNegativeSizes() {
        return Stream.of(
                sizes("BFloat16Array", 2, BFloat16Array::new),
                sizes("ByteArray", 1, ByteArray::new),
                sizes("CharArray", 2, CharArray::new),
                sizes("DoubleArray", 8, DoubleArray::new),
                sizes("FloatArray", 4, FloatArray::new),
                sizes("FP8Array", 1, FP8Array::new),
                sizes("HalfFloatArray", 2, HalfFloatArray::new),
                sizes("IntArray", 4, IntArray::new),
                sizes("Int8Array", 1, Int8Array::new),
                sizes("LongArray", 8, LongArray::new),
                sizes("ShortArray", 2, ShortArray::new));
    }

    @TestFactory
    Stream<DynamicTest> byteSizeOverflowsAtFirstUnrepresentableCount() {
        return Stream.of(
                multiplicationOverflow("BFloat16Array", 2, BFloat16Array::new),
                multiplicationOverflow("CharArray", 2, CharArray::new),
                multiplicationOverflow("DoubleArray", 8, DoubleArray::new),
                multiplicationOverflow("FloatArray", 4, FloatArray::new),
                multiplicationOverflow("HalfFloatArray", 2, HalfFloatArray::new),
                multiplicationOverflow("IntArray", 4, IntArray::new),
                multiplicationOverflow("LongArray", 8, LongArray::new),
                multiplicationOverflow("ShortArray", 2, ShortArray::new));
    }

    @Test
    void byteSizeOverflowCanWrapToZero() {
        assertThrows(ArithmeticException.class, () -> new FloatArray(1L << 62));
    }

    @Test
    void byteSizeOverflowCanWrapToPositive() {
        assertThrows(ArithmeticException.class, () -> new FloatArray((1L << 62) + 1));
    }

    @Test
    void concatElementCountOverflow() throws ReflectiveOperationException {
        // Inflate only the logical count. The backing segment and copy size both remain zero.
        var input = new ByteArray(0);
        var count = ByteArray.class.getDeclaredField("numberOfElements");
        count.setAccessible(true);
        count.setLong(input, 1L << 62);

        // The unchecked sum would wrap to Long.MIN_VALUE with two inputs, and to zero with four.
        assertAll(
                () -> assertThrows(ArithmeticException.class, () -> ByteArray.concat(input, input)),
                () -> assertThrows(ArithmeticException.class, () -> ByteArray.concat(input, input, input, input)));
    }

    @Test
    void validConcatenation() {
        assertSize(0, Byte.BYTES, ByteArray.concat());

        var first = FloatArray.fromArray(new float[] { 1.25f, -2.5f });
        var last = FloatArray.fromArray(new float[] { 3.0f });
        var result = FloatArray.concat(first, new FloatArray(0), last);
        assertSize(3, Float.BYTES, result);
        assertArrayEquals(new float[] { 1.25f, -2.5f, 3.0f }, result.toHeapArray());
    }

    private static DynamicTest sizes(String name, int width, LongFunction<? extends TornadoNativeArray> allocate) {
        return DynamicTest.dynamicTest(name, () -> {
            assertSize(0, width, allocate.apply(0));
            assertSize(3, width, allocate.apply(3));
            assertThrows(IllegalArgumentException.class, () -> allocate.apply(-1));
            assertThrows(IllegalArgumentException.class, () -> allocate.apply(Long.MIN_VALUE));
        });
    }

    private static DynamicTest multiplicationOverflow(String name, int width, LongFunction<? extends TornadoNativeArray> allocate) {
        // All affected widths are powers of two, so an unchecked product here is Long.MIN_VALUE.
        return DynamicTest.dynamicTest(name, () -> assertThrows(ArithmeticException.class, () -> allocate.apply(Long.MAX_VALUE / width + 1)));
    }

    private static void assertSize(long size, int width, TornadoNativeArray array) {
        assertEquals(size, array.getSizeLong());
        assertEquals(size * width, array.getNumBytesOfSegment());
        assertEquals(size * width, array.getSegment().byteSize());
    }
}
