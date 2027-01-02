/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.drivers.metal;

import static uk.ac.manchester.tornado.drivers.metal.MetalCommandQueue.EMPTY_EVENT;

import java.nio.ByteOrder;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.options.LibraryFlags;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.drivers.common.TornadoBufferProvider;
import uk.ac.manchester.tornado.drivers.common.mm.DeviceBufferOperations;
import uk.ac.manchester.tornado.drivers.common.power.PowerMetric;
import uk.ac.manchester.tornado.drivers.common.utils.EventDescriptor;
import uk.ac.manchester.tornado.drivers.metal.ffm.MetalAPI;
import uk.ac.manchester.tornado.drivers.metal.ffm.MetalObjects;
import uk.ac.manchester.tornado.drivers.metal.mm.MetalMemoryManager;
import uk.ac.manchester.tornado.drivers.metal.power.MetalEmptyPowerMetricHandler;
import uk.ac.manchester.tornado.drivers.metal.runtime.MetalBufferProvider;
import uk.ac.manchester.tornado.drivers.metal.runtime.MetalTornadoDevice;
import uk.ac.manchester.tornado.runtime.tasks.meta.TaskDataContext;

public class MetalDeviceContext implements MetalDeviceContextInterface, DeviceBufferOperations {

    /** Events kept per command queue before the oldest are reused. */
    private static final int EVENT_WINDOW = 1024;

    private final MetalTargetDevice device;

    /**
     * Table to represent {@link uk.ac.manchester.tornado.api.TornadoExecutionPlan} -> {@link MetalCommandQueueTable}
     */
    private final Map<Long, MetalCommandQueueTable> commandQueueTable;
    private final MetalContext context;
    private final PowerMetric powerMetricHandler;
    private final MetalMemoryManager memoryManager;
    private final Map<Long, MetalEventPool> metalEventPool;
    private final TornadoBufferProvider bufferProvider;
    /** Execution plans whose device state has been torn down; see TornadoDeviceContext. */
    private final java.util.Set<Long> resetPlans = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Set<Long> executionIDs;

    /**
     * Map table to represent the compiled-code per execution plan. Each entry in the execution plan has its own
     * code cache. The code cache manages the compilation and the cache for each task within an execution plan.
     */
    private final Map<Long, MetalCodeCache> codeCache;

    public MetalDeviceContext(MetalTargetDevice device, MetalContext context) {
        this.device = device;
        this.context = context;
        this.memoryManager = new MetalMemoryManager(this);
        this.metalEventPool = new ConcurrentHashMap<>();
        this.bufferProvider = new MetalBufferProvider(this);
        this.commandQueueTable = new ConcurrentHashMap<>();
        this.device.setDeviceContext(this);
        this.executionIDs = Collections.synchronizedSet(new HashSet<>());
        this.powerMetricHandler = new MetalEmptyPowerMetricHandler();
        codeCache = new ConcurrentHashMap<>();
    }

    public static String checkKernelName(String entryPoint) {
        if (entryPoint.contains("$")) {
            return entryPoint.replace("$", "_");
        }
        return entryPoint;
    }

    @Override
    public MetalTargetDevice getDevice() {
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
        return TornadoRuntimeProvider.getTornadoRuntime().getBackendIndex(MetalBackendImpl.class);
    }

    @Override
    public Set<Long> getRegisteredPlanIds() {
        return executionIDs;
    }

    @Override
    public MetalContext getPlatformContext() {
        return context;
    }

    @Override
    public MetalMemoryManager getMemoryManager() {
        return memoryManager;
    }

    @Override
    public TornadoBufferProvider getBufferProvider() {
        return bufferProvider;
    }

    /** CPU address of the given position in the buffer, which is in shared storage. */
    @Override
    public long getLibraryAddress(long bufferId, long offset) {
        // A library may read this address on the CPU: pending kernels that bind the buffer must finish first.
        MetalObjects.awaitBuffer(bufferId);
        return MetalAPI.bufferContents(bufferId) + offset;
    }

