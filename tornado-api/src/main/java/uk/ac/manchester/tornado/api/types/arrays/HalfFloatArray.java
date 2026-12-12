/*
 * Copyright (c) 2024, APT Group, Department of Computer Science,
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
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.vectors.Half2;
import uk.ac.manchester.tornado.api.types.vectors.Half4;

import java.lang.foreign.MemorySegment;
import java.util.Arrays;

import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * This class represents an array of half floats (float16 types) stored in native memory. The half float data is stored in a {@link MemorySegment}, which represents a contiguous region of off-heap
 * memory. The class also encapsulates methods for setting and getting half float values, for initializing the half float array, and for converting the array to and from different representations.
 */
@SegmentElementSize(size = 2)
public final class HalfFloatArray extends TornadoNativeArray {

    private static final int HALF_FLOAT_BYTES = 2;
    private TornadoMemorySegment segment;

    private long numberOfElements;

    private int arrayHeaderSize;

    private int baseIndex;

    private long segmentByteSize;

    /**
     * Constructs a new instance of the {@link HalfFloatArray} that will store a user-specified number of elements.
     *
     * @param numberOfElements
     *         The number of elements in the array.
     */
    public HalfFloatArray(int numberOfElements) {
        this((long) numberOfElements);
    }

    /**
     * Constructs a new instance of the {@link HalfFloatArray} that will store a user-specified number of elements. The number of elements can exceed
     * {@link Integer#MAX_VALUE}; access such arrays with the {@code long}-index accessors.
     *
     * @param numberOfElements
     *         The number of elements in the array.
     */
    public HalfFloatArray(long numberOfElements) {
        this.numberOfElements = checkNumElements(numberOfElements);
        arrayHeaderSize = (int) TornadoNativeArray.ARRAY_HEADER;
        baseIndex = arrayHeaderSize / HALF_FLOAT_BYTES;
        segmentByteSize = (long) numberOfElements * HALF_FLOAT_BYTES + arrayHeaderSize;
        segment = new TornadoMemorySegment(segmentByteSize, numberOfElements);
    }

    /**
     * Constructs a new instance of the {@link HalfFloatArray} by wrapping an existing {@link MemorySegment} without copying its contents.
     *
     * @param existingSegment
     *         The {@link MemorySegment} containing *both* the off-heap half-float *header* and *data*.
     */
    private HalfFloatArray(MemorySegment existingSegment) {
        this.arrayHeaderSize = (int) TornadoNativeArray.ARRAY_HEADER;
        this.baseIndex = arrayHeaderSize / HALF_FLOAT_BYTES;

        // Calculate number of elements from segment size
        long dataSize = existingSegment.byteSize() - arrayHeaderSize;
        this.numberOfElements = toNumElements(dataSize, HALF_FLOAT_BYTES);

        // Set up the segment and initialize header
        this.segmentByteSize = existingSegment.byteSize();
        this.segment = new TornadoMemorySegment(existingSegment);
        this.segment.getSegment().setAtIndex(JAVA_LONG, 0, numberOfElements);
    }

    /**
     * Wraps headerless host data. See {@link #wrap(MemorySegment)}.
     */
    private HalfFloatArray(MemorySegment data, long numberOfElements) {
        this.numberOfElements = numberOfElements;
        this.arrayHeaderSize = 0;
        this.baseIndex = 0;
        this.segmentByteSize = data.byteSize() + TornadoNativeArray.ARRAY_HEADER;
        this.segment = new TornadoMemorySegment(data);
        markAsHostHeaderless(numberOfElements);
    }

    /**
     * Wraps native host memory that holds only half-float elements, with no TornadoVM array header in front
     * of them, without copying it. Element {@code i} is at byte {@code i * HALF_FLOAT_BYTES} of {@code data}, and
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
     * @return A {@link HalfFloatArray} backed by {@code data}.
     * @throws IllegalArgumentException
     *         if {@code data} is not native memory, or its size or address does not fit the element size.
     */
    public static HalfFloatArray wrap(MemorySegment data) {
        return new HalfFloatArray(data, checkWrappable(data, HALF_FLOAT_BYTES));
    }

    /**
     * Constructs a new {@link HalfFloatArray} instance by concatenating the contents of the given array of {@link HalfFloatArray} instances.
     *
     * @param arrays
     *         An array of {@link HalfFloatArray} instances to be concatenated into the new instance.
     */
    public HalfFloatArray(HalfFloatArray... arrays) {
        concat(arrays);
    }

