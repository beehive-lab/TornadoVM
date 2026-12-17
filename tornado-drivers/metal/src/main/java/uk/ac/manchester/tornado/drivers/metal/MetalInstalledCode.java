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

import static uk.ac.manchester.tornado.api.exceptions.TornadoInternalError.guarantee;
import static uk.ac.manchester.tornado.api.exceptions.TornadoInternalError.shouldNotReachHere;
import static uk.ac.manchester.tornado.runtime.common.RuntimeUtilities.isBoxedPrimitive;

import java.nio.ByteBuffer;

import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.options.DebugFlags;
import uk.ac.manchester.tornado.api.profiler.ProfilerType;
import uk.ac.manchester.tornado.drivers.common.mm.PrimitiveSerialiser;
import uk.ac.manchester.tornado.drivers.metal.mm.MetalByteBuffer;
import uk.ac.manchester.tornado.drivers.metal.mm.MetalExternalDeviceBuffer.BorrowedBufferArgument;
import uk.ac.manchester.tornado.drivers.metal.mm.MetalKernelStackFrame;
import uk.ac.manchester.tornado.drivers.metal.runtime.MetalTornadoDevice;
import uk.ac.manchester.tornado.drivers.metal.scheduler.MetalAppleGPUScheduler;
import uk.ac.manchester.tornado.drivers.metal.scheduler.MetalKernelScheduler;
import uk.ac.manchester.tornado.drivers.metal.scheduler.MetalScheduler;
import uk.ac.manchester.tornado.runtime.common.KernelStackFrame;
import uk.ac.manchester.tornado.runtime.common.ProfilerActivation;
import uk.ac.manchester.tornado.runtime.common.RuntimeUtilities;
import uk.ac.manchester.tornado.runtime.common.TornadoInstalledCode;
import uk.ac.manchester.tornado.runtime.common.TornadoLogger;
import uk.ac.manchester.tornado.runtime.tasks.meta.TaskDataContext;

public class MetalInstalledCode implements TornadoInstalledCode {

    private final String name;

    public String getName() {
        return name;
    }

    private static final int METAL_MEM_SIZE = 8;
    private final MetalKernelScheduler DEFAULT_SCHEDULER;
    private final ByteBuffer buffer = ByteBuffer.allocate(METAL_MEM_SIZE);
    private final byte[] code;
    private final MetalProgram program;
    private final MetalDeviceContext deviceContext;
    private final MetalKernel kernel;
    private final MetalKernelScheduler scheduler;
    private final long[] singleThreadGlobalWorkSize = new long[] { 1 };
    private final long[] singleThreadLocalWorkSize = new long[] { 1 };
    private final boolean isSPIRVBinary;
    private boolean valid;
    TornadoLogger logger = new TornadoLogger(this.getClass());

    public MetalInstalledCode(final String entryPoint, final byte[] code, final MetalDeviceContext deviceContext, final MetalProgram program, final MetalKernel kernel, boolean isSPIRVBinary) {
        this.name = entryPoint;
        this.code = code;
        this.deviceContext = deviceContext;
        this.scheduler = MetalScheduler.create(deviceContext);
        this.DEFAULT_SCHEDULER = new MetalAppleGPUScheduler(deviceContext);
        this.kernel = kernel;
        this.program = program;
        valid = kernel != null;
        buffer.order(deviceContext.getByteOrder());
        this.isSPIRVBinary = isSPIRVBinary;
        // If native reflection is enabled and debugging requested, print argument info
        if (kernel != null && DebugFlags.FULL_DEBUG.get()) {
            try {
                int argc = kernel.getArgCount();
                logger.debug("kernel reflection: %s args=%d", kernel.getName(), argc);
                for (int i = 0; i < argc; i++) {
                    MetalKernel.KernelArgInfo info = kernel.getArgInfoObject(i);
                    logger.debug("  arg[%d]=%s", i, (info != null) ? info.toString() : "<null>");
                }
            } catch (Exception e) {
                logger.error("unable to query kernel reflection: %s", e.getMessage());
            }
        }
    }

    @Override
    public void invalidate() {
        if (valid) {
            program.cleanup();
            valid = false;
        }
    }

    public MetalProgram getProgram() {
        return program;
    }

    /** See {@link TornadoInstalledCode#getLengthArguments()}. */
    private int[] lengthArguments = new int[0];

    @Override
    public int[] getLengthArguments() {
        return lengthArguments;
    }

    @Override
    public void setLengthArguments(int[] positions) {
        this.lengthArguments = positions.clone();
    }

    @Override
    public boolean isValid() {
        return valid;
    }

    public MetalKernel getKernel() {
        return kernel;
    }


    public byte[] getCode() {
        return code;
    }

    public String getGeneratedSourceCode() {
        return new String(code);
    }

