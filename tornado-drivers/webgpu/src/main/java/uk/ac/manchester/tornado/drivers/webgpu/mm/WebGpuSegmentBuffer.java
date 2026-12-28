/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.drivers.webgpu.mm;

import java.lang.foreign.MemorySegment;
import java.util.List;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.exceptions.TornadoMemoryException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.HostMemory;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.api.types.collections.TornadoCollectionInterface;
import uk.ac.manchester.tornado.api.types.images.TornadoImagesInterface;
import uk.ac.manchester.tornado.api.types.matrix.TornadoMatrixInterface;
import uk.ac.manchester.tornado.api.types.volumes.TornadoVolumesInterface;
import uk.ac.manchester.tornado.drivers.webgpu.WebGpuDeviceContext;

/** The copy of data in native memory: a TornadoVM array or segment, or a collection, matrix, image or volume over one. */
public final class WebGpuSegmentBuffer implements XPUBuffer {

    private final WebGpuDeviceContext context;
    private final int elementSize;
    private final Access access;
    /** The buffer allocated for this data, or 0. */
    private long own;
    /** The buffer that holds this data: its own, or another array's that it is a region of. */
    private long buffer;
    private long offset;
    private long bytes;
    private long subRegion;

    public WebGpuSegmentBuffer(WebGpuDeviceContext context, Access access, int elementSize) {
        this.context = context;
        this.access = access;
        this.elementSize = elementSize;
    }

    private static MemorySegment segment(Object reference) {
        return switch (reference) {
            case MemorySegment memory -> memory;
            case TornadoNativeArray array -> array.getSegment();
            case TornadoCollectionInterface<?> collection -> collection.getSegment();
            case TornadoImagesInterface<?> image -> image.getSegment();
            case TornadoMatrixInterface<?> matrix -> matrix.getSegment();
            case TornadoVolumesInterface<?> volume -> volume.getSegment();
            default -> throw new TornadoMemoryException("Memory Segment not supported: " + reference.getClass());
        };
    }

    @Override
    public void allocate(Object reference, long batchSize, Access access) {
        bytes = batchSize > 0 ? batchSize : segment(reference).byteSize();
        own = context.getBufferProvider().getOrAllocateBufferWithSize(bytes, access);
        buffer = own;
        offset = 0;
    }

    @Override
    public void markAsFreeBuffer() {
        if (own != 0) { // else released already, by another task-graph of the plan that shares this buffer
            context.getBufferProvider().markBufferReleased(own, access);
            own = 0;
            buffer = 0;
            offset = 0;
        }
    }

    @Override
    public long deallocate() {
        return context.getBufferProvider().deallocate(access);
    }

    @Override
    public long toBuffer() {
        if (buffer == 0) {
            throw new TornadoMemoryException("[ERROR] The device buffer has been released");
        }
        return buffer;
    }

    @Override
    public Object kernelArgument() {
        return offset == 0 ? (Object) toBuffer() : new BufferRegion(toBuffer(), offset);
    }

    @Override
    public void setBuffer(XPUBufferWrapper wrapper) {
        throw new TornadoRuntimeException("[ERROR] The WebGPU backend does not place arrays inside another buffer");
    }

    @Override
    public long getBufferOffset() {
        return offset;
    }

    /** What the buffer holds now: the array, or a batch of it that can be smaller than the buffer. */
    private long contents() {
        return subRegion > 0 ? subRegion : bytes;
    }

    @Override
    public void read(long executionPlanId, Object reference) {
        read(executionPlanId, reference, 0, 0, null, false);
    }

    @Override
    public int read(long executionPlanId, Object reference, long hostOffset, long partialReadSize, int[] events, boolean useDeps) {
        // A partial copy reads the same region of the device and host arrays.
        long from = partialReadSize > 0 ? hostOffset : 0;
        long size = partialReadSize > 0 ? partialReadSize : contents();
        int event = context.readBuffer(executionPlanId, toBuffer(), offset + from, size, HostMemory.writableAddress(segment(reference)), hostOffset, null);
        return useDeps ? event : -1;
    }

    @Override
    public int enqueueRead(long executionPlanId, Object reference, long hostOffset, int[] events, boolean useDeps) {
        return read(executionPlanId, reference, hostOffset, 0, events, useDeps);
    }

    @Override
    public void write(long executionPlanId, Object reference) {
        enqueueWrite(executionPlanId, reference, 0, 0, null, false);
    }

    @Override
    public List<Integer> enqueueWrite(long executionPlanId, Object reference, long batchSize, long hostOffset, int[] events, boolean useDeps) {
        long size = batchSize > 0 ? contents() : bytes;
        return List.of(context.enqueueWriteBuffer(executionPlanId, toBuffer(), offset, size, segment(reference).address(), hostOffset, null));
    }

    @Override
    public long size() {
        return bytes;
    }

    @Override
    public void setSizeSubRegion(long batchSize) {
        subRegion = batchSize;
    }

    @Override
    public long getSizeSubRegionSize() {
        return subRegion;
    }

    @Override
    public void mapOnDeviceMemoryRegion(long executionPlanId, XPUBuffer srcPointer, long elements) {
        if (!(srcPointer instanceof WebGpuSegmentBuffer source)) {
            throw new TornadoRuntimeException("[ERROR] Only a TornadoVM array can be mapped to an array on the WebGPU backend, not " + srcPointer);
        }
        long start = elements * elementSize;
        if (start < 0 || start + bytes > source.bytes) {
            throw new TornadoRuntimeException("[ERROR] The region of " + bytes + " bytes at byte " + start + " is not inside the source array of " + source.bytes + " bytes");
        }
        int alignment = context.getDevice().limits().storageOffsetAlignment();
        if ((source.offset + start) % alignment != 0) {
            throw new TornadoRuntimeException("[ERROR] On this WebGPU device a region of an array must start at a multiple of " + alignment + " bytes, not at byte " + start);
        }
        buffer = source.toBuffer();
        offset = source.offset + start;
    }

    @Override
    public int getSizeOfType() {
        return elementSize;
    }
}
