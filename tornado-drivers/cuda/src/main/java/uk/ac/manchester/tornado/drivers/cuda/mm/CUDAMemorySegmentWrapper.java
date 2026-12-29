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
package uk.ac.manchester.tornado.drivers.cuda.mm;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.exceptions.TornadoMemoryException;
import uk.ac.manchester.tornado.api.exceptions.TornadoOutOfMemoryException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.HostMemory;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.options.CudaFlags;
import uk.ac.manchester.tornado.api.options.DebugFlags;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.api.types.collections.TornadoCollectionInterface;
import uk.ac.manchester.tornado.api.types.images.TornadoImagesInterface;
import uk.ac.manchester.tornado.api.types.matrix.TornadoMatrixInterface;
import uk.ac.manchester.tornado.api.types.volumes.TornadoVolumesInterface;
import uk.ac.manchester.tornado.drivers.cuda.CUDADeviceContext;
import uk.ac.manchester.tornado.runtime.common.TornadoLogger;
import uk.ac.manchester.tornado.runtime.common.exceptions.TornadoUnsupportedError;

public class CUDAMemorySegmentWrapper implements XPUBuffer {

    private static final int INIT_VALUE = -1;

    private final CUDADeviceContext deviceContext;
    private final long batchSize;
    private long bufferId;
    private long bufferOffset;
    private long bufferSize;

    private long subregionSize;
    private Access access;
    private final int sizeOfType;

    /** Base address of the host segment this wrapper holds pinned, or 0 when not pinned. */
    private long pinnedHostPointer;

    /** Whether the owning task-graph transfers this buffer on every execution (set before allocate). */
    private boolean transferredEveryExecution;

    public void setTransferredEveryExecution(boolean transferredEveryExecution) {
        this.transferredEveryExecution = transferredEveryExecution;
    }

