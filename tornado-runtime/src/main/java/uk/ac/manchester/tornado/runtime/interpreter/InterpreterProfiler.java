/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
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
package uk.ac.manchester.tornado.runtime.interpreter;

import java.util.List;

import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.profiler.ProfilerType;
import uk.ac.manchester.tornado.api.profiler.TornadoProfiler;
import uk.ac.manchester.tornado.runtime.common.TornadoOptions;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.common.XPUDeviceBufferState;
import uk.ac.manchester.tornado.runtime.graph.TornadoExecutionContext;
import uk.ac.manchester.tornado.runtime.profiler.TimeProfiler;
import uk.ac.manchester.tornado.runtime.tasks.PrebuiltTask;

/**
 * The interpreter's profiler bookkeeping. The timing methods do nothing unless the profiler is
 * on, and nothing inside a CUDA-graph capture: waiting on an event there would invalidate the
 * capture.
 */
final class InterpreterProfiler {

    private final TornadoXPUDevice device;
    private final TornadoExecutionContext context;
    private final ExecutionGraphs executionGraphs;
    private TornadoProfiler profiler;

    InterpreterProfiler(TornadoProfiler profiler, TornadoXPUDevice device, TornadoExecutionContext context, ExecutionGraphs executionGraphs) {
        this.profiler = profiler;
        this.device = device;
        this.context = context;
        this.executionGraphs = executionGraphs;
    }

    TornadoProfiler profiler() {
        return profiler;
    }

    void setProfiler(TornadoProfiler profiler) {
        this.profiler = profiler;
    }

    /** Whether device work is timed: the profiler is on and no capture is open. */
    boolean isProfiling() {
        return TornadoOptions.isProfilerEnabled() && !executionGraphs.isCapturing();
    }

    /** Resolves a device event and waits for it, so that its timestamps can be read. */
    Event awaitEvent(int eventId) {
        final long planId = context.getExecutionPlanId();
        final Event event = device.resolveEvent(planId, eventId);
        event.waitForEvents(planId);
        return event;
    }

    void addToTimer(ProfilerType type, long nanoseconds) {
        profiler.setTimer(type, profiler.getTimer(type) + nanoseconds);
    }

    /** Copy-in time, bytes and driver dispatch time of a host-to-device transfer. */
    void accountCopyIn(List<Integer> transferEvents, XPUDeviceBufferState objectState) {
        if (!isProfiling() || transferEvents == null) {
            return;
        }
        for (int transferEvent : transferEvents) {
            final Event event = awaitEvent(transferEvent);
            addToTimer(ProfilerType.COPY_IN_TIME, event.getElapsedTime());
            profiler.addValueToMetric(ProfilerType.TOTAL_COPY_IN_SIZE_BYTES, TimeProfiler.NO_TASK_NAME, objectState.getXPUBuffer().size());
            addToTimer(ProfilerType.TOTAL_DISPATCH_DATA_TRANSFERS_TIME, event.getDriverDispatchTime());
        }
    }

    /**
     * Copy-out bytes, time and driver dispatch time of a device-to-host transfer. The size is
     * known whether or not the copy produced an event to time: a copy-out issued without
     * dependency tracking returns {@link EventLists#NO_EVENT} ({@code XPUBuffer.read} ends in
     * {@code useDeps ? returnEvent : -1}), and skipping the accounting for it left
     * {@code getTotalBytesCopyOut()} reporting 0 for transfers that demonstrably happened.
     */
    void accountCopyOut(int readEvent, XPUDeviceBufferState objectState) {
        if (!isProfiling()) {
            return;
        }
        profiler.addValueToMetric(ProfilerType.TOTAL_COPY_OUT_SIZE_BYTES, TimeProfiler.NO_TASK_NAME, objectState.getXPUBuffer().size());
        if (readEvent != EventLists.NO_EVENT) {
            final Event event = awaitEvent(readEvent);
            addToTimer(ProfilerType.COPY_OUT_TIME, event.getElapsedTime());
            addToTimer(ProfilerType.TOTAL_DISPATCH_DATA_TRANSFERS_TIME, event.getDriverDispatchTime());
        }
    }

    /** Copy-in time of the atomics buffer uploaded before a launch. */
    void accountAtomicsUpload(List<Integer> transferEvents) {
        if (isProfiling()) {
            for (int transferEvent : transferEvents) {
                addToTimer(ProfilerType.COPY_IN_TIME, awaitEvent(transferEvent).getElapsedTime());
            }
        }
    }

    /**
     * Bytes allocated by an ALLOC. Recorded with the profiler on, inside a capture too: it does
     * not wait on anything.
     */
    void accountAllocations(XPUDeviceBufferState[] objectStates, long allocationSize) {
        if (TornadoOptions.isProfilerEnabled() && allocationSize > 0) {
            for (XPUDeviceBufferState objectState : objectStates) {
                profiler.addValueToMetric(ProfilerType.ALLOCATION_BYTES, TimeProfiler.NO_TASK_NAME, objectState.getXPUBuffer().getAllocatedSize());
            }
        }
    }

    /** Host-measured kernel time of a library call. */
    void accountLibraryCall(String taskId, long nanoseconds) {
        profiler.setTaskTimer(ProfilerType.TASK_KERNEL_TIME, taskId, nanoseconds);
        addToTimer(ProfilerType.TOTAL_KERNEL_TIME, nanoseconds);
    }

    /** Backend, device id and device name of a task, for the profiler's per-task report. */
    void registerTask(SchedulableTask task) {
        if (profiler instanceof TimeProfiler) {
            profiler.registerBackend(task.getId(), task.getDevice().getTornadoVMBackend().name());
            profiler.registerDeviceID(task.getId(), task.meta().getBackendIndex() + ":" + task.meta().getDeviceIndex());
            profiler.registerDeviceName(task.getId(), task.getDevice().getPhysicalDevice().getDeviceName());
        }
    }

    /** A prebuilt task reports the device of its own metadata. */
    void registerPrebuiltTask(SchedulableTask task) {
        if (task instanceof PrebuiltTask prebuiltTask && profiler instanceof TimeProfiler) {
            profiler.registerDeviceID(task.getId(), prebuiltTask.meta().getXPUDevice().getBackendIndex() + ":" + prebuiltTask.meta().getDeviceIndex());
            profiler.registerDeviceName(task.getId(), prebuiltTask.meta().getXPUDevice().getPhysicalDevice().getDeviceName());
        }
    }
}
