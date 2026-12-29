/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2022-2023 APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.drivers.opencl.mm;

import uk.ac.manchester.tornado.api.options.RuntimeFlags;
import uk.ac.manchester.tornado.drivers.opencl.OCLDeviceContext;
import uk.ac.manchester.tornado.runtime.common.KernelStackFrame;

import java.util.ArrayList;
import java.util.List;

public class OCLKernelStackFrame extends OCLByteBuffer implements KernelStackFrame {

    public static final int RETURN_VALUE_INDEX = 0;
    public static final int RESERVED_SLOTS = 3;

    private final ArrayList<CallArgument> callArguments;

    /**
     * The slots that were last written to the device, and the plan and thread that wrote them. Tasks without a
     * grid all have the same slots, so most launches need no write.
     */
    private final long[] deviceSlots = new long[RESERVED_SLOTS];
    private boolean deviceSlotsValid;
    private long writerPlanId;
    private long writerThreadId;

    private boolean isValid;

    OCLKernelStackFrame(long bufferId, int numArgs, OCLDeviceContext device) {
        super(device, bufferId, 0, RESERVED_SLOTS << 3);
        this.callArguments = new ArrayList<>(numArgs);
        buffer.clear();
        this.isValid = true;
    }

    /**
     * The region that holds the atomic integers of an execution plan. Plans made from the same task-graph share the
     * frame, so it is asked for with each launch.
     */
    public long toAtomicAddress(long executionPlanId) {
        return deviceContext.getMemoryManager().toAtomicAddress(executionPlanId);
    }

    @Override
    public void addCallArgument(Object value, boolean isReferenceType) {
        callArguments.add(new CallArgument(value, isReferenceType));
    }

    @Override
    public void reset() {
        callArguments.clear();
    }

    @Override
    public boolean isValid() {
        return isValid;
    }

    @Override
    public void invalidate() {
        isValid = false;
        deviceSlotsValid = false;
        deviceContext.getPlatformContext().releaseBuffer(toBuffer());
    }

    /**
     * @return the event of the write, or -1 if the device already has these slots
     */
    @Override
    public int enqueueWrite(long executionPlanId, int[] events) {
        if (isOnDevice(executionPlanId)) {
            return -1;
        }
        deviceSlotsValid = false;
        int event = super.enqueueWrite(executionPlanId, events);
        for (int i = 0; i < RESERVED_SLOTS; i++) {
            deviceSlots[i] = buffer.getLong(i << 3);
        }
        writerPlanId = executionPlanId;
        writerThreadId = Thread.currentThread().threadId();
        deviceSlotsValid = true;
        return event;
    }

    /**
     * Each thread of a plan has its own command queue, and only an in-order queue runs the kernel after an earlier
     * write without an event to wait on.
     */
    private boolean isOnDevice(long executionPlanId) {
        if (!deviceSlotsValid || writerPlanId != executionPlanId || writerThreadId != Thread.currentThread().threadId() || RuntimeFlags.OUT_OF_ORDER_EXECUTION.get()) {
            return false;
        }
        for (int i = 0; i < RESERVED_SLOTS; i++) {
            if (buffer.getLong(i << 3) != deviceSlots[i]) {
                return false;
            }
        }
        return true;
    }

    @Override
    public List<CallArgument> getCallArguments() {
        return callArguments;
    }

    @Override
    public void setKernelContext(long[] globalWork) {
        buffer.clear();
        for (int i = 0; i < RESERVED_SLOTS; i++) {
            buffer.putLong(globalWork != null && i < globalWork.length ? globalWork[i] : 0);
        }
    }
}
