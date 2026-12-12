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

import uk.ac.manchester.tornado.api.memory.CUDADeviceViewBinding;
import uk.ac.manchester.tornado.api.memory.DeviceViewBinding;

import java.lang.foreign.MemorySegment;
import java.nio.LongBuffer;
import java.util.Arrays;

import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * This class represents an array of longs stored in native memory. The long data is stored in a {@link MemorySegment}, which represents a contiguous region of off-heap memory. The class also
 * encapsulates methods for setting and getting long values, for initializing the long array, and for converting the array to and from different representations.
 */
@SegmentElementSize(size = 8)
public final class LongArray extends TornadoNativeArray {
    private static final int LONG_BYTES = 8;
    private TornadoMemorySegment segment;
    private long numberOfElements;

    private long segmentByteSize;

    /**
     * Constructs a new instance of the {@link LongArray} that will store a user-specified number of elements.
     *
     * @param numberOfElements
     *         The number of elements in the array.
     */
    public LongArray(int numberOfElements) {
        this((long) numberOfElements);
    }

    /**
     * Constructs a new instance of the {@link LongArray} that will store a user-specified number of elements. The number of elements can exceed
     * {@link Integer#MAX_VALUE}; access such arrays with the {@code long}-index accessors.
     *
     * @param numberOfElements
     *         The number of elements in the array.
     */
    public LongArray(long numberOfElements) {
        this.numberOfElements = checkNumElements(numberOfElements);

        segmentByteSize = (long) numberOfElements * LONG_BYTES;
        segment = new TornadoMemorySegment(segmentByteSize);

    }

    /**
     * Constructs a new instance of the {@link LongArray} by wrapping an existing {@link MemorySegment} without copying its contents.
     *
     * @param existingSegment
     *         The {@link MemorySegment} holding the elements, element 0 at offset 0.
     */
    private LongArray(MemorySegment existingSegment) {
        // Calculate number of elements from segment size
        long dataSize = existingSegment.byteSize();
        this.numberOfElements = toNumElements(dataSize, LONG_BYTES);
        // The segment holds the elements only, and is not written to
        this.segmentByteSize = existingSegment.byteSize();
        this.segment = new TornadoMemorySegment(existingSegment);
    }

    /**
     * Constructs a new {@link LongArray} instance by concatenating the contents of the given array of {@link LongArray} instances.
     *
     * @param arrays
     *         An array of {@link LongArray} instances to be concatenated into the new instance.
     */
    public LongArray(LongArray... arrays) {
        concat(arrays);
    }

    /**
     * Internal method used to create a new instance of the {@link LongArray} from on-heap data.
     *
     * @param values
     *         The on-heap long array to create the instance from.
     * @return A new {@link LongArray} instance, initialized with values of the on-heap long array.
     */
    private static LongArray createSegment(long[] values) {
        LongArray array = new LongArray(values.length);
        // one bulk copy rather than a bounds-checked store per element
        MemorySegment.copy(values, 0, array.getSegment(), JAVA_LONG, 0, values.length);
        return array;
    }

    /**
     * Creates a new instance of the {@link LongArray} class from an on-heap long array.
     *
     * @param values
     *         The on-heap long array to create the instance from.
     * @return A new {@link LongArray} instance, initialized with values of the on-heap long array.
     */
    public static LongArray fromArray(long[] values) {
        return createSegment(values);
    }

    /**
     * Creates a new instance of the {@link LongArray} class from a set of long values.
     *
     * @param values
     *         The long values to initialize the array with.
     * @return A new {@link LongArray} instance, initialized with the given values.
     */
    public static LongArray fromElements(long... values) {
        return createSegment(values);
    }

    /**
     * Creates a new instance of the {@link LongArray} class from a {@link MemorySegment}.
     *
     * @param segment
     *         The {@link MemorySegment} containing the off-heap long data.
     * @return A new {@link LongArray} instance, initialized with the segment data.
     */
    public static LongArray fromSegment(MemorySegment segment) {
        long byteSize = segment.byteSize();
        long numElements = toNumElements(byteSize, LONG_BYTES);
        LongArray longArray = new LongArray(numElements);
        MemorySegment.copy(segment, 0, longArray.segment.getSegment(), 0, byteSize);
        return longArray;
    }

    /**
     * Wraps an existing {@link MemorySegment} without copying it: element 0 of the array is byte 0 of the
     * segment, its length is the segment's size in elements, and nothing is written to the segment. The array
     * and the segment share their storage, and the segment must stay alive while the array is in use.
     *
     * @param segment
     *         native memory whose size is a whole number of elements and whose address is aligned to the
     *         element size; it may be empty
     * @return A new {@link LongArray} backed by {@code segment}.
     * @throws IllegalArgumentException
     *         if the segment is not native, is not aligned to the element size, or is not a whole number of
     *         elements long
     */
    public static LongArray wrap(MemorySegment segment) {
        return new LongArray(checkWrappable(segment, LONG_BYTES));
    }

