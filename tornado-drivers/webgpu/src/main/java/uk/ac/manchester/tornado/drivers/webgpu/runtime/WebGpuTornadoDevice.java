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
package uk.ac.manchester.tornado.drivers.webgpu.runtime;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.enums.TornadoDeviceType;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoDeviceFP64NotSupported;
import uk.ac.manchester.tornado.api.exceptions.TornadoInternalError;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.internal.annotations.Vector;
import uk.ac.manchester.tornado.api.memory.DeviceBufferState;
import uk.ac.manchester.tornado.api.memory.TornadoMemoryProvider;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.options.RuntimeFlags;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.drivers.common.TornadoBufferProvider;
import uk.ac.manchester.tornado.drivers.common.mm.AtomicsBuffer;
import uk.ac.manchester.tornado.drivers.common.mm.ByteArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.CharArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.FloatArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.IntArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.LongArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.ShortArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.VectorWrapper;
import uk.ac.manchester.tornado.drivers.common.tc.TcKernels;
import uk.ac.manchester.tornado.drivers.common.tc.TcTargetDevice;
import uk.ac.manchester.tornado.drivers.webgpu.WebGpuDeviceContext;
import uk.ac.manchester.tornado.drivers.webgpu.WebGpuInstalledCode;
import uk.ac.manchester.tornado.drivers.webgpu.WebGpuKernelStackFrame;
import uk.ac.manchester.tornado.drivers.webgpu.WebGpuTargetDevice;
import uk.ac.manchester.tornado.drivers.webgpu.mm.WebGpuObjectBuffer;
import uk.ac.manchester.tornado.drivers.webgpu.mm.WebGpuSegmentBuffer;
import uk.ac.manchester.tornado.api.memory.NativeArrayLayouts;
import uk.ac.manchester.tornado.runtime.common.KernelStackFrame;
import uk.ac.manchester.tornado.runtime.common.ProfilerActivation;
import uk.ac.manchester.tornado.runtime.common.RuntimeUtilities;
import uk.ac.manchester.tornado.runtime.common.TornadoInstalledCode;
import uk.ac.manchester.tornado.runtime.common.TornadoSchedulingStrategy;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.common.XPUDeviceBufferState;
import uk.ac.manchester.tornado.runtime.tasks.CompilableTask;
import uk.ac.manchester.tornado.runtime.tasks.PrebuiltTask;
import uk.ac.manchester.tornado.runtime.tasks.meta.TaskDataContext;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;

/** A WebGPU device as the runtime uses it. */
public final class WebGpuTornadoDevice implements TornadoXPUDevice, TcTargetDevice {

    private static final String PLATFORM = "WebGPU";
    private static final Access[] ACCESS_TYPES = Access.values();

    private final WebGpuDeviceContext deviceContext;
    /** Scratch for {@link #countObjectsPerAccess}, indexed by {@link Access#ordinal()}. */
    private final int[] objectsPerAccess = new int[ACCESS_TYPES.length];
    private XPUBuffer atomicsBuffer;
    private ConcurrentHashMap<Object, Integer> mappingAtomics = new ConcurrentHashMap<>();

    public WebGpuTornadoDevice(WebGpuDeviceContext deviceContext) {
        this.deviceContext = deviceContext;
    }

    /** What the compiler may assume: WGSL has no double precision. */
    @Override
    public TargetCaps tcTarget() {
        var device = getPhysicalDevice();
        return new TargetCaps(TargetCaps.Dialect.WEBGPU, 0, false, device.hasHalfPrecision(), device.getMaxThreadsPerBlock(), (int) device.getDeviceLocalMemorySize(), device.subgroupSize(), false,
                0);
    }

    // Code

