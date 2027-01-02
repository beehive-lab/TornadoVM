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
package uk.ac.manchester.tornado.drivers.webgpu;

import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.enums.TornadoExecutionStatus;

/** A command. Times are in nanoseconds: of the GPU for a kernel launched with the profiler on, else of the host's calls. */
record WebGpuEvent(WebGpuDeviceContext context, String name, long queued, long start, long end) implements Event {

    @Override
    public String getName() {
        return name;
    }

    @Override
    public long getQueuedTime() {
        return queued;
    }

    @Override
    public long getSubmitTime() {
        return queued;
    }

    @Override
    public long getStartTime() {
        return start;
    }

    @Override
    public long getEndTime() {
        return end;
    }

    @Override
    public long getElapsedTime() {
        return end - start;
    }

    @Override
    public long getDriverDispatchTime() {
        return Math.max(0, start - queued);
    }

    @Override
    public double getElapsedTimeInSeconds() {
        return getElapsedTime() * 1e-9;
    }

    @Override
    public double getTotalTimeInSeconds() {
        return getElapsedTimeInSeconds();
    }

    @Override
    public TornadoExecutionStatus getStatus() {
        waitOn();
        return TornadoExecutionStatus.COMPLETE;
    }

    @Override
    public void waitForEvents(long executionPlanId) {
        waitOn();
    }

    /** Commands run in order, so this waits for all of them. */
    @Override
    public void waitOn() {
        context.finish();
    }
}
