/*
 * Copyright (c) 2013-2020, 2022, 2024, APT Group, Department of Computer Science,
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

package uk.ac.manchester.tornado.unittests.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.DoubleBuffer;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.DataRange;
import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.*;
import uk.ac.manchester.tornado.unittests.arrays.TestArrays;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * How to run?
 *
 * <p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.api.TestAPI
 * </code>
 * </p>
 */
public class TestAPI extends TornadoTestBase {
    // CHECKSTYLE:OFF

    @Test
    public void testSegmentsByte() {
        ByteArray dataA = ByteArray.fromElements((byte) 0, (byte) 1, (byte) 2, (byte) 3);
        ByteArray dataB = ByteArray.fromArray(new byte[] { 0, 1, 2, 3 });

        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(dataA.get(i), dataB.get(i));
        }
        byte[] fArray = dataA.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArray[i], dataA.get(i));
        }

        byte[] fArrayB = dataB.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArrayB[i], dataB.get(i));
        }
    }

    @Test
    public void testSegmentsChar() {
        CharArray dataA = CharArray.fromElements((char) 0, (char) 1, (char) 2, (char) 3);
        CharArray dataB = CharArray.fromArray(new char[] { 0, 1, 2, 3 });

        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(dataA.get(i), dataB.get(i));
        }
        char[] fArray = dataA.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArray[i], dataA.get(i));
        }

        char[] fArrayB = dataB.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArrayB[i], dataB.get(i));
        }
    }

    @Test
    public void testSegmentsShort() {
        ShortArray dataA = ShortArray.fromElements((short) 0, (short) 1, (short) 2, (short) 3);
        ShortArray dataB = ShortArray.fromArray(new short[] { 0, 1, 2, 3 });

        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(dataA.get(i), dataB.get(i));
        }
        short[] fArray = dataA.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArray[i], dataA.get(i));
        }

        short[] fArrayB = dataB.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArrayB[i], dataB.get(i));
        }
    }

    @Test
    public void testSegmentsIntegers() {
        IntArray dataA = IntArray.fromElements(0, 1, 2, 3);
        IntArray dataB = IntArray.fromArray(new int[] { 0, 1, 2, 3 });

        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(dataA.get(i), dataB.get(i));
        }
        int[] fArray = dataA.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArray[i], dataA.get(i));
        }

        int[] fArrayB = dataB.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArrayB[i], dataB.get(i));
        }
    }

    @Test
    public void testSegmentsLong() {
        LongArray dataA = LongArray.fromElements(0, 1, 2, 3);
        LongArray dataB = LongArray.fromArray(new long[] { 0, 1, 2, 3 });

        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(dataA.get(i), dataB.get(i));
        }
        long[] fArray = dataA.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArray[i], dataA.get(i));
        }

        long[] fArrayB = dataB.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArrayB[i], dataB.get(i));
        }
    }

    @Test
    public void testSegmentsFloats() {
        FloatArray dataA = FloatArray.fromElements(0, 1, 2, 3);
        FloatArray dataB = FloatArray.fromArray(new float[] { 0, 1, 2, 3 });

        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(dataA.get(i), dataB.get(i), 0.01f);
        }
        float[] fArray = dataA.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArray[i], dataA.get(i), 0.01f);
        }

        float[] fArrayB = dataB.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArrayB[i], dataB.get(i), 0.01f);
        }
    }

    @Test
    public void testSegmentsDouble() {
        DoubleArray dataA = DoubleArray.fromElements(0, 1, 2, 3);
        DoubleArray dataB = DoubleArray.fromArray(new double[] { 0, 1, 2, 3 });

        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(dataA.get(i), dataB.get(i), 0.001);
        }
        double[] fArray = dataA.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArray[i], dataA.get(i), 0.001);
        }

        double[] fArrayB = dataB.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArrayB[i], dataB.get(i), 0.001);
        }
    }

    /**
     * Perform the copy out under demand. It performs a copy from the device to the host of the entire array via the execution result.
     */
    @Test
    public void testSegmentsHalfFloats() {
        HalfFloatArray dataA = HalfFloatArray.fromElements(new HalfFloat(0), new HalfFloat(1), new HalfFloat(2), new HalfFloat(3));
        HalfFloatArray dataB = HalfFloatArray.fromArray(new HalfFloat[] { new HalfFloat(0), new HalfFloat(1), new HalfFloat(2), new HalfFloat(3) });

        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(dataA.get(i).getFloat32(), dataB.get(i).getFloat32(), 0.01f);
        }
        HalfFloat[] fArray = dataA.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArray[i].getFloat32(), dataA.get(i).getFloat32(), 0.01f);
        }

        HalfFloat[] fArrayB = dataB.toHeapArray();
        for (int i = 0; i < dataA.getSize(); i++) {
            assertEquals(fArrayB[i].getFloat32(), dataB.get(i).getFloat32(), 0.01f);
        }
    }

    @Test
    public void testLazyCopyOut() throws TornadoExecutionPlanException {
        final int N = 1024;
        int size = 20;
        IntArray data = new IntArray(N);

        data.init(size);

        TaskGraph taskGraph = new TaskGraph("s0");
        assertNotNull(taskGraph);

        taskGraph.transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestArrays::addAccumulator, data, 1) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, data);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {

            TornadoExecutionResult executionResult = executionPlan.execute();

            // Force data transfers from D->H after the execution of a task-graph
            executionResult.transferToHost(data);
        }

        for (int i = 0; i < N; i++) {
            assertEquals(21, data.get(i));
        }
    }

    /**
     * Perform the copy out under demand. It performs a copy from the device to the host of the entire array via the execution result.
     * In this test, input and output use the same array.
     */
    @Test
    public void testLazyCopyOut2() throws TornadoExecutionPlanException {
        final int N = 128;
        int size = 20;

        IntArray data = new IntArray(N);

        IntStream.range(0, N).parallel().forEach(idx -> data.set(idx, size));

        TaskGraph taskGraph = new TaskGraph("s0");
        assertNotNull(taskGraph);

        taskGraph.transferToDevice(DataTransferMode.FIRST_EXECUTION, data);
        taskGraph.task("t0", TestArrays::addAccumulator, data, 1);
        taskGraph.transferToHost(DataTransferMode.UNDER_DEMAND, data);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {

            TornadoExecutionResult executionResult = executionPlan.execute();

            executionResult.transferToHost(data);
        }

        for (int i = 0; i < N; i++) {
            assertEquals(21, data.get(i));
        }
    }

    /**
     * Perform the copy out under demand. It performs a copy of a subset of the output array.
     */
    @Test
    public void testLazyPartialCopyOut() throws TornadoExecutionPlanException {
        final int N = 1024;
        int size = 20;
        IntArray data = new IntArray(N);

        IntStream.range(0, N).parallel().forEach(idx -> data.set(idx, size));

        TaskGraph taskGraph = new TaskGraph("s0");
        assertNotNull(taskGraph);

        taskGraph.transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestArrays::addAccumulator, data, 1) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, data);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            TornadoExecutionResult executionResult = executionPlan.execute();

            DataRange dataRange = new DataRange(data);

            executionResult.transferToHost(dataRange.withSize(N / 2));

            executionResult.transferToHost(dataRange.withOffset(N / 2).withSize(N / 2));
        }

        for (int i = 0; i < N; i++) {
            assertEquals(21, data.get(i));
        }
    }

    @Test
    public void testWarmUp() throws TornadoExecutionPlanException {
        final int N = 128;
        int size = 20;

        IntArray data = new IntArray(N);

        IntStream.range(0, N).parallel().forEach(idx -> data.set(idx, size));

        TaskGraph taskGraph = new TaskGraph("s0");
        assertNotNull(taskGraph);

        taskGraph.transferToDevice(DataTransferMode.FIRST_EXECUTION, data) //
                .task("t0", TestArrays::addAccumulator, data, 1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withPreCompilation() //
                    .execute();
        }

        for (int i = 0; i < N; i++) {
            assertEquals(21, data.get(i));
        }
    }

    @Test
    public void testBuildWithSegmentsFloat() {

        final int n = 10;
        // Allocate 10 elements
        MemorySegment m = Arena.ofAuto().allocate(ValueLayout.JAVA_FLOAT.byteSize() * n);

        // Set 10 elements
        for (int i = 0; i < n; i++) {
            m.setAtIndex(ValueLayout.JAVA_FLOAT, i, 10 + i);
        }

        // Factory method to build a float array from a segment
        FloatArray floatArray = FloatArray.fromSegment(m);

        for (int i = 0; i < n; i++) {
            assertEquals(10 + i, floatArray.get(i), 0.001f);
        }
    }

    @Test
    public void testBuildWithSegmentsDouble() {

        final int n = 10;
        // Allocate 10 elements
        MemorySegment m = Arena.ofAuto().allocate(ValueLayout.JAVA_DOUBLE.byteSize() * n);

        // Set 10 elements
        for (int i = 0; i < n; i++) {
            m.setAtIndex(ValueLayout.JAVA_DOUBLE, i, 10 + i);
        }

        // Factory method to build a double array from a segment
        DoubleArray doubleArray = DoubleArray.fromSegment(m);

        for (int i = 0; i < n; i++) {
            assertEquals(10 + i, doubleArray.get(i), 0.001);
        }
    }

    @Test
    public void testBuildWithSegmentsInt() {

        final int n = 10;
        // Allocate 10 elements
        MemorySegment m = Arena.ofAuto().allocate(ValueLayout.JAVA_INT.byteSize() * n);

        // Set 10 elements
        for (int i = 0; i < n; i++) {
            m.setAtIndex(ValueLayout.JAVA_INT, i, 10 + i);
        }

        // Factory method to build an integer array from a segment
        IntArray intArray = IntArray.fromSegment(m);

        for (int i = 0; i < n; i++) {
            assertEquals(10 + i, intArray.get(i));
        }
    }

    @Test
    public void testBuildWithSegmentsLong() {

        final int n = 10;
        // Allocate 10 elements
        MemorySegment m = Arena.ofAuto().allocate(ValueLayout.JAVA_LONG.byteSize() * n);

        // Set 10 elements
        for (int i = 0; i < n; i++) {
            m.setAtIndex(ValueLayout.JAVA_LONG, i, 10 + i);
        }

        // Factory method to build a long array from a segment
        LongArray longArray = LongArray.fromSegment(m);

        for (int i = 0; i < n; i++) {
            assertEquals(10 + i, longArray.get(i));
        }
    }

    @Test
    public void testBuildWithSegmentsShort() {

        final int n = 10;
        // Allocate 10 elements
        MemorySegment m = Arena.ofAuto().allocate(ValueLayout.JAVA_SHORT.byteSize() * n);

        // Set 10 elements
        for (int i = 0; i < n; i++) {
            m.setAtIndex(ValueLayout.JAVA_SHORT, i, (short) (10 + i));
        }

        // Factory method to build a short array from a segment
        ShortArray shortArray = ShortArray.fromSegment(m);

        for (int i = 0; i < n; i++) {
            assertEquals((short) 10 + i, shortArray.get(i));
        }
    }

    @Test
    public void testBuildWithSegmentsByte() {

        final int n = 10;
        // Allocate 10 elements
        MemorySegment m = Arena.ofAuto().allocate(ValueLayout.JAVA_BYTE.byteSize() * n);

        // Set 10 elements
        for (int i = 0; i < n; i++) {
            m.setAtIndex(ValueLayout.JAVA_BYTE, i, (byte) (10 + i));
        }

        ByteArray array = ByteArray.fromSegment(m);

        for (int i = 0; i < n; i++) {
            assertEquals((byte) 10 + i, array.get(i));
        }
    }

    @Test
    public void testBuildWithSegmentsChar() {

        final int n = 10;
        // Allocate 10 elements
        MemorySegment m = Arena.ofAuto().allocate(ValueLayout.JAVA_CHAR.byteSize() * n);

        // Set 10 elements
        for (int i = 0; i < n; i++) {
            m.setAtIndex(ValueLayout.JAVA_CHAR, i, (char) (10 + i));
        }

        CharArray charArray = CharArray.fromSegment(m);

        for (int i = 0; i < n; i++) {
            assertEquals((char) 10 + i, charArray.get(i));
        }
    }

    @Test
    public void testBuildWithSegmentsHalfFloat() {

        final int n = 10;
        // Allocate 10 elements
        MemorySegment m = Arena.ofAuto().allocate(ValueLayout.JAVA_SHORT.byteSize() * n);

        // Set 10 elements
        for (int i = 0; i < n; i++) {
            m.setAtIndex(ValueLayout.JAVA_SHORT, i, Float.floatToFloat16(10 + i));
        }

        // Factory method to build a float array from a segment
        HalfFloatArray halfFloatArray = HalfFloatArray.fromSegment(m);

        for (int i = 0; i < n; i++) {
            assertEquals(10 + i, halfFloatArray.get(i).getFloat32(), 0.001f);
        }
    }

    @Test
    public void testBuildWithSegmentsWrongSize() {
        assertThrows(IllegalArgumentException.class, () -> {
            final int num_elements = 10;
            final int additional_bytes = 1;
            final long byteSize = Integer.BYTES * num_elements + additional_bytes;

            MemorySegment m = Arena.ofAuto().allocate(byteSize);
            IntArray intArray = IntArray.fromSegment(m);
        });
    }

    @Test
    public void testWrapSegmentFloat() {
        final int n = 10;

        // A segment holding the elements of a FloatArray
        long dataSize = ValueLayout.JAVA_FLOAT.byteSize() * n;
        long totalSize = dataSize;
        MemorySegment segment = Arena.ofAuto().allocate(totalSize);

        // Set the elements: element 0 is at byte 0
        for (int i = 0; i < n; i++) {
            segment.setAtIndex(ValueLayout.JAVA_FLOAT, i, 20 + i);
        }

        // Wrap the segment as a FloatArray: no copy, nothing written to it
        FloatArray floatArray = FloatArray.wrap(segment);

        // Verify the calculated size and data
        assertEquals(n, floatArray.getSize());
        for (int i = 0; i < n; i++) {
            assertEquals(20 + i, floatArray.get(i), 0.001f);
        }
    }

    @Test
    public void testWrapSegmentHalfFloat() {
        final int n = 10;

        // A segment holding the elements of a HalfFloatArray
        long dataSize = ValueLayout.JAVA_SHORT.byteSize() * n;
        long totalSize = dataSize;
        MemorySegment segment = Arena.ofAuto().allocate(totalSize);

        // Set the elements: element 0 is at byte 0
        for (int i = 0; i < n; i++) {
            segment.setAtIndex(ValueLayout.JAVA_SHORT, i, Float.floatToFloat16(20 + i));
        }

        // Wrap the segment as a HalfFloatArray: no copy, nothing written to it
        HalfFloatArray halfFloatArray = HalfFloatArray.wrap(segment);

        // Verify the calculated size and data
        assertEquals(n, halfFloatArray.getSize());
        for (int i = 0; i < n; i++) {
            assertEquals(20 + i, halfFloatArray.get(i).getFloat32(), 0.001f);
        }
    }

    @Test
    public void testWrapSegmentByte() {
        final int n = 10;

        // A segment holding the elements of a ByteArray
        long dataSize = ValueLayout.JAVA_BYTE.byteSize() * n;
        long totalSize = dataSize;
        MemorySegment segment = Arena.ofAuto().allocate(totalSize);

        // Set the elements: element 0 is at byte 0
        for (int i = 0; i < n; i++) {
            segment.setAtIndex(ValueLayout.JAVA_BYTE, i, (byte) (20 + i));
        }

        // Wrap the segment as a ByteArray: no copy, nothing written to it
        ByteArray byteArray = ByteArray.wrap(segment);

        // Verify the calculated size and data
        assertEquals(n, byteArray.getSize());
        for (int i = 0; i < n; i++) {
            assertEquals((byte) (20 + i), byteArray.get(i));
        }
    }

    @Test
    public void testWrapSegmentChar() {
        final int n = 10;

        // A segment holding the elements of a CharArray
        long dataSize = ValueLayout.JAVA_CHAR.byteSize() * n;
        long totalSize = dataSize;
        MemorySegment segment = Arena.ofAuto().allocate(totalSize);

        // Set the elements: element 0 is at byte 0
        for (int i = 0; i < n; i++) {
            segment.setAtIndex(ValueLayout.JAVA_CHAR, i, (char) (20 + i));
        }

        // Wrap the segment as a CharArray: no copy, nothing written to it
        CharArray charArray = CharArray.wrap(segment);

        // Verify the calculated size and data
        assertEquals(n, charArray.getSize());
        for (int i = 0; i < n; i++) {
            assertEquals((char) 20 + i, charArray.get(i));
        }
    }

    @Test
    public void testWrapSegmentDouble() {
        final int n = 10;

        // A segment holding the elements of a DoubleArray
        long dataSize = ValueLayout.JAVA_DOUBLE.byteSize() * n;
        long totalSize = dataSize;
        MemorySegment segment = Arena.ofAuto().allocate(totalSize);

        // Set the elements: element 0 is at byte 0
        for (int i = 0; i < n; i++) {
            segment.setAtIndex(ValueLayout.JAVA_DOUBLE, i, 20 + i);
        }

        // Wrap the segment as a DoubleArray: no copy, nothing written to it
        DoubleArray doubleArray = DoubleArray.wrap(segment);

        // Verify the calculated size and data
        assertEquals(n, doubleArray.getSize());
        for (int i = 0; i < n; i++) {
            assertEquals(20 + i, doubleArray.get(i), 0.001f);
        }
    }

    @Test
    public void testWrapSegmentInt8() {
        final int n = 10;

        // A segment holding the elements of a Int8Array
        long dataSize = ValueLayout.JAVA_BYTE.byteSize() * n;
        long totalSize = dataSize;
        MemorySegment segment = Arena.ofAuto().allocate(totalSize);

        // Set the elements: element 0 is at byte 0
        for (int i = 0; i < n; i++) {
            segment.setAtIndex(ValueLayout.JAVA_BYTE, i, (byte) (20 + i));
        }

        // Wrap the segment as a Int8Array: no copy, nothing written to it
        Int8Array int8Array = Int8Array.wrap(segment);

        // Verify the calculated size and data
        assertEquals(n, int8Array.getSize());
        for (int i = 0; i < n; i++) {
            assertEquals((byte) (20 + i), int8Array.get(i));
        }
    }

    @Test
    public void testWrapSegmentInt() {
        final int n = 10;

        // A segment holding the elements of a IntArray
        long dataSize = ValueLayout.JAVA_INT.byteSize() * n;
        long totalSize = dataSize;
        MemorySegment segment = Arena.ofAuto().allocate(totalSize);

        // Set the elements: element 0 is at byte 0
        for (int i = 0; i < n; i++) {
            segment.setAtIndex(ValueLayout.JAVA_INT, i, 20 + i);
        }

        // Wrap the segment as a IntArray: no copy, nothing written to it
        IntArray intArray = IntArray.wrap(segment);

        // Verify the calculated size and data
        assertEquals(n, intArray.getSize());
        for (int i = 0; i < n; i++) {
            assertEquals(20 + i, intArray.get(i));
        }
    }

    @Test
    public void testWrapSegmentLong() {
        final int n = 10;

        // A segment holding the elements of a LongArray
        long dataSize = ValueLayout.JAVA_LONG.byteSize() * n;
        long totalSize = dataSize;
        MemorySegment segment = Arena.ofAuto().allocate(totalSize);

        // Set the elements: element 0 is at byte 0
        for (int i = 0; i < n; i++) {
            segment.setAtIndex(ValueLayout.JAVA_LONG, i, 20 + i);
        }

        // Wrap the segment as a LongArray: no copy, nothing written to it
        LongArray longArray = LongArray.wrap(segment);

        // Verify the calculated size and data
        assertEquals(n, longArray.getSize());
        for (int i = 0; i < n; i++) {
            assertEquals(20 + i, longArray.get(i));
        }
    }

    @Test
    public void testWrapSegmentShort() {
        final int n = 10;

        // A segment holding the elements of a ShortArray
        long dataSize = ValueLayout.JAVA_SHORT.byteSize() * n;
        long totalSize = dataSize;
        MemorySegment segment = Arena.ofAuto().allocate(totalSize);

        // Set the elements: element 0 is at byte 0
        for (int i = 0; i < n; i++) {
            segment.setAtIndex(ValueLayout.JAVA_SHORT, i, (short) (20 + i));
        }

        // Wrap the segment as a ShortArray: no copy, nothing written to it
        ShortArray shortArray = ShortArray.wrap(segment);

        // Verify the calculated size and data
        assertEquals(n, shortArray.getSize());
        for (int i = 0; i < n; i++) {
            assertEquals((short) (20 + i), shortArray.get(i));
        }
    }

    public static void simpleAddition(DoubleArray a, DoubleArray b) {
        for (@Parallel int i = 0; i < b.getSize(); i++) {
            b.set(i, a.get(i) + 1);
        }
    }

    @Test
    public void testArrayFromMemorySegment() throws TornadoExecutionPlanException {
        final int numberOfElements = 256;

        double[] someArray = new double[numberOfElements];
        IntStream.range(0, numberOfElements).sequential().forEach(i -> {
            someArray[i] = i;
        });

        MemorySegment a = MemorySegment.ofArray(someArray);
        DoubleArray dataA = DoubleArray.fromSegment(a);

        DoubleArray dataB = new DoubleArray(numberOfElements);

        DoubleArray dataBSeq = new DoubleArray(numberOfElements);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, dataA) //
                .task("t0", TestAPI::simpleAddition, dataA, dataB) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, dataB);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        simpleAddition(dataA, dataBSeq);

        for (int i = 0; i < dataB.getSize(); i++) {
            assertEquals(dataBSeq.get(i), dataB.get(i), 0.01f);
        }
    }

    @Test
    public void testArrayFromBuffer() throws TornadoExecutionPlanException {
        final int numberOfElements = 256;

        double[] someArray = new double[numberOfElements];
        IntStream.range(0, numberOfElements).sequential().forEach(i -> {
            someArray[i] = i;
        });

        DoubleBuffer buffer = DoubleBuffer.allocate(someArray.length);
        buffer.put(someArray);
        buffer.flip();
        DoubleArray dataA = DoubleArray.fromDoubleBuffer(buffer);

        DoubleArray dataB = new DoubleArray(numberOfElements);

        DoubleArray dataBSeq = new DoubleArray(numberOfElements);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, dataA) //
                .task("t0", TestAPI::simpleAddition, dataA, dataB) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, dataB);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        simpleAddition(dataA, dataBSeq);

        for (int i = 0; i < dataB.getSize(); i++) {
            assertEquals(dataBSeq.get(i), dataB.get(i), 0.01f);
        }
    }

    // CHECKSTYLE:ON
}
