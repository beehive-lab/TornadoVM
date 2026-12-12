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
import java.nio.CharBuffer;
import java.util.Arrays;

import static java.lang.foreign.ValueLayout.JAVA_CHAR;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * This class represents an array of characters stored in native memory. The char data is stored in a {@link MemorySegment}, which represents a contiguous region of off-heap memory. The class also
 * encapsulates methods for setting and getting char values, for initializing the char array, and for converting the array to and from different representations.
 */
@SegmentElementSize(size = 2)
public final class CharArray extends TornadoNativeArray {
    private static final int CHAR_BYTES = 2;
    private TornadoMemorySegment segment;
    private long numberOfElements;
    private int arrayHeaderSize;

    private int baseIndex;

    private long segmentByteSize;

    /**
     * Constructs a new instance of the {@link CharArray} that will store a user-specified number of elements.
     *
     * @param numberOfElements
     *         The number of elements in the array.
     */
    public CharArray(int numberOfElements) {
        this((long) numberOfElements);
    }

    /**
     * Constructs a new instance of the {@link CharArray} that will store a user-specified number of elements. The number of elements can exceed
     * {@link Integer#MAX_VALUE}; access such arrays with the {@code long}-index accessors.
     *
     * @param numberOfElements
     *         The number of elements in the array.
     */
    public CharArray(long numberOfElements) {
        this.numberOfElements = checkNumElements(numberOfElements);
        arrayHeaderSize = (int) TornadoNativeArray.ARRAY_HEADER;
        baseIndex = arrayHeaderSize / CHAR_BYTES;
        segmentByteSize = (long) numberOfElements * CHAR_BYTES + arrayHeaderSize;
        segment = new TornadoMemorySegment(segmentByteSize, numberOfElements);
    }

    /**
     * Constructs a new instance of the {@link CharArray} by wrapping an existing {@link MemorySegment} without copying its contents.
     *
     * @param existingSegment
     *         The {@link MemorySegment} containing *both* the off-heap char *header* and *data*.
     */
    private CharArray(MemorySegment existingSegment) {
        this.arrayHeaderSize = (int) TornadoNativeArray.ARRAY_HEADER;
        this.baseIndex = arrayHeaderSize / CHAR_BYTES;

        // Calculate number of elements from segment size
        long dataSize = existingSegment.byteSize() - arrayHeaderSize;
        this.numberOfElements = toNumElements(dataSize, CHAR_BYTES);

        // Set up the segment and initialize header
        this.segmentByteSize = existingSegment.byteSize();
        this.segment = new TornadoMemorySegment(existingSegment);
        this.segment.getSegment().setAtIndex(JAVA_LONG, 0, numberOfElements);
    }

    /**
     * Wraps headerless host data. See {@link #wrap(MemorySegment)}.
     */
    private CharArray(MemorySegment data, long numberOfElements) {
        this.numberOfElements = numberOfElements;
        this.arrayHeaderSize = 0;
        this.baseIndex = 0;
        this.segmentByteSize = data.byteSize() + TornadoNativeArray.ARRAY_HEADER;
        this.segment = new TornadoMemorySegment(data);
        markAsHostHeaderless(numberOfElements);
    }

    /**
     * Wraps native host memory that holds only char elements, with no TornadoVM array header in front
     * of them, without copying it. Element {@code i} is at byte {@code i * CHAR_BYTES} of {@code data}, and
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
     * @return A {@link CharArray} backed by {@code data}.
     * @throws IllegalArgumentException
     *         if {@code data} is not native memory, or its size or address does not fit the element size.
     */
    public static CharArray wrap(MemorySegment data) {
        return new CharArray(data, checkWrappable(data, CHAR_BYTES));
    }

    /**
     * Constructs a new {@link CharArray} instance by concatenating the contents of the given array of {@link CharArray} instances.
     *
     * @param arrays
     *         An array of {@link CharArray} instances to be concatenated into the new instance.
     */
    public CharArray(CharArray... arrays) {
        concat(arrays);
    }

    /**
     * Internal method used to create a new instance of the {@link CharArray} from on-heap data.
     *
     * @param values
     *         The on-heap char array to create the instance from.
     * @return A new {@link CharArray} instance, initialized with values of the on-heap char array.
     */
    private static CharArray createSegment(char[] values) {
        CharArray array = new CharArray(values.length);
        // one bulk copy rather than a bounds-checked store per element
        MemorySegment.copy(values, 0, array.getSegment(), JAVA_CHAR, 0, values.length);
        return array;
    }

