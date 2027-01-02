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
package uk.ac.manchester.tornado.drivers.opencl;

import static uk.ac.manchester.tornado.api.exceptions.TornadoInternalError.guarantee;
import static uk.ac.manchester.tornado.api.exceptions.TornadoInternalError.shouldNotReachHere;
import static uk.ac.manchester.tornado.runtime.common.RuntimeUtilities.isBoxedPrimitive;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.options.DebugFlags;
import uk.ac.manchester.tornado.drivers.common.mm.PrimitiveSerialiser;
import uk.ac.manchester.tornado.drivers.common.KernelProfiling;
import uk.ac.manchester.tornado.drivers.opencl.mm.OCLKernelStackFrame;
import uk.ac.manchester.tornado.drivers.opencl.runtime.OCLTornadoDevice;
import uk.ac.manchester.tornado.drivers.opencl.scheduler.OCLKernelScheduler;
import uk.ac.manchester.tornado.drivers.opencl.scheduler.OCLScheduler;
import uk.ac.manchester.tornado.runtime.common.KernelStackFrame;
import uk.ac.manchester.tornado.runtime.common.ProfilerActivation;
import uk.ac.manchester.tornado.runtime.common.RuntimeUtilities;
import uk.ac.manchester.tornado.runtime.common.TornadoInstalledCode;
import uk.ac.manchester.tornado.runtime.common.TornadoLogger;
import uk.ac.manchester.tornado.runtime.tasks.meta.TaskDataContext;

/**
 * An OpenCL kernel built for one device, ready to launch: it sets the kernel's arguments from a
 * {@link OCLKernelStackFrame}, writes the frame to the device and enqueues the NDRange.
 *
 * <p>
 * Argument order for kernels compiled from OpenCL C: the stack frame, the constant region, the
 * local region, the global atomics region, then the task's scalar parameters. SPIR-V kernels take
 * the stack frame followed directly by the parameters, with the frame passed again wherever the
 * task has a {@code KernelContext}.
 * </p>
 */
public class OCLInstalledCode implements TornadoInstalledCode {

    private final TornadoLogger logger = new TornadoLogger(OCLInstalledCode.class);

    private final String name;
    private final byte[] code;
    private final OCLDeviceContext deviceContext;
    private final OCLProgram program;
    private final OCLKernel kernel;
    private final OCLKernelScheduler scheduler;
    private final boolean isSPIRVBinary;
    private boolean valid;

    /** Staging for one by-value argument: every argument fits in 8 bytes. */
    private final ByteBuffer argument = ByteBuffer.allocate(Long.BYTES);
    /** The frame-write event a dependent launch waits on. */
    private final int[] frameWritten = new int[1];
    /** Global and local size of a single-work-item launch. */
    private final long[] oneWorkItem = { 1 };

    public OCLInstalledCode(String entryPoint, byte[] code, OCLDeviceContext deviceContext, OCLProgram program, OCLKernel kernel, boolean isSPIRVBinary) {
        this.name = entryPoint;
        this.code = code;
        this.deviceContext = deviceContext;
        this.program = program;
        this.kernel = kernel;
        this.isSPIRVBinary = isSPIRVBinary;
        this.scheduler = OCLScheduler.create(deviceContext);
        this.valid = kernel != null;
        argument.order(deviceContext.getByteOrder());
    }

    public String getName() {
        return name;
    }

    public byte[] getCode() {
        return code;
    }

    public String getGeneratedSourceCode() {
        return new String(code, StandardCharsets.UTF_8);
    }

    public OCLProgram getProgram() {
        return program;
    }

