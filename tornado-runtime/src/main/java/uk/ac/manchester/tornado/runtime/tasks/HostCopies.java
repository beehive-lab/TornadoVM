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
import java.util.List;
import java.util.Set;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.options.DebugFlags;
import uk.ac.manchester.tornado.api.profiler.ProfilerType;
import uk.ac.manchester.tornado.runtime.common.BatchConfiguration;
import uk.ac.manchester.tornado.runtime.common.ProfilerActivation;
import uk.ac.manchester.tornado.runtime.common.TornadoLogger;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.common.XPUDeviceBufferState;
import uk.ac.manchester.tornado.runtime.graph.TornadoExecutionContext;
import uk.ac.manchester.tornado.runtime.profiler.TimeProfiler;

/**
 * Copies objects of a task-graph back to the host when the user asks for them after an execution, and waits for each
 * copy.
 */
final class HostCopies {

    private final TornadoExecutionContext executionContext;
    private final DeclaredTransfers transfers;
    /** The objects the graph declares; a task may use others that its lambda captures. */
    private final Set<Object> declaredObjects;
    private final UnifiedMemoryInputs unifiedMemory;
    private final TaskGraphBuffers buffers;
    private final TaskGraphProfiler profiler;

    HostCopies(TornadoExecutionContext executionContext, DeclaredTransfers transfers, Set<Object> declaredObjects, UnifiedMemoryInputs unifiedMemory, TaskGraphBuffers buffers,
            TaskGraphProfiler profiler) {
        this.executionContext = executionContext;
        this.transfers = transfers;
        this.declaredObjects = declaredObjects;
        this.unifiedMemory = unifiedMemory;
        this.buffers = buffers;
        this.profiler = profiler;
    }

    void copy(long executionPlanId, long batchSizeBytes, Object... objects) {
        List<Event> events = new ArrayList<>();
        for (Object object : objects) {
            if (DebugFlags.DEBUG.get()) {
                if (transfers.isCopiedOutUnderDemand(object)) {
                    new TornadoLogger().debug("Object " + object + " to be copied UNDER_DEMAND");
                }
            }
            // Check if it is an argument captured by the scope (not in the parameter list).
            if (!declaredObjects.contains(object)) {
                copyCaptured();
            } else {
                Event eventParameter = copyAndWait(executionPlanId, batchSizeBytes, object);
                events.add(eventParameter);
            }
        }

        if (ProfilerActivation.isEnabled()) {

            /*
             * Clean the profiler. It avoids the possibility of reporting the `execute`
             * profiling information twice.
             */
            profiler.current().clean();
            for (int i = 0; i < events.size(); i++) {
                Event eventParameter = events.get(i);
                if (eventParameter == null) {
                    continue;
                }
                record(executionPlanId, objects[i], eventParameter);
            }
            profiler.report(executionContext);
        }
    }

    void copyPart(long executionPlanId, Object object, long offset, long partialCopySize) {
        Event event = null;
        if (DebugFlags.DEBUG.get()) {
            if (transfers.isCopiedOutUnderDemand(object)) {
                new TornadoLogger().debug(partialCopySize + " bytes of the object " + object + " to be copied UNDER_DEMAND from offset " + offset);
            }
        }

        // Check if it is an argument captured by the scope (not in the parameter list).
        if (!declaredObjects.contains(object)) {
            copyCaptured();
        } else {
            event = copyRegionAndWait(executionPlanId, object, offset, partialCopySize);
        }

        if (ProfilerActivation.isEnabled()) {
            profiler.current().clean();
            if (event != null) {
                record(executionPlanId, object, event);
                profiler.report(executionContext);
            }
        }
    }

    /** Adds the time and size of a copy to the profiler. */
    private void record(long executionPlanId, Object object, Event event) {
        long value = profiler.current().getTimer(ProfilerType.COPY_OUT_TIME_SYNC);
        event.waitForEvents(executionPlanId);
        value += event.getElapsedTime();
        profiler.current().setTimer(ProfilerType.COPY_OUT_TIME_SYNC, value);
        Access objectAccess = transfers.accessOf(object);
        LocalObjectState localState = executionContext.getLocalStateObject(object, objectAccess);
        XPUDeviceBufferState deviceObjectState = localState.getDataObjectState().getDeviceBufferState(executionContext.meta().getXPUDevice());
        profiler.current().addValueToMetric(ProfilerType.COPY_OUT_SIZE_BYTES_SYNC, TimeProfiler.NO_TASK_NAME, deviceObjectState.getXPUBuffer().size());
    }

