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
import uk.ac.manchester.tornado.api.types.vectors.Float4;

import uk.ac.manchester.tornado.api.memory.CUDADeviceViewBinding;
import uk.ac.manchester.tornado.api.memory.DeviceViewBinding;

import java.lang.foreign.MemorySegment;
import java.nio.FloatBuffer;
import java.util.Arrays;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT;

/**
 * This class represents an array of floats stored in native memory. The float data is stored in a {@link MemorySegment}, which represents a contiguous region of off-heap memory. The class also
 * encapsulates methods for setting and getting float values, for initializing the float array, and for converting the array to and from different representations.
 */
@SegmentElementSize(size = 4)
public final class FloatArray extends TornadoNativeArray {
    private static final int FLOAT_BYTES = 4;
    private TornadoMemorySegment segment;

    private long numberOfElements;

    private long segmentByteSize;

    /**
     * Constructs a new instance of the {@link FloatArray} that will store a user-specified number of elements.
     *
     * @param numberOfElements
     *         The number of elements in the array.
     */
    public FloatArray(int numberOfElements) {
        this((long) numberOfElements);
    }

    /**
     * Constructs a new instance of the {@link FloatArray} that will store a user-specified number of elements. The number of elements can exceed
     * {@link Integer#MAX_VALUE}; access such arrays with the {@code long}-index accessors.
     *
     * @param numberOfElements
     *         The number of elements in the array.
     */
    public FloatArray(long numberOfElements) {
        this.numberOfElements = checkNumElements(numberOfElements);
        segmentByteSize = (long) numberOfElements * FLOAT_BYTES;
        segment = new TornadoMemorySegment(segmentByteSize);
    }

    /**
     * Constructs a new instance of the {@link FloatArray} by wrapping an existing {@link MemorySegment} without copying its contents.
     *
     * @param existingSegment
     *         The {@link MemorySegment} holding the elements, element 0 at offset 0.
     */
    private FloatArray(MemorySegment existingSegment) {
        // Calculate number of elements from segment size
        long dataSize = existingSegment.byteSize();
        this.numberOfElements = toNumElements(dataSize, FLOAT_BYTES);
        // The segment holds the elements only, and is not written to
        this.segmentByteSize = existingSegment.byteSize();
        this.segment = new TornadoMemorySegment(existingSegment);
    }

    /**
     * Constructs a new {@link FloatArray} instance by concatenating the contents of the given array of {@link FloatArray} instances.
     *
     * @param arrays
     *         An array of {@link FloatArray} instances to be concatenated into the new instance.
     */
    public FloatArray(FloatArray... arrays) {
        concat(arrays);
    }

    /**
     * Internal method used to create a new instance of the {@link FloatArray} from on-heap data.
     *
     * @param values
     *         The on-heap float array to create the instance from.
     * @return A new {@link FloatArray} instance, initialized with values of the on-heap float array.
     */
    private static FloatArray createSegment(float[] values) {
        FloatArray array = new FloatArray(values.length);
        // one bulk copy rather than a bounds-checked store per element
        MemorySegment.copy(values, 0, array.getSegment(), JAVA_FLOAT, 0, values.length);
        return array;
    }

    /**
     * Creates a new instance of the {@link FloatArray} class from an on-heap float array.
     *
     * @param values
     *         The on-heap float array to create the instance from.
     * @return A new {@link FloatArray} instance, initialized with values of the on-heap float array.
     */
    public static FloatArray fromArray(float[] values) {
        return createSegment(values);
    }

    /**
     * Creates a new instance of the {@link FloatArray} class from a set of float values.
     *
     * @param values
     *         The float values to initialize the array with.
     * @return A new {@link FloatArray} instance, initialized with the given values.
     */
    public static FloatArray fromElements(float... values) {
        return createSegment(values);
    }