    public OCLKernel getKernel() {
        return kernel;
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

    @Override
    public void invalidate() {
        if (valid) {
            program.release(kernel);
            valid = false;
        }
    }

    @Override
    public int launchWithDependencies(long executionPlanId, KernelStackFrame frame, XPUBuffer atomicSpace, TaskDataContext meta, long batchThreads, int[] waitEvents) {
        return submitWithEvents(executionPlanId, (OCLKernelStackFrame) frame, atomicSpace, meta, waitEvents, batchThreads);
    }

    @Override
    public int launchWithoutDependencies(long executionPlanId, KernelStackFrame frame, XPUBuffer atomicSpace, TaskDataContext meta, long batchThreads) {
        submitWithoutEvents(executionPlanId, (OCLKernelStackFrame) frame, meta, batchThreads);
        return -1;
    }

    /**
     * Launches after {@code events}: the frame write waits on them and the kernel waits on the frame
     * write.
     *
     * @return the kernel's event
     */
    public int submitWithEvents(long executionPlanId, OCLKernelStackFrame frame, XPUBuffer atomicSpace, TaskDataContext meta, int[] events, long batchThreads) {
        guarantee(kernel != null, "kernel is null");
        logSubmission();
        setKernelArgs(executionPlanId, frame, meta);
        final int[] waitEvents = writeFrame(executionPlanId, frame, meta, events);

        if (meta == null) {
            return enqueue(executionPlanId, oneWorkItem, oneWorkItem, waitEvents, true);
        }
        if (meta.isParallel() || meta.isWorkerGridAvailable()) {
            return scheduler.submit(executionPlanId, kernel, meta, waitEvents, batchThreads);
        }
        if (meta.isDebug()) {
            printDeviceInfo(meta);
        }
        return meta.getGlobalWork() == null //
                ? enqueue(executionPlanId, oneWorkItem, oneWorkItem, waitEvents, true)
                : enqueue(executionPlanId, meta.getGlobalWork(), meta.getLocalWork(), waitEvents, true);
    }

    /**
     * Enqueues the frame write after {@code events} and returns what the launch must wait on: the event of
     * the write, or {@code events} if the device already has the frame.
     */
    private int[] writeFrame(long executionPlanId, OCLKernelStackFrame frame, TaskDataContext meta, int[] events) {
        int written = frame.enqueueWrite(executionPlanId, events);
        if (written == -1) {
            return events;
        }
        frameWritten[0] = written;
        recordFrameWrite(executionPlanId, written, meta, frame);
        return frameWritten;
    }

    private void submitWithoutEvents(long executionPlanId, OCLKernelStackFrame frame, TaskDataContext meta, long batchThreads) {
        if (kernel == null) {
            throw new TornadoRuntimeException("[ERROR] Generated Kernel is NULL. \nPlease report this issue to https://github.com/beehive-lab/TornadoVM");
        }
        logSubmission();
        setKernelArgs(executionPlanId, frame, meta);
        int written = frame.enqueueWrite(executionPlanId);
        if (written != -1) {
            recordFrameWrite(executionPlanId, written, meta, frame);
        }

        if (meta == null) {
            enqueue(executionPlanId, oneWorkItem, oneWorkItem, null, ProfilerActivation.isEnabled());
        } else if (meta.isParallel() || meta.isWorkerGridAvailable()) {
            scheduler.submit(executionPlanId, kernel, meta, batchThreads);
        } else {
            submitSequential(executionPlanId, meta);
        }
    }

    /** A task without a parallel loop or worker grid: one work item, or the ahead-of-time sizes when the task has them. */
    private void submitSequential(long executionPlanId, TaskDataContext meta) {
        if (meta.isThreadInfoEnabled()) {
            meta.printThreadDims();
        }
        boolean profiled = ProfilerActivation.isEnabled();
        long[] global = meta.getGlobalWork();
        int kernelEvent = global == null || global.length == 0 //
                ? enqueue(executionPlanId, oneWorkItem, oneWorkItem, null, profiled)
                : enqueue(executionPlanId, global, meta.getLocalWork(), null, profiled);
        if (profiled) {
            KernelProfiling.recordKernel(executionPlanId, meta, deviceContext.resolveEvent(executionPlanId, kernelEvent));
        }
    }

    private int enqueue(long executionPlanId, long[] global, long[] local, int[] waitEvents, boolean withEvent) {
        return deviceContext.enqueueNDRangeKernel(executionPlanId, kernel, 1, null, global, local, waitEvents, withEvent);
    }

    private void setKernelArgs(long executionPlanId, OCLKernelStackFrame frame, TaskDataContext meta) {
        int index = 0;
        setAddressArg(index++, frame.toBuffer());

        if (isSPIRVBinary) {
            for (KernelStackFrame.CallArgument arg : frame.getCallArguments()) {
                if (arg.value() instanceof KernelStackFrame.KernelContextArgument) {
                    setAddressArg(index++, frame.toBuffer());
                } else {
                    setValueArg(index++, arg.value());
                }
            }
            return;
        }

        if (meta != null && meta.getConstantSize() > 0) {
            kernel.setArg(index++, ByteBuffer.wrap(meta.getConstantData()));
        } else {
            setAddressArg(index++, frame.toConstantAddress());
        }

        if (meta != null && meta.getLocalSize() > 0) {
            logger.info("\tallocating %s of local memory", RuntimeUtilities.humanReadableByteCount(meta.getLocalSize(), true));
            kernel.setLocalRegion(index++, meta.getLocalSize());
        } else {
            kernel.setArgUnused(index++);
        }

        setAddressArg(index++, frame.toAtomicAddress(executionPlanId));

        // The KernelContext exists only on the Java side: OpenCL C kernels read work-item ids directly.
        for (KernelStackFrame.CallArgument arg : frame.getCallArguments()) {
            if (!(arg.value() instanceof KernelStackFrame.KernelContextArgument)) {
                setValueArg(index++, arg.value());
            }
        }
    }

    private void setAddressArg(int index, long address) {
        argument.clear();
        argument.putLong(address);
        kernel.setArg(index, argument);
    }

    private void setValueArg(int index, Object value) {
        if (!isBoxedPrimitive(value) && !value.getClass().isPrimitive()) {
            throw shouldNotReachHere();
        }
        argument.clear();
        PrimitiveSerialiser.put(argument, value);
        kernel.setArg(index, argument);
    }

    private void logSubmission() {
        if (DebugFlags.DEBUG.get()) {
            logger.info("kernel submitted: id=0x%x, method = %s, device =%s", kernel.getOclKernelID(), kernel.getName(), deviceContext.getDevice().getDeviceName());
        }
    }

    private static void printDeviceInfo(TaskDataContext meta) {
        System.out.println("Running on: ");
        System.out.println("\tPlatform: " + meta.getXPUDevice().getPlatformName());
        if (meta.getXPUDevice() instanceof OCLTornadoDevice device) {
            System.out.println("\tDevice  : " + device.getPhysicalDevice().getDeviceName());
        }
    }

    private void recordFrameWrite(long executionPlanId, int eventId, TaskDataContext meta, OCLKernelStackFrame frame) {
        if (!ProfilerActivation.isEnabled()) {
            return;
        }
        KernelProfiling.recordFrameWrite(executionPlanId, meta, deviceContext.resolveEvent(executionPlanId, eventId), frame.getSize());
    }
}
