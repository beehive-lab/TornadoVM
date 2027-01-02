/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.runtime.tasks;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.runtime.common.MappedDeviceMemory;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.common.XPUDeviceBufferState;
import uk.ac.manchester.tornado.runtime.graph.TornadoExecutionContext;

/**
 * The device buffers of the objects of one task-graph: keeps them between executions, shares them with other
 * task-graphs, and releases them.
 */
final class TaskGraphBuffers {

    private final TornadoExecutionContext executionContext;
    private final DeclaredTransfers transfers;
    /** The objects the graph declares; any other object its tasks use is an intermediate. */
    private final Set<Object> declaredObjects;
    private final UnifiedMemoryInputs unifiedMemory;
    /**
     * Objects whose device buffers this graph shares with a graph of another execution plan: the
     * ones it consumes from an external producer, and the ones an external consumer takes from it.
     * Their device work is ordered through {@link SharedBufferFences}.
     */
    private final Set<Object> sharedObjects = Collections.newSetFromMap(Collections.synchronizedMap(new IdentityHashMap<>()));
    /**
     * Objects whose device buffer this graph bound from a producer in another execution plan. The
     * producer owns those buffers, so releasing this graph's resources detaches them instead of
     * freeing them.
     */
    private final Set<Object> boundFromOtherPlans = Collections.newSetFromMap(Collections.synchronizedMap(new IdentityHashMap<>()));

    TaskGraphBuffers(TornadoExecutionContext executionContext, DeclaredTransfers transfers, Set<Object> declaredObjects, UnifiedMemoryInputs unifiedMemory) {
        this.executionContext = executionContext;
        this.transfers = transfers;
        this.declaredObjects = declaredObjects;
        this.unifiedMemory = unifiedMemory;
    }

    /** Maps the buffer of {@code destArray} onto the buffer {@code source} has for {@code srcArray}. */
    void map(long executionPlanId, Object destArray, TaskGraphBuffers source, Object srcArray, long offset) {
        if (offset == 0) {
            // With another offset the region is copied, and the buffers stay apart.
            MappedDeviceMemory.add(destArray);
            MappedDeviceMemory.add(srcArray);
        }
        Access objectAccessSrc = source.transfers.accessOf(srcArray);
        final LocalObjectState localStateSrc = source.executionContext.getLocalStateObject(srcArray, objectAccessSrc);
        final DataObjectState dataObjectStateSrc = localStateSrc.getDataObjectState();

        // The device is the same for both task-graphs
        final TornadoXPUDevice device = source.executionContext.meta().getXPUDevice();

        final XPUDeviceBufferState deviceStateSrc = dataObjectStateSrc.getDeviceBufferState(device);

        Access objectAccessDest = transfers.accessOf(destArray);
        final LocalObjectState localStateDest = executionContext.getLocalStateObject(destArray, objectAccessDest);
        final DataObjectState dataObjectStateDest = localStateDest.getDataObjectState();
        final XPUDeviceBufferState deviceStateDest = dataObjectStateDest.getDeviceBufferState(device);

        // We need to alloc if needed
        if (!deviceStateDest.hasObjectBuffer()) {
            device.allocate(destArray, 0, deviceStateDest, objectAccessDest);
        }

        final TornadoXPUDevice deviceDest = executionContext.meta().getXPUDevice();
        // destDevice and device must be the same

        // Then we need to copy the pointers
        deviceDest.mapDeviceRegion(executionPlanId, destArray, srcArray, deviceStateSrc, deviceStateDest, offset);
    }

