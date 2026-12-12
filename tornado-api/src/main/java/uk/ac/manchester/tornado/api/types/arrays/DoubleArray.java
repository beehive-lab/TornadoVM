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
import java.nio.DoubleBuffer;
import java.util.Arrays;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * This class represents an array of doubles stored in native memory. The double data is stored in a {@link MemorySegment}, which represents a contiguous region of off-heap memory. The class also
 * encapsulates methods for setting and getting double values, for initializing the double array, and for converting the array to and from different representations.
 */
@SegmentElementSize(size = 8)
public final class DoubleArray extends TornadoNativeArray {
    private static final int DOUBLE_BYTES = 8;
    private TornadoMemorySegment segment;
    private long numberOfElements;

    private int arrayHeaderSize;

    private int baseIndex;

    private long segmentByteSize;

    /**
     * Constructs a new instance of the {@link DoubleArray} that will store a user-specified number of elements.
     *
     * @param numberOfElements
     *         The number of elements in the array.
     */
    public DoubleArray(int numberOfElements) {
        this((long) numberOfElements);
    }

    /**
     * Constructs a new instance of the {@link DoubleArray} that will store a user-specified number of elements. The number of elements can exceed
     * {@link Integer#MAX_VALUE}; access such arrays with the {@code long}-index accessors.
     *
     * @param numberOfElements
     *         The number of elements in the array.
     */
    public DoubleArray(long numberOfElements) {
        this.numberOfElements = checkNumElements(numberOfElements);
        arrayHeaderSize = (int) TornadoNativeArray.ARRAY_HEADER;
        assert arrayHeaderSize >= 8;
        baseIndex = arrayHeaderSize / DOUBLE_BYTES;
        segmentByteSize = (long) numberOfElements * DOUBLE_BYTES + arrayHeaderSize;
        segment = new TornadoMemorySegment(segmentByteSize, numberOfElements);
    }

    /**
     * Constructs a new instance of the {@link DoubleArray} by wrapping an existing {@link MemorySegment} without copying its contents.
     *
     * @param existingSegment
     *         The {@link MemorySegment} containing *both* the off-heap double *header* and *data*.
     */
    private DoubleArray(MemorySegment existingSegment) {
        this.arrayHeaderSize = (int) TornadoNativeArray.ARRAY_HEADER;
        this.baseIndex = arrayHeaderSize / DOUBLE_BYTES;

        // Calculate number of elements from segment size
        long dataSize = existingSegment.byteSize() - arrayHeaderSize;
        this.numberOfElements = toNumElements(dataSize, DOUBLE_BYTES);

        // Set up the segment and initialize header
        this.segmentByteSize = existingSegment.byteSize();
        this.segment = new TornadoMemorySegment(existingSegment);
        this.segment.getSegment().setAtIndex(JAVA_LONG, 0, numberOfElements);
    }

    /**
     * Wraps headerless host data. See {@link #wrap(MemorySegment)}.
     */
    private DoubleArray(MemorySegment data, long numberOfElements) {
        this.numberOfElements = numberOfElements;
        this.arrayHeaderSize = 0;
        this.baseIndex = 0;
        this.segmentByteSize = data.byteSize() + TornadoNativeArray.ARRAY_HEADER;
        this.segment = new TornadoMemorySegment(data);
        markAsHostHeaderless(numberOfElements);
    }

    /**
     * Wraps native host memory that holds only double elements, with no TornadoVM array header in front
     * of them, without copying it. Element {@code i} is at byte {@code i * DOUBLE_BYTES} of {@code data}, and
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
     * @return A {@link DoubleArray} backed by {@code data}.
     * @throws IllegalArgumentException
     *         if {@code data} is not native memory, or its size or address does not fit the element size.
     */
    public static DoubleArray wrap(MemorySegment data) {
        return new DoubleArray(data, checkWrappable(data, DOUBLE_BYTES));
    }

    /**
     * Constructs a new {@link DoubleArray} instance by concatenating the contents of the given array of {@link DoubleArray} instances.
     *
     * @param arrays
     *         An array of {@link DoubleArray} instances to be concatenated into the new instance.
     */
    public DoubleArray(DoubleArray... arrays) {
        concat(arrays);
    }