    /**
     * Creates a new instance of the {@link FloatArray} class from a {@link MemorySegment}.
     *
     * @param segment
     *         The {@link MemorySegment} containing the off-heap float data.
     * @return A new {@link FloatArray} instance, initialized with the segment data.
     */
    public static FloatArray fromSegment(MemorySegment segment) {
        long byteSize = segment.byteSize();
        long numElements = toNumElements(byteSize, FLOAT_BYTES);
        FloatArray floatArray = new FloatArray(numElements);
        MemorySegment.copy(segment, 0, floatArray.segment.getSegment(), 0, byteSize);
        return floatArray;
    }

    /**
     * Wraps an existing {@link MemorySegment} without copying it: element 0 of the array is byte 0 of the
     * segment, its length is the segment's size in elements, and nothing is written to the segment. The array
     * and the segment share their storage, and the segment must stay alive while the array is in use.
     *
     * @param segment
     *         native memory whose size is a whole number of elements and whose address is aligned to the
     *         element size; it may be empty
     * @return A new {@link FloatArray} backed by {@code segment}.
     * @throws IllegalArgumentException
     *         if the segment is not native, is not aligned to the element size, or is not a whole number of
     *         elements long
     */
    public static FloatArray wrap(MemorySegment segment) {
        return new FloatArray(checkWrappable(segment, FLOAT_BYTES));
    }

    /**
     * Creates a new instance of the {@link FloatArray} class from a {@link FloatBuffer}.
     *
     * @param buffer
     *         The {@link FloatBuffer} containing the float data.
     * @return A new {@link FloatArray} instance, initialized with the buffer data.
     */
    public static FloatArray fromFloatBuffer(FloatBuffer buffer) {
        int numElements = buffer.remaining();
        FloatArray floatArray = new FloatArray(numElements);
        floatArray.getSegment().copyFrom(MemorySegment.ofBuffer(buffer));
        return floatArray;
    }