    @Override
    public void sync(long executionPlanId) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        if (MetalObjects.batchesDispatches()) {
            // The host sees results only by reading a buffer back, and every read waits for the
            // command buffers that bind that buffer, so committing the open one is enough. Waiting
            // here would drain the GPU at the end of every task graph, which is where a plan of
            // many small graphs spends most of its time.
            commandQueue.flush();
            return;
        }
        commandQueue.finish();
    }

    @Override
    public long getDeviceId() {
        return device.getDevicePointer();
    }

    @Override
    public int enqueueBarrier(long executionPlanId) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        long metalEvent = commandQueue.enqueueBarrier();
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return (commandQueue.getOpenclVersion() < 120) ? -1 : eventPool.registerEvent(metalEvent, EventDescriptor.DESC_SYNC_BARRIER, commandQueue);
    }

    /** A point in a command queue's work: reached once its shared event has the value. */
    public record Fence(long queue, long value) {
    }

    /** Records a fence after the work the calling thread has encoded for the plan, committing it. */
    public Fence recordFence(long executionPlanId) {
        long queue = getCommandQueue(executionPlanId).getCommandQueuePtr();
        return new Fence(queue, MetalObjects.markFence(queue));
    }

    /** Blocks the calling thread until the work before the fence has finished. */
    public static void awaitFence(Fence fence) {
        MetalObjects.awaitFence(fence.queue(), fence.value());
    }

    @Override
    public int enqueueMarker(long executionPlanId) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        long metalEvent = commandQueue.enqueueMarker();
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return commandQueue.getOpenclVersion() < 120 ? -1 : eventPool.registerEvent(metalEvent, EventDescriptor.DESC_SYNC_MARKER, commandQueue);
    }

    @Override
    public MetalProgram createProgramWithSource(byte[] source, long[] lengths) {
        return context.createProgramWithSource(source, lengths, this);
    }

    @Override
    public MetalProgram createProgramWithSource(byte[] source, long[] lengths, boolean strictFloatingPoint) {
        return context.createProgramWithSource(source, lengths, this, strictFloatingPoint);
    }

    @Override
    public MetalProgram createProgramWithBinary(byte[] binary, long[] lengths) {
        return context.createProgramWithBinary(device.getDevicePointer(), binary, lengths, this);
    }

    @Override
    public MetalProgram createProgramWithIL(byte[] spirvBinary, long[] lengths) {
        return context.createProgramWithIL(spirvBinary, lengths, this);
    }

    public int enqueueNDRangeKernel(long executionPlanId, MetalKernel kernel, int dim, long[] globalWorkOffset, long[] globalWorkSize, long[] localWorkSize, long[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueNDRangeKernel(kernel, dim, globalWorkOffset, globalWorkSize, localWorkSize, eventPool.serialiseEvents(waitEvents, commandQueue)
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
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, MetalBlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_BYTE, commandQueue);
    }

    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, MetalBlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_BYTE, commandQueue);
    }

    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, MetalBlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_INT, commandQueue);
    }

    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, MetalBlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_LONG, commandQueue);
    }

    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, MetalBlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_SHORT, commandQueue);
    }

    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, MetalBlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_FLOAT, commandQueue);
    }

    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, MetalBlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_DOUBLE, commandQueue);
    }

    private MetalCommandQueue getCommandQueue(long executionPlanId) {
        executionIDs.add(executionPlanId);
        if (!commandQueueTable.containsKey(executionPlanId)) {
            MetalTargetDevice device = context.devices().get(getDeviceIndex());
            MetalCommandQueueTable oclCommandQueueTable = new MetalCommandQueueTable();
            oclCommandQueueTable.get(device, context);
            commandQueueTable.put(executionPlanId, oclCommandQueueTable);
        }
        return commandQueueTable.get(executionPlanId).get(context.devices().get(getDeviceIndex()), context);
    }

    private MetalEventPool getMetalEventPool(long executionPlanId) {
        if (!metalEventPool.containsKey(executionPlanId)) {
            MetalEventPool eventPool = new MetalEventPool(EVENT_WINDOW);
            metalEventPool.put(executionPlanId, eventPool);
        }
        return metalEventPool.get(executionPlanId);
    }

    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long deviceOffset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        long eventId = commandQueue.enqueueWrite(bufferId, MetalBlocking.FALSE, deviceOffset, bytes, hostPointer, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null);
        return eventPool.registerEvent(eventId, EventDescriptor.DESC_WRITE_SEGMENT, commandQueue);
    }

    /*
     * ASync reads from device
     *
     */
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, byte[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_BYTE, commandQueue);
    }

    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_BYTE, commandQueue);
    }

    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_INT, commandQueue);
    }

    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_LONG, commandQueue);
    }

    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_FLOAT, commandQueue);
    }

    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_DOUBLE, commandQueue);
    }

    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.FALSE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_SHORT, commandQueue);
    }

    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.FALSE, offset, bytes, hostPointer, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_SEGMENT, commandQueue);
    }

    /*
     * Synchronous writes to device
     */
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, byte[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, MetalBlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_BYTE, commandQueue);
    }

    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, MetalBlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_BYTE, commandQueue);
    }

    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, MetalBlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_INT, commandQueue);
    }

    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, MetalBlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_LONG, commandQueue);
    }

    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, MetalBlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_SHORT, commandQueue);
    }

    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, MetalBlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_FLOAT, commandQueue);
    }

    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, MetalBlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_DOUBLE, commandQueue);
    }

    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        eventPool.registerEvent(commandQueue.enqueueWrite(bufferId, MetalBlocking.TRUE, offset, bytes, hostPointer, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_WRITE_SEGMENT, commandQueue);
    }

    /*
     * Synchronous reads from device
     */
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, byte[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_BYTE, commandQueue);
    }

    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_BYTE, commandQueue);
    }

    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_INT, commandQueue);
    }

    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_LONG, commandQueue);
    }

    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_FLOAT, commandQueue);
    }

    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_DOUBLE, commandQueue);

    }

    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.TRUE, offset, bytes, array, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_SHORT, commandQueue);
    }

    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return eventPool.registerEvent(commandQueue.enqueueRead(bufferId, MetalBlocking.TRUE, offset, bytes, hostPointer, hostOffset, eventPool.serialiseEvents(waitEvents, commandQueue)
                ? eventPool.waitEventsBuffer
                : null), EventDescriptor.DESC_READ_SEGMENT, commandQueue);
    }

    @Override
    public int enqueueBarrier(long executionPlanId, int[] events) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        long metalEvent = commandQueue.enqueueBarrier(eventPool.serialiseEvents(events, commandQueue) ? eventPool.waitEventsBuffer : null);
        return commandQueue.getOpenclVersion() < 120 ? -1 : eventPool.registerEvent(metalEvent, EventDescriptor.DESC_SYNC_BARRIER, commandQueue);
    }

    @Override
    public int enqueueMarker(long executionPlanId, int[] events) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        long metalEvent = commandQueue.enqueueMarker(eventPool.serialiseEvents(events, commandQueue) ? eventPool.waitEventsBuffer : null);
        return commandQueue.getOpenclVersion() < 120 ? -1 : eventPool.registerEvent(metalEvent, EventDescriptor.DESC_SYNC_MARKER, commandQueue);
    }

    @Override
    public void reset(long executionPlanId) {
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        eventPool.reset();
        metalEventPool.remove(executionPlanId);
        MetalCommandQueueTable table = commandQueueTable.get(executionPlanId);
        if (table != null) {
            table.cleanup(device);
            if (table.size() == 0) {
                commandQueueTable.remove(executionPlanId);
            }
            executionIDs.remove(executionPlanId);
        }
        getMemoryManager().releaseKernelStackFrame(executionPlanId);
        MetalCodeCache metalCodeCache = getMetalCodeCache(executionPlanId);
        metalCodeCache.reset();
        codeCache.remove(executionPlanId);
        resetPlans.add(executionPlanId);
    }

    public MetalTornadoDevice toDevice() {
        return new MetalTornadoDevice(context.getPlatformIndex(), device.getIndex());
    }

    public String getId() {
        return String.format("metal-%d-%d", context.getPlatformIndex(), device.getIndex());
    }

    public void dumpEvents() {
        Set<Long> executionPlanIds = metalEventPool.keySet();
        for (Long id : executionPlanIds) {
            MetalEventPool eventPool = getMetalEventPool(id);
            List<MetalEvent> events = eventPool.getEvents();
            final String deviceName = "Metal" + context.getPlatformIndex() + "-" + device.getIndex();
            System.out.printf("Found %d events on device %s:\n", events.size(), deviceName);
            if (events.isEmpty()) {
                return;
            }
            events.sort(Comparator.comparingLong(MetalEvent::getCLSubmitTime).thenComparingLong(MetalEvent::getCLStartTime));
            long base = events.getFirst().getCLSubmitTime();
            System.out.println("event: device,type,info,queued,submitted,start,end,status");
            events.forEach(event -> System.out.printf("event: %s,%s,%s,0x%x,%d,%d,%d,%s\n", deviceName, event.getName(), event.getMetalEventID(), event.getCLQueuedTime() - base, event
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
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        MetalEventPool eventPool = getMetalEventPool(executionPlanId);
        return new MetalEvent(eventPool.getDescriptor(event).getNameDescription(), commandQueue, event, eventPool.getMetalEvent(event));
    }

    @Override
    public void flush(long executionPlanId) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        commandQueue.flush();
    }

    @Override
    public void finishDeviceViewWork(long executionPlanId) {
        // Queues are per thread: this finds the queue of the thread that launched the work.
        MetalObjects.awaitBorrowedBuffers(getCommandQueue(executionPlanId).getCommandQueuePtr());
    }

    @Override
    public void flushEvents(long executionPlanId) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        commandQueue.flushEvents();
    }

    private MetalCodeCache getMetalCodeCache(long executionPlanId) {
        if (!codeCache.containsKey(executionPlanId)) {
            codeCache.put(executionPlanId, new MetalCodeCache(this));
        }
        return codeCache.get(executionPlanId);
    }

    @Override
    public boolean isKernelAvailable(long executionPlanId) {
        MetalCodeCache metalCodeCache = getMetalCodeCache(executionPlanId);
        return metalCodeCache.isKernelAvailable();
    }

    @Override
    public MetalInstalledCode installCode(long executionPlanId, TaskDataContext meta, String id, String entryPoint, byte[] code) {
        entryPoint = checkKernelName(entryPoint);
        MetalCodeCache metalCodeCache = getMetalCodeCache(executionPlanId);
        return metalCodeCache.installSource(meta, id, entryPoint, code);
    }

    @Override
    public boolean isCached(long executionPlanId, String id, String entryPoint) {
        entryPoint = checkKernelName(entryPoint);
        MetalCodeCache metalCodeCache = getMetalCodeCache(executionPlanId);
        return metalCodeCache.isCached(id + "-" + entryPoint);
    }

    @Override
    public boolean isCached(long executionPlanId, String methodName, SchedulableTask task) {
        methodName = checkKernelName(methodName);
        MetalCodeCache metalCodeCache = getMetalCodeCache(executionPlanId);
        return metalCodeCache.isCached(task.getId() + "-" + methodName);
    }

    @Override
    public MetalInstalledCode getInstalledCode(long executionPlanId, String id, String entryPoint) {
        entryPoint = checkKernelName(entryPoint);
        MetalCodeCache metalCodeCache = getMetalCodeCache(executionPlanId);
        return metalCodeCache.getInstalledCode(id, entryPoint);
    }

    @Override
    public MetalCodeCache getCodeCache(long executionPlanId) {
        return getMetalCodeCache(executionPlanId);
    }

    public long mapOnDeviceMemoryRegion(long executionPlanId, long destDevicePtr, long srcDevicePtr, long offset, int sizeOfType, long sizeSource, long sizeDest) {
        MetalCommandQueue commandQueue = getCommandQueue(executionPlanId);
        return commandQueue.mapOnDeviceMemoryRegion(commandQueue.getCommandQueuePtr(), destDevicePtr, srcDevicePtr, offset, sizeOfType, sizeSource, sizeDest);
    }

    /* ---- Native interop (external libraries, e.g. Apple MLX) ---- */

    /** -Dtornado.mlx.async=true: commit the batch before a library task without waiting for it. */
    private static final boolean ASYNC_LIBRARY_DISPATCH = LibraryFlags.MLX_ASYNC.get();

    @Override
    public long getNativeStream(long executionPlanId) {
        long queue = getCommandQueue(executionPlanId).getCommandQueuePtr();
        // A library encodes its own command buffers on this queue (or reads buffers on the CPU), so
        // the kernels batched before it are committed and finished first.
        if (ASYNC_LIBRARY_DISPATCH) {
            MetalObjects.flush(queue);
            // The library returns without waiting for what it encodes, and its command buffers signal
            // none of this backend's events: record it, so that a later host read or finish waits.
            MetalObjects.markForeignWork(queue);
        } else {
            MetalObjects.finish(queue);
        }
        return queue;
    }

    @Override
    public long getNativeStreamForEncoding(long executionPlanId) {
        long queue = getCommandQueue(executionPlanId).getCommandQueuePtr();
        MetalObjects.flush(queue);
        return queue;
    }

    @Override
    public void nativeWorkEncoded(long executionPlanId) {
        // After the library's command buffers are committed, not before: a host read on another thread
        // may answer this record right away with a command buffer that signals their completion.
        MetalObjects.markForeignWork(getCommandQueue(executionPlanId).getCommandQueuePtr());
    }

    @Override
    public long getNativeContext(long executionPlanId) {
        // Taken from the queue itself so the two handles always belong together.
        return MetalAPI.queueDevice(getNativeStream(executionPlanId));
    }
}