    /**
     * Set arguments into the Metal device Kernel.
     *
     * @param kernelArgs
     *     Metal kernel parameters {@link MetalByteBuffer}
     * @param meta
     *     task metadata {@link TaskDataContext}
     */
    private void setKernelArgs(final MetalKernelStackFrame kernelArgs, final XPUBuffer atomicSpace, TaskDataContext meta) {
        int index = 0;

        // If native reflection is available, print/reflection info in debug mode
        if (kernel != null && DebugFlags.FULL_DEBUG.get()) {
            try {
                int argCount = kernel.getArgCount();
                logger.debug("Native kernel reflection: kernel=%s reflectedArgs=%d", kernel.getName(), argCount);
            } catch (Exception e) {
                logger.error("failed to query native kernel reflection: %s", e.getMessage());
            }
        }

        // kernel context
        if (DebugFlags.DEBUG.get()) {
            try {
                int argCount = (kernel != null) ? kernel.getArgCount() : 0;
                logger.info("[Metal-reflection] kernel=%s argCount=%d", (kernel != null ? kernel.getName() : "null"), argCount);
                for (int ai = 0; ai < argCount; ai++) {
                    MetalKernel.KernelArgInfo info = kernel.getArgInfoObject(ai);
                    logger.info("[Metal-reflection] arg[%d]=%s", ai, (info != null) ? info.toString() : "<null>");
                }
            } catch (Exception e) {
                logger.error("unable to query kernel reflection: %s", e.getMessage());
            }
        }

        // Metal requires setArgRef (setBuffer:) for device/constant buffer parameters,
        // unlike OpenCL where metalSetKernelArg handles both buffer refs and inline data.
        // The kernel context is the exception: its slots (the grid sizes a kernel with dynamic loop
        // bounds reads) are bound by value, so that each dispatch reads the values it was launched
        // with even while earlier dispatches of the plan, which share the stack frame, are still
        // pending in the same command buffer.
        kernel.setArg(index, kernelArgs.contents());
        index++;

        if (isSPIRVBinary) {
            // Set the rest of the SPIR-V kernel arguments.
            for (int i = 0, argIndex = 0; i < kernelArgs.getCallArguments().size(); i++) {
                KernelStackFrame.CallArgument arg = kernelArgs.getCallArguments().get(i);
                // Include the extra kernel context argument for SPIR-V binaries.
                if (arg.getValue() instanceof KernelStackFrame.KernelContextArgument) {
                    kernel.setArgRef(index + argIndex, kernelArgs.toBuffer());
                    argIndex++;
                    continue;
                }
                if (isBoxedPrimitive(arg.getValue()) || arg.getValue().getClass().isPrimitive()) {
                    buffer.clear();
                    PrimitiveSerialiser.put(buffer, arg.getValue());
                    kernel.setArg(index + argIndex, buffer);
                } else {
                    shouldNotReachHere();
                }
                argIndex++;
            }
            return;
        }

        // constant memory buffer
        if (meta != null && meta.getConstantSize() > 0) {
            kernel.setArg(index, ByteBuffer.wrap(meta.getConstantData()));
        } else {
            kernel.setArgRef(index, kernelArgs.toConstantAddress());
        }
        index++;

        // local memory buffers
        final int localIndex = index; // remember where the driver previously expected local region
        // We'll defer setting local regions until we inspect native reflection. If reflection
        // reports threadgroup arguments we will set local region at the per-argument native
        // index; otherwise fall back to the single local slot behaviour.
        index++;

        // Atomics in Global Memory - use setArgRef for device buffer
        kernel.setArgRef(index, kernelArgs.toAtomicAddress());
        index++;

        // Parameters
        // Decide where to place local (threadgroup) regions: use native reflection when available
        boolean hasThreadgroupArgs = false;
        try {
            if (kernel != null) {
                for (MetalKernel.KernelArgInfo info : kernel.getArgInfoList()) {
                    if (info != null && info.type == MetalKernel.KernelArgInfo.ArgType.THREADGROUP) {
                        hasThreadgroupArgs = true;
                        break;
                    }
                }
            }
        } catch (Exception e) {
            // ignore reflection failures and fall back to legacy behaviour
            hasThreadgroupArgs = false;
        }

        final int paramBaseIndex = index; // native arg index where parameters start

        // If no threadgroup args reported by reflection, preserve legacy single-slot behaviour
        if (!hasThreadgroupArgs) {
            if (meta != null && meta.getLocalSize() > 0) {
                logger.info("\tallocating %s of local memory", RuntimeUtilities.humanReadableByteCount(meta.getLocalSize(), true));
                kernel.setLocalRegion(localIndex, meta.getLocalSize());
            } else {
                kernel.setArgUnused(localIndex);
            }
        } else {
            // mark the legacy localIndex unused; actual local allocations will be set per-argument below
            kernel.setArgUnused(localIndex);
        }

        for (int i = 0, argIndex = 0; i < kernelArgs.getCallArguments().size(); i++) {
            KernelStackFrame.CallArgument arg = kernelArgs.getCallArguments().get(i);
            if (arg.getValue() instanceof KernelStackFrame.KernelContextArgument) {
                // We do not set any kernel context argument. This is only for the Java side.
                continue;
            }

            final int nativeArgIndex = paramBaseIndex + argIndex;

            // Use native reflection at the correct Metal argument index (not user-arg index)
            MetalKernel.KernelArgInfo argInfo = null;
            try {
                if (kernel != null) {
                    argInfo = kernel.getArgInfoObject(nativeArgIndex);
                }
            } catch (Exception e) {
                // ignore reflection errors per-argument
            }

            if (argInfo != null && argInfo.type == MetalKernel.KernelArgInfo.ArgType.THREADGROUP) {
                if (meta != null && meta.getLocalSize() > 0) {
                    logger.info("\tallocating %s of threadgroup memory for arg %d", RuntimeUtilities.humanReadableByteCount(meta.getLocalSize(), true), i);
                    kernel.setLocalRegion(nativeArgIndex, meta.getLocalSize());
                } else {
                    kernel.setArgUnused(nativeArgIndex);
                }
                argIndex++;
                continue;
            }

            // Metal: use setArgRef for device buffer parameters, setArg for scalar inline data.
            // We use the isReferenceType() flag set by the TornadoVM bytecode interpreter
            // (true = PUSH_REFERENCE_ARGUMENT = device buffer, false = PUSH_CONSTANT_ARGUMENT
            // = scalar). We must NOT rely on argInfo.type for this decision: Metal reflection
            // reports both device-array pointers and constant-scalar parameters (e.g.
            // constant long& val [[buffer(N)]]) as MTLArgumentTypeBuffer, so reflection alone
            // cannot distinguish them. Calling setArgRef on a scalar value crashes with
            // objc_retain on a garbage pointer.
            if (arg.isReferenceType()) {
                // Device buffer: arg value is a Long containing the native MTLBuffer pointer, or the
                // pointer and the offset to bind it at when the buffer is borrowed.
                if (arg.getValue() instanceof BorrowedBufferArgument borrowed) {
                    kernel.setBorrowedArgRef(nativeArgIndex, borrowed.buffer(), borrowed.byteOffset());
                } else {
                    kernel.setArgRef(nativeArgIndex, (Long) arg.getValue());
                }
            } else if (isBoxedPrimitive(arg.getValue()) || arg.getValue().getClass().isPrimitive()) {
                buffer.clear();
                PrimitiveSerialiser.put(buffer, arg.getValue());
                kernel.setArg(nativeArgIndex, buffer);
            } else {
                shouldNotReachHere();
            }
            argIndex++;
        }
    }

