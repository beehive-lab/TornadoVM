/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2013-2021, 2024, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.drivers.cuda;

import static uk.ac.manchester.tornado.drivers.cuda.CUDACommandQueue.EMPTY_EVENT;
import static uk.ac.manchester.tornado.runtime.common.TornadoOptions.EVENT_WINDOW;

import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.EnumMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.drivers.common.TornadoBufferProvider;
import uk.ac.manchester.tornado.drivers.common.power.PowerMetric;
import uk.ac.manchester.tornado.drivers.common.utils.EventDescriptor;
import uk.ac.manchester.tornado.drivers.cuda.enums.CUDADeviceType;
import uk.ac.manchester.tornado.drivers.cuda.mm.CUDAMemoryManager;
import uk.ac.manchester.tornado.drivers.cuda.power.CUDAEmptyPowerMetricHandler;
import uk.ac.manchester.tornado.drivers.cuda.power.CUDANvidiaPowerMetricHandler;
import uk.ac.manchester.tornado.drivers.cuda.runtime.CUDABufferProvider;
import uk.ac.manchester.tornado.drivers.cuda.runtime.CUDATornadoDevice;
import uk.ac.manchester.tornado.drivers.cuda.ffm.CUDACompiler;
import uk.ac.manchester.tornado.runtime.common.TornadoOptions;
import uk.ac.manchester.tornado.runtime.tasks.meta.TaskDataContext;

public class CUDADeviceContext implements CUDADeviceContextInterface {

    private final CUDATargetDevice device;

    /**
     * Table to represent {@link uk.ac.manchester.tornado.api.TornadoExecutionPlan} -> {@link CUDACommandQueueTable}
     */
    private final Map<Long, CUDACommandQueueTable> commandQueueTable;
    private final CUDAContext context;
    private final PowerMetric powerMetricHandler;
    private final CUDAMemoryManager memoryManager;
    private final Map<Long, CUDAEventPool> oclEventPool;
    private final TornadoBufferProvider bufferProvider;
    /** Execution plans whose device state has been torn down; see TornadoDeviceContext. */
    private final java.util.Set<Long> resetPlans = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Set<Long> executionIDs;

    /**
     * Ring of pinned host staging slots for staged transfers (one pinned block of
     * depth * chunk bytes, sliced into slots). 0 = unallocated (lazy). Shared across plans;
     * access is serialised by the synchronized staged-write method.
     */
    private long stagedRingPtr = 0L;
    private long stagedChunkSize;
    private int stagedRingDepth;
    /** Per-slot raw CUevent handle of the slot's last enqueued DMA; 0 = slot never used. */
    private long[] stagedSlotEvents;

    /** Execution plans that requested intra-plan concurrency (multi-queue issue). */
    private final Set<Long> intraPlanConcurrencyPlans = Collections.synchronizedSet(new HashSet<>());

    /**
     * Whether large one-shot H2D uploads go through the pinned staging ring. Defaults to the
     * -Dtornado.staged.transfers property and is overridden by the plan-level withStagedTransfers()
     * API. Device-wide rather than per-plan: it also drives the host-pin decision in
     * {@code allocate()}, and pinning is a property of the buffer, not of the plan using it.
     */
    private volatile boolean stagedTransfersEnabled = TornadoOptions.ENABLE_STAGED_TRANSFERS;
    /** Guards the one-time warning emitted when concurrency is requested on hardware that cannot overlap. */
    private boolean warnedUnsupportedConcurrency;
    /** Per-plan single-instance role queues (H2D / D2H) used when intra-plan concurrency is enabled. */
    private final Map<Long, EnumMap<CUDAStreamType, CUDACommandQueue>> roleQueueTable = new ConcurrentHashMap<>();

    /**
     * Number of CUDA streams in the per-plan COMPUTE pool. DAG-independent kernels are round-robined
     * across these so they can execute concurrently (CUDA serialises within a single stream). A single
     * COMPUTE queue would serialise every kernel, which is why kernel/kernel overlap needs a pool.
     * Configurable via {@code -Dtornado.cuda.compute.streams}; defaults to 4.
     */
    private static final int COMPUTE_POOL_SIZE = Math.max(1, Integer.getInteger("tornado.cuda.compute.streams", 4));
    /** Per-plan COMPUTE stream pool, grown lazily up to {@link #COMPUTE_POOL_SIZE}. */
    private final Map<Long, List<CUDACommandQueue>> computePool = new ConcurrentHashMap<>();
    /** Per-plan round-robin cursor for assigning kernels to COMPUTE-pool streams. */
    private final Map<Long, AtomicInteger> computeCursor = new ConcurrentHashMap<>();

    /**
     * Kernel stack-frame writes deferred during CUDA graph capture. The stack
     * frame holds device buffer addresses and grid metadata that are constant
     * across graph replays, so it is written once outside the captured graph
     * rather than recorded as a graph node (which would pin a transient Java
     * heap array). Flushed when capture ends, before the first graph launch. Kept per execution plan,
     * so that plans capturing on the same device do not flush, or drop, each other's writes.
     */
    private final java.util.Map<Long, java.util.List<uk.ac.manchester.tornado.drivers.cuda.mm.CUDAKernelStackFrame>> pendingKernelContextWrites = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The live CUDA graphs of this device, by the opaque handle given to the runtime. Handles are
     * never reused, so a handle retired by a device reset is simply not found when the plan is
     * closed later, rather than naming a graph the driver has since handed out again.
     */
    private final Map<Long, CUDAExecutionGraph> executionGraphs = new ConcurrentHashMap<>();