    @Override
    public TornadoInstalledCode installCode(long executionPlanId, SchedulableTask task) {
        return switch (task) {
            case CompilableTask executable -> {
                if (executable.meta().isStrictFloatingPoint()) {
                    throw new TornadoBailoutRuntimeException("[ERROR] Task " + task.getId() + ": strict floating point is not available on the WebGPU backend, because WGSL lets a device fuse "
                            + "multiplications and additions and assume that no value is infinite or NaN");
                }
                var cached = task.shouldCompile() ? null : deviceContext.installed(executionPlanId, task.getId(), executable.getMethod().getName());
                yield cached != null ? cached : TcKernels.compile(executable, tcTarget(), (entry, source) -> install(executionPlanId, task, executable.meta(), executable.getMethod().getName(), entry, source));
            }
            case PrebuiltTask prebuilt -> {
                var entry = prebuilt.getEntryPoint();
                var cached = deviceContext.installed(executionPlanId, task.getId(), entry);
                yield cached != null ? cached : install(executionPlanId, task, prebuilt.meta(), entry, entry, prebuiltSource(prebuilt));
            }
            default -> throw new TornadoRuntimeException("[ERROR] Task of unknown type: " + task.getClass().getName());
        };
    }

    private static byte[] prebuiltSource(PrebuiltTask task) {
        var path = Path.of(task.getFilename());
        try {
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new TornadoRuntimeException("Cannot read the prebuilt kernel file " + path.toAbsolutePath() + " of task " + task.getId(), e);
        }
    }

    private WebGpuInstalledCode install(long executionPlanId, SchedulableTask task, TaskDataContext meta, String method, String entry, byte[] source) {
        if (meta.isPrintKernelEnabled()) {
            RuntimeUtilities.dumpKernel(source);
        }
        var code = new WebGpuInstalledCode(deviceContext, entry, new String(source, StandardCharsets.UTF_8));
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
        return new WebGpuKernelStackFrame();
    }

    @Override
    public TornadoSchedulingStrategy getPreferredSchedule() {
        return TornadoSchedulingStrategy.PER_ACCELERATOR_ITERATION;
    }

    // Data

    private XPUBuffer createBuffer(Object object, long batchSize, Access access) {
        return switch (object) {
            case float[] _ -> new FloatArrayWrapper(deviceContext, batchSize, access);
            case int[] _ -> new IntArrayWrapper(deviceContext, batchSize, access);
            case short[] _ -> new ShortArrayWrapper(deviceContext, batchSize, access);
            case byte[] _ -> new ByteArrayWrapper(deviceContext, batchSize, access);
            case long[] _ -> new LongArrayWrapper(deviceContext, batchSize, access);
            case char[] _ -> new CharArrayWrapper(deviceContext, batchSize, access);
            case double[] _ -> throw new TornadoDeviceFP64NotSupported("The WebGPU backend does not support FP64 (double)");
            case DoubleArray _ -> throw new TornadoDeviceFP64NotSupported("The WebGPU backend does not support FP64 (double)");
            case AtomicInteger _ -> new AtomicsBuffer(new int[0], deviceContext, deviceContext, access);
            case MemorySegment _ -> new WebGpuSegmentBuffer(deviceContext, access, 1);
            case Object array when array.getClass().isArray() -> throw new TornadoRuntimeException("[ERROR] The WebGPU backend does not support arrays of type " + array.getClass().getTypeName());
            case Object vector when vector.getClass().getAnnotation(Vector.class) != null -> new VectorWrapper(deviceContext, vector, batchSize, access);
            default -> {
                var elementSize = NativeArrayLayouts.elementSizeOf(object);
                yield elementSize.isPresent() ? new WebGpuSegmentBuffer(deviceContext, access, elementSize.getAsInt()) : new WebGpuObjectBuffer(deviceContext, access);
            }
        };
    }

    /**
     * Counts the objects of each access type, indexed by {@link Access#ordinal()}. The array is a
     * field reused on every call rather than a fresh map: this runs on every execution, and
     * {@link #allocateObjects} (its only caller) is synchronized.
     */
    private int[] countObjectsPerAccess(Access[] accesses) {
        Arrays.fill(objectsPerAccess, 0);
        for (Access access : accesses) {
            objectsPerAccess[access.ordinal()]++;
        }
        return objectsPerAccess;
    }

