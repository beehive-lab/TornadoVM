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
package uk.ac.manchester.tornado.drivers.neuron.runtime;

import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import uk.ac.manchester.tornado.api.types.matrix.MatrixFragmentCaps;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.enums.TornadoDeviceType;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoDeviceFP64NotSupported;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.DeviceBufferState;
import uk.ac.manchester.tornado.api.memory.TornadoMemoryProvider;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.profiler.ProfilerType;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.drivers.common.tc.TcKernels;
import uk.ac.manchester.tornado.drivers.common.tc.TcTargetDevice;
import uk.ac.manchester.tornado.drivers.common.tc.TensorFields;
import uk.ac.manchester.tornado.drivers.neuron.NeuronBuffer;
import uk.ac.manchester.tornado.drivers.neuron.NeuronObjectBuffer;
import uk.ac.manchester.tornado.drivers.neuron.NeuronDeviceContext;
import uk.ac.manchester.tornado.drivers.neuron.NeuronInstalledCode;
import uk.ac.manchester.tornado.drivers.neuron.NeuronKernelStackFrame;
import uk.ac.manchester.tornado.drivers.neuron.NeuronTargetDevice;
import uk.ac.manchester.tornado.runtime.common.KernelStackFrame;
import uk.ac.manchester.tornado.runtime.common.ProfilerActivation;
import uk.ac.manchester.tornado.runtime.common.TornadoInstalledCode;
import uk.ac.manchester.tornado.runtime.common.TornadoSchedulingStrategy;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.common.XPUDeviceBufferState;
import uk.ac.manchester.tornado.runtime.tasks.CompilableTask;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;

/**
 * A NeuronCore as the runtime uses it. Kernels run as tensor programs. Every command finishes before
 * its call returns, so there is nothing to wait for or to flush.
 */
public final class NeuronTornadoDevice implements TornadoXPUDevice, TcTargetDevice {

    private static final String PLATFORM = "AWS Neuron";

    private final NeuronDeviceContext deviceContext;

    public NeuronTornadoDevice(NeuronDeviceContext deviceContext) {
        this.deviceContext = deviceContext;
    }

    @Override
    public TargetCaps tcTarget() {
        return TargetCaps.NEURON_CORE;
    }

    // Code

    @Override
    public TornadoInstalledCode installCode(long executionPlanId, SchedulableTask task) {
        if (!(task instanceof CompilableTask executable)) {
            throw new TornadoBailoutRuntimeException("[ERROR] Task " + task.getId() + ": prebuilt kernels are not supported on the Neuron backend");
        }
        var method = executable.getMethod().getName();
        var cached = deviceContext.installed(executionPlanId, task.getId(), method);
        if (cached != null && !task.shouldCompile()) {
            return cached;
        }
        var meta = executable.meta();
        var code = new NeuronInstalledCode(deviceContext, TcKernels.compileTensorKernel(executable, tcTarget()));
        var profiler = executable.getProfiler();
        profiler.start(ProfilerType.TASK_COMPILE_DRIVER_TIME, meta.getId());
        code.prepare(meta, executable.getBatchThreads());
        profiler.stop(ProfilerType.TASK_COMPILE_DRIVER_TIME, meta.getId());
        profiler.sum(ProfilerType.TOTAL_DRIVER_COMPILE_TIME, profiler.getTaskTimer(ProfilerType.TASK_COMPILE_DRIVER_TIME, meta.getId()));
        deviceContext.install(executionPlanId, task.getId(), method, code);
        return code;
    }

    @Override
    public TornadoInstalledCode getCodeFromCache(long executionPlanId, SchedulableTask task) {
        return deviceContext.installed(executionPlanId, task.getId(), task.getTaskName());
    }

    @Override
    public boolean isFullJITMode(long executionPlanId, SchedulableTask task) {
        return false;
    }

    @Override
    public KernelStackFrame createKernelStackFrame(long executionPlanId, int numArgs, Access access) {
        return new NeuronKernelStackFrame();
    }

    @Override
    public TornadoSchedulingStrategy getPreferredSchedule() {
        return TornadoSchedulingStrategy.PER_ACCELERATOR_ITERATION;
    }

    // Data