    /**
     * The handles of {@link #executionGraphs} that each execution plan instantiated. Guarded by
     * {@link #executionGraphLock}, which also guards every change to {@link #executionGraphs}, so
     * that a graph and its plan membership are added and removed together: a reset never sees a
     * graph without its plan, or the reverse. Launches read {@link #executionGraphs} without it.
     */
    private final Map<Long, Set<Long>> planExecutionGraphs = new java.util.HashMap<>();

    private final Object executionGraphLock = new Object();

    private static final AtomicLong NEXT_EXECUTION_GRAPH = new AtomicLong(1);

    /**
     * Map table to represent the compiled-code per execution plan. Each entry in the execution plan has its own
     * code cache. The code cache manages the compilation and the cache for each task within an execution plan.
     */
    private final Map<Long, CUDACodeCache> codeCache;

    public CUDADeviceContext(CUDATargetDevice device, CUDAContext context) {
        this.device = device;
        this.context = context;
        this.memoryManager = new CUDAMemoryManager(this);
        this.oclEventPool = new ConcurrentHashMap<>();
        this.bufferProvider = new CUDABufferProvider(this);
        this.commandQueueTable = new ConcurrentHashMap<>();
        this.device.setDeviceContext(this);
        this.executionIDs = Collections.synchronizedSet(new HashSet<>());
        if (isDeviceContextOfNvidia()) {
            this.powerMetricHandler = new CUDANvidiaPowerMetricHandler(this);
        } else {
            this.powerMetricHandler = new CUDAEmptyPowerMetricHandler();
        }
        codeCache = new ConcurrentHashMap<>();
    }

    private boolean isDeviceContextOfNvidia() {
        return this.getPlatformContext().getPlatform().getName().toLowerCase().contains("nvidia");
    }

    public static String checkKernelName(String entryPoint) {
        if (entryPoint.contains("$")) {
            return entryPoint.replace("$", "_");
        }
        return entryPoint;
    }

    @Override
    public CUDATargetDevice getDevice() {
        return device;
    }

    @Override
    public String toString() {
        return String.format("[%d] %s", this.getDevice().getIndex(), this.getDevice().getDeviceName());
    }

    @Override
    public String getDeviceName() {
        return device.getDeviceName();
    }

    @Override
    public int getDriverIndex() {
        return TornadoRuntimeProvider.getTornadoRuntime().getBackendIndex(CUDABackendImpl.class);
    }

    @Override
    public Set<Long> getRegisteredPlanIds() {
        return executionIDs;
    }

    /**
     * Sets {@code CU_LIMIT_DEV_RUNTIME_PENDING_LAUNCH_COUNT} on this device's context, as requested
     * with {@code withCUDAPendingLaunchCount}. The driver is called only when the value changes.
     */
    @Override
    public void setDevicePendingLaunchCount(int count) {
        CUDACompiler.setPendingLaunchCount(getPlatformContext().getContextId(getDeviceIndex()), count);
    }

    @Override
    public CUDAContext getPlatformContext() {
        return context;
    }

    @Override
    public CUDAMemoryManager getMemoryManager() {
        return memoryManager;
    }

    @Override
    public TornadoBufferProvider getBufferProvider() {
        return bufferProvider;
    }

