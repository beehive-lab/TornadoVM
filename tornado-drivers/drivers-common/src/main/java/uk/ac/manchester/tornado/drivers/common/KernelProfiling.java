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
package uk.ac.manchester.tornado.drivers.common;

import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.profiler.ProfilerType;
import uk.ac.manchester.tornado.runtime.tasks.meta.TaskDataContext;

/**
 * Adds the timings of finished device commands to the profiler of a task. Every method blocks until
 * the event completes, so callers check first that the profiler is enabled.
 */
public final class KernelProfiling {

    private KernelProfiling() {
    }

    /**
     * Records the execution and dispatch time of a kernel launch.
     */
    public static void recordKernel(long executionPlanId, TaskDataContext meta, Event kernelEvent) {
        kernelEvent.waitForEvents(executionPlanId);
        var profiler = meta.getProfiler();
        long elapsed = kernelEvent.getElapsedTime();
        profiler.setTimer(ProfilerType.TOTAL_KERNEL_TIME, profiler.getTimer(ProfilerType.TOTAL_KERNEL_TIME) + elapsed);
        profiler.setTaskTimer(ProfilerType.TASK_KERNEL_TIME, meta.getId(), elapsed);
        profiler.setTimer(ProfilerType.TOTAL_DISPATCH_KERNEL_TIME, profiler.getTimer(ProfilerType.TOTAL_DISPATCH_KERNEL_TIME) + kernelEvent.getDriverDispatchTime());
    }

    /**
     * Records the transfer of a kernel stack frame of {@code frameSize} bytes to the device.
     */
    public static void recordFrameWrite(long executionPlanId, TaskDataContext meta, Event writeEvent, long frameSize) {
        writeEvent.waitForEvents(executionPlanId);
        var profiler = meta.getProfiler();
        profiler.setTimer(ProfilerType.COPY_IN_TIME, profiler.getTimer(ProfilerType.COPY_IN_TIME) + writeEvent.getElapsedTime());
        profiler.addValueToMetric(ProfilerType.TOTAL_COPY_IN_SIZE_BYTES, meta.getId(), frameSize);
        profiler.setTimer(ProfilerType.TOTAL_DISPATCH_DATA_TRANSFERS_TIME, profiler.getTimer(ProfilerType.TOTAL_DISPATCH_DATA_TRANSFERS_TIME) + writeEvent.getDriverDispatchTime());
    }
}