    /**
     * Internal method used to create a new instance of the {@link DoubleArray} from on-heap data.
     *
     * @param values
     *         The on-heap double array to create the instance from.
     * @return A new {@link DoubleArray} instance, initialized with values of the on-heap double array.
     */
    private static DoubleArray createSegment(double[] values) {
        DoubleArray array = new DoubleArray(values.length);
        // one bulk copy rather than a bounds-checked store per element
        MemorySegment.copy(values, 0, array.getSegment(), JAVA_DOUBLE, 0, values.length);
        return array;
    }

    /**
     * Creates a new instance of the {@link DoubleArray} class from an on-heap double array.
     *
     * @param values
     *         The on-heap double array to create the instance from.
     * @return A new {@link DoubleArray} instance, initialized with values of the on-heap double array.
     */
    public static DoubleArray fromArray(double[] values) {
        return createSegment(values);
    }

    /**
     * Creates a new instance of the {@link DoubleArray} class from a set of double values.
     *
     * @param values
     *         The double values to initialize the array with.
     * @return A new {@link DoubleArray} instance, initialized with the given values.
     */
    public static DoubleArray fromElements(double... values) {
        return createSegment(values);
    }

    /**
     * Creates a new instance of the {@link DoubleArray} class from a {@link MemorySegment}.
     *
     * @param segment
     *         The {@link MemorySegment} containing the off-heap double data.
     * @return A new {@link DoubleArray} instance, initialized with the segment data.
     */
    public static DoubleArray fromSegment(MemorySegment segment) {
        long byteSize = segment.byteSize();
        long numElements = toNumElements(byteSize, DOUBLE_BYTES);
        DoubleArray doubleArray = new DoubleArray(numElements);
        MemorySegment.copy(segment, 0, doubleArray.segment.getSegment(), (long) doubleArray.baseIndex * DOUBLE_BYTES, byteSize);
        return doubleArray;
    }

    /**
     * Creates a new instance of the {@link DoubleArray} class by wrapping an existing {@link MemorySegment} without copying its contents.
     *
     * @param segment
     *         The {@link MemorySegment} containing *both* the off-heap double *header* and *data*.
     * @return A new {@link DoubleArray} instance that wraps the given segment.
     */
    public static DoubleArray fromSegmentShallow(MemorySegment segment) {
        return new DoubleArray(segment);
    }

    /**
     * Creates a new instance of the {@link DoubleArray} class from a {@link DoubleBuffer}.
     *
     * @param buffer
     *         The {@link DoubleBuffer} containing the double data.
     * @return A new {@link DoubleArray} instance, initialized with the buffer data.
     */
    public static DoubleArray fromDoubleBuffer(DoubleBuffer buffer) {
        int numElements = buffer.remaining();
        DoubleArray doubleArray = new DoubleArray(numElements);
        doubleArray.getSegment().copyFrom(MemorySegment.ofBuffer(buffer));
        return doubleArray;
    }

