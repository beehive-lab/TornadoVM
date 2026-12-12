/*
 * Copyright (c) 2013-2024, APT Group, Department of Computer Science,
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
import java.nio.ShortBuffer;
import java.util.Arrays;

import static java.lang.foreign.ValueLayout.JAVA_SHORT;

/**
 * This class represents an array of shorts stored in native memory. The short data is stored in a {@link MemorySegment}, which represents a contiguous region of off-heap memory. The class also
 * encapsulates methods for setting and getting short values, for initializing the short array, and for converting the array to and from different representations.
 */
@SegmentElementSize(size = 2)
public final class ShortArray extends TornadoNativeArray {
    private static final int SHORT_BYTES = 2;
    private TornadoMemorySegment segment;
    private long numberOfElements;

    private long segmentByteSize;

    /**
     * Constructs a new instance of the {@link ShortArray} that will store a user-specified number of elements.
     *
     * @param numberOfElements
     *         The number of elements in the array.
     */
    public ShortArray(int numberOfElements) {
        this((long) numberOfElements);
    }

    /**
     * Constructs a new instance of the {@link ShortArray} that will store a user-specified number of elements. The number of elements can exceed
     * {@link Integer#MAX_VALUE}; access such arrays with the {@code long}-index accessors.
     *
     * @param numberOfElements
     *         The number of elements in the array.
     */
    public ShortArray(long numberOfElements) {
        this.numberOfElements = checkNumElements(numberOfElements);
        segmentByteSize = (long) numberOfElements * SHORT_BYTES;
        segment = new TornadoMemorySegment(segmentByteSize);
    }

    /**
     * Constructs a new instance of the {@link ShortArray} by wrapping an existing {@link MemorySegment} without copying its contents.
     *
     * @param existingSegment
     *         The {@link MemorySegment} holding the elements, element 0 at offset 0.
     */
    private ShortArray(MemorySegment existingSegment) {
        // Calculate number of elements from segment size
        long dataSize = existingSegment.byteSize();
        this.numberOfElements = toNumElements(dataSize, SHORT_BYTES);
        // The segment holds the elements only, and is not written to
        this.segmentByteSize = existingSegment.byteSize();
        this.segment = new TornadoMemorySegment(existingSegment);

    }

    /**
     * Constructs a new {@link ShortArray} instance by concatenating the contents of the given array of {@link ShortArray} instances.
     *
     * @param arrays
     *         An array of {@link ShortArray} instances to be concatenated into the new instance.
     */
    public ShortArray(ShortArray... arrays) {
        concat(arrays);
    }

    /**
     * Internal method used to create a new instance of the {@link ShortArray} from on-heap data.
     *
     * @param values
     *         The on-heap short array to create the instance from.
     * @return A new {@link ShortArray} instance, initialized with values of the on-heap short array.
     */
    private static ShortArray createSegment(short[] values) {
        ShortArray array = new ShortArray(values.length);
        // one bulk copy rather than a bounds-checked store per element
        MemorySegment.copy(values, 0, array.getSegment(), JAVA_SHORT, 0, values.length);
        return array;
    }

    /**
     * Creates a new instance of the {@link ShortArray} class from an on-heap short array.
     *
     * @param values
     *         The on-heap short array to create the instance from.
     * @return A new {@link ShortArray} instance, initialized with values of the on-heap short array.
     */
    public static ShortArray fromArray(short[] values) {
        return createSegment(values);
    }

    /**
     * Creates a new instance of the {@link ShortArray} class from a set of short values.
     *
     * @param values
     *         The short values to initialize the array with.
     * @return A new {@link ShortArray} instance, initialized with the given values.
     */
    public static ShortArray fromElements(short... values) {
        return createSegment(values);
    }

    /**
     * Creates a new instance of the {@link ShortArray} class from a {@link MemorySegment}.
     *
     * @param segment
     *         The {@link MemorySegment} containing the off-heap short data.
     * @return A new {@link ShortArray} instance, initialized with the segment data.
     */
    public static ShortArray fromSegment(MemorySegment segment) {
        long byteSize = segment.byteSize();
        long numElements = toNumElements(byteSize, SHORT_BYTES);
        ShortArray shortArray = new ShortArray(numElements);
        MemorySegment.copy(segment, 0, shortArray.segment.getSegment(), 0, byteSize);
        return shortArray;
    }

    /**
     * Wraps an existing {@link MemorySegment} without copying it: element 0 of the array is byte 0 of the
     * segment, its length is the segment's size in elements, and nothing is written to the segment. The array
     * and the segment share their storage, and the segment must stay alive while the array is in use.
     *
     * @param segment
     *         native memory whose size is a whole number of elements and whose address is aligned to the
     *         element size; it may be empty
     * @return A new {@link ShortArray} backed by {@code segment}.
     * @throws IllegalArgumentException
     *         if the segment is not native, is not aligned to the element size, or is not a whole number of
     *         elements long
     */
    public static ShortArray wrap(MemorySegment segment) {
        return new ShortArray(checkWrappable(segment, SHORT_BYTES));
    }

    /**
     * Creates a new instance of the {@link ShortArray} class from a {@link ShortBuffer}.
     *
     * @param buffer
     *         The {@link ShortBuffer} containing the short data.
     * @return A new {@link ShortArray} instance, initialized with the buffer data.
     */
    public static ShortArray fromShortBuffer(ShortBuffer buffer) {
        int numElements = buffer.remaining();
        ShortArray shortArray = new ShortArray(numElements);
        shortArray.getSegment().copyFrom(MemorySegment.ofBuffer(buffer));
        return shortArray;
    }