    @Override
    public void sync(long executionPlanId) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId);
        if (TornadoOptions.USE_SYNC_FLUSH) {
            commandQueue.flush();
        }
        // Join the plan's secondary queues (role + COMPUTE pool) into the default queue via
        // events, then host-sync ONCE: a cuStreamSynchronize per queue would serialise the
        // host against up to 7 queues per execution.
        joinRoleQueues(executionPlanId, commandQueue);
        commandQueue.finish();
    }

    @Override
    public long getDeviceId() {
        return device.getDevicePointer();
    }

    @Override
    public int enqueueBarrier(long executionPlanId) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId);
        joinRoleQueues(executionPlanId, commandQueue);
        long oclEvent = commandQueue.enqueueBarrier();
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return (commandQueue.getOpenclVersion() < 120) ? -1 : eventPool.registerEvent(oclEvent, EventDescriptor.DESC_SYNC_BARRIER, commandQueue);
    }

    /**
     * Records a fence after the work the calling thread has enqueued for the plan, including the
     * work on its secondary queues, which are joined into the default queue first.
     */
    public long recordFence(long executionPlanId) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId);
        joinRoleQueues(executionPlanId, commandQueue);
        return commandQueue.recordFenceEvent();
    }

    /** Makes the plan's default queue wait, on the device, for a fence of any plan. */
    public void waitFence(long executionPlanId, long fence) {
        getCommandQueue(executionPlanId).waitForFenceEvent(fence);
    }

    /** Blocks the calling thread until a fence recorded by {@link #recordFence} has completed. */
    public static void awaitFence(long fence) {
        CUDACommandQueue.awaitFenceEvent(fence);
    }

    /** Releases a fence recorded by {@link #recordFence}. */
    public static void releaseFence(long fence) {
        CUDACommandQueue.releaseFenceEvent(fence);
    }

    @Override
    public int enqueueMarker(long executionPlanId) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId);
        joinRoleQueues(executionPlanId, commandQueue);
        long oclEvent = commandQueue.enqueueMarker();
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return commandQueue.getOpenclVersion() < 120 ? -1 : eventPool.registerEvent(oclEvent, EventDescriptor.DESC_SYNC_MARKER, commandQueue);
    }

    @Override
    public CUDAProgram createProgramWithSource(byte[] source, long[] lengths) {
        return context.createProgramWithSource(source, lengths, this);
    }

    @Override
    public CUDAProgram createProgramWithBinary(byte[] binary, long[] lengths) {
        return context.createProgramWithBinary(device.getDevicePointer(), binary, lengths, this);
    }

    @Override
    public CUDAProgram createProgramWithIL(byte[] spirvBinary, long[] lengths) {
        return context.createProgramWithIL(spirvBinary, lengths, this);
    }

    public int enqueueNDRangeKernel(long executionPlanId, CUDAKernel kernel, int dim, long[] globalWorkOffset, long[] globalWorkSize, long[] localWorkSize, int[] waitEvents) {
        CUDACommandQueue commandQueue = getComputeQueue(executionPlanId);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueNDRangeKernel(kernel, dim, globalWorkOffset, globalWorkSize, localWorkSize, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_PARALLEL_KERNEL, commandQueue);
    }

    public long getPowerUsage() {
        long[] powerUsage = new long[1];
        powerMetricHandler.getPowerUsage(powerUsage);
        return powerUsage[0];
    }

    public ByteOrder getByteOrder() {
        return device.isLittleEndian() ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN;
    }

    /*
     * Asynchronous writes to device
     */
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, byte[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, CUDABlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_BYTE, commandQueue);
    }

    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, CUDABlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_BYTE, commandQueue);
    }

    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, CUDABlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_INT, commandQueue);
    }

    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, CUDABlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_LONG, commandQueue);
    }

    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, CUDABlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_SHORT, commandQueue);
    }

    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, CUDABlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_FLOAT, commandQueue);
    }

    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, CUDABlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_DOUBLE, commandQueue);
    }

    private CUDACommandQueue getCommandQueue(long executionPlanId) {
        executionIDs.add(executionPlanId);
        if (!commandQueueTable.containsKey(executionPlanId)) {
            CUDATargetDevice device = context.devices().get(getDeviceIndex());
            CUDACommandQueueTable oclCommandQueueTable = new CUDACommandQueueTable();
            oclCommandQueueTable.get(device, context).nameStream(CUDAStreamType.DEFAULT.name());
            commandQueueTable.put(executionPlanId, oclCommandQueueTable);
        }
        return commandQueueTable.get(executionPlanId).get(context.devices().get(getDeviceIndex()), context);
    }

    private CUDAEventPool getCUDAEventPool(long executionPlanId) {
        if (!oclEventPool.containsKey(executionPlanId)) {
            CUDAEventPool eventPool = new CUDAEventPool(EVENT_WINDOW);
            oclEventPool.put(executionPlanId, eventPool);
        }
        return oclEventPool.get(executionPlanId);
    }

    /**
     * Records, per execution plan, whether intra-plan concurrency (multi-queue issue) is enabled.
     * Pushed by the runtime before issuing a plan's bytecodes.
     */
    public void setIntraPlanConcurrency(long executionPlanId, boolean enabled) {
        // Piggyback on this per-execution hook (the interpreter calls it before issuing any
        // bytecode) to push the CURRENT profiler state to the native layer: the profiler can be
        // enabled dynamically per plan (withProfiler), and per-op timing events are only worth
        // creating while it is active.
        CUDACommandQueue.nativeEnableTiming(TornadoOptions.isProfilerEnabled());
        if (enabled && deviceSupportsIntraPlanConcurrency()) {
            intraPlanConcurrencyPlans.add(executionPlanId);
        } else {
            if (enabled && !warnedUnsupportedConcurrency) {
                System.err.printf("Warning: intra-plan concurrency requested but device '%s' cannot overlap work "
                        + "(asyncEngineCount=%d, concurrentKernels=%b); falling back to single-queue execution.%n",
                        device.getDeviceName(), device.getAsyncEngineCount(), device.supportsConcurrentKernels());
                warnedUnsupportedConcurrency = true;
            }
            intraPlanConcurrencyPlans.remove(executionPlanId);
        }
    }

    @Override
    public void setStagedTransfers(boolean enabled) {
        stagedTransfersEnabled = enabled;
    }

    @Override
    public boolean isStagedTransfersEnabled() {
        return stagedTransfersEnabled;
    }

    /**
     * Intra-plan concurrency (multi-queue issue) is only beneficial when the device can actually overlap
     * work: either run kernels concurrently or overlap copies with compute (async copy engines). On hardware
     * that supports neither, role queues add cross-queue event overhead for no gain, so we fall back to
     * single-queue execution.
     */
    private boolean deviceSupportsIntraPlanConcurrency() {
        return device.supportsConcurrentKernels() || device.getAsyncEngineCount() >= 1;
    }

    /**
     * Multi-queue issue is disabled while the plan's stream is capturing into a CUDA graph:
     * capture records a single stream, and touching other streams would invalidate it.
     */
    public boolean isMultiStreamEnabled(long executionPlanId) {
        return intraPlanConcurrencyPlans.contains(executionPlanId) && !isStreamCapturing(executionPlanId);
    }

    /**
     * Returns the queue that should execute an operation of the given role: a dedicated per-plan
     * role queue under intra-plan concurrency, the plan's default queue otherwise. Cross-queue
     * ordering is preserved by serialising the dependency wait lists into CUevent waits (see
     * {@link CUDAEventPool#serialiseEvents(int[], CUDACommandQueue, boolean)}).
     */
    private CUDACommandQueue getCommandQueue(long executionPlanId, CUDAStreamType streamType) {
        if (streamType == CUDAStreamType.DEFAULT || !isMultiStreamEnabled(executionPlanId)) {
            return getCommandQueue(executionPlanId);
        }
        CUDACommandQueue queue = roleQueueTable.computeIfAbsent(executionPlanId, id -> new EnumMap<>(CUDAStreamType.class)).computeIfAbsent(streamType, type -> createQueue(type.name()));
        queue.markDirty();
        return queue;
    }

    /**
     * Returns the COMPUTE queue a kernel should run on: round-robined across the per-plan COMPUTE pool
     * under intra-plan concurrency so DAG-independent kernels overlap, or the plan's default queue
     * otherwise. During CUDA-graph capture {@link #isMultiStreamEnabled} is already false, so capture
     * records on the single default queue. Mirrors the PTX COMPUTE stream pool.
     */
    private CUDACommandQueue getComputeQueue(long executionPlanId) {
        if (!isMultiStreamEnabled(executionPlanId)) {
            return getCommandQueue(executionPlanId);
        }
        int index = nextComputeIndex(executionPlanId);
        List<CUDACommandQueue> pool = computePool.computeIfAbsent(executionPlanId, id -> new ArrayList<>());
        synchronized (pool) {
            while (pool.size() <= index) {
                pool.add(createQueue(pool.isEmpty() ? "COMPUTE" : "COMPUTE_" + pool.size()));
            }
            CUDACommandQueue queue = pool.get(index);
            queue.markDirty();
            return queue;
        }
    }

    /** Round-robin index of the next COMPUTE-pool stream for this plan (0..COMPUTE_POOL_SIZE-1). */
    private int nextComputeIndex(long executionPlanId) {
        AtomicInteger cursor = computeCursor.computeIfAbsent(executionPlanId, id -> new AtomicInteger());
        return Math.floorMod(cursor.getAndIncrement(), COMPUTE_POOL_SIZE);
    }

    /**
     * The plan's secondary queues (role + COMPUTE pool) that received work since the last join,
     * clearing their dirty flags. Untouched queues are excluded: their last marker is already
     * ordered into the default queue by the previous join, so re-joining them is pure overhead.
     */
    private List<CUDACommandQueue> drainDirtySecondaryQueues(long executionPlanId) {
        List<CUDACommandQueue> dirty = new ArrayList<>();
        EnumMap<CUDAStreamType, CUDACommandQueue> roles = roleQueueTable.get(executionPlanId);
        if (roles != null) {
            for (CUDACommandQueue queue : roles.values()) {
                if (queue.pollDirty()) {
                    dirty.add(queue);
                }
            }
        }
        List<CUDACommandQueue> pool = computePool.get(executionPlanId);
        if (pool != null) {
            synchronized (pool) {
                for (CUDACommandQueue queue : pool) {
                    if (queue.pollDirty()) {
                        dirty.add(queue);
                    }
                }
            }
        }
        return dirty;
    }

    private CUDACommandQueue createQueue(String nvtxName) {
        CUDATargetDevice targetDevice = context.devices().get(getDeviceIndex());
        try {
            long queuePtr = context.clCreateCommandQueue(context.getContextId(getDeviceIndex()), targetDevice.getDevicePointer(), context.getProperties());
            CUDACommandQueue queue = new CUDACommandQueue(queuePtr, context.getProperties(), targetDevice.deviceVersion());
            queue.nameStream(nvtxName);
            return queue;
        } catch (uk.ac.manchester.tornado.drivers.cuda.exceptions.CUDAException e) {
            throw new uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException(e);
        }
    }

    /**
     * Staged H2D transfer through a ring of pinned host slots. The transfer is split into
     * chunks; each chunk is memcpy'd (multi-threaded) into a pinned slot and uploaded with an
     * async copy, so the staging of chunk i+1 overlaps the DMA of chunk i. Slot reuse is gated
     * on the slot's previous DMA event. Unlike the direct path, the source segment does not
     * need to be page-locked - the pinned slots are what makes the DMA asynchronous. Returns
     * the pool id of the LAST chunk's event (ordering-equivalent to the single-copy event of
     * the direct path, since all chunks are issued in-order on the same queue).
     */
    public synchronized int enqueueStagedWriteBuffer(long executionPlanId, long bufferId, long deviceOffset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        if (isStreamCapturing(executionPlanId) || CUDAExecutionGraph.openOnThisThread() != null) {
            // Host-side slot waits are illegal during CUDA graph capture, and a captured copy must
            // not read from a ring slot that is reused: use the direct path, from the caller's
            // segment. The second test covers a transfer stream joined to a capture.
            return enqueueWriteBuffer(executionPlanId, bufferId, deviceOffset, bytes, hostPointer, hostOffset, waitEvents);
        }
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        ensureStagedRing();
        long[] firstChunkWaits = eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId)) ? eventPool.waitEventsBuffer : null;
        long offset = 0;
        int chunkIndex = 0;
        while (offset < bytes) {
            int slot = chunkIndex % stagedRingDepth;
            long chunkBytes = Math.min(stagedChunkSize, bytes - offset);
            if (stagedSlotEvents[slot] != 0) {
                // Wait (host-side) until the slot's previous upload has drained before refilling
                // it, then destroy the guard: slot-guard events are RING-owned. They must NOT be
                // registered in the per-plan event pool - the pool destroys its events on slot
                // recycling and on plan reset, while this ring is device-wide and outlives plans,
                // so a pooled handle kept here would dangle (use-after-free in the driver).
                try {
                    CUDAEvent.clWaitForEvents(new long[] { 1, stagedSlotEvents[slot] });
                    CUDAEvent.clReleaseEvent(stagedSlotEvents[slot]);
                } catch (uk.ac.manchester.tornado.drivers.cuda.exceptions.CUDAException e) {
                    throw new uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException(e.getMessage());
                }
                stagedSlotEvents[slot] = 0;
            }
            long slotPtr = stagedRingPtr + (long) slot * stagedChunkSize;
            fillSlot(slotPtr, hostPointer + hostOffset + offset, chunkBytes);
            stagedSlotEvents[slot] = commandQueue.enqueueWrite(bufferId, CUDABlocking.FALSE, deviceOffset + offset, chunkBytes, slotPtr, 0, chunkIndex == 0 ? firstChunkWaits : null);
            offset += chunkBytes;
            chunkIndex++;
        }
        // The dependency event handed back to the caller is a pool-registered marker enqueued
        // AFTER all chunks (the queue is in-order, so it is ordering-equivalent to the last
        // chunk's event). The pool owns this marker; the ring keeps owning the chunk events.
        return eventPool.registerEvent(commandQueue.enqueueMarker(), EventDescriptor.DESC_WRITE_SEGMENT, commandQueue);
    }

    private void ensureStagedRing() {
        if (stagedRingPtr == 0L) {
            stagedChunkSize = TornadoOptions.STAGED_TRANSFER_CHUNK_SIZE;
            stagedRingDepth = Math.max(2, TornadoOptions.STAGED_TRANSFER_RING_DEPTH);
            // Pinned host memory belongs to the context current at allocation time.
            context.makeCurrent(getDeviceIndex());
            stagedRingPtr = CUDACommandQueue.cuMemAllocHost(stagedChunkSize * stagedRingDepth);
            if (stagedRingPtr == 0L) {
                throw new uk.ac.manchester.tornado.api.exceptions.TornadoOutOfMemoryException("[CUDA] cuMemAllocHost failed: could not allocate " + (stagedChunkSize * stagedRingDepth) + " bytes of pinned host memory for the staging ring");
            }
            stagedSlotEvents = new long[stagedRingDepth];
        }
    }

    /**
     * Frees the pinned staging ring. Called at device teardown, matching the ring's scope: the ring is
     * device-wide and shared across plans, so it must NOT be released from the per-plan reset - that
     * would pull it out from under a concurrent plan.
     * <p>
     * Each in-flight slot DMA reads FROM ring memory, so every outstanding slot event is drained
     * before the pinned block is released; freeing it under a live DMA is undefined behaviour. The
     * ring is left unallocated, so a subsequent staged transfer lazily rebuilds it.
     */
    @Override
    public synchronized void releaseStagedRing() {
        if (stagedRingPtr == 0L) {
            return;
        }
        for (int slot = 0; slot < stagedSlotEvents.length; slot++) {
            if (stagedSlotEvents[slot] != 0) {
                try {
                    CUDAEvent.clWaitForEvents(new long[] { 1, stagedSlotEvents[slot] });
                    CUDAEvent.clReleaseEvent(stagedSlotEvents[slot]);
                } catch (uk.ac.manchester.tornado.drivers.cuda.exceptions.CUDAException e) {
                    throw new uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException(e.getMessage());
                }
                stagedSlotEvents[slot] = 0;
            }
        }
        makeCurrent();
        CUDACommandQueue.cuMemFreeHost(stagedRingPtr);
        stagedRingPtr = 0L;
        stagedSlotEvents = null;
    }

    /**
     * Fills a pinned staging slot from the source. A single thread's memcpy is slower than the
     * PCIe DMA it feeds, which would make the staged path fill-bound; splitting the copy across
     * threads lifts the fill above the DMA rate so the transfer stays DMA-bound.
     */
    private void fillSlot(long dstPtr, long srcPtr, long bytes) {
        int threads = TornadoOptions.STAGED_TRANSFER_FILL_THREADS;
        long minPerThread = 1 << 21;
        if (threads <= 1 || bytes < threads * minPerThread) {
            CUDACommandQueue.memcpyHostToHost(dstPtr, srcPtr, bytes);
            return;
        }
        long subSize = bytes / threads;
        java.util.stream.IntStream.range(0, threads).parallel().forEach(t -> {
            long subOffset = t * subSize;
            long subBytes = (t == threads - 1) ? bytes - subOffset : subSize;
            CUDACommandQueue.memcpyHostToHost(dstPtr + subOffset, srcPtr + subOffset, subBytes);
        });
    }

    /**
     * Joins the plan's dirty (touched since the last join) secondary queues into its default
     * queue: records a marker event on each and makes the default queue wait on all of them,
     * so a subsequent marker/barrier on the default queue covers the whole plan.
     */
    private void joinRoleQueues(long executionPlanId, CUDACommandQueue defaultQueue) {
        List<CUDACommandQueue> queues = drainDirtySecondaryQueues(executionPlanId);
        if (queues.isEmpty()) {
            return;
        }
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        long[] buffer = new long[queues.size() + 1];
        int index = 0;
        for (CUDACommandQueue queue : queues) {
            long event = queue.enqueueMarker();
            eventPool.registerEvent(event, EventDescriptor.DESC_SYNC_MARKER, queue);
            buffer[++index] = event;
        }
        buffer[0] = index;
        defaultQueue.enqueueBarrier(buffer);
    }

    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long deviceOffset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        long eventId = commandQueue.enqueueWrite(bufferId, CUDABlocking.FALSE, deviceOffset, bytes, hostPointer, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null);
        return eventPool.registerEvent(eventId, EventDescriptor.DESC_WRITE_SEGMENT, commandQueue);
    }

    /*
     * ASync reads from device
     *
     */
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, byte[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, CUDABlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_BYTE, commandQueue);
    }

    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, CUDABlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_BYTE, commandQueue);
    }

    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, CUDABlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_INT, commandQueue);
    }

    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, CUDABlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_LONG, commandQueue);
    }

    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, CUDABlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_FLOAT, commandQueue);
    }

    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, CUDABlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_DOUBLE, commandQueue);
    }

    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, CUDABlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_SHORT, commandQueue);
    }

    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, CUDABlocking.FALSE, offset, bytes, hostPointer, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_SEGMENT, commandQueue);
    }

    /*
     * Synchronous writes to device
     */
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, byte[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, CUDABlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_BYTE, commandQueue);
    }

    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, CUDABlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_BYTE, commandQueue);
    }

    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, CUDABlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_INT, commandQueue);
    }

    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, CUDABlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_LONG, commandQueue);
    }

    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, CUDABlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_SHORT, commandQueue);
    }

    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, CUDABlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_FLOAT, commandQueue);
    }

    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, CUDABlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_DOUBLE, commandQueue);
    }

    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_H2D);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, CUDABlocking.TRUE, offset, bytes, hostPointer, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_SEGMENT, commandQueue);
    }

    /*
     * Synchronous reads from device
     */
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, byte[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, CUDABlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_BYTE, commandQueue);
    }

    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, CUDABlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_BYTE, commandQueue);
    }

    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, CUDABlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_INT, commandQueue);
    }

    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, CUDABlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_LONG, commandQueue);
    }

    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, CUDABlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_FLOAT, commandQueue);
    }

    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, CUDABlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_DOUBLE, commandQueue);

    }

    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, CUDABlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_SHORT, commandQueue);
    }

    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId, CUDAStreamType.DATA_TRANSFER_D2H);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        // non-blocking/async copy-out for off-heap (and therefore pinned) buffers when we go multi-stream
        boolean blocking = (isMultiStreamEnabled(executionPlanId) && waitEvents != null) ? CUDABlocking.FALSE : CUDABlocking.TRUE;
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, blocking, offset, bytes, hostPointer, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue, isMultiStreamEnabled(executionPlanId))
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_SEGMENT, commandQueue);
    }

    @Override
    public int enqueueBarrier(long executionPlanId, int[] events) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId);
        joinRoleQueues(executionPlanId, commandQueue);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        long oclEvent = commandQueue.enqueueBarrier(eventPool.serialiseEvents(events, commandQueue, isMultiStreamEnabled(executionPlanId)) ? eventPool.waitEventsBuffer : null);
        return commandQueue.getOpenclVersion() < 120 ? -1 : eventPool.registerEvent(oclEvent, EventDescriptor.DESC_SYNC_BARRIER, commandQueue);
    }

    @Override
    public int enqueueMarker(long executionPlanId, int[] events) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId);
        joinRoleQueues(executionPlanId, commandQueue);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        long oclEvent = commandQueue.enqueueMarker(eventPool.serialiseEvents(events, commandQueue, isMultiStreamEnabled(executionPlanId)) ? eventPool.waitEventsBuffer : null);
        return commandQueue.getOpenclVersion() < 120 ? -1 : eventPool.registerEvent(oclEvent, EventDescriptor.DESC_SYNC_MARKER, commandQueue);
    }

    @Override
    public void reset(long executionPlanId) {
        // Graphs first, while the queues their last launches ran on still exist.
        RuntimeException graphFailure = retireExecutionGraphs(executionPlanId);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        eventPool.reset();
        EnumMap<CUDAStreamType, CUDACommandQueue> queues = roleQueueTable.remove(executionPlanId);
        if (queues != null) {
            for (CUDACommandQueue roleQueue : queues.values()) {
                roleQueue.cleanup();
            }
        }
        List<CUDACommandQueue> pool = computePool.remove(executionPlanId);
        if (pool != null) {
            for (CUDACommandQueue computeQueue : pool) {
                computeQueue.cleanup();
            }
        }
        computeCursor.remove(executionPlanId);
        intraPlanConcurrencyPlans.remove(executionPlanId);
        oclEventPool.remove(executionPlanId);
        CUDACommandQueueTable table = commandQueueTable.get(executionPlanId);
        if (table != null) {
            table.cleanup(device);
            if (table.size() == 0) {
                commandQueueTable.remove(executionPlanId);
            }
            executionIDs.remove(executionPlanId);
        }
        getMemoryManager().releaseKernelStackFrame(executionPlanId);
        CUDACodeCache oclCodeCache = getCUDACodeCache(executionPlanId);
        oclCodeCache.reset();
        codeCache.remove(executionPlanId);
        // Plan teardown may bulk-release device buffers without the per-buffer free hook
        // running, which would leave host pins behind - the stale-pin hazard. Drain all
        // owned pins here once no execution plan is left. While other plans are alive, drop
        // only the pins no live buffer holds: a live plan's captured CUDA graphs copy from the
        // pinned host buffers it holds, and unregistering them under it crashes its next launch.
        if (executionIDs.isEmpty()) {
            context.getPinnedMemoryRegistry().unpinAll();
        } else {
            context.getPinnedMemoryRegistry().unpinUnheld();
        }
        resetPlans.add(executionPlanId);
        if (graphFailure != null) {
            throw graphFailure;
        }
    }

    /** Adds a graph and its plan membership together. */
    private void registerExecutionGraph(long executionPlanId, long handle, CUDAExecutionGraph graph) {
        synchronized (executionGraphLock) {
            executionGraphs.put(handle, graph);
            planExecutionGraphs.computeIfAbsent(executionPlanId, id -> new HashSet<>()).add(handle);
        }
    }

    /** Removes a retired graph and its plan membership together, if it is still registered. */
    private void unregisterExecutionGraph(long handle, CUDAExecutionGraph graph) {
        synchronized (executionGraphLock) {
            if (!executionGraphs.remove(handle, graph)) {
                return;
            }
            planExecutionGraphs.values().removeIf(handles -> handles.remove(handle) && handles.isEmpty());
        }
    }

    /**
     * Retires every live CUDA graph of a plan: waits for its last launch, frees the host memory it
     * owns and destroys it. Its handle is then invalidated, so the plan's own release of the same
     * graph later finds nothing to do. A graph that cannot be retired keeps its handle and stays
     * owned by the plan, but accepts no further launch. Returns the first failure, after trying
     * the others.
     */
    private RuntimeException retireExecutionGraphs(long executionPlanId) {
        Map<Long, CUDAExecutionGraph> graphs = new java.util.LinkedHashMap<>();
        synchronized (executionGraphLock) {
            Set<Long> handles = planExecutionGraphs.get(executionPlanId);
            if (handles == null) {
                return null;
            }
            for (long handle : handles) {
                CUDAExecutionGraph graph = executionGraphs.get(handle);
                if (graph != null) {
                    graphs.put(handle, graph);
                }
            }
        }
        RuntimeException failure = null;
        for (Map.Entry<Long, CUDAExecutionGraph> entry : graphs.entrySet()) {
            try {
                // Unregistered only once retired: a graph whose last launch cannot be confirmed
                // stays owned here, and the plan's own release of it later retries.
                entry.getValue().retire();
                unregisterExecutionGraph(entry.getKey(), entry.getValue());
            } catch (RuntimeException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        return failure;
    }

    public CUDATornadoDevice toDevice() {
        return new CUDATornadoDevice(context.getPlatformIndex(), device.getIndex());
    }

    public String getId() {
        return String.format("opencl-%d-%d", context.getPlatformIndex(), device.getIndex());
    }

    public void dumpEvents() {
        Set<Long> executionPlanIds = oclEventPool.keySet();
        for (Long id : executionPlanIds) {
            CUDAEventPool eventPool = getCUDAEventPool(id);
            List<CUDAEvent> events = eventPool.getEvents();
            final String deviceName = "Opencl-" + context.getPlatformIndex() + "-" + device.getIndex();
            System.out.printf("Found %d events on device %s:\n", events.size(), deviceName);
            if (events.isEmpty()) {
                return;
            }
            events.sort(Comparator.comparingLong(CUDAEvent::getCLSubmitTime).thenComparingLong(CUDAEvent::getCLStartTime));
            long base = events.getFirst().getCLSubmitTime();
            System.out.println("event: device,type,info,queued,submitted,start,end,status");
            events.forEach(event -> System.out.printf("event: %s,%s,%s,0x%x,%d,%d,%d,%s\n", deviceName, event.getName(), event.getOclEventID(), event.getCLQueuedTime() - base, event
                    .getCLSubmitTime() - base, event.getCLStartTime() - base, event.getCLEndTime() - base, event.getStatus()));
        }
    }

    @Override
    public boolean wasReset(long executionPlanId) {
        return resetPlans.contains(executionPlanId);
    }

    @Override
    public void setResetToFalse(long executionPlanId) {
        resetPlans.remove(executionPlanId);
    }

    @Override
    public boolean isFP64Supported() {
        return device.isDeviceDoubleFPSupported();
    }

    @Override
    public int getDeviceIndex() {
        return device.getIndex();
    }

    @Override
    public int getDevicePlatform() {
        return context.getPlatformIndex();
    }

    @Override
    public Event resolveEvent(long executionPlanId, int event) {
        if (event == -1) {
            return EMPTY_EVENT;
        }
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId);
        CUDAEventPool eventPool = getCUDAEventPool(executionPlanId);
        return new CUDAEvent(eventPool.getDescriptor(event).getNameDescription(), commandQueue, event, eventPool.getCUDAEvent(event));
    }

    @Override
    public void flush(long executionPlanId) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId);
        commandQueue.flush();
    }

    @Override
    public void flushEvents(long executionPlanId) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId);
        commandQueue.flushEvents();
    }

    private CUDACodeCache getCUDACodeCache(long executionPlanId) {
        if (!codeCache.containsKey(executionPlanId)) {
            codeCache.put(executionPlanId, new CUDACodeCache(this));
        }
        return codeCache.get(executionPlanId);
    }

    @Override
    public boolean isKernelAvailable(long executionPlanId) {
        CUDACodeCache oclCodeCache = getCUDACodeCache(executionPlanId);
        return oclCodeCache.isKernelAvailable();
    }

    @Override
    public CUDAInstalledCode installCode(long executionPlanId, TaskDataContext meta, String id, String entryPoint, byte[] code) {
        entryPoint = checkKernelName(entryPoint);
        CUDACodeCache oclCodeCache = getCUDACodeCache(executionPlanId);
        return oclCodeCache.installSource(meta, id, entryPoint, code);
    }

    @Override
    public boolean isCached(long executionPlanId, String id, String entryPoint) {
        entryPoint = checkKernelName(entryPoint);
        CUDACodeCache oclCodeCache = getCUDACodeCache(executionPlanId);
        return oclCodeCache.isCached(id + "-" + entryPoint);
    }

    @Override
    public boolean isCached(long executionPlanId, String methodName, SchedulableTask task) {
        methodName = checkKernelName(methodName);
        CUDACodeCache oclCodeCache = getCUDACodeCache(executionPlanId);
        return oclCodeCache.isCached(task.getId() + "-" + methodName);
    }

    @Override
    public CUDAInstalledCode getInstalledCode(long executionPlanId, String id, String entryPoint) {
        entryPoint = checkKernelName(entryPoint);
        CUDACodeCache oclCodeCache = getCUDACodeCache(executionPlanId);
        return oclCodeCache.getInstalledCode(id, entryPoint);
    }

    @Override
    public CUDACodeCache getCodeCache(long executionPlanId) {
        return getCUDACodeCache(executionPlanId);
    }

    public long mapOnDeviceMemoryRegion(long executionPlanId, long destDevicePtr, long srcDevicePtr, long offset, int sizeOfType, long sizeSource, long sizeDest) {
        CUDACommandQueue commandQueue = getCommandQueue(executionPlanId);
        return commandQueue.mapOnDeviceMemoryRegion(commandQueue.getCommandQueuePtr(), destDevicePtr, srcDevicePtr, offset, sizeOfType, sizeSource, sizeDest);
    }

    /* ---- CUDA Graph (stream capture) support ---- */

    /**
     * Begins capturing the device operations submitted to the execution-plan
     * stream into a CUDA graph. Subsequent host-to-device copies, kernel
     * launches and device-to-host copies are recorded as graph nodes.
     */
    public void beginExecutionGraphCapture(long executionPlanId) {
        getCommandQueue(executionPlanId).beginGraphCapture();
    }

    /**
     * Ends capture and instantiates the recorded graph into a replayable
     * CUgraphExec, returning its opaque handle. Any kernel stack-frame writes
     * deferred during capture are flushed here (synchronously, outside the
     * graph) so the device-side argument buffers are valid before the first
     * graph launch.
     */
    public long endExecutionGraphCaptureAndInstantiate(long executionPlanId) {
        CUDAExecutionGraph graph = getCommandQueue(executionPlanId).endCaptureAndInstantiateGraph();
        long handle = NEXT_EXECUTION_GRAPH.getAndIncrement();
        try {
            flushPendingKernelContextWrites(executionPlanId);
        } catch (RuntimeException | Error e) {
            // The graph is not handed back to the caller, so retire it here or it leaks. If that
            // fails too, the plan keeps it, and its reset retries.
            try {
                graph.retire();
            } catch (RuntimeException cleanupFailure) {
                registerExecutionGraph(executionPlanId, handle, graph);
                e.addSuppressed(cleanupFailure);
            }
            throw e;
        }
        registerExecutionGraph(executionPlanId, handle, graph);
        return handle;
    }

    /**
     * Records a kernel stack-frame write to be performed once capture ends, or
     * returns false if the stream is not capturing (so the caller writes it
     * inline as usual).
     */
    public boolean deferKernelContextWriteIfCapturing(long executionPlanId, uk.ac.manchester.tornado.drivers.cuda.mm.CUDAKernelStackFrame kernelArgs) {
        if (!isStreamCapturing(executionPlanId)) {
            return false;
        }
        pendingKernelContextWrites.computeIfAbsent(executionPlanId, id -> new java.util.ArrayList<>()).add(kernelArgs);
        return true;
    }

    private void flushPendingKernelContextWrites(long executionPlanId) {
        java.util.List<uk.ac.manchester.tornado.drivers.cuda.mm.CUDAKernelStackFrame> pending = pendingKernelContextWrites.remove(executionPlanId);
        if (pending == null) {
            return;
        }
        for (uk.ac.manchester.tornado.drivers.cuda.mm.CUDAKernelStackFrame kernelArgs : pending) {
            kernelArgs.write(executionPlanId);
        }
    }

    /**
     * Abandons the capture of a plan whose execution failed inside its capture region: the stream
     * stops capturing and the writes deferred for that capture are dropped, so neither leaks into
     * the next capture on this device.
     */
    @Override
    public void abortExecutionGraphCapture(long executionPlanId) {
        pendingKernelContextWrites.remove(executionPlanId);
        getCommandQueue(executionPlanId).abortGraphCapture();
    }

    /**
     * Replays a previously instantiated CUDA graph on the execution-plan stream of the calling
     * thread. Host-to-device copy nodes re-read their host sources on every launch, so updated host
     * data is picked up.
     */
    public int launchExecutionGraph(long executionPlanId, long executionGraphHandle) {
        CUDAExecutionGraph graph = executionGraphs.get(executionGraphHandle);
        if (graph == null) {
            throw new uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException("CUDA graph " + executionGraphHandle + " was released, for example by a device reset");
        }
        getCommandQueue(executionPlanId).launchGraph(graph);
        return -1;
    }

    /**
     * @return whether the execution-plan stream is currently capturing.
     */
    public boolean isStreamCapturing(long executionPlanId) {
        return getCommandQueue(executionPlanId).isCapturing();
    }

    /**
     * Destroys an instantiated CUDA graph. cuGraphExecDestroy needs no stream,
     * so this does not go through an execution-plan queue: when a plan of several
     * graphs is freed, the first graph's free resets the plan's queues, and the
     * later graphs would otherwise find no queue and leak their CUDA graphs (and
     * anything they hold, such as an NCCL communicator that then cannot be
     * destroyed).
     */
    public void destroyExecutionGraph(long executionGraphHandle) {
        CUDAExecutionGraph graph = executionGraphs.get(executionGraphHandle);
        if (graph == null) {
            // Already retired, by a device reset.
            return;
        }
        // If the retirement fails, the graph stays registered and a later call retries.
        graph.retire();
        unregisterExecutionGraph(executionGraphHandle, graph);
    }

    /* ---- Native interop (external libraries, e.g. cuBLAS) ---- */

    /**
     * Raw CUstream handle of the execution-plan queue, for binding external
     * libraries (e.g., cublasSetStream) to TornadoVM's stream.
     */
    public long getNativeStream(long executionPlanId) {
        return getCommandQueue(executionPlanId).getNativeStream();
    }

    @Override
    public void warmUp() {
        context.warmUp(getDeviceIndex());
    }

    /** Makes this device's context current on the calling thread. */
    @Override
    public void makeCurrent() {
        context.makeCurrent(getDeviceIndex());
    }

    /**
     * Raw CUcontext handle of the execution-plan queue.
     */
    public long getNativeContext(long executionPlanId) {
        return getCommandQueue(executionPlanId).getNativeContext();
    }
}
