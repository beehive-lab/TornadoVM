/*
 * Copyright (c) 2027, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.api;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;

/** A kernel that runs as plain Java adds with atomicAdd, as it does on a device. */
public class KernelContextAtomicAddTest {

    private final KernelContext context = new KernelContext();

    @Test
    public void testFloatArray() {
        var array = FloatArray.fromElements(1.5f, -2.0f);
        context.atomicAdd(array, 0, 0.25f);
        context.atomicAdd(array, 0, 0.25f);
        context.atomicAdd(array, 1, 3.0f);
        assertArrayEquals(new float[] { 2.0f, 1.0f }, array.toHeapArray());
    }

    @Test
    public void testDoubleArray() {
        var array = DoubleArray.fromElements(1.5, -2.0);
        context.atomicAdd(array, 0, 0.25);
        context.atomicAdd(array, 0, 0.25);
        context.atomicAdd(array, 1, 3.0);
        assertArrayEquals(new double[] { 2.0, 1.0 }, array.toHeapArray());
    }

    @Test
    public void testIntegers() {
        var ints = IntArray.fromElements(1, Integer.MAX_VALUE);
        context.atomicAdd(ints, 0, 2);
        context.atomicAdd(ints, 1, 1);
        assertArrayEquals(new int[] { 3, Integer.MIN_VALUE }, ints.toHeapArray());
        var longs = LongArray.fromElements(1L << 40);
        context.atomicAdd(longs, 0, -1L);
        assertEquals((1L << 40) - 1, longs.get(0));
        var heap = new int[] { 5 };
        context.atomicAdd(heap, 0, 7);
        assertEquals(12, heap[0]);
    }
}
