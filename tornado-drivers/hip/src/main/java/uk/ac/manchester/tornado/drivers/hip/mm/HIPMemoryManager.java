/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2013-2020, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.drivers.hip.mm;

import static uk.ac.manchester.tornado.drivers.hip.mm.HIPKernelStackFrame.RESERVED_SLOTS;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.memory.TornadoMemoryProvider;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.options.RuntimeFlags;
import uk.ac.manchester.tornado.drivers.common.mm.AtomicsBuffer;
import uk.ac.manchester.tornado.drivers.common.mm.AtomicsRegion;
import uk.ac.manchester.tornado.drivers.common.mm.PlanAtomicsRegions;
import uk.ac.manchester.tornado.drivers.hip.HIPContext;
import uk.ac.manchester.tornado.drivers.hip.HIPDeviceContext;
import uk.ac.manchester.tornado.drivers.hip.enums.HIPMemFlags;

public class HIPMemoryManager implements TornadoMemoryProvider, AtomicsRegion {

    private static final int MAX_NUMBER_OF_ATOMICS_PER_KERNEL = 32;
    private static final int INTEGER_BYTES_SIZE = 4;
    private final HIPDeviceContext deviceContext;
    private final Map<Long, List<HIPKernelStackFrame>> kernelStackFrames = new ConcurrentHashMap<>();
    private long constantMemoryPointer;
    private final PlanAtomicsRegions atomicsRegions = new PlanAtomicsRegions(this::allocateAtomicRegion, this::releaseBuffer);

    public HIPMemoryManager(final HIPDeviceContext deviceContext) {
        this.deviceContext = deviceContext;
    }

    @Override
    public long getHeapSize() {
        return RuntimeFlags.DEVICE_MEMORY.get();
    }

    /**
     * Creates a new stack frame on each call. The interpreter keeps one frame per task: tasks with different grids
     * would overwrite each other's slots in a shared frame, and each launch would write it to the device again. All
     * frames of a plan are released together by {@link #releaseKernelStackFrame(long)}.
     */
    public HIPKernelStackFrame createKernelStackFrame(long executionPlanId, final int numberOfArguments) {
        long kernelStackFramePtr = createBuffer(RESERVED_SLOTS * Long.BYTES, HIPMemFlags.CL_MEM_READ_ONLY).getBuffer();
        var stackFrame = new HIPKernelStackFrame(kernelStackFramePtr, numberOfArguments, deviceContext);
        kernelStackFrames.computeIfAbsent(executionPlanId, id -> new CopyOnWriteArrayList<>()).add(stackFrame);
        return stackFrame;
    }

    public void releaseKernelStackFrame(long executionPlanId) {
        List<HIPKernelStackFrame> stackFrames = kernelStackFrames.remove(executionPlanId);
        if (stackFrames != null) {
            stackFrames.forEach(HIPKernelStackFrame::invalidate);
        }
        atomicsRegions.release(executionPlanId);
    }

    public XPUBuffer createAtomicsBuffer(final int[] array, Access access) {
        return new AtomicsBuffer(array, deviceContext, this, access);
    }

    /**
     * Allocate regions on the device.
     */
    public void allocateDeviceMemoryRegions() {
        this.constantMemoryPointer = createBuffer(4, HIPMemFlags.CL_MEM_READ_ONLY | HIPMemFlags.CL_MEM_ALLOC_HOST_PTR).getBuffer();
        atomicsRegions.allocateUnusedRegion();
    }

    public HIPContext.HIPBufferResult createBuffer(long size, long flags) {
        return deviceContext.getPlatformContext().createBuffer(deviceContext.getDeviceIndex(), flags, size);
    }

    public void releaseBuffer(long bufferId) {
        deviceContext.getPlatformContext().releaseBuffer(deviceContext.getDeviceIndex(), bufferId);
    }

    long toConstantAddress() {
        return constantMemoryPointer;
    }

    @Override
    public long toAtomicAddress(long executionPlanId) {
        return atomicsRegions.toAtomicAddress(executionPlanId);
    }

    @Override
    public long acquireAtomicRegion(long executionPlanId) {
        return atomicsRegions.acquireAtomicRegion(executionPlanId);
    }

    private long allocateAtomicRegion() {
        return createBuffer(atomicRegionSize(), HIPMemFlags.CL_MEM_READ_WRITE | HIPMemFlags.CL_MEM_ALLOC_HOST_PTR).getBuffer();
    }

    public static long atomicRegionSize() {
        return INTEGER_BYTES_SIZE * MAX_NUMBER_OF_ATOMICS_PER_KERNEL;
    }
}