    private void printDebugLaunchInfo(final TaskDataContext meta) {
        logger.info("Running on: Platform=%s", meta.getXPUDevice().getPlatformName());
        if (meta.getXPUDevice() instanceof MetalTornadoDevice metalDevice) {
            logger.info("Device=%s", metalDevice.getPhysicalDevice().getDeviceName());
        }
    }

    public int submitWithEvents(long executionPlanId, final MetalKernelStackFrame kernelArgs, final XPUBuffer atomicSpace, final TaskDataContext meta, final int[] events, long batchThreads) {
        guarantee(kernel != null, "kernel is null");

        if (DebugFlags.DEBUG.get()) {
            logger.info("kernel submitted: id=0x%x, method = %s, device =%s", kernel.getMetalKernelID(), kernel.getName(), deviceContext.getDevice().getDeviceName());
        }

        /*
         * Only set the kernel arguments if they are either: - not set or - have changed
         */
        // The stack frame is bound by value in setKernelArgs, so it is not written to the device.
        setKernelArgs(kernelArgs, atomicSpace, meta);
        long[] waitEventsLong = null;
        if (events != null) {
            waitEventsLong = new long[events.length];
            for (int i = 0; i < events.length; i++) {
                waitEventsLong[i] = events[i];
            }
        }

        int task;
        if (meta == null) {
            task = deviceContext.enqueueNDRangeKernel(executionPlanId, kernel, 1, null, singleThreadGlobalWorkSize, singleThreadLocalWorkSize, waitEventsLong);
        } else {
            if (meta.isParallel()) {
                task = scheduler.submit(executionPlanId, kernel, meta, waitEventsLong, batchThreads);
            } else {
                if (meta.isDebug()) {
                    printDebugLaunchInfo(meta);
                }
                if (meta.getGlobalWork() == null) {
                    task = deviceContext.enqueueNDRangeKernel(executionPlanId, kernel, 1, null, singleThreadGlobalWorkSize, singleThreadLocalWorkSize, waitEventsLong);
                } else {
                    task = deviceContext.enqueueNDRangeKernel(executionPlanId, kernel, 1, null, meta.getGlobalWork(), meta.getLocalWork(), waitEventsLong);
                }
            }
        }
        return task;
    }