    /**
     * Internal method used to create a new instance of the {@link HalfFloatArray} from on-heap data.
     *
     * @param values
     *         The on-heap {@link HalfFloat} to create the instance from.
     * @return A new {@link HalfFloatArray} instance, initialized with values of the on-heap {@link HalfFloat} array.
     */
    private static HalfFloatArray createSegment(HalfFloat[] values) {
        HalfFloatArray array = new HalfFloatArray(values.length);
        for (int i = 0; i < values.length; i++) {
            array.set(i, values[i]);
        }
        return array;
    }

    /**
     * Creates a new instance of the {@link HalfFloatArray} class from an on-heap {@link HalfFloat}.
     *
     * @param values
     *         The on-heap {@link HalfFloat} array to create the instance from.
     * @return A new {@link HalfFloatArray} instance, initialized with values of the on-heap {@link HalfFloat} array.
     */
    public static HalfFloatArray fromArray(HalfFloat[] values) {
        return createSegment(values);
    }

    /**
     * Creates a new instance of the {@link HalfFloatArray} class from a set of {@link HalfFloat} values.
     *
     * @param values
     *         The {@link HalfFloat} values to initialize the array with.
     * @return A new {@linkHalfFloatArray} instance, initialized with the given values.
     */
    public static HalfFloatArray fromElements(HalfFloat... values) {
        return createSegment(values);
    }

    /**
     * Creates a new instance of the {@link HalfFloatArray} class from a {@link MemorySegment}.
     *
     * @param segment
     *         The {@link MemorySegment} containing the off-heap half float data.
     * @return A new {@link HalfFloatArray} instance, initialized with the segment data.
     */
    public static HalfFloatArray fromSegment(MemorySegment segment) {
        long byteSize = segment.byteSize();
        long numElements = toNumElements(byteSize, HALF_FLOAT_BYTES);
        HalfFloatArray halfFloatArray = new HalfFloatArray(numElements);
        MemorySegment.copy(segment, 0, halfFloatArray.segment.getSegment(), (long) halfFloatArray.baseIndex * HALF_FLOAT_BYTES, byteSize);
        return halfFloatArray;
    }

    /**
     * Creates a new instance of the {@link HalfFloatArray} class by wrapping an existing {@link MemorySegment} without copying its contents.
     *
     * @param segment
     *         The {@link MemorySegment} containing *both* the off-heap half-float *header* and *data*.
     * @return A new {@link HalfFloatArray} instance that wraps the given segment.
     */
    public static HalfFloatArray fromSegmentShallow(MemorySegment segment) {
        return new HalfFloatArray(segment);
    }