    /**
     * Factory method to initialize a {@link FloatArray}. This method can be invoked from a Task-Graph.
     *
     * @param array
     *         Input Array.
     * @param value
     *         The float value to initialize the {@code FloatArray} instance with.
     */
    public static void initialize(FloatArray array, float value) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, value);
        }
    }

    /**
     * Concatenates multiple {@link FloatArray} instances into a single {@link FloatArray}.
     *
     * @param arrays
     *         Variable number of {@link FloatArray} objects to be concatenated.
     * @return A new {@link FloatArray} instance containing all the elements of the input arrays, concatenated in the order they were provided.
     */
    public static FloatArray concat(FloatArray... arrays) {
        long newSize = checkNumElements(Arrays.stream(arrays).mapToLong(FloatArray::getSizeLong).sum());
        FloatArray concatArray = new FloatArray(newSize);
        long currentPositionBytes = 0;
        for (FloatArray array : arrays) {
            MemorySegment.copy(array.getSegment(), 0, concatArray.getSegment(), currentPositionBytes, array.getNumBytesOfSegment());
            currentPositionBytes += array.getNumBytesOfSegment();
        }
        return concatArray;
    }

    /**
     * Converts the float data from off-heap to on-heap, by copying the values of a {@link FloatArray} instance into a new on-heap array.
     *
     * @return A new on-heap float array, initialized with the values stored in the {@link FloatArray} instance.
     */
    public float[] toHeapArray() {
        float[] outputArray = new float[getSize()];
        // one bulk copy rather than a bounds-checked load per element
        MemorySegment.copy(getSegment(), JAVA_FLOAT, 0, outputArray, 0, outputArray.length);
        return outputArray;
    }

    /**
     * Sets the float value at a specified index of the {@link FloatArray} instance.
     *
     * @param index
     *         The index at which to set the float value.
     * @param value
     *         The float value to store at the specified index.
     */
    public void set(int index, float value) {
        segment.setAtIndex(index, value);
    }

    /**
     * Sets the float value at a specified index of the {@link FloatArray} instance.
     *
     * @param index
     *         The index at which to set the float value.
     * @param value
     *         The float value to store at the specified index.
     */
    public void set(long index, float value) {
        segment.setAtIndex(index, value);
    }

    /**
     * Gets the float value stored at the specified index of the {@link FloatArray} instance.
     *
     * @param index
     *         The index of which to retrieve the float value.
     * @return
     */
    public float get(int index) {
        return segment.getFloatAtIndex(index);
    }

    /**
     * Gets four consecutive float values starting at the specified element index as a {@link Float4}. On backends
     * with vector loads this maps to a single 16-byte load, so {@code index} must be a multiple of 4.
     *
     * @param index
     *         The element index of the first lane; must be a multiple of 4.
     * @return A {@link Float4} holding elements {@code index} to {@code index + 3}.
     */
    public Float4 getFloat4(int index) {
        // Unchecked, like get(int): device kernels cannot throw. Callers guarantee bounds and alignment.
        return new Float4(get(index), get(index + 1), get(index + 2), get(index + 3));
    }

    /**
     * Sets four consecutive float values starting at the specified element index from a {@link Float4}. On
     * backends with vector stores this maps to a single 16-byte store, so {@code index} must be a multiple of 4.
     *
     * @param index
     *         The element index of the first lane; must be a multiple of 4.
     * @param value
     *         The values for elements {@code index} to {@code index + 3}.
     * @throws IllegalArgumentException
     *         if {@code index} is not a multiple of 4.
     */
    public void setFloat4(int index, Float4 value) {
        // The GPU backends compile this to one 16-byte store, which faults on a misaligned index: fail here too.
        if (index % 4 != 0) {
            throw new IllegalArgumentException("setFloat4 index must be a multiple of 4, got " + index);
        }
        set(index, value.getX());
        set(index + 1, value.getY());
        set(index + 2, value.getZ());
        set(index + 3, value.getW());
    }

    /**
     * Gets the float value stored at the specified index of the {@link FloatArray} instance.
     *
     * @param index
     *         The index of which to retrieve the float value.
     * @return
     */
    public float get(long index) {
        return segment.getFloatAtIndex(index);
    }

    /**
     * Sets all the values of the {@link FloatArray} instance to zero.
     */
    @Override
    public void clear() {
        init(0.0f);
    }

    @Override
    public int getElementSize() {
        return FLOAT_BYTES;
    }

    /**
     * Initializes all the elements of the {@link FloatArray} instance with a specified value.
     *
     * @param value
     *         The float value to initialize the {@link FloatArray} instance with.
     */
    public void init(float value) {
        if (Float.floatToRawIntBits(value) == 0) {
            segment.fill(numberOfElements, FLOAT_BYTES, (byte) 0);
        } else if (numberOfElements > 0) {
            segment.setAtIndex(0L, value);
            segment.replicateFirstElement(numberOfElements, FLOAT_BYTES);
        }
    }

    /**
     * Returns the number of float elements stored in the {@link FloatArray} instance.
     *
     * @return
     */
    /**
     * Constructs a {@link FloatArray} that is a device view: no host memory is allocated, and the
     * array stands for a device allocation somebody else owns, bound later with
     * {@code bindDeviceBuffer}.
     */
    private FloatArray(DeviceViewBinding binding) {
        this.numberOfElements = binding.capacityElements();
        this.segmentByteSize = 0;
        this.segment = null;
        markAsDeviceView(binding);
    }

    /**
     * Creates a device-only view that can address up to {@code capacityElements} elements of
     * foreign device memory. Unlike {@code new FloatArray(n)} this allocates nothing, on the host or
     * on the device, and the view carries no array header, so element {@code i} is at
     * {@code i * 4} bytes from the start of the binding. Bind a device buffer with
     * {@link uk.ac.manchester.tornado.api.TornadoExecutionPlan#bindDeviceBuffer} before
     * executing a plan that uses it. Host accessors are not available on a view, and the buffer
     * stays the caller's to free. {@link DeviceViewBinding} states the contract in full.
     *
     * @param capacityElements
     *         the largest number of elements any binding of this view may hold.
     * @return A detached {@link FloatArray} device view.
     */
    public static FloatArray deviceView(long capacityElements) {
        return new FloatArray(new DeviceViewBinding(checkNumElements(capacityElements), FLOAT_BYTES));
    }

    /**
     * Creates a device-only view. See {@link #deviceView(long)}.
     */
    public static FloatArray deviceView(int capacityElements) {
        return deviceView((long) capacityElements);
    }

    /**
     * Compatibility form of {@link #deviceView(long)} for code written against the CUDA-only API. The
     * view can only be bound to a CUDA device address; a view for another backend comes from
     * {@link #deviceView(long)}.
     */
    public static FloatArray cudaDeviceView(long capacityElements) {
        return new FloatArray(new CUDADeviceViewBinding(checkNumElements(capacityElements), FLOAT_BYTES));
    }

    /**
     * Compatibility form of {@link #deviceView(int)}. See {@link #cudaDeviceView(long)}.
     */
    public static FloatArray cudaDeviceView(int capacityElements) {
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
     * Returns the underlying {@link MemorySegment} of the {@link FloatArray} instance.
     *
     * @return The {@link MemorySegment} associated with the {@link FloatArray} instance.
     */
    @Override
    public MemorySegment getSegment() {
        checkNotDeviceView("getSegment()");
        return segment.getSegment();
    }

    /**
     * Returns the underlying {@link MemorySegment} of the {@link FloatArray} instance, including the header.
     *
     * @return The {@link MemorySegment} associated with the {@link FloatArray} instance.
     */
    @Override
    public MemorySegment getSegmentWithHeader() {
        checkNotDeviceView("getSegmentWithHeader()");
        return segment.getSegment();
    }

    /**
     * Returns the total number of bytes that the {@link MemorySegment}, associated with the {@link FloatArray} instance, occupies.
     *
     * @return The total number of bytes of the {@link MemorySegment}.
     */
    @Override
    public long getNumBytesOfSegmentWithHeader() {
        // A device view has no header, so both byte counts are the same: the payload it spans.
        return isDeviceView() ? getNumBytesOfSegment() : segmentByteSize;
    }

    /**
     * Returns the number of bytes of the {@link MemorySegment} that is associated with the {@link FloatArray} instance, excluding the header bytes.
     *
     * @return The number of bytes of the raw data in the {@link MemorySegment}.
     */
    @Override
    public long getNumBytesOfSegment() {
        return isDeviceView() ? getSizeLong() * FLOAT_BYTES : segmentByteSize;
    }

    /**
     * Extracts a slice of elements from a given {@link FloatArray}, creating a new {@link FloatArray} instance.
     *
     * @param offset
     *         The starting index from which to begin the slice, inclusive.
     * @param length
     *         The number of elements to include in the slice.
     * @return A new {@link FloatArray} instance representing the specified slice of the original array.
     * @throws IllegalArgumentException
     *         if the specified slice is out of the bounds of the original array.
     */
    public FloatArray slice(int offset, int length) {
        return slice((long) offset, (long) length);
    }

    /**
     * Extracts a slice of elements using {@code long} bounds. See {@link #slice(int, int)}.
     */
    public FloatArray slice(long offset, long length) {
        if (offset < 0 || length < 0 || offset > numberOfElements - length) {
            throw new IllegalArgumentException("Slice out of bounds");
        }

        long sliceOffsetInBytes = (long) offset * FLOAT_BYTES;
        long sliceByteLength = (long) length * FLOAT_BYTES;
        MemorySegment sliceSegment = segment.getSegment().asSlice(sliceOffsetInBytes, sliceByteLength);
        FloatArray slice = fromSegment(sliceSegment);
        return slice;
    }
}