    public CUDAMemorySegmentWrapper(long bufferSize, CUDADeviceContext deviceContext, long batchSize, Access access, int sizeOfType) {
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

    public CUDAMemorySegmentWrapper(CUDADeviceContext deviceContext, long batchSize, Access access, int sizeOfType) {
        this(INIT_VALUE, deviceContext, batchSize, access, sizeOfType);
    }

    /**
     * Whether transfers of this buffer should go through the pinned staging ring -
     * enabled, non-batch (batched chunks are pipelined by the device-buffer ring instead), and
     * large enough that the per-chunk staging overhead is amortised.
     */
    private boolean useStagedTransfer() {
        return deviceContext.isStagedTransfersEnabled() && batchSize <= 0 && bufferSize >= CudaFlags.STAGED_MIN_SIZE.get();
    }

    @Override
    public long toBuffer() {
        return this.bufferId;
    }

    /**
     * The device address to transfer to or from, read once. {@link #markAsFreeBuffer()} resets the
     * address and size to {@link #INIT_VALUE}; a transfer that read them afterwards would hand the
     * driver {@code 0xffffffffffffffff} as a pointer and crash the JVM inside libcuda (#1373), so a
     * released buffer is refused here with an exception instead.
     */
    private long liveBufferId() {
        final long id = bufferId;
        if (id == INIT_VALUE) {
            throw new TornadoMemoryException("[ERROR] Transfer on a released device buffer (" + this
                    + "). Was the execution plan closed, or its device memory freed, while it was executing on another thread?");
        }
        return id;
    }

    /** The size to transfer, read once; see {@link #liveBufferId()}. */
    private long liveBufferSize() {
        final long size = bufferSize;
        if (size < 0) {
            throw new TornadoMemoryException("[ERROR] Transfer on a released device buffer (" + this + "): size " + size);
        }
        return size;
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

    private MemorySegment segmentOf(final Object reference) {
        return switch (reference) {
            case TornadoNativeArray tornadoNativeArray -> tornadoNativeArray.getSegment();
            case TornadoCollectionInterface<?> tornadoCollectionInterface -> tornadoCollectionInterface.getSegment();
            case TornadoImagesInterface<?> imagesInterface -> imagesInterface.getSegment();
            case TornadoMatrixInterface<?> matrixInterface -> matrixInterface.getSegment();
            case TornadoVolumesInterface<?> volumesInterface -> volumesInterface.getSegment();
            default -> throw new TornadoMemoryException("Memory Segment not supported: " + reference.getClass());
        };
    }

    @Override
    public int read(long executionPlanId, final Object reference, long hostOffset, long partialReadSize, int[] events, boolean useDeps) {
        MemorySegment segment;
        segment = segmentOf(reference);
        final int returnEvent;
        final long deviceBuffer = liveBufferId();
        final long numBytes = getSizeSubRegionSize() > 0 ? getSizeSubRegionSize() : liveBufferSize();
        if (partialReadSize != 0) {
            // Partial Copy Out due to an under demand copy by the user
            // in this case the host offset is equal to the device offset
            returnEvent = deviceContext.readBuffer(executionPlanId, deviceBuffer, hostOffset, partialReadSize, HostMemory.writableAddress(segment), hostOffset, (useDeps) ? events : null);
        } else {
            // The whole buffer: the array, or the batch it currently holds
            returnEvent = deviceContext.readBuffer(executionPlanId, deviceBuffer, bufferOffset, numBytes, HostMemory.writableAddress(segment), hostOffset, (useDeps) ? events : null);
        }

        return useDeps ? returnEvent : -1;
    }

    @Override

    public void write(long executionPlanId, Object reference) {
        MemorySegment segment;
        segment = segmentOf(reference);
        if (batchSize <= 0) {
            deviceContext.writeBuffer(executionPlanId, liveBufferId(), bufferOffset, liveBufferSize(), segment.address(), 0, null);
        } else {
            throw new TornadoUnsupportedError("[UNSUPPORTED] batch processing for writeBuffer operation");
        }
    }

    @Override
    public int enqueueRead(long executionPlanId, Object reference, long hostOffset, int[] events, boolean useDeps) {
        MemorySegment segment;
        segment = segmentOf(reference);

        final int returnEvent;
        if (batchSize <= 0) {
            returnEvent = deviceContext.enqueueReadBuffer(executionPlanId, liveBufferId(), bufferOffset, liveBufferSize(), HostMemory.writableAddress(segment), hostOffset, (useDeps) ? events : null);
        } else {
            throw new TornadoUnsupportedError("[UNSUPPORTED] batch processing for enqueueReadBuffer operation");
        }
        return useDeps ? returnEvent : -1;
    }

    @Override
    public List<Integer> enqueueWrite(long executionPlanId, Object reference, long batchSize, long hostOffset, int[] events, boolean useDeps) {
        List<Integer> returnEvents = new ArrayList<>();
        MemorySegment segment;
        segment = segmentOf(reference);

        int internalEvent;
        // Read the address and size once, so that the values checked are the values transferred.
        final long deviceBuffer = liveBufferId();
        if (batchSize <= 0) {
            final long numBytes = liveBufferSize();
            if (useStagedTransfer()) {
                // Large one-shot upload (e.g. FIRST_EXECUTION weights) through the pinned staging ring.
                internalEvent = deviceContext.enqueueStagedWriteBuffer(executionPlanId, deviceBuffer, bufferOffset, numBytes, segment.address(), hostOffset, (useDeps) ? events : null);
            } else {
                internalEvent = deviceContext.enqueueWriteBuffer(executionPlanId, deviceBuffer, bufferOffset, numBytes, segment.address(), hostOffset, (useDeps) ? events : null);
            }
        } else {
            // Honour the sub-region size like read() does: a reused (locked) buffer can be larger than
            // the current chunk (e.g. a full-chunk buffer serving the smaller remainder chunk), and
            // copying its full bufferSize would overrun the host segment.
            final long numBytes = getSizeSubRegionSize() > 0 ? getSizeSubRegionSize() : liveBufferSize();
            internalEvent = deviceContext.enqueueWriteBuffer(executionPlanId, deviceBuffer, bufferOffset, numBytes, segment.address(), hostOffset, (useDeps) ? events : null);
        }
        returnEvents.add(internalEvent);
        return returnEvents;
    }

    @Override
    public void allocate(Object reference, long batchSize, Access access) throws TornadoOutOfMemoryException, TornadoMemoryException {
        MemorySegment segment;
        segment = segmentOf(reference);

        // The payload starts at the base of the allocation, which the driver aligns for any access.
        bufferSize = batchSize <= 0 ? segment.byteSize() : batchSize;
        bufferId = deviceContext.getBufferProvider().getOrAllocateBufferWithSize(bufferSize, access);

        // Pin the full host segment of a buffer the task-graph transfers on every execution, so its
        // async H2D/D2H transfers DMA directly (no driver staging copy, true transfer/compute overlap).
        // Pinning happens here, at allocation, so it precedes any CUDA graph capture of the transfers.
        // Buffers uploaded once or never transferred stay pageable (see PIN_ALL_BUFFERS). Ownership,
        // aliasing and pin caching are handled by the central CUDAPinnedMemoryRegistry (refcounted,
        // stale-pin safe). Any hold from a previous allocate is released first, so the refcount stays
        // balanced across alloc/free cycles.
        // For large read-only segments served by the staged-transfer ring, skip the whole-segment
        // pin: registering synchronously pages in and pins the entire (possibly cold, mmap'd)
        // segment - exactly the upfront cost the staging ring exists to avoid - and the ring's
        // own pinned slots already make the chunked H2D DMA async.
        if (segment != null && pinnedHostPointer != 0) {
            deviceContext.getPlatformContext().getPinnedMemoryRegistry().unpin(pinnedHostPointer);
            pinnedHostPointer = 0;
        }
        boolean pin = CUDAPinnedMemoryRegistry.PIN_ALL_BUFFERS || transferredEveryExecution;
        if (useStagedTransfer() && access == Access.READ_ONLY) {
            if (DebugFlags.FULL_DEBUG.get()) {
                new TornadoLogger().info("skipping host pinning (staged transfers): %s", toString());
            }
        } else if (segment != null && pin) {
            if (deviceContext.getPlatformContext().getPinnedMemoryRegistry().pin(reference, segment, segment.byteSize())) {
                pinnedHostPointer = segment.address();
            }
        }

        if (bufferSize < 0) {
            throw new TornadoMemoryException("[ERROR] Bytes Allocated < 0: " + bufferSize);
        }

        if (DebugFlags.FULL_DEBUG.get()) {
            new TornadoLogger().info("allocated: %s", toString());
        }
    }

    @Override
    public void markAsFreeBuffer() throws TornadoMemoryException {
        if (bufferId == INIT_VALUE) {
            // already released, e.g. by another task-graph of the plan that shares this buffer
            return;
        }

        // Release this wrapper's hold on the host pin before recycling; the registry
        // unregisters (after a context sync) only when the last holder releases.
        if (pinnedHostPointer != 0) {
            deviceContext.getPlatformContext().getPinnedMemoryRegistry().unpin(pinnedHostPointer);
            pinnedHostPointer = 0;
        }

        deviceContext.getBufferProvider().markBufferReleased(bufferId, access);
        bufferId = INIT_VALUE;
        bufferSize = INIT_VALUE;

        if (DebugFlags.FULL_DEBUG.get()) {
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
        if (!(srcPointer instanceof CUDAMemorySegmentWrapper oclMemorySegmentWrapper)) {
            throw new TornadoRuntimeException("[ERROR] copy pointer must be an instance of CUDAMemorySegmentWrapper: " + srcPointer);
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