    @Override
    public long allocate(Object object, long batchSize, DeviceBufferState state, Access access) {
        if (object instanceof KernelContext) {
            state.setXPUBuffer(NeuronBuffer.empty(deviceContext));
        } else if (!keepsBuffer(object, batchSize, state)) {
            if (object instanceof double[] || object instanceof DoubleArray) {
                throw new TornadoDeviceFP64NotSupported("The Neuron backend does not support FP64 (double)");
            }
            boolean fields = TensorFields.isObject(object);
            if (!fields && !NeuronBuffer.accepts(object)) {
                throw new TornadoRuntimeException("[ERROR] The Neuron backend supports TornadoVM arrays, vectors and matrices, Java arrays of primitives and objects of these, not "
                        + object.getClass().getName());
            }
            XPUBuffer buffer = fields ? new NeuronObjectBuffer(deviceContext) : new NeuronBuffer(deviceContext, object);
            buffer.allocate(object, batchSize, access);
            state.setXPUBuffer(buffer);
        }
        return state.getXPUBuffer().size();
    }

    /** Whether the buffer {@code object} has can be used again. A program takes arrays of one size, so a smaller last batch needs another buffer. */
    private static boolean keepsBuffer(Object object, long batchSize, DeviceBufferState state) {
        if (!state.hasObjectBuffer() || !state.isLockedBuffer() && batchSize == 0) {
            return false;
        }
        if (state.getXPUBuffer() instanceof NeuronBuffer buffer && !buffer.holds(object, batchSize)) {
            buffer.markAsFreeBuffer();
            return false;
        }
        return true;
    }

    @Override
    public synchronized long allocateObjects(Object[] objects, long batchSize, DeviceBufferState[] states, Access[] accesses) {
        long bytes = 0;
        for (int i = 0; i < objects.length; i++) {
            bytes += allocate(objects[i], batchSize, states[i], accesses[i]);
        }
        return bytes;
    }

    @Override
    public synchronized long deallocate(DeviceBufferState state) {
        if (state.isLockedBuffer()) {
            return 0;
        }
        state.getXPUBuffer().markAsFreeBuffer();
        long freed = state.getXPUBuffer().deallocate();
        state.setContents(false);
        state.setXPUBuffer(null);
        return freed;
    }

    @Override
    public List<Integer> ensurePresent(long executionPlanId, Object object, DeviceBufferState state, int[] events, long batchSize, long hostOffset) {
        return state.hasContent() ? null : streamIn(executionPlanId, object, batchSize, hostOffset, state, events);
    }

    @Override
    public List<Integer> streamIn(long executionPlanId, Object object, long batchSize, long hostOffset, DeviceBufferState state, int[] events) {
        state.setContents(true);
        return state.getXPUBuffer().enqueueWrite(executionPlanId, object, batchSize, hostOffset, events, events == null);
    }

    @Override
    public int streamOut(long executionPlanId, Object object, long hostOffset, DeviceBufferState state, int[] events) {
        return streamOutBlocking(executionPlanId, object, hostOffset, state, events);
    }

    @Override
    public int streamOutBlocking(long executionPlanId, Object object, long hostOffset, DeviceBufferState state, int[] events) {
        return state.getXPUBuffer().read(executionPlanId, object, hostOffset, state.getPartialCopySize(), events, events == null);
    }

    @Override
    public void mapDeviceRegion(long executionPlanId, Object destArray, Object srcArray, DeviceBufferState deviceStateSrc, DeviceBufferState deviceStateDest, long offset) {
        deviceStateDest.getXPUBuffer().mapOnDeviceMemoryRegion(executionPlanId, deviceStateSrc.getXPUBuffer(), offset);
    }

    // Events

    @Override
    public Event resolveEvent(long executionPlanId, int event) {
        return deviceContext.event(event);
    }

    @Override
    public int enqueueBarrier(long executionPlanId) {
        return deviceContext.lastEvent();
    }

    @Override
    public int enqueueBarrier(long executionPlanId, int[] events) {
        return deviceContext.lastEvent();
    }

    @Override
    public int enqueueMarker(long executionPlanId) {
        return deviceContext.lastEvent();
    }

    @Override
    public int enqueueMarker(long executionPlanId, int[] events) {
        return deviceContext.lastEvent();
    }

    @Override
    public void sync(long executionPlanId) {
        // every command has finished
    }

    @Override
    public void flush(long executionPlanId) {
        // every command has finished
    }

