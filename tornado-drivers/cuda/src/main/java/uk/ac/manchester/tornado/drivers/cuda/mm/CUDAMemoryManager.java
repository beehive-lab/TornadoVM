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
package uk.ac.manchester.tornado.drivers.cuda.mm;

import static uk.ac.manchester.tornado.drivers.cuda.mm.CUDAKernelStackFrame.RESERVED_SLOTS;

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
import uk.ac.manchester.tornado.drivers.cuda.CUDAContext;
import uk.ac.manchester.tornado.drivers.cuda.CUDADeviceContext;
import uk.ac.manchester.tornado.drivers.cuda.enums.CUDAMemFlags;

public class CUDAMemoryManager implements TornadoMemoryProvider, AtomicsRegion {

    private static final int MAX_NUMBER_OF_ATOMICS_PER_KERNEL = 32;
    private static final int INTEGER_BYTES_SIZE = 4;
    private final CUDADeviceContext deviceContext;
    private final Map<Long, List<CUDAKernelStackFrame>> kernelStackFrames = new ConcurrentHashMap<>();
    private long constantMemoryPointer;
    private final PlanAtomicsRegions atomicsRegions = new PlanAtomicsRegions(this::allocateAtomicRegion, this::releaseBuffer);

    public CUDAMemoryManager(final CUDADeviceContext deviceContext) {
        this.deviceContext = deviceContext;
    }

    @Override
    public long getHeapSize() {
        return RuntimeFlags.DEVICE_MEMORY.get();
    }

    /**
     * Creates a new stack frame on each call. The interpreter keeps one frame per task, so tasks of the same execution
     * plan do not share a frame: a shared frame could be rewritten by a later task while an earlier task's
     * asynchronous frame upload or kernel still read it. All frames of a plan are released together by
     * {@link #releaseKernelStackFrame(long)}.
     */
    public CUDAKernelStackFrame createKernelStackFrame(long executionPlanId, final int numberOfArguments) {
        long kernelStackFramePtr = createBuffer(RESERVED_SLOTS * Long.BYTES, CUDAMemFlags.CL_MEM_READ_ONLY).getBuffer();
        CUDAKernelStackFrame stackFrame = new CUDAKernelStackFrame(kernelStackFramePtr, numberOfArguments, deviceContext);
        kernelStackFrames.computeIfAbsent(executionPlanId, id -> new CopyOnWriteArrayList<>()).add(stackFrame);
        return stackFrame;
    }

    public void releaseKernelStackFrame(long executionPlanId) {
        List<CUDAKernelStackFrame> stackFrames = kernelStackFrames.remove(executionPlanId);
        if (stackFrames != null) {
            for (CUDAKernelStackFrame stackFrame : stackFrames) {
                stackFrame.invalidate();
            }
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
        this.constantMemoryPointer = createBuffer(4, CUDAMemFlags.CL_MEM_READ_ONLY | CUDAMemFlags.CL_MEM_ALLOC_HOST_PTR).getBuffer();
        atomicsRegions.allocateUnusedRegion();
    }

    public CUDAContext.CUDABufferResult createBuffer(long size, long flags) {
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
        return createBuffer(atomicRegionSize(), CUDAMemFlags.CL_MEM_READ_WRITE | CUDAMemFlags.CL_MEM_ALLOC_HOST_PTR).getBuffer();
    }

    public static long atomicRegionSize() {
        return INTEGER_BYTES_SIZE * MAX_NUMBER_OF_ATOMICS_PER_KERNEL;
    }
}