    /**
     * Makes {@code objectToSync} in this graph refer to the device buffer that {@code source}
     * allocated for it. Returns false when the producer has no buffer yet (it has not run).
     */
    boolean bind(TaskGraphBuffers source, Object objectToSync) {
        Access objectAccessSrc = source.transfers.accessOf(objectToSync);
        if (objectAccessSrc == null) {
            return false;
        }
        LocalObjectState localStateSrc = source.executionContext.getLocalStateObject(objectToSync, objectAccessSrc);
        if (localStateSrc == null) {
            return false;
        }
        DataObjectState dataObjectStateSrc = localStateSrc.getDataObjectState();

        // The device is the same for both task-graphs
        TornadoXPUDevice device = source.executionContext.meta().getXPUDevice();
        XPUDeviceBufferState deviceStateSrc = dataObjectStateSrc.getDeviceBufferState(device);

        Access objectAccessDest = Access.READ_WRITE;
        LocalObjectState localStateDest = executionContext.getLocalStateObject(objectToSync, objectAccessDest);
        if (localStateDest == null) {
            return false;
        }
        if (!device.equals(executionContext.meta().getXPUDevice())) {
            throw new TornadoRuntimeException("[ERROR] Object " + objectToSync + " is not on the same device persisted and consumed: " + device + "  vs " + executionContext.meta().getXPUDevice());
        }

        if (deviceStateSrc.getXPUBuffer() == null) {
            // the producer has not executed yet, so there is no device buffer to alias
            return false;
        }

        DataObjectState dataObjectStateDest = localStateDest.getDataObjectState();
        XPUDeviceBufferState deviceStateDest = dataObjectStateDest.getDeviceBufferState(device);

        deviceStateDest.setXPUBuffer(deviceStateSrc.getXPUBuffer());
        return true;
    }

    /** {@link #bind} for a producer in another execution plan, which keeps owning the buffer. */
    boolean bindFromOtherPlan(TaskGraphBuffers source, Object object) {
        if (!bind(source, object)) {
            return false;
        }
        boundFromOtherPlans.add(object);
        return true;
    }

    /** Orders the device work on {@code objects} with the other execution plans that use them. */
    void share(Object... objects) {
        Collections.addAll(sharedObjects, objects);
    }

    void shareSameAs(TaskGraphBuffers other) {
        sharedObjects.addAll(other.sharedObjects);
    }

    boolean isAnyShared() {
        return !sharedObjects.isEmpty();
    }

    /**
     * The device buffers this graph shares with graphs of other execution plans, as currently bound.
     */
    List<XPUBuffer> shared(TornadoXPUDevice device) {
        if (sharedObjects.isEmpty()) {
            return List.of();
        }
        Object[] objects;
        synchronized (sharedObjects) {
            objects = sharedObjects.toArray();
        }
        List<XPUBuffer> buffers = new ArrayList<>(objects.length);
        for (Object object : objects) {
            Access access = transfers.accessOf(object);
            if (access == null) {
                continue;
            }
            LocalObjectState state = executionContext.getLocalStateObject(object, access);
            if (state == null) {
                continue;
            }
            XPUBuffer buffer = state.getDataObjectState().getDeviceBufferState(device).getXPUBuffer();
            if (buffer != null) {
                buffers.add(buffer);
            }
        }
        return buffers;
    }

    /** Keeps the buffer of {@code object} from one execution to the next. */
    void lock(Object object) {
        // Since we do not know upfront the device to use, the buffer is locked on every device. This
        // does not allocate any buffer, just annotates a Java object as pinned, so the TornadoVM runtime
        // is free to reuse the space. It needs no list of devices, so it creates no backend.
        executionContext.getLocalStateObject(object, transfers.accessOf(object)).getDataObjectState().lockOnEveryDevice();
    }

    /** Locks the buffer of every object of the graph on {@code device}. */
    void lockOn(TornadoDevice device) {
        for (LocalObjectState localState : executionContext.getObjectStates()) {
            lock(localState, device);
        }
    }

    private static void lock(final LocalObjectState localState, final TornadoDevice device) {
        final DataObjectState dataObjectState = localState.getDataObjectState();
        final XPUDeviceBufferState deviceState = dataObjectState.getDeviceBufferState(device);
        deviceState.setLockBuffer(true);
    }

    /** Locks the buffers of the objects that only the tasks use. */
    void lockIntermediates() {
        // All Fields are set to reuse buffers by default
        final int taskCount = executionContext.getTaskCount();
        for (int i = 0; i < taskCount; i++) {
            SchedulableTask task = executionContext.getTask(i);
            Object[] arguments = task.getArguments();
            for (Object arg : arguments) {
                if (TornadoTaskGraph.isArgumentIgnorable(arg)) {
                    continue;
                }
                if (!declaredObjects.contains(arg)) {
                    lock(arg);
                }
            }
        }
    }