    /**
     * Factory method to initialize a {@link HalfFloatArray}. This method can be invoked from a Task-Graph.
     *
     * @param array
     *         Input Array.
     * @param value
     *         The float value to initialize the {@code HalfFloatArray} instance with.
     */
    public static void initialize(HalfFloatArray array, HalfFloat value) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, value);
        }
    }

    /**
     * Concatenates multiple {@link HalfFloatArray} instances into a single {@link HalfFloatArray}.
     *
     * @param arrays
     *         Variable number of {@link HalfFloatArray} objects to be concatenated.
     * @return A new {@link HalfFloatArray} instance containing all the elements of the input arrays, concatenated in the order they were provided.
     */
    public static HalfFloatArray concat(HalfFloatArray... arrays) {
        long newSize = checkNumElements(Arrays.stream(arrays).mapToLong(HalfFloatArray::getSizeLong).sum());
        HalfFloatArray concatArray = new HalfFloatArray(newSize);
        long currentPositionBytes = 0;
        for (HalfFloatArray array : arrays) {
            MemorySegment.copy(array.getSegment(), 0, concatArray.getSegment(), currentPositionBytes, array.getNumBytesOfSegment());
            currentPositionBytes += array.getNumBytesOfSegment();
        }
        return concatArray;
    }

    /**
     * Converts the {@link HalfFloat} data from off-heap to on-heap, by copying the values of a {@link HalfFloatArray} instance into a new on-heap {@link HalfFloat}.
     *
     * @return A new on-heap {@link HalfFloat} array, initialized with the values stored in the {@link HalfFloatArray} instance.
     */
    public HalfFloat[] toHeapArray() {
        HalfFloat[] outputArray = new HalfFloat[getSize()];
        for (int i = 0; i < getSize(); i++) {
            outputArray[i] = get(i);
        }
        return outputArray;
    }

    /**
     * Converts the {@link HalfFloat} data from off-heap to an on-heap short representation, by getting the values of a {@link HalfFloatArray} instance as short and coping them into a new on-heap
     * short array.
     *
     * @return A new on-heap short array, initialized with the values stored in the {@link HalfFloatArray} instance.
     */
    public short[] toShortArray() {
        short[] outputArray = new short[getSize()];
        for (int i = 0; i < getSize(); i++) {
            outputArray[i] = get(i).getHalfFloatValue();
        }
        return outputArray;
    }

    /**
     * Sets the {@link HalfFloat} value at a specified index of the {@link HalfFloatArray} instance.
     *
     * @param index
     *         The index at which to set the {@link HalfFloat} value.
     * @param value
     *         The {@link HalfFloat} value to store at the specified index.
     */
    public void set(int index, HalfFloat value) {
        segment.setAtIndex(index, value.getHalfFloatValue(), baseIndex);
    }

    /**
     * Sets the {@link HalfFloat} value at a specified index of the {@link HalfFloatArray} instance.
     *
     * @param index
     *         The index at which to set the {@link HalfFloat} value.
     * @param value
     *         The {@link HalfFloat} value to store at the specified index.
     */
    public void set(long index, HalfFloat value) {
        segment.setAtIndex(index, value.getHalfFloatValue(), baseIndex);
    }

    /**
     * Gets the {@link HalfFloat} value stored at the specified index of the {@link HalfFloatArray} instance.
     *
     * @param index
     *         The index of which to retrieve the {@link HalfFloat} value.
     * @return
     */
    public HalfFloat get(int index) {
        short halfFloatValue = segment.getShortAtIndex(index, baseIndex);
        return new HalfFloat(halfFloatValue);
    }

    /**
     * Gets the {@link HalfFloat} value stored at the specified index of the {@link HalfFloatArray} instance.
     *
     * @param index
     *         The index of which to retrieve the {@link HalfFloat} value.
     * @return
     */
    public HalfFloat get(long index) {
        short halfFloatValue = segment.getShortAtIndex(index, baseIndex);
        return new HalfFloat(halfFloatValue);
    }

    /**
     * Gets two consecutive {@link HalfFloat} values starting at the specified element index as a packed {@link Half2}.
     * On backends with packed half2 support this maps to a single 32-bit load; {@code index} must be even so the
     * access is 4-byte aligned.
     *
     * @param index
     *         The element index of the first lane; must be even.
     * @return A {@link Half2} holding elements {@code index} and {@code index + 1}.
     */
    public Half2 getHalf2(int index) {
        // Unchecked, like get(int)/set(int): device kernels cannot throw. Callers guarantee bounds.
        return new Half2(get(index), get(index + 1));
    }

    /**
     * Gets four consecutive {@link HalfFloat} values starting at the specified element index as a {@link Half4}. On
     * backends with vector loads this maps to a single 8-byte load, so {@code index} must be a multiple of 4.
     *
     * @param index
     *         The element index of the first lane; must be a multiple of 4.
     * @return A {@link Half4} holding elements {@code index} to {@code index + 3}.
     */
    public Half4 getHalf4(int index) {
        // Unchecked, like get(int): device kernels cannot throw. Callers guarantee bounds and alignment.
        return new Half4(get(index), get(index + 1), get(index + 2), get(index + 3));
    }

    /**
     * Gets two consecutive {@link HalfFloat} values starting at the specified element index as a packed {@link Half2}.
     * On backends with packed half2 support this maps to a single 32-bit load; {@code index} must be even so the
     * access is 4-byte aligned.
     *
     * @param index
     *         The element index of the first lane; must be even.
     * @return A {@link Half2} holding elements {@code index} and {@code index + 1}.
     */
    public Half2 getHalf2(long index) {
        // Unchecked, like get(int)/set(int): device kernels cannot throw. Callers guarantee bounds.
        return new Half2(get(index), get(index + 1));
    }

    /**
     * Stores a {@link Half2} into two consecutive elements starting at the specified element index.
     * On backends with packed half2 support this maps to a single 32-bit store; {@code index} must be even so the
     * access is 4-byte aligned.
     *
     * @param index
     *         The element index of the first lane; must be even.
     * @param value
     *         The {@link Half2} whose lanes are stored at {@code index} and {@code index + 1}.
     */
    public void setHalf2(int index, Half2 value) {
        // Unchecked, like get(int)/set(int): device kernels cannot throw. Callers guarantee bounds.
        set(index, value.getX());
        set(index + 1, value.getY());
    }

    /**
     * Stores a {@link Half2} into two consecutive elements starting at the specified element index.
     * On backends with packed half2 support this maps to a single 32-bit store; {@code index} must be even so the
     * access is 4-byte aligned.
     *
     * @param index
     *         The element index of the first lane; must be even.
     * @param value
     *         The {@link Half2} whose lanes are stored at {@code index} and {@code index + 1}.
     */
    public void setHalf2(long index, Half2 value) {
        // Unchecked, like get(int)/set(int): device kernels cannot throw. Callers guarantee bounds.
        set(index, value.getX());
        set(index + 1, value.getY());
    }

    /**
     * Sets all the values of the {@link HalfFloatArray} instance to zero.
     */
    @Override
    public void clear() {
        init(new HalfFloat(0.0f));
    }

    @Override
    public int getElementSize() {
        return HALF_FLOAT_BYTES;
    }

    /**
     * Initializes all the elements of the {@link HalfFloatArray} instance with a specified value.
     *
     * @param value
     *         The {@link HalfFloat} value to initialize the {@link HalfFloatArray} instance with.
     */
    public void init(HalfFloat value) {
        short bits = value.getHalfFloatValue();
        if (bits == 0) {
            segment.fill(baseIndex, numberOfElements, HALF_FLOAT_BYTES, (byte) 0);
        } else if (numberOfElements > 0) {
            segment.setAtIndex(0L, bits, baseIndex);
            segment.replicateFirstElement(baseIndex, numberOfElements, HALF_FLOAT_BYTES);
        }
    }

    /**
     * Returns the number of half float elements stored in the {@link HalfFloatArray} instance.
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
     * Returns the underlying {@link MemorySegment} of the {@link HalfFloatArray} instance.
     *
     * @return The {@link MemorySegment} associated with the {@link HalfFloatArray} instance.
     */
    @Override
    public MemorySegment getSegment() {
        return isHostHeaderless() ? segment.getSegment() : segment.getSegment().asSlice(arrayHeaderSize);
    }

    /**
     * Returns the underlying {@link MemorySegment} of the {@link HalfFloatArray} instance, including the header.
     *
     * @return The {@link MemorySegment} associated with the {@link HalfFloatArray} instance.
     */
    @Override
    public MemorySegment getSegmentWithHeader() {
        checkHasHostHeader("getSegmentWithHeader()");
        return segment.getSegment();
    }

    /**
     * Returns the total number of bytes that the {@link MemorySegment}, associated with the {@link HalfFloatArray} instance, occupies.
     *
     * @return The total number of bytes of the {@link MemorySegment}.
     */
    @Override
    public long getNumBytesOfSegmentWithHeader() {
        return segmentByteSize;
    }

    /**
     * Returns the number of bytes of the {@link MemorySegment} that is associated with the {@link HalfFloatArray} instance, excluding the header bytes.
     *
     * @return The number of bytes of the raw data in the {@link MemorySegment}.
     */
    @Override
    public long getNumBytesOfSegment() {
        return segmentByteSize - TornadoNativeArray.ARRAY_HEADER;
    }

    /**
     * Extracts a slice of elements from a given {@linkHalfFloatArray}, creating a new {@linkHalfFloatArray} instance.
     *
     * @param offset
     *         The starting index from which to begin the slice, inclusive.
     * @param length
     *         The number of elements to include in the slice.
     * @return A new {@linkHalfFloatArray} instance representing the specified slice of the original array.
     * @throws IllegalArgumentException
     *         if the specified slice is out of the bounds of the original array.
     */
    public HalfFloatArray slice(int offset, int length) {
        return slice((long) offset, (long) length);
    }

    /**
     * Extracts a slice of elements using {@code long} bounds. See {@link #slice(int, int)}.
     */
    public HalfFloatArray slice(long offset, long length) {
        if (offset < 0 || length < 0 || offset > numberOfElements - length) {
            throw new IllegalArgumentException("Slice out of bounds");
        }

        long sliceOffsetInBytes = arrayHeaderSize + (long) offset * HALF_FLOAT_BYTES;
        long sliceByteLength = (long) length * HALF_FLOAT_BYTES;
        MemorySegment sliceSegment = segment.getSegment().asSlice(sliceOffsetInBytes, sliceByteLength);
        HalfFloatArray slice = fromSegment(sliceSegment);
        return slice;
    }

}