    @Override
    public synchronized long allocateObjects(Object[] objects, long batchSize, DeviceBufferState[] states, Access[] accesses) {
        TornadoBufferProvider bufferProvider = deviceContext.getBufferProvider();
        int[] distinctAccesses = countObjectsPerAccess(accesses);
        for (Access access : ACCESS_TYPES) {
            int numOfObjectsForAccessType = distinctAccesses[access.ordinal()];
            if (numOfObjectsForAccessType > 0 && !bufferProvider.isNumFreeBuffersAvailable(numOfObjectsForAccessType, access)) {
                bufferProvider.resetBuffers(access);
            }
        }

        long allocatedSpace = 0L;
        for (int i = 0; i < objects.length; i++) {
            if (!reuseBatchBuffer(batchSize, accesses[i], bufferProvider, distinctAccesses, states[i])) {
                allocatedSpace += allocate(objects[i], batchSize, states[i], accesses[i]);
            } else if (batchSize != 0 && states[i].hasObjectBuffer()) {
                // Reusing the object's existing buffer skips allocate(), which is what normally
                // refreshes the sub-region size. Without this the buffer keeps the sub-region of the
                // LAST chunk it held (e.g. a smaller remainder chunk from a previous execution), and
                // subsequent transfers silently copy too few bytes.
                states[i].getXPUBuffer().setSizeSubRegion(batchSize);
            }
        }
        return allocatedSpace;
    }

    private boolean reuseBatchBuffer(long batchSize, Access access, TornadoBufferProvider bufferProvider, int[] distinctAccesses, DeviceBufferState state) {
        // A state with no buffer of its own has nothing to reuse: reuseBufferForBatchProcessing()
        // answers the global question "is a buffer of this size and access already in use", which is
        // true as soon as any other object of the same access type holds one. Treating that as "this
        // object may reuse its buffer" leaves the object unallocated, and the LAUNCH that follows
        // dereferences a null device buffer - which is what a batched graph with more than one
        // output used to do on its second chunk.
        if (batchSize != 0 && state.hasObjectBuffer()) {
            int numberOfBuffersForAccessType = distinctAccesses[access.ordinal()];
            // if there is a buffer available in the used-list with the same access type, reuse it
            if (bufferProvider.reuseBufferForBatchProcessing(batchSize, access, numberOfBuffersForAccessType)) {
                state.markBufferAsReused();
                return true;
            }
        }
        return false;
    }

    private XPUBuffer newDeviceBufferAllocation(Object object, long batchSize, DeviceBufferState deviceObjectState, Access access) {
        final XPUBuffer buffer;
        TornadoInternalError.guarantee(deviceObjectState.isAtomicRegionPresent() || !deviceObjectState.hasObjectBuffer() || batchSize != 0, "A device memory leak might be occurring.");
        buffer = createBuffer(object, batchSize, access);
        try {
            buffer.allocate(object, batchSize, access);
        } catch (RuntimeException allocationFailure) {
            try {
                buffer.markAsFreeBuffer();
                if (RuntimeFlags.DEALLOCATE_BUFFERS.get()) {
                    buffer.deallocate();
                }
            } catch (RuntimeException cleanupFailure) {
                allocationFailure.addSuppressed(cleanupFailure);
            }
            throw allocationFailure;
        }
        // The state takes the buffer only once it is allocated: a failed allocation (out of device
        // memory) must not leave the state holding a buffer whose address is the unallocated sentinel.
        // A retry of the plan would otherwise reuse it (a locked FIRST_EXECUTION input: a copy to
        // address -1 that crashes the JVM in the driver) or stop at the guarantee above.
        deviceObjectState.setXPUBuffer(buffer);
        return buffer;
    }

