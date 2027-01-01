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

import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.foreign.Arena;
import java.util.Arrays;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

class NativeArrayConcatConstructorTest {

    @TestFactory
    Stream<DynamicTest> concatenationConstructors() {
        return Stream.of(
                cases("BFloat16Array", BFloat16Array[]::new, BFloat16Array::new, BFloat16Array::new, BFloat16Array::concat),
                cases("ByteArray", ByteArray[]::new, ByteArray::new, ByteArray::new, ByteArray::concat),
                cases("CharArray", CharArray[]::new, CharArray::new, CharArray::new, CharArray::concat),
                cases("DoubleArray", DoubleArray[]::new, DoubleArray::new, DoubleArray::new, DoubleArray::concat),
                cases("FloatArray", FloatArray[]::new, FloatArray::new, FloatArray::new, FloatArray::concat),
                cases("HalfFloatArray", HalfFloatArray[]::new, HalfFloatArray::new, HalfFloatArray::new, HalfFloatArray::concat),
                cases("IntArray", IntArray[]::new, IntArray::new, IntArray::new, IntArray::concat),
                cases("Int8Array", Int8Array[]::new, Int8Array::new, Int8Array::new, Int8Array::concat),
                cases("LongArray", LongArray[]::new, LongArray::new, LongArray::new, LongArray::concat),
                cases("ShortArray", ShortArray[]::new, ShortArray::new, ShortArray::new, ShortArray::concat))
                .flatMap(scenarios -> scenarios);
    }

    @Test
    void resultOutlivesWrappedInput() {
        FloatArray result;
        try (Arena arena = Arena.ofConfined()) {
            FloatArray input = FloatArray.wrap(arena.allocate(JAVA_FLOAT));
            input.set(0, 42.0f);
            result = new FloatArray(input);
        }
        assertArrayEquals(new float[] { 42.0f }, result.toHeapArray());
    }

    private static <A extends TornadoNativeArray> Stream<DynamicTest> cases(String type, IntFunction<A[]> inputs, IntFunction<A> allocate,
            Function<A[], A> constructor, Function<A[], A> concat) {
        return Stream.of(
                DynamicTest.dynamicTest(type + " no inputs", () -> verify(inputs, allocate, constructor, concat)),
                DynamicTest.dynamicTest(type + " empty input", () -> verify(inputs, allocate, constructor, concat, 0)),
                DynamicTest.dynamicTest(type + " one input", () -> verify(inputs, allocate, constructor, concat, 2)),
                DynamicTest.dynamicTest(type + " multiple inputs", () -> verify(inputs, allocate, constructor, concat, 2, 1)),
                DynamicTest.dynamicTest(type + " empty inputs between nonempty inputs", () -> verify(inputs, allocate, constructor, concat, 2, 0, 0, 1)));
    }

    private static <A extends TornadoNativeArray> void verify(IntFunction<A[]> inputs, IntFunction<A> allocate, Function<A[], A> constructor,
            Function<A[], A> concat, int... lengths) {
        A[] arrays = inputs.apply(lengths.length);
        int elementSize = allocate.apply(0).getElementSize();
        int size = Arrays.stream(lengths).sum();
        byte[] expected = new byte[size * elementSize];
        int offset = 0;
        for (int i = 0; i < lengths.length; i++) {
            A input = allocate.apply(lengths[i]);
            byte value = (byte) (i + 1);
            input.getSegment().fill(value);
            arrays[i] = input;
            int end = offset + lengths[i] * elementSize;
            Arrays.fill(expected, offset, end, value);
            offset = end;
        }

        A concatenated = concat.apply(arrays);
        assertContents(concatenated, size, expected);

        A actual = constructor.apply(arrays);
        for (A input : arrays) {
            input.getSegment().fill((byte) -1);
        }
        assertContents(actual, size, expected);
    }

    private static void assertContents(TornadoNativeArray array, int size, byte[] expected) {
        assertEquals(size, array.getSize());
        assertEquals(size, array.getSizeLong());
        assertEquals(expected.length, array.getNumBytesOfSegment());
        assertArrayEquals(expected, array.getSegment().toArray(JAVA_BYTE));
    }
}
