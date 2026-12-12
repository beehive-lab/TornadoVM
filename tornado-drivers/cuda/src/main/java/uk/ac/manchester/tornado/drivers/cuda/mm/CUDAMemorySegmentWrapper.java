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
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.api.types.collections.TornadoCollectionInterface;
import uk.ac.manchester.tornado.api.types.images.TornadoImagesInterface;
import uk.ac.manchester.tornado.api.types.matrix.TornadoMatrixInterface;
import uk.ac.manchester.tornado.api.types.volumes.TornadoVolumesInterface;
import uk.ac.manchester.tornado.drivers.common.mm.HostArrayTransfers;
import uk.ac.manchester.tornado.drivers.cuda.CUDADeviceContext;
import uk.ac.manchester.tornado.runtime.common.TornadoLogger;
import uk.ac.manchester.tornado.runtime.common.TornadoOptions;
import uk.ac.manchester.tornado.runtime.common.exceptions.TornadoUnsupportedError;

public class CUDAMemorySegmentWrapper implements XPUBuffer {

    private static final int INIT_VALUE = -1;

    /**
     * Alignment, in bytes, that the first data element of a native array is placed on.
     *
     * <p>
     * A warp reads 32 x 4 = 128 contiguous bytes and the L1-to-L2 path is addressed in 32-byte sectors, so an aligned
     * warp-wide access is served by exactly 4 sectors. {@code cuMemAlloc} returns a suitably aligned base, but the
     * generated kernel reaches the data at {@code base + ARRAY_HEADER} -- 16 bytes in -- and that sub-sector offset
     * makes every warp-wide access straddle a fifth sector: 5 transactions instead of 4.
     * </p>
     *
     * <p>
     * For warp-wide accesses of whole lines, 32 bytes is enough: measured on an RTX 4090 (sm_89), a payload on a 32-,
     * 64- or 128-byte boundary all give 4.00 sectors per request, while the 16-byte offset gives 5.00. Kernels that
     * copy rows in pieces shorter than a line need more. A GEMM that stages 16 floats of each row per step with
     * 16-byte {@code cp.async} reads 64-byte pieces; on a 32-byte boundary half of them span two 128-byte lines. At
     * 4096^3, TF32 with B transposed runs at 42.4 TFLOP/s on an RTX 5070 Ti and 81.5 on an A100 with 32-byte
     * alignment, and at 44.7 and 89.9 with 128-byte alignment (FP16, BF16 and FP32 GEMMs gain 1-2%). The default is
     * therefore <b>128 bytes</b>, at a cost of 112 bytes of padding per buffer instead of 16.
     * </p>
     */
    private static final long PAYLOAD_ALIGNMENT = Long.getLong("tornado.cuda.payloadAlignment", 128L);

    /**
     * Bytes prepended to the device allocation so that {@code base + HEADER_PAD + ARRAY_HEADER} is
     * {@link #PAYLOAD_ALIGNMENT}-aligned. The kernel is handed the padded pointer and still indexes at
     * {@code + ARRAY_HEADER}, so the generated code and any pre-built kernel are unchanged -- only where the buffer
     * starts moves.
     */
    private static final long HEADER_PAD = PAYLOAD_ALIGNMENT <= 0 ? 0 : Math.floorMod(-TornadoNativeArray.ARRAY_HEADER, PAYLOAD_ALIGNMENT);

