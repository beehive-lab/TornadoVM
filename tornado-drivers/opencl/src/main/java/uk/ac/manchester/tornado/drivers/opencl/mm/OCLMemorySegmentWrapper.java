/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2023, 2024, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.drivers.opencl.mm;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.exceptions.TornadoMemoryException;
import uk.ac.manchester.tornado.api.exceptions.TornadoOutOfMemoryException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.api.types.collections.TornadoCollectionInterface;
import uk.ac.manchester.tornado.api.types.images.TornadoImagesInterface;
import uk.ac.manchester.tornado.api.types.matrix.TornadoMatrixInterface;
import uk.ac.manchester.tornado.api.types.volumes.TornadoVolumesInterface;
import uk.ac.manchester.tornado.drivers.common.mm.HostArrayTransfers;
import uk.ac.manchester.tornado.drivers.opencl.OCLDeviceContext;
import uk.ac.manchester.tornado.runtime.common.TornadoLogger;
import uk.ac.manchester.tornado.runtime.common.TornadoOptions;
import uk.ac.manchester.tornado.runtime.common.exceptions.TornadoUnsupportedError;

public class OCLMemorySegmentWrapper implements XPUBuffer {

    private static final int INIT_VALUE = -1;
    private final OCLDeviceContext deviceContext;
    private final long batchSize;
    private long bufferId;
    private long bufferOffset;
    private long bufferSize;

    private long subregionSize;
    private Access access;
    private final int sizeOfType;

    public OCLMemorySegmentWrapper(long bufferSize, OCLDeviceContext deviceContext, long batchSize, Access access, int sizeOfType) {
        this.deviceContext = deviceContext;
        this.batchSize = batchSize;
        this.bufferSize = bufferSize;
        this.bufferId = INIT_VALUE;
        this.bufferOffset = 0;
        this.access = access;
        this.sizeOfType = sizeOfType;
        if (sizeOfType <= 0) {
            throw new TornadoRuntimeException("Invalid size of type " + sizeOfType);
        }
    }

    public OCLMemorySegmentWrapper(OCLDeviceContext deviceContext, long batchSize, Access access, int sizeOfType) {
        this(INIT_VALUE, deviceContext, batchSize, access, sizeOfType);
    }

    @Override
    public long toBuffer() {
        return this.bufferId;
    }

    @Override
    public void setBuffer(XPUBufferWrapper bufferWrapper) {
        this.bufferId = bufferWrapper.buffer;
        this.bufferOffset = bufferWrapper.bufferOffset;

        bufferWrapper.bufferOffset += bufferSize;
    }

    @Override
    public long getBufferOffset() {
        return bufferOffset;
    }

    @Override
    public void read(long executionPlanId, final Object reference) {
        read(executionPlanId, reference, 0, 0, null, false);
    }

    /** The host segment transfers of {@code reference} start from; see {@link HostArrayTransfers#hostSegment}. */
    private MemorySegment getHostSegment(final Object reference) {
        return switch (reference) {
            case TornadoNativeArray tornadoNativeArray -> HostArrayTransfers.hostSegment(tornadoNativeArray);
            case TornadoCollectionInterface<?> tornadoCollectionInterface -> tornadoCollectionInterface.getSegmentWithHeader();
            case TornadoImagesInterface<?> imagesInterface -> imagesInterface.getSegmentWithHeader();
            case TornadoMatrixInterface<?> matrixInterface -> matrixInterface.getSegmentWithHeader();
            case TornadoVolumesInterface<?> volumesInterface -> volumesInterface.getSegmentWithHeader();
            default -> throw new TornadoMemoryException("Memory Segment not supported: " + reference.getClass());
        };
    }

    @Override
    public int read(long executionPlanId, final Object reference, long hostOffset, long partialReadSize, int[] events, boolean useDeps) {
        MemorySegment segment;
        segment = getHostSegment(reference);
        final int returnEvent;
        final long numBytes = getSizeSubRegionSize() > 0 ? getSizeSubRegionSize() : bufferSize;
        if (partialReadSize != 0) {
            // Partial Copy Out due to an under demand copy by the user
            // in this case the host offset is equal to the device offset
            returnEvent = HostArrayTransfers.read(reference, segment, hostOffset, partialReadSize, hostOffset,
                    (d, n, address, h) -> deviceContext.readBuffer(executionPlanId, toBuffer(), d, n, address, h, (useDeps) ? events : null));
        } else if (batchSize <= 0) {
            // Partial Copy Out due to batch processing
            returnEvent = HostArrayTransfers.read(reference, segment, bufferOffset, numBytes, hostOffset,
                    (d, n, address, h) -> deviceContext.readBuffer(executionPlanId, toBuffer(), d, n, address, h, (useDeps) ? events : null));
        } else {
            // Full copy out (default)
            returnEvent = HostArrayTransfers.read(reference, segment, TornadoNativeArray.ARRAY_HEADER, numBytes, hostOffset + TornadoNativeArray.ARRAY_HEADER,
                    (d, n, address, h) -> deviceContext.readBuffer(executionPlanId, toBuffer(), d, n, address, h, (useDeps) ? events : null));
        }

        return useDeps ? returnEvent : -1;
    }

    @Override

    public void write(long executionPlanId, Object reference) {
        MemorySegment segment;
        segment = getHostSegment(reference);
        if (batchSize <= 0) {
            HostArrayTransfers.write(reference, segment, bufferOffset, bufferSize, 0, (d, n, address, h) -> {
                deviceContext.writeBuffer(executionPlanId, toBuffer(), d, n, address, h, null);
                return -1;
            });
        } else {
            throw new TornadoUnsupportedError("[UNSUPPORTED] batch processing for writeBuffer operation");
        }
    }