    /**
     * Creates a new instance of the {@link CharArray} class from an on-heap char array.
     *
     * @param values
     *         The on-heap char array to create the instance from.
     * @return A new {@link CharArray} instance, initialized with values of the on-heap char array.
     */
    public static CharArray fromArray(char[] values) {
        return createSegment(values);
    }

    /**
     * Creates a new instance of the {@link CharArray} class from a set of char values.
     *
     * @param values
     *         The char values to initialize the array with.
     * @return A new {@link CharArray} instance, initialized with the given values.
     */
    public static CharArray fromElements(char... values) {
        return createSegment(values);
    }

    /**
     * Creates a new instance of the {@link CharArray} class from a {@link MemorySegment}.
     *
     * @param segment
     *         The {@link MemorySegment} containing the off-heap char data.
     * @return A new {@link CharArray} instance, initialized with the segment data.
     */
    public static CharArray fromSegment(MemorySegment segment) {
        long byteSize = segment.byteSize();
        long numElements = toNumElements(byteSize, CHAR_BYTES);
        CharArray charArray = new CharArray(numElements);
        MemorySegment.copy(segment, 0, charArray.segment.getSegment(), (long) charArray.baseIndex * CHAR_BYTES, byteSize);
        return charArray;
    }

    /**
     * Creates a new instance of the {@link CharArray} class by wrapping an existing {@link MemorySegment} without copying its contents.
     *
     * @param segment
     *         The {@link MemorySegment} containing *both* the off-heap char *header* and *data*.
     * @return A new {@link CharArray} instance that wraps the given segment.
     */
    public static CharArray fromSegmentShallow(MemorySegment segment) {
        return new CharArray(segment);
    }

    /**
     * Creates a new instance of the {@link CharArray} class from a {@link CharBuffer}.
     *
     * @param buffer
     *         The {@link CharBuffer} containing the float data.
     * @return A new {@link CharArray} instance, initialized with the buffer data.
     */
    public static CharArray fromCharBuffer(CharBuffer buffer) {
        int numElements = buffer.remaining();
        CharArray charArray = new CharArray(numElements);
        charArray.getSegment().copyFrom(MemorySegment.ofBuffer(buffer));
        return charArray;
    }