    private void executeSingleThread(long executionPlanId) {
        deviceContext.enqueueNDRangeKernel(executionPlanId, kernel, 1, null, singleThreadGlobalWorkSize, singleThreadLocalWorkSize, null);
    }

    private int submitSequential(long executionPlanId, final TaskDataContext meta) {
        final int task;

        if (meta.isThreadInfoEnabled()) {
            meta.printThreadDims();
        }

        if ((meta.getGlobalWork() == null) || (meta.getGlobalWork().length == 0)) {
            // Sequential kernel execution
            task = deviceContext.enqueueNDRangeKernel(executionPlanId, kernel, 1, null, singleThreadGlobalWorkSize, singleThreadLocalWorkSize, null);
        } else {
            // Ahead Of Time kernel execution
            task = deviceContext.enqueueNDRangeKernel(executionPlanId, kernel, 1, null, meta.getGlobalWork(), meta.getLocalWork(), null);
        }
        if (ProfilerActivation.isEnabled()) {
            Event tornadoKernelEvent = deviceContext.resolveEvent(executionPlanId, task);
            tornadoKernelEvent.waitForEvents(executionPlanId);
            long timer = meta.getProfiler().getTimer(ProfilerType.TOTAL_KERNEL_TIME);
            // Register globalTime
            meta.getProfiler().setTimer(ProfilerType.TOTAL_KERNEL_TIME, timer + tornadoKernelEvent.getElapsedTime());
            // Register the time for the task
            meta.getProfiler().setTaskTimer(ProfilerType.TASK_KERNEL_TIME, meta.getId(), tornadoKernelEvent.getElapsedTime());
            // Register the dispatch time of the kernel
            long dispatchValue = meta.getProfiler().getTimer(ProfilerType.TOTAL_DISPATCH_KERNEL_TIME);
            dispatchValue += tornadoKernelEvent.getDriverDispatchTime();
            meta.getProfiler().setTimer(ProfilerType.TOTAL_DISPATCH_KERNEL_TIME, dispatchValue);
        }
        return task;
    }

    private int submitParallel(long executionPlanId, final TaskDataContext meta, long batchThreads) {
        return scheduler.submit(executionPlanId, kernel, meta, batchThreads);
    }

    private void launchKernel(long executionPlanId, final MetalKernelStackFrame callWrapper, final TaskDataContext meta, long batchThreads) {
        if (meta.isParallel() || meta.isWorkerGridAvailable()) {
            submitParallel(executionPlanId, meta, batchThreads);
        } else {
            submitSequential(executionPlanId, meta);
        }
    }

    private void checkKernelNotNull() {
        if (kernel == null) {
            throw new TornadoRuntimeException("[ERROR] Generated Kernel is NULL. \nPlease report this issue to https://github.com/beehive-lab/TornadoVM");
        }
    }

    private void submitWithoutEvents(long executionPlanId, final MetalKernelStackFrame metalKernelStackFrame, final XPUBuffer atomicSpace, final TaskDataContext meta, long batchThreads) {
        checkKernelNotNull();
        if (DebugFlags.DEBUG.get()) {
            logger.info("kernel submitted: id=0x%x, method = %s, device =%s", kernel.getMetalKernelID(), kernel.getName(), deviceContext.getDevice().getDeviceName());
        }

        // The stack frame is bound by value in setKernelArgs, so it is not written to the device.
        setKernelArgs(metalKernelStackFrame, atomicSpace, meta);

        if (meta == null) {
            executeSingleThread(executionPlanId);
        } else {
            launchKernel(executionPlanId, metalKernelStackFrame, meta, batchThreads);
        }
    }

    @Override
    public int launchWithDependencies(long executionPlanId, KernelStackFrame callWrapper, XPUBuffer atomicSpace, TaskDataContext meta, long batchThreads, int[] waitEvents) {
        return submitWithEvents(executionPlanId, (MetalKernelStackFrame) callWrapper, atomicSpace, meta, waitEvents, batchThreads);
    }

    @Override
    public int launchWithoutDependencies(long executionPlanId, KernelStackFrame callWrapper, XPUBuffer atomicSpace, TaskDataContext meta, long batchThreads) {
        submitWithoutEvents(executionPlanId, (MetalKernelStackFrame) callWrapper, atomicSpace, meta, batchThreads);
        return -1;
    }
}