    private void copyCaptured() {
        // Clean the profiler: it avoids the possibility of reporting
        // the `execute` profiling information twice.
        profiler.current().clean();

        // sync all objects from the context
        executionContext.sync();

        // update the profiler if needed
        profiler.report(executionContext);
    }

    private Event copyAndWait(long executionPlanId, long batchSizeBytes, Object object) {
        Event eventParameter = null;
        if (batchSizeBytes != TornadoExecutionContext.INIT_VALUE) {
            BatchConfiguration batchConfiguration = BatchConfiguration.computeChunkSizes(executionContext, batchSizeBytes);
            long hostOffset = 0;
            for (int i = 0; i < batchConfiguration.getTotalChunks(); i++) {
                hostOffset = (batchSizeBytes * i);
                eventParameter = copyChunk(executionPlanId, object, hostOffset, batchSizeBytes);
            }
            // Last chunk
            if (batchConfiguration.getRemainingChunkSize() != 0) {
                hostOffset += batchSizeBytes;
                eventParameter = copyChunk(executionPlanId, object, hostOffset, batchConfiguration.getRemainingChunkSize());
            }
        } else {
            eventParameter = copyWhole(executionPlanId, object);
        }
        if (eventParameter != null) {
            eventParameter.waitOn();
        }
        return eventParameter;
    }

    private Event copyRegionAndWait(long executionPlanId, Object object, long offset, long partialCopySize) {
        Event eventParameter = copyRegion(executionPlanId, object, offset, partialCopySize);
        if (eventParameter != null) {
            eventParameter.waitOn();
        }
        return eventParameter;
    }

    private Event copyWhole(long executionPlanId, Object object) {
        Access objectAccess = transfers.accessOf(object);
        final LocalObjectState localState = executionContext.getLocalStateObject(object, objectAccess);
        final DataObjectState dataObjectState = localState.getDataObjectState();
        final TornadoXPUDevice device = buffers.deviceHolding(dataObjectState);
        final XPUDeviceBufferState deviceState = dataObjectState.getDeviceBufferState(device);
        if (deviceState.isLockedBuffer()) {
            return device.resolveEvent(executionPlanId, device.streamOutBlocking(executionPlanId, object, 0, deviceState, null));
        }
        return null;
    }

    private Event copyRegion(long executionPlanId, Object object, long offset, long partialCopySize) {
        Access objectAccess = transfers.accessOf(object);
        final LocalObjectState localState = executionContext.getLocalStateObject(object, objectAccess);
        final DataObjectState dataObjectState = localState.getDataObjectState();
        final TornadoXPUDevice device = buffers.deviceHolding(dataObjectState);
        final XPUDeviceBufferState deviceState = dataObjectState.getDeviceBufferState(device);
        if (!deviceState.isLockedBuffer()) {
            return null;
        }
        deviceState.setPartialCopySize(partialCopySize);
        try {
            return device.resolveEvent(executionPlanId, device.streamOutBlocking(executionPlanId, object, offset, deviceState, null));
        } finally {
            // The size is for this copy only: left behind, it turned every later copy of the object,
            // whole ones included, into this partial one.
            deviceState.setPartialCopySize(0);
        }
    }

    private Event copyChunk(long executionPlanId, Object object, long hostOffset, long bufferSize) {
        unifiedMemory.refuse(object);
        Access objectAccess = transfers.accessOf(object);
        final LocalObjectState localState = executionContext.getLocalStateObject(object, objectAccess);
        final DataObjectState dataObjectState = localState.getDataObjectState();
        final TornadoXPUDevice device = executionContext.meta().getXPUDevice();
        final XPUDeviceBufferState deviceBufferState = dataObjectState.getDeviceBufferState(device);
        if (deviceBufferState.isLockedBuffer()) {
            deviceBufferState.getXPUBuffer().setSizeSubRegion(bufferSize);
            return device.resolveEvent(executionPlanId, device.streamOutBlocking(executionPlanId, object, hostOffset, deviceBufferState, null));
        }
        return null;
    }
}