    @Override
    public long allocate(Object object, long batchSize, DeviceBufferState state, Access access) {
        XPUBuffer buffer;
        if (state.hasObjectBuffer() && state.isLockedBuffer()) {
            buffer = state.getXPUBuffer();
            if (batchSize != 0) {
                buffer.setSizeSubRegion(batchSize);
            }
        } else {
            buffer = newDeviceBufferAllocation(object, batchSize, state, access);
        }
        if (buffer instanceof AtomicsBuffer) {
            state.setAtomicRegion();
        }
        return buffer.getAllocatedSize();
    }

    @Override
    public synchronized long deallocate(DeviceBufferState deviceBufferState) {
        long deallocatedSpace = 0L;
        if (deviceBufferState.isLockedBuffer()) {
            return deallocatedSpace;
        }
        deviceBufferState.getXPUBuffer().markAsFreeBuffer();
        if (RuntimeFlags.DEALLOCATE_BUFFERS.get()) {
            deallocatedSpace = deviceBufferState.getXPUBuffer().deallocate();
        }
        deviceBufferState.setContents(false);
        deviceBufferState.setXPUBuffer(null);
        return deallocatedSpace;
    }

    @Override
    public List<Integer> ensurePresent(long executionPlanId, Object object, DeviceBufferState state, int[] events, long batchSize, long offset) {
        if (!state.hasContent()) {
            state.setContents(true);
            return state.getXPUBuffer().enqueueWrite(executionPlanId, object, batchSize, offset, events, events == null);
        }
        // return a NULL list
        return null;
    }

    @Override
    public List<Integer> streamIn(long executionPlanId, Object object, long batchSize, long offset, DeviceBufferState state, int[] events) {
        state.setContents(true);
        return state.getXPUBuffer().enqueueWrite(executionPlanId, object, batchSize, offset, events, events == null);
    }

    @Override
    public int streamOut(long executionPlanId, Object object, long offset, DeviceBufferState state, int[] events) {
        TornadoInternalError.guarantee(state.hasObjectBuffer(), "invalid variable");
        final boolean returnEvent = returnCopyOutEvent(events);
        int event = state.getXPUBuffer().enqueueRead(executionPlanId, object, offset, events, returnEvent);
        return returnEvent ? event : -1;
    }

    /**
     * A copy-out hands its event back when the caller tracks dependencies, and also when
     * profiling: the interpreter can only record COPY_OUT_TIME for a read that returns an
     * event to time. The wait list itself is still applied only when {@code events} is
     * non-null, so the profiler does not change the ordering of the read.
     */
    private static boolean returnCopyOutEvent(int[] events) {
        return events != null || ProfilerActivation.isEnabled();
    }

    @Override
    public int streamOutBlocking(long executionPlanId, Object object, long hostOffset, DeviceBufferState state, int[] events) {
        long partialCopySize = state.getPartialCopySize();
        if (state.isAtomicRegionPresent()) {
            // Read for Atomics
            int eventID = state.getXPUBuffer().enqueueRead(executionPlanId, null, 0, null, false);
            if (object instanceof AtomicInteger ai) {
                int[] arr = getAtomic().getIntBuffer();
                int indexFromGlobalRegion = mappingAtomics.get(object);
                ((AtomicInteger) object).set(arr[indexFromGlobalRegion]);
            }
            return eventID;
        } else {
            // Read for any other buffer that is not an atomic buffer
            TornadoInternalError.guarantee(state.hasObjectBuffer(), "invalid variable");
            return state.getXPUBuffer().read(executionPlanId, object, hostOffset, partialCopySize, events, events == null);
        }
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
        deviceContext.finish();
    }

    @Override
    public void flush(long executionPlanId) {
        // commands are submitted when they are given
    }

    @Override
    public void flushEvents(long executionPlanId) {
        // commands are submitted when they are given
    }

    @Override
    public void dumpEvents(long executionPlanId) {
        // the profiler reports the events
    }

    // Atomics: the AtomicIntegers of a kernel are slots of one region

