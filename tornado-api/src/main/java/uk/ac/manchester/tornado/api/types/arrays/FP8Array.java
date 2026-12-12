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

import uk.ac.manchester.tornado.api.internal.annotations.SegmentElementSize;
import uk.ac.manchester.tornado.api.types.FP8;

import java.lang.foreign.MemorySegment;

/**
 * Off-heap array of 8-bit floating-point (FP8) values - one byte per element - for low-precision
 * weight/activation storage on the GPU. Layout is identical to {@link Int8Array} (1 byte/element
 * plus the standard Tornado array header); the bytes are interpreted as FP8 through the
 * {@link FP8} codecs, in either OCP format: <b>E4M3</b> (default) or <b>E5M2</b>.
 *
 * <p>The element decoders ({@link #getE4M3(int)} / {@link #getE5M2(int)}) are pure arithmetic
 * (see {@link FP8}), so reading and dequantizing FP8 weights <em>inside a TornadoVM kernel</em>
 * compiles and runs on the CUDA backend with no special code generation - the same pattern the
 * Q8 dequant path uses. Host code fills the array with {@link #setE4M3(int, float)} /
 * {@link #setE5M2(int, float)} or writes raw bytes with {@link #set(int, byte)}.</p>
 */
@SegmentElementSize(size = 1)
public final class FP8Array extends TornadoNativeArray {

    private static final int FP8_BYTES = 1;

    private final long numberOfElements;
    private final long segmentByteSize;
    private final TornadoMemorySegment segment;

    /**
     * Allocates an FP8 array of {@code numberOfElements}, zero-initialized (FP8 all-zero byte is
     * {@code +0.0} in both formats).
     */
    public FP8Array(int numberOfElements) {
        this((long) numberOfElements);
    }

    /**
     * Constructs a new instance of the {@link FP8Array} that will store a user-specified number of elements. The number of elements can exceed
     * {@link Integer#MAX_VALUE}; access such arrays with the {@code long}-index accessors.
     *
     * @param numberOfElements
     *         The number of elements in the array.
     */
    public FP8Array(long numberOfElements) {
        this.numberOfElements = checkNumElements(numberOfElements);
        this.segmentByteSize = (long) numberOfElements * FP8_BYTES;
        this.segment = new TornadoMemorySegment(segmentByteSize);
    }

    private FP8Array(MemorySegment existingSegment) {
        long dataSize = existingSegment.byteSize();
        this.numberOfElements = toNumElements(dataSize, FP8_BYTES);
        this.segmentByteSize = existingSegment.byteSize();
        this.segment = new TornadoMemorySegment(existingSegment);
    }

    /**
     * Wraps an existing {@link MemorySegment} without copying it: element 0 of the array is byte 0 of the
     * segment, its length is the segment's size in elements, and nothing is written to the segment. The array
     * and the segment share their storage, and the segment must stay alive while the array is in use.
     *
     * @param segment
     *         native memory whose size is a whole number of elements and whose address is aligned to the
     *         element size; it may be empty
     * @return A new {@link FP8Array} backed by {@code segment}.
     * @throws IllegalArgumentException
     *         if the segment is not native, is not aligned to the element size, or is not a whole number of
     *         elements long
     */
    public static FP8Array wrap(MemorySegment segment) {
        return new FP8Array(checkWrappable(segment, FP8_BYTES));
    }

    /** Builds an E4M3 array from float values (host-side encode). */
    public static FP8Array fromFloatsE4M3(float... values) {
        FP8Array a = new FP8Array(values.length);
        for (int i = 0; i < values.length; i++) {
            a.setE4M3(i, values[i]);
        }
        return a;
    }

    /** Builds an E5M2 array from float values (host-side encode). */
    public static FP8Array fromFloatsE5M2(float... values) {
        FP8Array a = new FP8Array(values.length);
        for (int i = 0; i < values.length; i++) {
            a.setE5M2(i, values[i]);
        }
        return a;
    }

    // - Raw byte access -

    public void set(int index, byte value) {
        segment.setAtIndex(index, value);
    }

    public void set(long index, byte value) {
        segment.setAtIndex(index, value);
    }

    public byte get(int index) {
        return segment.getByteAtIndex(index);
    }

    public byte get(long index) {
        return segment.getByteAtIndex(index);
    }

    // - FP8 float access -

    /** Decode element {@code index} as E4M3 -> float. Kernel-safe. */
    public float getE4M3(int index) {
        return FP8.e4m3ToFloat(segment.getByteAtIndex(index));
    }

    /** Decode element {@code index} as E4M3 -> float. Kernel-safe. */
    public float getE4M3(long index) {
        return FP8.e4m3ToFloat(segment.getByteAtIndex(index));
    }

    /** Encode {@code value} to E4M3 and store at {@code index} (round-to-nearest-even, saturating). */
    public void setE4M3(int index, float value) {
        segment.setAtIndex(index, FP8.e4m3FromFloat(value));
    }

    /** Encode {@code value} to E4M3 and store at {@code index} (round-to-nearest-even, saturating). */
    public void setE4M3(long index, float value) {
        segment.setAtIndex(index, FP8.e4m3FromFloat(value));
    }

    /** Decode element {@code index} as E5M2 -> float. Kernel-safe. */
    public float getE5M2(int index) {
        return FP8.e5m2ToFloat(segment.getByteAtIndex(index));
    }

    /** Decode element {@code index} as E5M2 -> float. Kernel-safe. */
    public float getE5M2(long index) {
        return FP8.e5m2ToFloat(segment.getByteAtIndex(index));
    }

    /** Encode {@code value} to E5M2 and store at {@code index} (round-to-nearest-even). */
    public void setE5M2(int index, float value) {
        segment.setAtIndex(index, FP8.e5m2FromFloat(value));
    }

    /** Encode {@code value} to E5M2 and store at {@code index} (round-to-nearest-even). */
    public void setE5M2(long index, float value) {
        segment.setAtIndex(index, FP8.e5m2FromFloat(value));
    }

    // - TornadoNativeArray contract -

    @Override
    public void clear() {
        for (long i = 0; i < numberOfElements; i++) {
            segment.setAtIndex(i, (byte) 0);
        }
    }

    @Override
    public int getElementSize() {
        return FP8_BYTES;
    }

    @Override
    public int getSize() {
        return toIntSize(numberOfElements);
    }

    @Override
    public long getSizeLong() {
        return numberOfElements;
    }

    @Override
    public MemorySegment getSegment() {
        return segment.getSegment();
    }

    @Override
    public MemorySegment getSegmentWithHeader() {
        return segment.getSegment();
    }

    @Override
    public long getNumBytesOfSegmentWithHeader() {
        return segmentByteSize;
    }

    @Override
    public long getNumBytesOfSegment() {
        return segmentByteSize;
    }
}
