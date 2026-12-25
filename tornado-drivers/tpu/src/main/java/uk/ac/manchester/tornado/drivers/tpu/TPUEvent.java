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
package uk.ac.manchester.tornado.drivers.tpu;

import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.enums.TornadoExecutionStatus;
import uk.ac.manchester.tornado.drivers.tpu.pjrt.PjrtClient;

/**
 * A copy, which has ended when its event exists, or a kernel launch. PJRT does not time what a device
 * does: the times are the host's, and a launch ends when a wait for it returns.
 */
final class TPUEvent implements Event {

    private final PjrtClient client;
    private final String name;
    private final long queued;
    private final long start;
    private long end;
    /** The {@code PJRT_Event} of a launch no one has waited for; else 0. */
    private long event;

    /** Something that has ended now. */
    TPUEvent(String name, long start) {
        this.client = null;
        this.name = name;
        this.queued = start;
        this.start = start;
        this.end = System.nanoTime();
    }

    /** A launch that was asked for at {@code queued} and started now. */
    TPUEvent(PjrtClient client, String name, long queued, long event) {
        this.client = client;
        this.name = name;
        this.queued = queued;
        this.start = System.nanoTime();
        this.event = event;
    }

    @Override
    public synchronized void waitOn() {
        if (event != 0) {
            long waited = event;
            event = 0;
            try {
                client.await(waited);
            } finally {
                end = System.nanoTime();
            }
        }
    }

    @Override
    public void waitForEvents(long executionPlanId) {
        waitOn();
    }

    @Override
    public synchronized TornadoExecutionStatus getStatus() {
        return event == 0 || client.isReady(event) ? TornadoExecutionStatus.COMPLETE : TornadoExecutionStatus.RUNNING;
    }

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
        waitOn();
        return end;
    }

    @Override
    public long getElapsedTime() {
        return getEndTime() - start;
    }

    @Override
    public long getDriverDispatchTime() {
        return start - queued;
    }

    @Override
    public double getElapsedTimeInSeconds() {
        return getElapsedTime() / 1e9;
    }

    @Override
    public double getTotalTimeInSeconds() {
        return (getEndTime() - queued) / 1e9;
    }
}
