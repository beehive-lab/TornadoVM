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

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * The {@code TornadoMemorySegment} class provides a high-level interface for managing a {@link MemorySegment} with support for different data types.
 * <p>
 * This class allows the allocation of a memory segment with a specific size, and provides methods to set and get values of various types at specific indices counted from the start of the segment.
 * </p>
 */
public class TornadoMemorySegment {
    private MemorySegment segment;

    /**
     * Alignment of the segments this class allocates: enough for any element type and 16-byte vector accesses.
     */
    public static final long ALIGNMENT = 16;

    /**
     * Allocates a zero-filled segment of {@code segmentByteSize} bytes, aligned to {@link #ALIGNMENT}. The pages of a large segment take no
     * memory until they are touched, if this module has native access (see {@link LazyZeroedMemory}).
     *
     * @param segmentByteSize
     *         the size of the memory segment in bytes; zero is allowed
     */
    public TornadoMemorySegment(long segmentByteSize) {
        MemorySegment lazy = LazyZeroedMemory.allocate(segmentByteSize);
        this.segment = lazy != null ? lazy : Arena.ofAuto().allocate(segmentByteSize, ALIGNMENT);
    }

    public TornadoMemorySegment(MemorySegment memorySegment) {
        this.segment = memorySegment;
    }

    /**
     * Returns the underlying {@link MemorySegment}.
     *
     * @return the memory segment
     */
    public MemorySegment getSegment() {
        return segment;
    }

    public void setSegment(MemorySegment segment) {
        this.segment = segment;
    }

    /**
     * Sets a {@code float} value at the specified index.
     *
     * @param index
     *         the index where the value will be set
     * @param value
     *         the {@code float} value to set
     */
    public void setAtIndex(int index, float value) {
        segment.setAtIndex(ValueLayout.JAVA_FLOAT, index, value);
    }

    /**
     * Sets a {@code float} value at the specified index.
     *
     * @param index
     *         the index where the value will be set
     * @param value
     *         the {@code float} value to set
     */
    public void setAtIndex(long index, float value) {
        segment.setAtIndex(ValueLayout.JAVA_FLOAT, index, value);
    }

    /**
     * Returns the {@code float} value at the specified index.
     *
     * @param index
     *         the index from which the value will be retrieved
     * @return the {@code float} value at the specified index
     */
    public float getFloatAtIndex(int index) {
        return segment.getAtIndex(ValueLayout.JAVA_FLOAT, index);
    }

    /**
     * Returns the {@code float} value at the specified index.
     *
     * @param index
     *         the index from which the value will be retrieved
     * @return the {@code float} value at the specified index
     */
    public float getFloatAtIndex(long index) {
        return segment.getAtIndex(ValueLayout.JAVA_FLOAT, index);
    }

    /**
     * Sets a {@code double} value at the specified index.
     *
     * @param index
     *         the index where the value will be set
     * @param value
     *         the {@code double} value to set
     */
    public void setAtIndex(int index, double value) {
        segment.setAtIndex(ValueLayout.JAVA_DOUBLE, index, value);
    }

    /**
     * Sets a {@code double} value at the specified index.
     *
     * @param index
     *         the index where the value will be set
     * @param value
     *         the {@code double} value to set
     */
    public void setAtIndex(long index, double value) {
        segment.setAtIndex(ValueLayout.JAVA_DOUBLE, index, value);
    }

    /**
     * Returns the {@code double} value at the specified index.
     *
     * @param index
     *         the index from which the value will be retrieved
     * @return the {@code double} value at the specified index
     */
    public double getDoubleAtIndex(int index) {
        return segment.getAtIndex(ValueLayout.JAVA_DOUBLE, index);
    }

    /**
     * Returns the {@code double} value at the specified index.
     *
     * @param index
     *         the index from which the value will be retrieved
     * @return the {@code double} value at the specified index
     */
    public double getDoubleAtIndex(long index) {
        return segment.getAtIndex(ValueLayout.JAVA_DOUBLE, index);
    }

    /**
     * Sets a {@code byte} value at the specified index.
     *
     * @param index
     *         the index where the value will be set
     * @param value
     *         the {@code byte} value to set
     */
    public void setAtIndex(int index, byte value) {
        segment.setAtIndex(ValueLayout.JAVA_BYTE, index, value);
    }

    /**
     * Sets a {@code byte} value at the specified index.
     *
     * @param index
     *         the index where the value will be set
     * @param value
     *         the {@code byte} value to set
     */
    public void setAtIndex(long index, byte value) {
        segment.setAtIndex(ValueLayout.JAVA_BYTE, index, value);
    }

    /**
     * Returns the {@code byte} value at the specified index.
     *
     * @param index
     *         the index from which the value will be retrieved
     * @return the {@code byte} value at the specified index
     */
    public byte getByteAtIndex(int index) {
        return segment.getAtIndex(ValueLayout.JAVA_BYTE, index);
    }

    /**
     * Returns the {@code byte} value at the specified index.
     *
     * @param index
     *         the index from which the value will be retrieved
     * @return the {@code byte} value at the specified index
     */
    public byte getByteAtIndex(long index) {
        return segment.getAtIndex(ValueLayout.JAVA_BYTE, index);
    }

    /**
     * Sets a {@code char} value at the specified index.
     *
     * @param index
     *         the index where the value will be set
     * @param value
     *         the {@code char} value to set
     */
    public void setAtIndex(int index, char value) {
        segment.setAtIndex(ValueLayout.JAVA_CHAR, index, value);
    }