    /**
     * Factory method to initialize a {@link DoubleArray}. This method can be invoked from a Task-Graph.
     *
     * @param array
     *         Input Array.
     * @param value
     *         The float value to initialize the {@code DoubleArray} instance with.
     */
    public static void initialize(DoubleArray array, double value) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, value);
        }
    }

    /**
     * Concatenates multiple {@link DoubleArray} instances into a single {@link DoubleArray}.
     *
     * @param arrays
     *         Variable number of {@link DoubleArray} objects to be concatenated.
     * @return A new {@link DoubleArray} instance containing all the elements of the input arrays, concatenated in the order they were provided.
     */
    public static DoubleArray concat(DoubleArray... arrays) {
        long newSize = checkNumElements(Arrays.stream(arrays).mapToLong(DoubleArray::getSizeLong).sum());
        DoubleArray concatArray = new DoubleArray(newSize);
        long currentPositionBytes = 0;
        for (DoubleArray array : arrays) {
            MemorySegment.copy(array.getSegment(), 0, concatArray.getSegment(), currentPositionBytes, array.getNumBytesOfSegment());
            currentPositionBytes += array.getNumBytesOfSegment();
        }
        return concatArray;
    }

    /**
     * Converts the double data from off-heap to on-heap, by copying the values of a {@link DoubleArray} instance into a new on-heap array.
     *
     * @return A new on-heap double array, initialized with the values stored in the {@link DoubleArray} instance.
     */
    public double[] toHeapArray() {
        double[] outputArray = new double[getSize()];
        // one bulk copy rather than a bounds-checked load per element
        MemorySegment.copy(getSegment(), JAVA_DOUBLE, 0, outputArray, 0, outputArray.length);
        return outputArray;
    }

    /**
     * Sets the double value at a specified index of the {@link DoubleArray} instance.
     *
     * @param index
     *         The index at which to set the double value.
     * @param value
     *         The double value to store at the specified index.
     */
    public void set(int index, double value) {
        segment.setAtIndex(index, value, baseIndex);
    }

    /**
     * Sets the double value at a specified index of the {@link DoubleArray} instance.
     *
     * @param index
     *         The index at which to set the double value.
     * @param value
     *         The double value to store at the specified index.
     */
    public void set(long index, double value) {
        segment.setAtIndex(index, value, baseIndex);
    }

    /**
     * Gets the double value stored at the specified index of the {@link DoubleArray} instance.
     *
     * @param index
     *         The index of which to retrieve the double value.
     * @return
     */
    public double get(int index) {
        return segment.getDoubleAtIndex(index, baseIndex);
    }

    /**
     * Gets the double value stored at the specified index of the {@link DoubleArray} instance.
     *
     * @param index
     *         The index of which to retrieve the double value.
     * @return
     */
    public double get(long index) {
        return segment.getDoubleAtIndex(index, baseIndex);
    }

    /**
     * Sets all the values of the {@link DoubleArray} instance to zero.
     */
    @Override
    public void clear() {
        init(0.0);
    }

    @Override
    public int getElementSize() {
        return DOUBLE_BYTES;
    }

    /**
     * Initializes all the elements of the {@link DoubleArray} instance with a specified value.
     *
     * @param value
     *         The double value to initialize the {@link DoubleArray} instance with.
     */
    public void init(double value) {
        if (Double.doubleToRawLongBits(value) == 0L) {
            segment.fill(baseIndex, numberOfElements, DOUBLE_BYTES, (byte) 0);
        } else if (numberOfElements > 0) {
            segment.setAtIndex(0L, value, baseIndex);
            segment.replicateFirstElement(baseIndex, numberOfElements, DOUBLE_BYTES);
        }
    }

    /**
     * Returns the number of double elements stored in the {@link DoubleArray} instance.
     *
     * @return
     */
    /**
     * Constructs a {@link DoubleArray} that is a device view: no host memory is allocated, and the
     * array stands for a device allocation somebody else owns, bound later with
     * {@code bindDeviceBuffer}.
     */
    private DoubleArray(DeviceViewBinding binding) {
        this.numberOfElements = binding.capacityElements();
        this.arrayHeaderSize = (int) TornadoNativeArray.ARRAY_HEADER;
        this.baseIndex = arrayHeaderSize / DOUBLE_BYTES;
        this.segmentByteSize = 0;
        this.segment = null;
        markAsDeviceView(binding);
    }

    /**
     * Creates a device-only view that can address up to {@code capacityElements} elements of
     * foreign device memory. Unlike {@code new DoubleArray(n)} this allocates nothing, on the host or
     * on the device, and the view carries no array header, so element {@code i} is at
     * {@code i * 8} bytes from the start of the binding. Bind a device buffer with
     * {@link uk.ac.manchester.tornado.api.TornadoExecutionPlan#bindDeviceBuffer} before
     * executing a plan that uses it. Host accessors are not available on a view, and the buffer
     * stays the caller's to free. {@link DeviceViewBinding} states the contract in full.
     *
     * @param capacityElements
     *         the largest number of elements any binding of this view may hold.
     * @return A detached {@link DoubleArray} device view.
     */
    public static DoubleArray deviceView(long capacityElements) {
        return new DoubleArray(new DeviceViewBinding(checkNumElements(capacityElements), DOUBLE_BYTES));
    }

    /**
     * Creates a device-only view. See {@link #deviceView(long)}.
     */
    public static DoubleArray deviceView(int capacityElements) {
        return deviceView((long) capacityElements);
    }

    /**
     * Compatibility form of {@link #deviceView(long)} for code written against the CUDA-only API. The
     * view can only be bound to a CUDA device address; a view for another backend comes from
     * {@link #deviceView(long)}.
     */
    public static DoubleArray cudaDeviceView(long capacityElements) {
        return new DoubleArray(new CUDADeviceViewBinding(checkNumElements(capacityElements), DOUBLE_BYTES));
    }

    /**
     * Compatibility form of {@link #deviceView(int)}. See {@link #cudaDeviceView(long)}.
     */
    public static DoubleArray cudaDeviceView(int capacityElements) {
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
     * Returns the underlying {@link MemorySegment} of the {@link DoubleArray} instance.
     *
     * @return The {@link MemorySegment} associated with the {@link DoubleArray} instance.
     */
    @Override
    public MemorySegment getSegment() {
        checkNotDeviceView("getSegment()");
        return isHostHeaderless() ? segment.getSegment() : segment.getSegment().asSlice(arrayHeaderSize);
    }

    /**
     * Returns the underlying {@link MemorySegment} of the {@link DoubleArray} instance, including the header.
     *
     * @return The {@link MemorySegment} associated with the {@link DoubleArray} instance.
     */
    @Override
    public MemorySegment getSegmentWithHeader() {
        checkHasHostHeader("getSegmentWithHeader()");
        checkNotDeviceView("getSegmentWithHeader()");
        return segment.getSegment();
    }

    /**
     * Returns the total number of bytes that the {@link MemorySegment}, associated with the {@link DoubleArray} instance, occupies.
     *
     * @return The total number of bytes of the {@link MemorySegment}.
     */
    @Override
    public long getNumBytesOfSegmentWithHeader() {
        // A device view has no header, so both byte counts are the same: the payload it spans.
        return isDeviceView() ? getNumBytesOfSegment() : segmentByteSize;
    }

    /**
     * Returns the number of bytes of the {@link MemorySegment} that is associated with the {@link DoubleArray} instance, excluding the header bytes.
     *
     * @return The number of bytes of the raw data in the {@link MemorySegment}.
     */
    @Override
    public long getNumBytesOfSegment() {
        return isDeviceView() ? getSizeLong() * DOUBLE_BYTES : segmentByteSize - TornadoNativeArray.ARRAY_HEADER;
    }

    /**
     * Extracts a slice of elements from a given {@link DoubleArray}, creating a new {@link DoubleArray} instance.
     *
     * @param offset
     *         The starting index from which to begin the slice, inclusive.
     * @param length
     *         The number of elements to include in the slice.
     * @return A new {@link DoubleArray} instance representing the specified slice of the original array.
     * @throws IllegalArgumentException
     *         if the specified slice is out of the bounds of the original array.
     */
    public DoubleArray slice(int offset, int length) {
        return slice((long) offset, (long) length);
    }

    /**
     * Extracts a slice of elements using {@code long} bounds. See {@link #slice(int, int)}.
     */
    public DoubleArray slice(long offset, long length) {
        if (offset < 0 || length < 0 || offset > numberOfElements - length) {
            throw new IllegalArgumentException("Slice out of bounds");
        }

        long sliceOffsetInBytes = arrayHeaderSize + (long) offset * DOUBLE_BYTES;
        long sliceByteLength = (long) length * DOUBLE_BYTES;
        MemorySegment sliceSegment = segment.getSegment().asSlice(sliceOffsetInBytes, sliceByteLength);
        DoubleArray slice = fromSegment(sliceSegment);
        return slice;
    }
}