    private final CUDADeviceContext deviceContext;
    private final long batchSize;
    private long bufferId;
    /**
     * The address the buffer provider handed out, which is what has to be given back on release. {@link #bufferId} is
     * this plus {@link #HEADER_PAD} whenever this wrapper owns its allocation.
     */
    private long bufferIdBase;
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
        this.bufferIdBase = INIT_VALUE;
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
        return deviceContext.isStagedTransfersEnabled() && batchSize <= 0 && bufferSize >= TornadoOptions.STAGED_TRANSFER_MIN_SIZE;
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
        if (size <= 0) {
            throw new TornadoMemoryException("[ERROR] Transfer on a released device buffer (" + this + "): size " + size);
        }
        return size;
    }

    @Override
    public void setBuffer(XPUBufferWrapper bufferWrapper) {
        // A buffer handed over by someone else: it is not ours to pad or to release, so bufferIdBase tracks it
        // unchanged and no alignment padding is applied.
        this.bufferId = bufferWrapper.buffer;
        this.bufferIdBase = bufferWrapper.buffer;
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
        final long deviceBuffer = liveBufferId();
        final long numBytes = getSizeSubRegionSize() > 0 ? getSizeSubRegionSize() : liveBufferSize();
        if (partialReadSize != 0) {
            // Partial Copy Out due to an under demand copy by the user
            // in this case the host offset is equal to the device offset
            returnEvent = HostArrayTransfers.read(reference, segment, hostOffset, partialReadSize, hostOffset,
                    (d, n, address, h) -> deviceContext.readBuffer(executionPlanId, deviceBuffer, d, n, address, h, (useDeps) ? events : null));
        } else if (batchSize <= 0) {
            // Partial Copy Out due to batch processing
            returnEvent = HostArrayTransfers.read(reference, segment, bufferOffset, numBytes, hostOffset,
                    (d, n, address, h) -> deviceContext.readBuffer(executionPlanId, deviceBuffer, d, n, address, h, (useDeps) ? events : null));
        } else {
            // Full copy out (default)
            returnEvent = HostArrayTransfers.read(reference, segment, TornadoNativeArray.ARRAY_HEADER, numBytes, hostOffset + TornadoNativeArray.ARRAY_HEADER,
                    (d, n, address, h) -> deviceContext.readBuffer(executionPlanId, deviceBuffer, d, n, address, h, (useDeps) ? events : null));
        }

        return useDeps ? returnEvent : -1;
    }

    @Override

    public void write(long executionPlanId, Object reference) {
        MemorySegment segment;
        segment = getHostSegment(reference);
        if (batchSize <= 0) {
            // Read the address once: a wrap()-ed array is written in two copies, which must reach the same buffer.
            final long deviceBuffer = liveBufferId();
            HostArrayTransfers.write(reference, segment, bufferOffset, liveBufferSize(), 0, (d, n, address, h) -> {
                deviceContext.writeBuffer(executionPlanId, deviceBuffer, d, n, address, h, null);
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
            final long deviceBuffer = liveBufferId();
            returnEvent = HostArrayTransfers.read(reference, segment, bufferOffset, liveBufferSize(), hostOffset,
                    (d, n, address, h) -> deviceContext.enqueueReadBuffer(executionPlanId, deviceBuffer, d, n, address, h, (useDeps) ? events : null));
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

        // Read the address and size once, so that the values checked are the values transferred.
        final long deviceBuffer = liveBufferId();
        if (batchSize <= 0) {
            final long numBytes = liveBufferSize();
            if (useStagedTransfer()) {
                // Large one-shot upload (e.g. FIRST_EXECUTION weights) through the pinned staging ring.
                returnEvents.addAll(HostArrayTransfers.write(reference, segment, bufferOffset, numBytes, hostOffset,
                        (d, n, address, h) -> deviceContext.enqueueStagedWriteBuffer(executionPlanId, deviceBuffer, d, n, address, h, (useDeps) ? events : null)));
            } else {
                returnEvents.addAll(HostArrayTransfers.write(reference, segment, bufferOffset, numBytes, hostOffset,
                        (d, n, address, h) -> deviceContext.enqueueWriteBuffer(executionPlanId, deviceBuffer, d, n, address, h, (useDeps) ? events : null)));
            }
        } else {
            // Honour the sub-region size like read() does: a reused (locked) buffer can be larger than
            // the current chunk (e.g. a full-chunk buffer serving the smaller remainder chunk), and
            // copying its full bufferSize would overrun the host segment.
            final long numBytes = getSizeSubRegionSize() > 0 ? getSizeSubRegionSize() : liveBufferSize();
            returnEvents.addAll(HostArrayTransfers.write(reference, segment, 0, TornadoNativeArray.ARRAY_HEADER, 0,
                        (d, n, address, h) -> deviceContext.enqueueWriteBuffer(executionPlanId, deviceBuffer, d, n, address, h, (useDeps) ? events : null)));
            returnEvents.addAll(HostArrayTransfers.write(reference, segment, bufferOffset + TornadoNativeArray.ARRAY_HEADER, numBytes, hostOffset + TornadoNativeArray.ARRAY_HEADER,
                        (d, n, address, h) -> deviceContext.enqueueWriteBuffer(executionPlanId, deviceBuffer, d, n, address, h, (useDeps) ? events : null)));
        }
        return returnEvents;
    }

    @Override
    public void allocate(Object reference, long batchSize, Access access) throws TornadoOutOfMemoryException, TornadoMemoryException {
        MemorySegment segment;
        segment = getHostSegment(reference);

        if (batchSize <= 0) {
            // HEADER_PAD extra bytes are requested and skipped over, so that the data the kernel reaches at
            // base + ARRAY_HEADER starts on a PAYLOAD_ALIGNMENT boundary. Every transfer below is expressed relative
            // to toBuffer(), so shifting the base shifts the header and the payload together.
            bufferSize = HostArrayTransfers.imageSize(reference, segment);
            bufferIdBase = deviceContext.getBufferProvider().getOrAllocateBufferWithSize(bufferSize + HEADER_PAD, access);
            bufferId = bufferIdBase + HEADER_PAD;
        } else {
            // Batched slots are not padded. The slot size is chosen by the user (e.g. withBatch("300MB")) and is
            // checked against the device heap, so growing the request by HEADER_PAD would turn an allocation that
            // exactly fits into one that does not.
            bufferSize = batchSize;
            bufferIdBase = deviceContext.getBufferProvider().getOrAllocateBufferWithSize(bufferSize + TornadoNativeArray.ARRAY_HEADER, access);
            bufferId = bufferIdBase;
        }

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
            if (TornadoOptions.FULL_DEBUG) {
                new TornadoLogger().info("skipping host pinning (staged transfers): %s", toString());
            }
        } else if (segment != null && pin && !HostArrayTransfers.isHeaderless(reference)) {
            // A wrap()-ed array's memory is the caller's: its arena can be closed while the pin is held, so it stays pageable.
            if (deviceContext.getPlatformContext().getPinnedMemoryRegistry().pin(reference, segment, segment.byteSize())) {
                pinnedHostPointer = segment.address();
            }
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

        // Release this wrapper's hold on the host pin before recycling; the registry
        // unregisters (after a context sync) only when the last holder releases.
        if (pinnedHostPointer != 0) {
            deviceContext.getPlatformContext().getPinnedMemoryRegistry().unpin(pinnedHostPointer);
            pinnedHostPointer = 0;
        }

        deviceContext.getBufferProvider().markBufferReleased(bufferIdBase, access);
        bufferId = INIT_VALUE;
        bufferIdBase = INIT_VALUE;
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
        if (!(srcPointer instanceof CUDAMemorySegmentWrapper oclMemorySegmentWrapper)) {
            throw new TornadoRuntimeException("[ERROR] copy pointer must be an instance of CUDAMemorySegmentWrapper: " + srcPointer);
        }
        final long sizeSource = oclMemorySegmentWrapper.bufferSize;
        final long sizeDest = bufferSize;
        this.bufferId = deviceContext.mapOnDeviceMemoryRegion(executionPlanId, this.bufferId, oclMemorySegmentWrapper.bufferId, offset, sizeOfType, sizeSource, sizeDest);
        // The mapped region replaces this wrapper's allocation; keep release behaviour exactly as it was before the
        // alignment padding was introduced, i.e. hand back whatever bufferId now points at.
        this.bufferIdBase = this.bufferId;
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