    /**
     * Sets a {@code char} value at the specified index.
     *
     * @param index
     *         the index where the value will be set
     * @param value
     *         the {@code char} value to set
     */
    public void setAtIndex(long index, char value) {
        segment.setAtIndex(ValueLayout.JAVA_CHAR, index, value);
    }

    /**
     * Returns the {@code char} value at the specified index.
     *
     * @param index
     *         the index from which the value will be retrieved
     * @return the {@code char} value at the specified index
     */
    public char getCharAtIndex(int index) {
        return segment.getAtIndex(ValueLayout.JAVA_CHAR, index);
    }

    /**
     * Returns the {@code char} value at the specified index.
     *
     * @param index
     *         the index from which the value will be retrieved
     * @return the {@code char} value at the specified index
     */
    public char getCharAtIndex(long index) {
        return segment.getAtIndex(ValueLayout.JAVA_CHAR, index);
    }

    /**
     * Sets an {@code int} value at the specified index.
     *
     * @param index
     *         the index where the value will be set
     * @param value
     *         the {@code int} value to set
     */
    public void setAtIndex(int index, int value) {
        segment.setAtIndex(ValueLayout.JAVA_INT, index, value);
    }

    /**
     * Sets an {@code int} value at the specified index.
     *
     * @param index
     *         the index where the value will be set
     * @param value
     *         the {@code int} value to set
     */
    public void setAtIndex(long index, int value) {
        segment.setAtIndex(ValueLayout.JAVA_INT, index, value);
    }

    /**
     * Returns the {@code int} value at the specified index.
     *
     * @param index
     *         the index from which the value will be retrieved
     * @return the {@code int} value at the specified index
     */
    public int getIntAtIndex(int index) {
        return segment.getAtIndex(ValueLayout.JAVA_INT, index);
    }

    /**
     * Returns the {@code int} value at the specified index.
     *
     * @param index
     *         the index from which the value will be retrieved
     * @return the {@code int} value at the specified index
     */
    public int getIntAtIndex(long index) {
        return segment.getAtIndex(ValueLayout.JAVA_INT, index);
    }

    /**
     * Sets a {@code long} value at the specified index.
     *
     * @param index
     *         the index where the value will be set
     * @param value
     *         the {@code long} value to set
     */
    public void setAtIndex(int index, long value) {
        segment.setAtIndex(ValueLayout.JAVA_LONG, index, value);
    }

    /**
     * Sets a {@code long} value at the specified index.
     *
     * @param index
     *         the index where the value will be set
     * @param value
     *         the {@code long} value to set
     */
    public void setAtIndex(long index, long value) {
        segment.setAtIndex(ValueLayout.JAVA_LONG, index, value);
    }

    /**
     * Returns the {@code long} value at the specified index.
     *
     * @param index
     *         the index from which the value will be retrieved
     * @return the {@code long} value at the specified index
     */
    public long getLongAtIndex(int index) {
        return segment.getAtIndex(ValueLayout.JAVA_LONG, index);
    }

    /**
     * Returns the {@code long} value at the specified index.
     *
     * @param index
     *         the index from which the value will be retrieved
     * @return the {@code long} value at the specified index
     */
    public long getLongAtIndex(long index) {
        return segment.getAtIndex(ValueLayout.JAVA_LONG, index);
    }

    /**
     * Sets a {@code short} value at the specified index.
     *
     * @param index
     *         the index where the value will be set
     * @param value
     *         the {@code short} value to set
     */
    public void setAtIndex(int index, short value) {
        segment.setAtIndex(ValueLayout.JAVA_SHORT, index, value);
    }

    /**
     * Sets a {@code short} value at the specified index.
     *
     * @param index
     *         the index where the value will be set
     * @param value
     *         the {@code short} value to set
     */
    public void setAtIndex(long index, short value) {
        segment.setAtIndex(ValueLayout.JAVA_SHORT, index, value);
    }

    /**
     * Returns the {@code short} value at the specified index.
     *
     * @param index
     *         the index from which the value will be retrieved
     * @return the {@code short} value at the specified index
     */
    public short getShortAtIndex(int index) {
        return segment.getAtIndex(ValueLayout.JAVA_SHORT, index);
    }

    /**
     * Returns the {@code short} value at the specified index.
     *
     * @param index
     *         the index from which the value will be retrieved
     * @return the {@code short} value at the specified index
     */
    public short getShortAtIndex(long index) {
        return segment.getAtIndex(ValueLayout.JAVA_SHORT, index);
    }

    /**
     * Sets every byte of the first {@code numElements} elements to {@code value} with a single bulk fill.
     *
     * @param numElements
     *         the number of elements to fill
     * @param elementBytes
     *         the size of one element in bytes
     * @param value
     *         the byte value to store
     */
    public void fill(long numElements, int elementBytes, byte value) {
        segment.asSlice(0, numElements * elementBytes).fill(value);
    }

    /**
     * Copies element 0 into the following {@code numElements - 1} elements. The initialized prefix is doubled with
     * {@link MemorySegment#copy} until the region is full, instead of storing one element at a time.
     *
     * @param numElements
     *         the number of elements in the region, including the first one
     * @param elementBytes
     *         the size of one element in bytes
     */
    public void replicateFirstElement(long numElements, int elementBytes) {
        var data = segment.asSlice(0, numElements * elementBytes);
        long byteSize = data.byteSize();
        for (long filled = elementBytes; filled < byteSize; filled *= 2) {
            MemorySegment.copy(data, 0, data, filled, Math.min(filled, byteSize - filled));
        }
    }
}