    /**
     * Factory method to initialize a {@link ShortArray}. This method can be invoked from a Task-Graph.
     *
     * @param array
     *         Input Array.
     * @param value
     *         The float value to initialize the {@code ShortArray} instance with.
     */
    public static void initialize(ShortArray array, short value) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, value);
        }
    }

    /**
     * Concatenates multiple {@link ShortArray} instances into a single {@link ShortArray}.
     *
     * @param arrays
     *         Variable number of {@link ShortArray} objects to be concatenated.
     * @return A new {@link ShortArray} instance containing all the elements of the input arrays, concatenated in the order they were provided.
     */
    public static ShortArray concat(ShortArray... arrays) {
        long newSize = checkNumElements(Arrays.stream(arrays).mapToLong(ShortArray::getSizeLong).sum());
        ShortArray concatArray = new ShortArray(newSize);
        long currentPositionBytes = 0;
        for (ShortArray array : arrays) {
            MemorySegment.copy(array.getSegment(), 0, concatArray.getSegment(), currentPositionBytes, array.getNumBytesOfSegment());
            currentPositionBytes += array.getNumBytesOfSegment();
        }
        return concatArray;
    }

    /**
     * Converts the short data from off-heap to on-heap, by copying the values of a {@link ShortArray} instance into a new on-heap array.
     *
     * @return A new on-heap short array, initialized with the values stored in the {@link ShortArray} instance.
     */
    public short[] toHeapArray() {
        short[] outputArray = new short[getSize()];
        // one bulk copy rather than a bounds-checked load per element
        MemorySegment.copy(getSegment(), JAVA_SHORT, 0, outputArray, 0, outputArray.length);
        return outputArray;
    }

    /**
     * Sets the short value at a specified index of the {@link ShortArray} instance.
     *
     * @param index
     *         The index at which to set the short value.
     * @param value
     *         The short value to store at the specified index.
     */
    public void set(int index, short value) {
        segment.setAtIndex(index, value);
    }

    /**
     * Sets the short value at a specified index of the {@link ShortArray} instance.
     *
     * @param index
     *         The index at which to set the short value.
     * @param value
     *         The short value to store at the specified index.
     */
    public void set(long index, short value) {
        segment.setAtIndex(index, value);
    }

    /**
     * Gets the short value stored at the specified index of the {@link ShortArray} instance.
     *
     * @param index
     *         The index of which to retrieve the short value.
     * @return
     */
    public short get(int index) {
        return segment.getShortAtIndex(index);
    }

    /**
     * Gets the short value stored at the specified index of the {@link ShortArray} instance.
     *
     * @param index
     *         The index of which to retrieve the short value.
     * @return
     */
    public short get(long index) {
        return segment.getShortAtIndex(index);
    }

    /**
     * Sets all the values of the {@link ShortArray} instance to zero.
     */
    @Override
    public void clear() {
        init((short) 0);
    }

    @Override
    public int getElementSize() {
        return SHORT_BYTES;
    }

    /**
     * Initializes all the elements of the {@link ShortArray} instance with a specified value.
     *
     * @param value
     *         The short value to initialize the {@link ShortArray} instance with.
     */
    public void init(short value) {
        if (value == 0) {
            segment.fill(numberOfElements, SHORT_BYTES, (byte) 0);
        } else if (numberOfElements > 0) {
            segment.setAtIndex(0L, value);
            segment.replicateFirstElement(numberOfElements, SHORT_BYTES);
        }
    }

    /**
     * Returns the number of short elements stored in the {@link ShortArray} instance.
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
     * Returns the underlying {@link MemorySegment} of the {@link ShortArray} instance.
     *
     * @return The {@link MemorySegment} associated with the {@link ShortArray} instance.
     */
    @Override
    public MemorySegment getSegment() {
        return segment.getSegment();
    }

    /**
     * Returns the underlying {@link MemorySegment} of the {@link ShortArray} instance, including the header.
     *
     * @return The {@link MemorySegment} associated with the {@link ShortArray} instance.
     */
    @Override
    public MemorySegment getSegmentWithHeader() {
        return segment.getSegment();
    }

    /**
     * Returns the total number of bytes that the {@link MemorySegment}, associated with the {@link ShortArray} instance, occupies.
     *
     * @return The total number of bytes of the {@link MemorySegment}.
     */
    @Override
    public long getNumBytesOfSegmentWithHeader() {
        return segmentByteSize;
    }

    /**
     * Returns the number of bytes of the {@link MemorySegment} that is associated with the {@link ShortArray} instance, excluding the header bytes.
     *
     * @return The number of bytes of the raw data in the {@link MemorySegment}.
     */
    @Override
    public long getNumBytesOfSegment() {
        return segmentByteSize;
    }

    /**
     * Extracts a slice of elements from a given {@link ShortArray}, creating a new {@link ShortArray} instance.
     *
     * @param offset
     *         The starting index from which to begin the slice, inclusive.
     * @param length
     *         The number of elements to include in the slice.
     * @return A new {@link ShortArray} instance representing the specified slice of the original array.
     * @throws IllegalArgumentException
     *         if the specified slice is out of the bounds of the original array.
     */
    public ShortArray slice(int offset, int length) {
        return slice((long) offset, (long) length);
    }

    /**
     * Extracts a slice of elements using {@code long} bounds. See {@link #slice(int, int)}.
     */
    public ShortArray slice(long offset, long length) {
        if (offset < 0 || length < 0 || offset > numberOfElements - length) {
            throw new IllegalArgumentException("Slice out of bounds");
        }

        long sliceOffsetInBytes = (long) offset * SHORT_BYTES;
        long sliceByteLength = (long) length * SHORT_BYTES;
        MemorySegment sliceSegment = segment.getSegment().asSlice(sliceOffsetInBytes, sliceByteLength);
        ShortArray slice = fromSegment(sliceSegment);
        return slice;
    }
}