    /**
     * Creates a new instance of the {@link LongArray} class from a {@link LongBuffer}.
     *
     * @param buffer
     *         The {@link LongBuffer} containing the long data.
     * @return A new {@link LongArray} instance, initialized with the buffer data.
     */
    public static LongArray fromLongBuffer(LongBuffer buffer) {
        int numElements = buffer.remaining();
        LongArray longArray = new LongArray(numElements);
        longArray.getSegment().copyFrom(MemorySegment.ofBuffer(buffer));
        return longArray;
    }

    /**
     * Factory method to initialize a {@link LongArray}. This method can be invoked from a Task-Graph.
     *
     * @param array
     *         Input Array.
     * @param value
     *         The float value to initialize the {@code LongArray} instance with.
     */
    public static void initialize(LongArray array, long value) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, value);
        }
    }

    /**
     * Concatenates multiple {@link LongArray} instances into a single {@link LongArray}.
     *
     * @param arrays
     *         Variable number of {@link LongArray} objects to be concatenated.
     * @return A new {@link LongArray} instance containing all the elements of the input arrays, concatenated in the order they were provided.
     */
    public static LongArray concat(LongArray... arrays) {
        long newSize = checkNumElements(Arrays.stream(arrays).mapToLong(LongArray::getSizeLong).sum());
        LongArray concatArray = new LongArray(newSize);
        long currentPositionBytes = 0;
        for (LongArray array : arrays) {
            MemorySegment.copy(array.getSegment(), 0, concatArray.getSegment(), currentPositionBytes, array.getNumBytesOfSegment());
            currentPositionBytes += array.getNumBytesOfSegment();
        }
        return concatArray;
    }

    /**
     * Converts the long data from off-heap to on-heap, by copying the values of a {@link LongArray} instance into a new on-heap array.
     *
     * @return A new on-heap long array, initialized with the values stored in the {@link LongArray} instance.
     */
    public long[] toHeapArray() {
        long[] outputArray = new long[getSize()];
        // one bulk copy rather than a bounds-checked load per element
        MemorySegment.copy(getSegment(), JAVA_LONG, 0, outputArray, 0, outputArray.length);
        return outputArray;
    }

    /**
     * Sets the long value at a specified index of the {@link LongArray} instance.
     *
     * @param index
     *         The index at which to set the long value.
     * @param value
     *         The long value to store at the specified index.
     */
    public void set(int index, long value) {
        segment.setAtIndex(index, value);
    }

    /**
     * Sets the long value at a specified index of the {@link LongArray} instance.
     *
     * @param index
     *         The index at which to set the long value.
     * @param value
     *         The long value to store at the specified index.
     */
    public void set(long index, long value) {
        segment.setAtIndex(index, value);
    }

    /**
     * Gets the long value stored at the specified index of the {@link LongArray} instance.
     *
     * @param index
     *         The index of which to retrieve the long value.
     * @return
     */
    public long get(int index) {
        return segment.getLongAtIndex(index);
    }

    /**
     * Gets the long value stored at the specified index of the {@link LongArray} instance.
     *
     * @param index
     *         The index of which to retrieve the long value.
     * @return
     */
    public long get(long index) {
        return segment.getLongAtIndex(index);
    }

    /**
     * Sets all the values of the {@link LongArray} instance to zero.
     */
    @Override
    public void clear() {
        init(0);
    }

    @Override
    public int getElementSize() {
        return LONG_BYTES;
    }

    /**
     * Initializes all the elements of the {@link LongArray} instance with a specified value.
     *
     * @param value
     *         The long value to initialize the {@link LongArray} instance with.
     */
    public void init(long value) {
        if (value == 0L) {
            segment.fill(numberOfElements, LONG_BYTES, (byte) 0);
        } else if (numberOfElements > 0) {
            segment.setAtIndex(0L, value);
            segment.replicateFirstElement(numberOfElements, LONG_BYTES);
        }
    }

    /**
     * Returns the number of long elements stored in the {@link LongArray} instance.
     *
     * @return
     */
    /**
     * Constructs a {@link LongArray} that is a device view: no host memory is allocated, and the
     * array stands for a device allocation somebody else owns, bound later with
     * {@code bindDeviceBuffer}.
     */
    private LongArray(DeviceViewBinding binding) {
        this.numberOfElements = binding.capacityElements();
        this.segmentByteSize = 0;
        this.segment = null;
        markAsDeviceView(binding);
    }

    /**
     * Creates a device-only view that can address up to {@code capacityElements} elements of
     * foreign device memory. Unlike {@code new LongArray(n)} this allocates nothing, on the host or
     * on the device, and the view carries no array header, so element {@code i} is at
     * {@code i * 8} bytes from the start of the binding. Bind a device buffer with
     * {@link uk.ac.manchester.tornado.api.TornadoExecutionPlan#bindDeviceBuffer} before
     * executing a plan that uses it. Host accessors are not available on a view, and the buffer
     * stays the caller's to free. {@link DeviceViewBinding} states the contract in full.
     *
     * @param capacityElements
     *         the largest number of elements any binding of this view may hold.
     * @return A detached {@link LongArray} device view.
     */
    public static LongArray deviceView(long capacityElements) {
        return new LongArray(new DeviceViewBinding(checkNumElements(capacityElements), LONG_BYTES));
    }

    /**
     * Creates a device-only view. See {@link #deviceView(long)}.
     */
    public static LongArray deviceView(int capacityElements) {
        return deviceView((long) capacityElements);
    }

    /**
     * Compatibility form of {@link #deviceView(long)} for code written against the CUDA-only API. The
     * view can only be bound to a CUDA device address; a view for another backend comes from
     * {@link #deviceView(long)}.
     */
    public static LongArray cudaDeviceView(long capacityElements) {
        return new LongArray(new CUDADeviceViewBinding(checkNumElements(capacityElements), LONG_BYTES));
    }

    /**
     * Compatibility form of {@link #deviceView(int)}. See {@link #cudaDeviceView(long)}.
     */
    public static LongArray cudaDeviceView(int capacityElements) {
        return cudaDeviceView((long) capacityElements);
    }

    @Override
    public int getSize() {
        return toIntSize(getSizeLong());
    }

    @Override
    public long getSizeLong() {
        return isDeviceView() ? deviceViewBinding().logicalLength() : numberOfElements;
    }

    /**
     * Returns the underlying {@link MemorySegment} of the {@link LongArray} instance.
     *
     * @return The {@link MemorySegment} associated with the {@link LongArray} instance.
     */
    @Override
    public MemorySegment getSegment() {
        checkNotDeviceView("getSegment()");
        return segment.getSegment();
    }

    /**
     * Returns the underlying {@link MemorySegment} of the {@link LongArray} instance, including the header.
     *
     * @return The {@link MemorySegment} associated with the {@link LongArray} instance.
     */
    @Override
    public MemorySegment getSegmentWithHeader() {
        checkNotDeviceView("getSegmentWithHeader()");
        return segment.getSegment();
    }

    /**
     * Returns the total number of bytes that the {@link MemorySegment}, associated with the {@link LongArray} instance, occupies.
     *
     * @return The total number of bytes of the {@link MemorySegment}.
     */
    @Override
    public long getNumBytesOfSegmentWithHeader() {
        // A device view has no header, so both byte counts are the same: the payload it spans.
        return isDeviceView() ? getNumBytesOfSegment() : segmentByteSize;
    }

    /**
     * Returns the number of bytes of the {@link MemorySegment} that is associated with the {@link LongArray} instance, excluding the header bytes.
     *
     * @return The number of bytes of the raw data in the {@link MemorySegment}.
     */
    @Override
    public long getNumBytesOfSegment() {
        return isDeviceView() ? getSizeLong() * LONG_BYTES : segmentByteSize;
    }

    /**
     * Extracts a slice of elements from a given {@link LongArray}, creating a new {@link LongArray} instance.
     *
     * @param offset
     *         The starting index from which to begin the slice, inclusive.
     * @param length
     *         The number of elements to include in the slice.
     * @return A new {@link LongArray} instance representing the specified slice of the original array.
     * @throws IllegalArgumentException
     *         if the specified slice is out of the bounds of the original array.
     */
    public LongArray slice(int offset, int length) {
        return slice((long) offset, (long) length);
    }

    /**
     * Extracts a slice of elements using {@code long} bounds. See {@link #slice(int, int)}.
     */
    public LongArray slice(long offset, long length) {
        if (offset < 0 || length < 0 || offset > numberOfElements - length) {
            throw new IllegalArgumentException("Slice out of bounds");
        }

        long sliceOffsetInBytes = (long) offset * LONG_BYTES;
        long sliceByteLength = (long) length * LONG_BYTES;
        MemorySegment sliceSegment = segment.getSegment().asSlice(sliceOffsetInBytes, sliceByteLength);
        LongArray slice = fromSegment(sliceSegment);
        return slice;
    }
}