    @Override
    public int enqueueRead(long executionPlanId, Object reference, long hostOffset, int[] events, boolean useDeps) {
        MemorySegment segment;
        segment = getHostSegment(reference);

        final int returnEvent;
        if (batchSize <= 0) {
            returnEvent = HostArrayTransfers.read(reference, segment, bufferOffset, bufferSize, hostOffset,
                    (d, n, address, h) -> deviceContext.enqueueReadBuffer(executionPlanId, toBuffer(), d, n, address, h, (useDeps) ? events : null));
        } else {
            throw new TornadoUnsupportedError("[UNSUPPORTED] batch processing for enqueueReadBuffer operation");
        }
        return useDeps ? returnEvent : -1;
    }

    @Override
    public List<Integer> enqueueWrite(long executionPlanId, Object reference, long batchSize, long hostOffset, int[] events, boolean useDeps) {
        List<Integer> returnEvents = new ArrayList<>();
        MemorySegment segment;
        segment = getHostSegment(reference);

        if (batchSize <= 0) {
            returnEvents.addAll(HostArrayTransfers.write(reference, segment, bufferOffset, bufferSize, hostOffset,
                    (d, n, address, h) -> deviceContext.enqueueWriteBuffer(executionPlanId, toBuffer(), d, n, address, h, (useDeps) ? events : null)));
        } else {
            // Honour the sub-region size like read() does: a reused (locked) buffer can be larger than
            // the current chunk (e.g. a full-chunk buffer serving the smaller remainder chunk), and
            // copying its full bufferSize would overrun the host segment.
            final long numBytes = getSizeSubRegionSize() > 0 ? getSizeSubRegionSize() : bufferSize;
            returnEvents.addAll(HostArrayTransfers.write(reference, segment, 0, TornadoNativeArray.ARRAY_HEADER, 0,
                    (d, n, address, h) -> deviceContext.enqueueWriteBuffer(executionPlanId, toBuffer(), d, n, address, h, (useDeps) ? events : null)));
            returnEvents.addAll(HostArrayTransfers.write(reference, segment, bufferOffset + TornadoNativeArray.ARRAY_HEADER, numBytes, hostOffset + TornadoNativeArray.ARRAY_HEADER,
                    (d, n, address, h) -> deviceContext.enqueueWriteBuffer(executionPlanId, toBuffer(), d, n, address, h, (useDeps) ? events : null)));
        }
        return returnEvents;
    }

    @Override
    public void allocate(Object reference, long batchSize, Access access) throws TornadoOutOfMemoryException, TornadoMemoryException {
        MemorySegment segment;
        segment = getHostSegment(reference);

        if (batchSize <= 0) {
            bufferSize = HostArrayTransfers.imageSize(reference, segment);
            bufferId = deviceContext.getBufferProvider().getOrAllocateBufferWithSize(bufferSize, access);
        } else {
            bufferSize = batchSize;
            bufferId = deviceContext.getBufferProvider().getOrAllocateBufferWithSize(bufferSize + TornadoNativeArray.ARRAY_HEADER, access);
        }

        if (bufferSize <= 0) {
            throw new TornadoMemoryException("[ERROR] Bytes Allocated <= 0: " + bufferSize);
        }

        if (TornadoOptions.FULL_DEBUG) {
            new TornadoLogger().info("allocated: %s", toString());
        }
    }

    @Override
    public void markAsFreeBuffer() throws TornadoMemoryException {
        if (bufferId == INIT_VALUE) {
            // already released, e.g. by another task-graph of the plan that shares this buffer
            return;
        }
        deviceContext.getBufferProvider().markBufferReleased(bufferId, access);
        bufferId = INIT_VALUE;
        bufferSize = INIT_VALUE;

        if (TornadoOptions.FULL_DEBUG) {
            new TornadoLogger().info("deallocated: %s", toString());
        }
    }

    @Override
    public long deallocate() {
        return deviceContext.getBufferProvider().deallocate(access);
    }

    @Override
    public long size() {
        return bufferSize;
    }

    @Override
    public void setSizeSubRegion(long batchSize) {
        this.subregionSize = batchSize;
    }

    @Override
    public long getSizeSubRegionSize() {
        return subregionSize;
    }

    public long getBatchSize() {
        return batchSize;
    }

    @Override
    public void mapOnDeviceMemoryRegion(long executionPlanId, XPUBuffer srcPointer, long offset) {
        if (!(srcPointer instanceof OCLMemorySegmentWrapper oclMemorySegmentWrapper)) {
            throw new TornadoRuntimeException("[ERROR] copy pointer must be an instance of OCLMemorySegmentWrapper: " + srcPointer);
        }
        final long sizeSource = oclMemorySegmentWrapper.bufferSize;
        final long sizeDest = bufferSize;
        this.bufferId = deviceContext.mapOnDeviceMemoryRegion(executionPlanId, this.bufferId, oclMemorySegmentWrapper.bufferId, offset, sizeOfType, sizeSource, sizeDest);
    }

    @Override
    public int getSizeOfType() {
        return sizeOfType;
    }


    @Override
    public boolean supportsAsyncRead() {
        // enqueueRead and read copy the same region for a whole-segment transfer.
        return true;
    }
}