    /** Releases the buffers locked on {@code from} and locks them on {@code to}. */
    void move(TornadoDevice from, TornadoDevice to) {
        for (LocalObjectState localState : executionContext.getObjectStates()) {
            final XPUDeviceBufferState deviceState = localState.getDataObjectState().getDeviceBufferState(from);
            if (deviceState.isLockedBuffer()) {
                release(localState, from);
                lock(localState, to);
            }
        }
    }

    /** Releases every buffer of the graph. */
    void free(long executionPlanId) {
        freeDeclared(executionPlanId);
        freeIntermediates();
    }

    private void freeDeclared(long executionPlanId) {
        if (unifiedMemory.isDeclared()) {
            // The caller may close its backing storage immediately after plan closure.
            executionContext.meta().getXPUDevice().sync(executionPlanId);
        }
        for (LocalObjectState state : executionContext.getObjectStates()) {
            if (state.isUnifiedMemory()) {
                release(state, executionContext.meta().getXPUDevice());
            }
        }
        for (StreamingObject inputStreamObject : transfers.inputs()) {
            if (transfers.streamOut().contains(inputStreamObject.object())) {
                // READ-WRITE
                free(inputStreamObject.object(), Access.READ_WRITE);
            } else {
                free(inputStreamObject.object(), Access.READ_ONLY);
            }
        }

        for (StreamingObject outputStreamObject : transfers.outputs()) {
            if (transfers.streamIn().contains(outputStreamObject.object())) {
                // READ-WRITE
                free(outputStreamObject.object(), Access.READ_WRITE);
            } else {
                free(outputStreamObject.object(), Access.WRITE_ONLY);
            }
        }
    }

    /**
     * Releases the device buffers of the objects the tasks use that were never declared to cross
     * to or from the host: an intermediate one task writes and another reads, on the device only.
     * {@link #freeDeclared} only knows the declared ones, so these used to stay allocated -- in
     * device memory and against {@code tornado.device.memory} -- after the plan was closed.
     * Objects shared with another graph through {@code persistOnDevice}/{@code consumeFromDevice}
     * are declared, and so are left to that mechanism.
     */
    private void freeIntermediates() {
        List<Object> persisted = executionContext.getPersistedObjects();
        for (Object object : new ArrayList<>(executionContext.getObjects())) {
            if (object == null || declaredObjects.contains(object) || persisted.contains(object)) {
                continue;
            }
            Access access = executionContext.getObjectsAccesses().getOrDefault(object, Access.READ_WRITE);
            free(object, access);
        }
    }

    private void free(Object object, Access access) {
        final LocalObjectState localState = executionContext.getLocalStateObject(object, access);
        if (boundFromOtherPlans.contains(object)) {
            // The producer's plan owns this buffer and may still use it: only drop the binding.
            XPUDeviceBufferState deviceBufferState = localState.getDataObjectState().getDeviceBufferState(executionContext.meta().getXPUDevice());
            deviceBufferState.setLockBuffer(false);
            deviceBufferState.setXPUBuffer(null);
            return;
        }
        release(localState, executionContext.meta().getXPUDevice());
    }

    private static void release(final LocalObjectState localState, final TornadoDevice device) {
        final DataObjectState dataObjectState = localState.getDataObjectState();
        final XPUDeviceBufferState deviceBufferState = dataObjectState.getDeviceBufferState(device);
        deviceBufferState.setLockBuffer(false);
        if (deviceBufferState.hasObjectBuffer()) {
            device.deallocate(deviceBufferState);
        }
    }

    /**
     * The device holding {@code state}'s buffer: the graph's device, or else the device of a task that
     * ran elsewhere ({@code -D<graph>.<task>.device}). Copies back must come from where the data is.
     */
    TornadoXPUDevice deviceHolding(DataObjectState state) {
        final TornadoXPUDevice graphDevice = executionContext.meta().getXPUDevice();
        if (state.getDeviceBufferState(graphDevice).hasObjectBuffer()) {
            return graphDevice;
        }
        for (TornadoXPUDevice device : executionContext.getDevices()) {
            if (device != null && state.getDeviceBufferState(device).hasObjectBuffer()) {
                return device;
            }
        }
        return graphDevice;
    }
}