    @Override
    public void flushEvents(long executionPlanId) {
        // every command has finished
    }

    @Override
    public void dumpEvents(long executionPlanId) {
        // the profiler reports the events
    }

    // An AtomicInteger is an array of one int here, not a slot of a region that all of them share

    @Override
    public XPUBuffer createOrReuseAtomicsBuffer(int[] arr, Access access) {
        throw new TornadoRuntimeException("[ERROR] The Neuron backend has no region for atomics");
    }

    @Override
    public int[] checkAtomicsForTask(SchedulableTask task) {
        return null;
    }

    @Override
    public int[] checkAtomicsForTask(SchedulableTask task, int[] array, int paramIndex, Object value) {
        return array;
    }

    @Override
    public int[] updateAtomicRegionAndObjectState(SchedulableTask task, int[] array, int paramIndex, Object value, XPUDeviceBufferState objectState) {
        return array;
    }

    @Override
    public int getAtomicsGlobalIndexForTask(SchedulableTask task, int paramIndex) {
        return -1;
    }

    @Override
    public boolean checkAtomicsParametersForTask(SchedulableTask task) {
        return false;
    }

    @Override
    public void setAtomicRegion(XPUBuffer bufferAtomics) {
        // there is none
    }

    @Override
    public XPUBuffer getAtomic() {
        return null;
    }

    @Override
    public void setAtomicsMapping(ConcurrentHashMap<Object, Integer> mappingAtomics) {
        // there is none
    }

    // The device

    @Override
    public void ensureLoaded(long executionPlanId) {
        // the runtime was initialised when the device was found
    }

    @Override
    public void enableThreadSharing() {
        // threads share the device context already
    }

    @Override
    public void clean() {
        new HashSet<>(deviceContext.getRegisteredPlanIds()).forEach(deviceContext::reset);
        ProfilerActivation.disableFromApi();
    }

    @Override
    public String getDeviceName() {
        return deviceContext.getDeviceName();
    }

    @Override
    public String getDescription() {
        return getPhysicalDevice().getDeviceName();
    }

    @Override
    public String getPlatformName() {
        return PLATFORM;
    }

    @Override
    public NeuronDeviceContext getDeviceContext() {
        return deviceContext;
    }

    @Override
    public NeuronTargetDevice getPhysicalDevice() {
        return deviceContext.getDevice();
    }

    @Override
    public TornadoMemoryProvider getMemoryProvider() {
        return deviceContext.getMemoryManager();
    }

    /** Matrix fragments become matrix products of tensors, whatever the fragments' layout. */
    @Override
    public MatrixFragmentCaps getMatrixFragmentCaps() {
        var portable = MatrixFragmentCaps.PORTABLE;
        return new MatrixFragmentCaps(portable.groupSize(), portable.elementsPerLane(), !MatrixFragmentCaps.portableForced());
    }

    @Override
    public TornadoDeviceType getDeviceType() {
        return TornadoDeviceType.ACCELERATOR;
    }

    @Override
    public long getMaxAllocMemory() {
        return getPhysicalDevice().getDeviceMaxAllocationSize();
    }

    @Override
    public long getMaxGlobalMemory() {
        return getPhysicalDevice().getDeviceGlobalMemorySize();
    }

    @Override
    public long getDeviceLocalMemorySize() {
        return getPhysicalDevice().getDeviceLocalMemorySize();
    }

    @Override
    public long[] getDeviceMaxWorkgroupDimensions() {
        return getPhysicalDevice().getDeviceMaxWorkItemSizes();
    }

    @Override
    public String getDeviceOpenCLCVersion() {
        return "N/A";
    }

    @Override
    public Object getDeviceInfo() {
        return getPhysicalDevice().getDeviceInfo();
    }

    @Override
    public int getBackendIndex() {
        return deviceContext.getDriverIndex();
    }

    @Override
    public TornadoVMBackendType getTornadoVMBackend() {
        return TornadoVMBackendType.NEURON;
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof NeuronTornadoDevice other && other.deviceContext == deviceContext;
    }

    @Override
    public int hashCode() {
        return deviceContext.hashCode();
    }

    @Override
    public String toString() {
        return " [" + PLATFORM + "] -- " + getPhysicalDevice().getDeviceName();
    }
}
