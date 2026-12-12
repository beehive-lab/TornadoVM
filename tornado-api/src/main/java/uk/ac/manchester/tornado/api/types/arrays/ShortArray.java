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
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * This class represents an array of shorts stored in native memory. The short data is stored in a {@link MemorySegment}, which represents a contiguous region of off-heap memory. The class also
 * encapsulates methods for setting and getting short values, for initializing the short array, and for converting the array to and from different representations.
 */
@SegmentElementSize(size = 2)
public final class ShortArray extends TornadoNativeArray {
    private static final int SHORT_BYTES = 2;
    private TornadoMemorySegment segment;
    private long numberOfElements;
    private int arrayHeaderSize;

    private int baseIndex;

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
        arrayHeaderSize = (int) TornadoNativeArray.ARRAY_HEADER;
        assert arrayHeaderSize >= 4;
        baseIndex = arrayHeaderSize / SHORT_BYTES;
        segmentByteSize = (long) numberOfElements * SHORT_BYTES + arrayHeaderSize;
        segment = new TornadoMemorySegment(segmentByteSize, numberOfElements);
    }

    /**
     * Constructs a new instance of the {@link ShortArray} by wrapping an existing {@link MemorySegment} without copying its contents.
     *
     * @param existingSegment
     *         The {@link MemorySegment} containing *both* the off-heap short *header* and *data*.
     */
    private ShortArray(MemorySegment existingSegment) {
        this.arrayHeaderSize = (int) TornadoNativeArray.ARRAY_HEADER;
        this.baseIndex = arrayHeaderSize / SHORT_BYTES;

        // Calculate number of elements from segment size
        long dataSize = existingSegment.byteSize() - arrayHeaderSize;
        this.numberOfElements = toNumElements(dataSize, SHORT_BYTES);

        // Set up the segment and initialize header
        this.segmentByteSize = existingSegment.byteSize();
        this.segment = new TornadoMemorySegment(existingSegment);
        this.segment.getSegment().setAtIndex(JAVA_LONG, 0, numberOfElements);

    }

    /**
     * Wraps headerless host data. See {@link #wrap(MemorySegment)}.
     */
    private ShortArray(MemorySegment data, long numberOfElements) {
        this.numberOfElements = numberOfElements;
        this.arrayHeaderSize = 0;
        this.baseIndex = 0;
        this.segmentByteSize = data.byteSize() + TornadoNativeArray.ARRAY_HEADER;
        this.segment = new TornadoMemorySegment(data);
        markAsHostHeaderless(numberOfElements);
    }

    /**
     * Wraps native host memory that holds only short elements, with no TornadoVM array header in front
     * of them, without copying it. Element {@code i} is at byte {@code i * SHORT_BYTES} of {@code data}, and
     * reads and writes on the array go straight to that memory.
     *
     * <p>
     * The device copy still starts with a header, so kernels use the array like any other,
     * {@code getSize()} included. The array keeps that header itself and the runtime writes it next to
     * the data on every transfer to the device. {@link #getSegmentWithHeader()} is not available, since
     * the host memory has no header.
     * </p>
     *
     * <p>
     * The memory stays the caller's: TornadoVM writes into it only when copying results back from the
     * device and never frees it, so keep its arena open while the array is in use. A read-only segment,
     * such as a read-only file mapping, can be used as kernel input but cannot be copied back into.
     * </p>
     *
     * @param data
     *         native memory whose size is a multiple of the element size and whose address is aligned to it.
     * @return A {@link ShortArray} backed by {@code data}.
     * @throws IllegalArgumentException
     *         if {@code data} is not native memory, or its size or address does not fit the element size.
     */
    public static ShortArray wrap(MemorySegment data) {
        return new ShortArray(data, checkWrappable(data, SHORT_BYTES));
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
        MemorySegment.copy(segment, 0, shortArray.segment.getSegment(), (long) shortArray.baseIndex * SHORT_BYTES, byteSize);
        return shortArray;
    }

    /**
     * Creates a new instance of the {@link ShortArray} class by wrapping an existing {@link MemorySegment} without copying its contents.
     *
     * @param segment
     *         The {@link MemorySegment} containing *both* the off-heap short *header* and *data*.
     * @return A new {@link ShortArray} instance that wraps the given segment.
     */
    public static ShortArray fromSegmentShallow(MemorySegment segment) {
        return new ShortArray(segment);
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
        segment.setAtIndex(index, value, baseIndex);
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
        segment.setAtIndex(index, value, baseIndex);
    }

    /**
     * Gets the short value stored at the specified index of the {@link ShortArray} instance.
     *
     * @param index
     *         The index of which to retrieve the short value.
     * @return
     */
    public short get(int index) {
        return segment.getShortAtIndex(index, baseIndex);
    }

    /**
     * Gets the short value stored at the specified index of the {@link ShortArray} instance.
     *
     * @param index
     *         The index of which to retrieve the short value.
     * @return
     */
    public short get(long index) {
        return segment.getShortAtIndex(index, baseIndex);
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
            segment.fill(baseIndex, numberOfElements, SHORT_BYTES, (byte) 0);
        } else if (numberOfElements > 0) {
            segment.setAtIndex(0L, value, baseIndex);
            segment.replicateFirstElement(baseIndex, numberOfElements, SHORT_BYTES);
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
        return isHostHeaderless() ? segment.getSegment() : segment.getSegment().asSlice(arrayHeaderSize);
    }

    /**
     * Returns the underlying {@link MemorySegment} of the {@link ShortArray} instance, including the header.
     *
     * @return The {@link MemorySegment} associated with the {@link ShortArray} instance.
     */
    @Override
    public MemorySegment getSegmentWithHeader() {
        checkHasHostHeader("getSegmentWithHeader()");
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
        return segmentByteSize - TornadoNativeArray.ARRAY_HEADER;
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

        long sliceOffsetInBytes = arrayHeaderSize + (long) offset * SHORT_BYTES;
        long sliceByteLength = (long) length * SHORT_BYTES;
        MemorySegment sliceSegment = segment.getSegment().asSlice(sliceOffsetInBytes, sliceByteLength);
        ShortArray slice = fromSegment(sliceSegment);
        return slice;
    }
}