    /**
     * Factory method to initialize a {@link CharArray}. This method can be invoked from a Task-Graph.
     *
     * @param array
     *         Input Array.
     * @param value
     *         The float value to initialize the {@code CharArray} instance with.
     */
    public static void initialize(CharArray array, char value) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, value);
        }
    }

    /**
     * Concatenates multiple {@link CharArray} instances into a single {@link CharArray}.
     *
     * @param arrays
     *         Variable number of {@link CharArray} objects to be concatenated.
     * @return A new {@link CharArray} instance containing all the elements of the input arrays, concatenated in the order they were provided.
     */
    public static CharArray concat(CharArray... arrays) {
        long newSize = checkNumElements(Arrays.stream(arrays).mapToLong(CharArray::getSizeLong).sum());
        CharArray concatArray = new CharArray(newSize);
        long currentPositionBytes = 0;
        for (CharArray array : arrays) {
            MemorySegment.copy(array.getSegment(), 0, concatArray.getSegment(), currentPositionBytes, array.getNumBytesOfSegment());
            currentPositionBytes += array.getNumBytesOfSegment();
        }
        return concatArray;
    }

    /**
     * Sets all the values of the {@link CharArray} instance to \u0000, the default char value.
     */
    @Override
    public void clear() {
        init('\u0000');
    }

    @Override
    public int getElementSize() {
        return CHAR_BYTES;
    }

    /**
     * Converts the char data from off-heap to on-heap, by copying the values of a {@link CharArray} instance into a new on-heap array.
     *
     * @return A new on-heap char array, initialized with the values stored in the {@link CharArray} instance.
     */
    public char[] toHeapArray() {
        char[] outputArray = new char[getSize()];
        // one bulk copy rather than a bounds-checked load per element
        MemorySegment.copy(getSegment(), JAVA_CHAR, 0, outputArray, 0, outputArray.length);
        return outputArray;
    }

    /**
     * Sets the char value at a specified index of the {@link CharArray} instance.
     *
     * @param index
     *         The index at which to set the char value.
     * @param value
     *         The char value to store at the specified index.
     */
    public void set(int index, char value) {
        segment.setAtIndex(index, value, baseIndex);
    }

    /**
     * Sets the char value at a specified index of the {@link CharArray} instance.
     *
     * @param index
     *         The index at which to set the char value.
     * @param value
     *         The char value to store at the specified index.
     */
    public void set(long index, char value) {
        segment.setAtIndex(index, value, baseIndex);
    }

    /**
     * Gets the char value stored at the specified index of the {@link CharArray} instance.
     *
     * @param index
     *         The index of which to retrieve the char value.
     * @return
     */
    public char get(int index) {
        return segment.getCharAtIndex(index, baseIndex);
    }

    /**
     * Gets the char value stored at the specified index of the {@link CharArray} instance.
     *
     * @param index
     *         The index of which to retrieve the char value.
     * @return
     */
    public char get(long index) {
        return segment.getCharAtIndex(index, baseIndex);
    }

    /**
     * Initializes all the elements of the {@link CharArray} instance with a specified value.
     *
     * @param value
     *         The char value to initialize the {@link ByteArray} instance with.
     */
    public void init(char value) {
        if (value == '\u0000') {
            segment.fill(baseIndex, numberOfElements, CHAR_BYTES, (byte) 0);
        } else if (numberOfElements > 0) {
            segment.setAtIndex(0L, value, baseIndex);
            segment.replicateFirstElement(baseIndex, numberOfElements, CHAR_BYTES);
        }
    }

    /**
     * Returns the number of char elements stored in the {@link CharArray} instance.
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
     * Returns the underlying {@link MemorySegment} of the {@link CharArray} instance.
     *
     * @return The {@link MemorySegment} associated with the {@link CharArray} instance.
     */
    @Override
    public MemorySegment getSegment() {
        return isHostHeaderless() ? segment.getSegment() : segment.getSegment().asSlice(arrayHeaderSize);
    }

    /**
     * Returns the underlying {@link MemorySegment} of the {@link CharArray} instance, including the header.
     *
     * @return The {@link MemorySegment} associated with the {@link CharArray} instance.
     */
    @Override
    public MemorySegment getSegmentWithHeader() {
        checkHasHostHeader("getSegmentWithHeader()");
        return segment.getSegment();
    }

    /**
     * Returns the total number of bytes that the {@link MemorySegment}, associated with the {@link CharArray} instance, occupies.
     *
     * @return The total number of bytes of the {@link MemorySegment}.
     */
    @Override
    public long getNumBytesOfSegmentWithHeader() {
        return segmentByteSize;
    }

    /**
     * Returns the number of bytes of the {@link MemorySegment} that is associated with the {@link CharArray} instance, excluding the header bytes.
     *
     * @return The number of bytes of the raw data in the {@link MemorySegment}.
     */
    @Override
    public long getNumBytesOfSegment() {
        return segmentByteSize - TornadoNativeArray.ARRAY_HEADER;
    }

    /**
     * Extracts a slice of elements from a given {@link CharArray}, creating a new {@link CharArray} instance.
     *
     * @param offset
     *         The starting index from which to begin the slice, inclusive.
     * @param length
     *         The number of elements to include in the slice.
     * @return A new {@link CharArray} instance representing the specified slice of the original array.
     * @throws IllegalArgumentException
     *         if the specified slice is out of the bounds of the original array.
     */
    public CharArray slice(int offset, int length) {
        return slice((long) offset, (long) length);
    }

    /**
     * Extracts a slice of elements using {@code long} bounds. See {@link #slice(int, int)}.
     */
    public CharArray slice(long offset, long length) {
        if (offset < 0 || length < 0 || offset > numberOfElements - length) {
            throw new IllegalArgumentException("Slice out of bounds");
        }

        long sliceOffsetInBytes = arrayHeaderSize + (long) offset * CHAR_BYTES;
        long sliceByteLength = (long) length * CHAR_BYTES;
        MemorySegment sliceSegment = segment.getSegment().asSlice(sliceOffsetInBytes, sliceByteLength);
        CharArray slice = fromSegment(sliceSegment);
        return slice;
    }
}