    @Override
    public XPUBuffer createOrReuseAtomicsBuffer(int[] array, Access access) {
        if (atomicsBuffer == null) {
            atomicsBuffer = new AtomicsBuffer(array, deviceContext, deviceContext, access);
        }
        atomicsBuffer.setIntBuffer(array);
        return atomicsBuffer;
    }

    @Override
    public int[] checkAtomicsForTask(SchedulableTask task) {
        if (TcKernels.ATOMICS.containsKey(task.meta().getCompiledResolvedJavaMethod())) {
            ArrayList<Integer> values = TcKernels.ATOMICS.get(task.meta().getCompiledResolvedJavaMethod());
            int[] atomicsArray = new int[values.size()];
            int j = 0;
            for (Integer i : values) {
                atomicsArray[j++] = i;
            }
            return atomicsArray;
        } else {
            return null;
        }
    }

    @Override
    public int[] checkAtomicsForTask(SchedulableTask task, int[] array, int paramIndex, Object value) {
        if (value instanceof AtomicInteger ai) {
            Object compiledResolvedJavaMethod = task.meta().getCompiledResolvedJavaMethod();
            if (TcKernels.ATOMIC_PARAMETERS.containsKey(compiledResolvedJavaMethod)) {
                HashMap<Integer, Integer> values = TcKernels.ATOMIC_PARAMETERS.get(compiledResolvedJavaMethod);
                int index = values.get(paramIndex);
                array[index] = ai.get();
            }
        }
        return array;
    }

    @Override
    public int[] updateAtomicRegionAndObjectState(SchedulableTask task, int[] array, int paramIndex, Object value, XPUDeviceBufferState atomicState) {
        int[] atomicsArray = checkAtomicsForTask(task, array, paramIndex, value);
        mappingAtomics.put(value, getAtomicsGlobalIndexForTask(task, paramIndex));
        XPUBuffer xpuBufferForAtomic = atomicState.getXPUBuffer();
        xpuBufferForAtomic.setIntBuffer(atomicsArray);
        this.atomicsBuffer = xpuBufferForAtomic;
        atomicState.setAtomicRegion(xpuBufferForAtomic);
        return atomicsArray;
    }

    @Override
    public int getAtomicsGlobalIndexForTask(SchedulableTask task, int paramIndex) {
        if (TcKernels.ATOMIC_PARAMETERS.containsKey(task.meta().getCompiledResolvedJavaMethod())) {
            HashMap<Integer, Integer> values = TcKernels.ATOMIC_PARAMETERS.get(task.meta().getCompiledResolvedJavaMethod());
            return values.get(paramIndex);
        }
        return -1;
    }

    @Override
    public boolean checkAtomicsParametersForTask(SchedulableTask task) {
        return TcKernels.ATOMIC_PARAMETERS.containsKey(task.meta().getCompiledResolvedJavaMethod());
    }

    @Override
    public void setAtomicRegion(XPUBuffer bufferAtomics) {
        atomicsBuffer = bufferAtomics;
    }

    @Override
    public XPUBuffer getAtomic() {
        return atomicsBuffer;
    }

    @Override
    public void setAtomicsMapping(ConcurrentHashMap<Object, Integer> mappingAtomics) {
        this.mappingAtomics = mappingAtomics;
    }

    // The device

    @Override
    public void ensureLoaded(long executionPlanId) {
        // the first command opens the device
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
    public WebGpuDeviceContext getDeviceContext() {
        return deviceContext;
    }

    @Override
    public WebGpuTargetDevice getPhysicalDevice() {
        return deviceContext.getDevice();
    }

    @Override
    public TornadoMemoryProvider getMemoryProvider() {
        return deviceContext.getMemoryManager();
    }

    @Override
    public TornadoDeviceType getDeviceType() {
        return getPhysicalDevice().type();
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
        return TornadoVMBackendType.WEBGPU;
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof WebGpuTornadoDevice other && other.deviceContext == deviceContext;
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
