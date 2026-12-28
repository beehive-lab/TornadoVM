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
package uk.ac.manchester.tornado.drivers.tpu;

import java.lang.foreign.MemorySegment;
import java.util.List;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.exceptions.TornadoMemoryException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.HostMemory;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;

/** The device buffer of an off-heap array ({@code FloatArray} and the others). */
final class TPUMemorySegmentWrapper implements XPUBuffer {

    private static final long NONE = -1;

    private final TPUDeviceContext context;
    private final long batchSize;
    private final Access access;
    private final int elementBytes;
    private long bufferId = NONE;
    private long bytes = NONE;
    private long subRegion;

    TPUMemorySegmentWrapper(TPUDeviceContext context, long batchSize, Access access, int elementBytes) {
        this.context = context;
        this.batchSize = batchSize;
        this.access = access;
        this.elementBytes = elementBytes;
    }

    private static MemorySegment segment(Object array) {
        return ((TornadoNativeArray) array).getSegment();
    }

    @Override
    public void allocate(Object array, long batchSize, Access access) {
        bytes = batchSize > 0 ? batchSize : segment(array).byteSize();
        bufferId = context.getBufferProvider().getOrAllocateBufferWithSize(bytes, access);
    }

    @Override
    public void markAsFreeBuffer() {
        if (bufferId != NONE) {
            context.getBufferProvider().markBufferReleased(bufferId, access);
            bufferId = NONE;
            bytes = NONE;
        }
    }

    @Override
    public long deallocate() {
        return context.getBufferProvider().deallocate(access);
    }

    /** The bytes a copy moves: those of the batch the buffer holds, or all. */
    private long copyBytes() {
        return subRegion > 0 ? subRegion : bytes;
    }

    @Override
    public void read(long executionPlanId, Object array) {
        read(executionPlanId, array, 0, 0, null, false);
    }

    @Override
    public int read(long executionPlanId, Object array, long hostOffset, long partialReadSize, int[] events, boolean useDeps) {
        long to = HostMemory.writableAddress(segment(array));
        // A part the user asks for lies at the same place on the device.
        int event = partialReadSize != 0 ? context.readBuffer(executionPlanId, bufferId, hostOffset, partialReadSize, to, hostOffset, events)
                : context.readBuffer(executionPlanId, bufferId, 0, copyBytes(), to, hostOffset, events);
        return useDeps ? event : -1;
    }

    @Override
    public int enqueueRead(long executionPlanId, Object array, long hostOffset, int[] events, boolean useDeps) {
        int event = context.enqueueReadBuffer(executionPlanId, bufferId, 0, batchSize > 0 ? copyBytes() : bytes, HostMemory.writableAddress(segment(array)), hostOffset, events);
        return useDeps ? event : -1;
    }

    @Override
    public void write(long executionPlanId, Object array) {
        context.writeBuffer(executionPlanId, bufferId, 0, bytes, segment(array).address(), 0, null);
    }

    @Override
    public List<Integer> enqueueWrite(long executionPlanId, Object array, long batchSize, long hostOffset, int[] events, boolean useDeps) {
        return List.of(context.enqueueWriteBuffer(executionPlanId, bufferId, 0, batchSize > 0 ? copyBytes() : bytes, segment(array).address(), hostOffset, events));
    }

    @Override
    public long toBuffer() {
        return bufferId;
    }

    @Override
    public void setBuffer(XPUBufferWrapper wrapper) {
        throw new TornadoMemoryException("[ERROR] The TPU backend does not place an array inside another buffer");
    }

    @Override
    public long getBufferOffset() {
        return 0;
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
    public void mapOnDeviceMemoryRegion(long executionPlanId, XPUBuffer source, long offset) {
        throw new TornadoRuntimeException("[ERROR] Mapping device memory regions is not supported on the TPU backend");
    }

    @Override
    public int getSizeOfType() {
        return elementBytes;
    }
}
