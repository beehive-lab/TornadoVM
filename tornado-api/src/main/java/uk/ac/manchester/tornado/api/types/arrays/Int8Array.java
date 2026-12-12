/*
 * Copyright (c) 2025, APT Group, Department of Computer Science,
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

import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.internal.annotations.SegmentElementSize;

import java.lang.foreign.MemorySegment;
import java.util.Arrays;

import static java.lang.foreign.ValueLayout.JAVA_BYTE;

@SegmentElementSize(size = 1)
public final class Int8Array extends TornadoNativeArray {
    private static final int INT8_BYTES = 1;
    private TornadoMemorySegment segment;

    private long numberOfElements;

    private long segmentByteSize;

    /**
     * Constructs a new instance of the {@link Int8Array} that will store a user-specified number of elements.
     *
     * @param numberOfElements
     *         The number of elements in the array.
     */
    public Int8Array(int numberOfElements) {
        this((long) numberOfElements);
    }

    /**
     * Constructs a new instance of the {@link Int8Array} that will store a user-specified number of elements. The number of elements can exceed
     * {@link Integer#MAX_VALUE}; access such arrays with the {@code long}-index accessors.
     *
     * @param numberOfElements
     *         The number of elements in the array.
     */
    public Int8Array(long numberOfElements) {
        this.numberOfElements = checkNumElements(numberOfElements);
        segmentByteSize = (long) numberOfElements * INT8_BYTES;
        segment = new TornadoMemorySegment(segmentByteSize);
    }

    /**
     * Constructs a new instance of the {@link Int8Array} by wrapping an existing {@link MemorySegment} without copying its contents.
     *
     * @param existingSegment
     *         The {@link MemorySegment} holding the elements, element 0 at offset 0.
     */
    private Int8Array(MemorySegment existingSegment) {
        // Calculate number of elements from segment size
        long dataSize = existingSegment.byteSize();
        this.numberOfElements = toNumElements(dataSize, INT8_BYTES);
        // The segment holds the elements only, and is not written to
        this.segmentByteSize = existingSegment.byteSize();
        this.segment = new TornadoMemorySegment(existingSegment);
    }

    /**
     * Constructs a new {@link Int8Array} instance by concatenating the contents of the given array of {@link Int8Array} instances.
     *
     * @param arrays
     *         An array of {@link Int8Array} instances to be concatenated into the new instance.
     */
    public Int8Array(Int8Array... arrays) {
        concat(arrays);
    }

    /**
     * Internal method used to create a new instance of the {@link Int8Array} from on-heap data.
     *
     * @param values
     *         The on-heap byte array to create the instance from.
     * @return A new {@link Int8Array} instance, initialized with values of the on-heap byte array.
     */
    private static Int8Array createSegment(byte[] values) {
        Int8Array array = new Int8Array(values.length);
        // one bulk copy rather than a bounds-checked store per element
        MemorySegment.copy(values, 0, array.getSegment(), JAVA_BYTE, 0, values.length);
        return array;
    }

    /**
     * Creates a new instance of the {@link Int8Array} class from an on-heap byte.
     *
     * @param values
     *         The on-heap byte array to create the instance from.
     * @return A new {@link Int8Array} instance, initialized with values of the on-heap byte array.
     */
    public static Int8Array fromArray(byte[] values) {
        return createSegment(values);
    }

    /**
     * Creates a new instance of the {@link Int8Array} class from a set of byte values.
     *
     * @param values
     *         The byte values to initialize the array with.
     * @return A new {@link Int8Array} instance, initialized with the given values.
     */
    public static Int8Array fromElements(byte... values) {
        return createSegment(values);
    }

    /**
     * Creates a new instance of the {@link Int8Array} class from a {@link MemorySegment}.
     *
     * @param segment
     *         The {@link MemorySegment} containing the off-heap byte int8 data.
     * @return A new {@link Int8Array} instance, initialized with the segment data.
     */
    public static Int8Array fromSegment(MemorySegment segment) {
        long numElements = toNumElements(segment.byteSize(), INT8_BYTES);
        Int8Array int8Array = new Int8Array(numElements);
        MemorySegment.copy(segment, 0, int8Array.segment.getSegment(), 0, numElements);
        return int8Array;
    }

    /**
     * Wraps an existing {@link MemorySegment} without copying it: element 0 of the array is byte 0 of the
     * segment, its length is the segment's size in elements, and nothing is written to the segment. The array
     * and the segment share their storage, and the segment must stay alive while the array is in use.
     *
     * @param segment
     *         native memory whose size is a whole number of elements and whose address is aligned to the
     *         element size; it may be empty
     * @return A new {@link Int8Array} backed by {@code segment}.
     * @throws IllegalArgumentException
     *         if the segment is not native, is not aligned to the element size, or is not a whole number of
     *         elements long
     */
    public static Int8Array wrap(MemorySegment segment) {
        return new Int8Array(checkWrappable(segment, INT8_BYTES));
    }

    /**
     * Factory method to initialize a {@link Int8Array}. This method can be invoked from a Task-Graph.
     *
     * @param array
     *         Input Array.
     * @param value
     *         The byte int8 value to initialize the {@code Int8Array} instance with.
     */
    public static void initialize(Int8Array array, byte value) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, value);
        }
    }

    /**
     * Concatenates multiple {@link Int8Array} instances into a single {@link Int8Array}.
     *
     * @param arrays
     *         Variable number of {@link Int8Array} objects to be concatenated.
     * @return A new {@link Int8Array} instance containing all the elements of the input arrays, concatenated in the order they were provided.
     */
    public static Int8Array concat(Int8Array... arrays) {
        long newSize = checkNumElements(Arrays.stream(arrays).mapToLong(Int8Array::getSizeLong).sum());
        Int8Array concatArray = new Int8Array(newSize);
        long currentPositionBytes = 0;
        for (Int8Array array : arrays) {
            MemorySegment.copy(array.getSegment(), 0, concatArray.getSegment(), currentPositionBytes, array.getNumBytesOfSegment());
            currentPositionBytes += array.getNumBytesOfSegment();
        }
        return concatArray;
    }

    /**
     * Converts the byte array data from off-heap to on-heap, by copying the values of a {@link Int8Array} instance into a new on-heap byte array.
     *
     * @return A new on-heap byte array, initialized with the values stored in the {@link Int8Array} instance.
     */
    public byte[] toHeapArray() {
        byte[] outputArray = new byte[getSize()];
        // one bulk copy rather than a bounds-checked load per element
        MemorySegment.copy(getSegment(), JAVA_BYTE, 0, outputArray, 0, outputArray.length);
        return outputArray;
    }

    /**
     * Sets the byte value at a specified index of the {@link Int8Array} instance.
     *
     * @param index
     *         The index at which to set the byte value.
     * @param value
     *         The byte value to store at the specified index.
     */
    public void set(int index, byte value) {
        segment.setAtIndex(index, value);
    }

    /**
     * Sets the byte value at a specified index of the {@link Int8Array} instance.
     *
     * @param index
     *         The index at which to set the byte value.
     * @param value
     *         The byte value to store at the specified index.
     */
    public void set(long index, byte value) {
        segment.setAtIndex(index, value);
    }

    /**
     * Gets the byte value stored at the specified index of the {@link Int8Array} instance.
     *
     * @param index
     *         The index of which to retrieve the byte value.
     * @return
     */
    public byte get(int index) {
        return segment.getByteAtIndex(index);
    }

    /**
     * Gets the byte value stored at the specified index of the {@link Int8Array} instance.
     *
     * @param index
     *         The index of which to retrieve the byte value.
     * @return
     */
    public byte get(long index) {
        return segment.getByteAtIndex(index);
    }

    /**
     * Sets all the values of the {@link Int8Array} instance to zero.
     */
    @Override
    public void clear() {
        init((byte) 0);
    }

    @Override
    public int getElementSize() {
        return INT8_BYTES;
    }

    /**
     * Initializes all the elements of the {@link Int8Array} instance with a specified value.
     *
     * @param value
     *         The byte value to initialize the {@link Int8Array} instance with.
     */
    public void init(byte value) {
        segment.fill(numberOfElements, INT8_BYTES, value);
    }

    /**
     * Returns the number of byte (int 8) elements stored in the {@link Int8Array} instance.
     *
     * @return
     */
    @Override
    public int getSize() {
        return toIntSize(numberOfElements);
    }

    @Override
    public long getSizeLong() {
        return numberOfElements;
    }

    /**
     * Returns the underlying {@link MemorySegment} of the {@link Int8Array} instance.
     *
     * @return The {@link MemorySegment} associated with the {@link Int8Array} instance.
     */
    @Override
    public MemorySegment getSegment() {
        return segment.getSegment();
    }

    /**
     * Returns the underlying {@link MemorySegment} of the {@link Int8Array} instance, including the header.
     *
     * @return The {@link MemorySegment} associated with the {@link Int8Array} instance.
     */
    @Override
    public MemorySegment getSegmentWithHeader() {
        return segment.getSegment();
    }

    /**
     * Returns the total number of bytes that the {@link MemorySegment}, associated with the {@link Int8Array} instance, occupies.
     *
     * @return The total number of bytes of the {@link MemorySegment}.
     */
    @Override
    public long getNumBytesOfSegmentWithHeader() {
        return segmentByteSize;
    }

    /**
     * Returns the number of bytes of the {@link MemorySegment} that is associated with the {@link Int8Array} instance, excluding the header bytes.
     *
     * @return The number of bytes of the raw data in the {@link MemorySegment}.
     */
    @Override
    public long getNumBytesOfSegment() {
        return segmentByteSize;
    }

    /**
     * Extracts a slice of elements from a given {@link Int8Array}, creating a new {@link Int8Array} instance.
     *
     * @param offset
     *         The starting index from which to begin the slice, inclusive.
     * @param length
     *         The number of elements to include in the slice.
     * @return A new {@link Int8Array} instance representing the specified slice of the original array.
     * @throws IllegalArgumentException
     *         if the specified slice is out of the bounds of the original array.
     */
    public Int8Array slice(int offset, int length) {
        return slice((long) offset, (long) length);
    }

    /**
     * Extracts a slice of elements using {@code long} bounds. See {@link #slice(int, int)}.
     */
    public Int8Array slice(long offset, long length) {
        if (offset < 0 || length < 0 || offset > numberOfElements - length) {
            throw new IllegalArgumentException("Slice out of bounds");
        }

        long sliceOffsetInBytes = offset;
        long sliceByteLength = length;
        MemorySegment sliceSegment = segment.getSegment().asSlice(sliceOffsetInBytes, sliceByteLength);
        Int8Array slice = fromSegment(sliceSegment);
        return slice;
    }
}
