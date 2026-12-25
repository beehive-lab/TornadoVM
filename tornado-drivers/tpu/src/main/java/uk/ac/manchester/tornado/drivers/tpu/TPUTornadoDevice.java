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

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.enums.TornadoDeviceType;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoInternalError;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.DeviceBufferState;
import uk.ac.manchester.tornado.api.memory.NativeArrayLayouts;
import uk.ac.manchester.tornado.api.memory.TornadoMemoryProvider;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.options.RuntimeFlags;
import uk.ac.manchester.tornado.api.tile.TileContext;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.api.types.common.PrimitiveStorage;
import uk.ac.manchester.tornado.drivers.common.mm.ByteArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.CharArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.DoubleArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.FloatArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.IntArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.LongArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.ShortArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.tc.TcKernels;
import uk.ac.manchester.tornado.drivers.common.tc.TcTargetDevice;
import uk.ac.manchester.tornado.drivers.common.utils.EventDescriptor;
import uk.ac.manchester.tornado.runtime.TornadoCoreRuntime;
import uk.ac.manchester.tornado.runtime.common.KernelArrayLength;
import uk.ac.manchester.tornado.runtime.common.KernelStackFrame;
import uk.ac.manchester.tornado.runtime.common.ProfilerActivation;
import uk.ac.manchester.tornado.runtime.common.TornadoInstalledCode;
import uk.ac.manchester.tornado.runtime.common.TornadoSchedulingStrategy;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.common.WrappedArray;
import uk.ac.manchester.tornado.runtime.common.XPUDeviceBufferState;
import uk.ac.manchester.tornado.runtime.tasks.CompilableTask;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloEmitter;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;

/** A TPU: tasks are compiled to XLA HLO modules, which a PJRT plugin compiles and runs. */
public final class TPUTornadoDevice implements TornadoXPUDevice, TcTargetDevice {

    private final TPUDeviceContext context;

    TPUTornadoDevice(TPUDeviceContext context) {
        this.context = context;
    }

    // ------------------------------------------------------------------- compilation

    @Override
    public TargetCaps tcTarget() {
        return TargetCaps.TPU;
    }

    @Override
    public TornadoInstalledCode installCode(long executionPlanId, SchedulableTask task) {
        if (!(task instanceof CompilableTask executable)) {
            throw new TornadoRuntimeException("[ERROR] The TPU backend runs only Java kernels; " + task.getId() + " is a prebuilt task");
        }
        Method method = executable.getMethod();
        if (!task.shouldCompile()) {
            var installed = context.getInstalledCode(executionPlanId, task.getId(), method.getName());
            if (installed != null) {
                return installed;
            }
        }
        boolean objects = Arrays.stream(executable.getArguments()).anyMatch(TPUTornadoDevice::isObject);
        var code = objects ? new TPUInstalledCode(context, TcKernels.compileTensorKernel(executable, tcTarget()).code())
                : (TPUInstalledCode) TcKernels.compile(executable, tcTarget(), (entry, source) -> new TPUInstalledCode(context, entry, new String(source, StandardCharsets.UTF_8)));
        compileModule(executable, code);
        context.install(executionPlanId, task.getId(), method.getName(), code);
        return code;
    }

    /** Compiles the module of the first launch now, while the runtime can still run the task on the host instead. */
    private static void compileModule(CompilableTask task, TPUInstalledCode code) {
        long batchThreads = task.getBatchThreads();
        var arguments = task.getArguments();
        try {
            var lengths = Arrays.stream(code.getLengthArguments()).mapToObj(i -> KernelArrayLength.of(arguments[i], batchThreads)).toList();
            // Compared by identity, as arrays do not define equality.
            var same = Arrays.stream(code.getLengthArguments()).mapToObj(i -> arguments[i]).toList();
            code.module(task.meta(), batchThreads, lengths, same);
        } catch (HloEmitter.UnsupportedException e) {
            throw new TornadoBailoutRuntimeException("[ERROR] The TPU backend cannot compile task " + task.getId() + ": " + e.getMessage());
        }
    }

    @Override
    public TornadoInstalledCode getCodeFromCache(long executionPlanId, SchedulableTask task) {
        return context.getInstalledCode(executionPlanId, task.getId(), task.getTaskName());
    }

    @Override
    public boolean isFullJITMode(long executionPlanId, SchedulableTask task) {
        return false;
    }

    @Override
    public KernelStackFrame createKernelStackFrame(long executionPlanId, int numArgs, Access access) {
        return new TPUKernelStackFrame();
    }

    @Override
    public TornadoSchedulingStrategy getPreferredSchedule() {
        return TornadoSchedulingStrategy.PER_ACCELERATOR_ITERATION;
    }

    // ------------------------------------------------------------------- AtomicInteger: an array of one int here, not a slot of a region that all share

    @Override
    public XPUBuffer createOrReuseAtomicsBuffer(int[] array, Access access) {
        throw new TornadoRuntimeException("[ERROR] The TPU backend has no region for atomics");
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
        // There is none.
    }

    @Override
    public Object getAtomic() {
        return null;
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setAtomicsMapping(ConcurrentHashMap<Object, Integer> mappingAtomics) {
        // Nothing to map.
    }

    // ------------------------------------------------------------------- memory

    /** Whether {@code argument} is passed field by field, or as the array of one {@code int} that an {@code AtomicInteger} is. */
    private static boolean isObject(Object argument) {
        return !(argument instanceof KernelContext || argument instanceof TileContext || argument instanceof PrimitiveStorage<?>) && TPUObjectBuffer.accepts(argument);
    }

    private XPUBuffer createDeviceBuffer(Object object, long batchSize, Access access) {
        return switch (object) {
            case float[] a -> new FloatArrayWrapper(context, batchSize, access);
            case int[] a -> new IntArrayWrapper(context, batchSize, access);
            case double[] a -> new DoubleArrayWrapper(context, batchSize, access);
            case long[] a -> new LongArrayWrapper(context, batchSize, access);
            case short[] a -> new ShortArrayWrapper(context, batchSize, access);
            case byte[] a -> new ByteArrayWrapper(context, batchSize, access);
            case char[] a -> new CharArrayWrapper(context, batchSize, access);
            case TornadoNativeArray a when !a.isDeviceView() && NativeArrayLayouts.elementSizeOf(a).isPresent() ->
                new TPUMemorySegmentWrapper(context, batchSize, access, NativeArrayLayouts.elementSizeOf(a).getAsInt());
            case PrimitiveStorage<?> s -> new TPUWrappedArrayBuffer(createDeviceBuffer(WrappedArray.of(s), batchSize, access));
            case KernelContext c -> new TPUContextBuffer();
            case TileContext c -> new TPUContextBuffer();
            case Object o when isObject(o) -> new TPUObjectBuffer(array -> createDeviceBuffer(array, 0, access));
            default -> throw new TornadoRuntimeException("[ERROR] The TPU backend takes arrays of primitives, TornadoVM's native arrays, vectors, images, matrices and objects of these, not " + object.getClass().getName());
        };
    }

    @Override
    public synchronized long allocateObjects(Object[] objects, long batchSize, DeviceBufferState[] states, Access[] accesses) {
        var provider = context.getBufferProvider();
        for (var access : Access.values()) {
            int count = (int) Arrays.stream(accesses).filter(a -> a == access).count();
            if (count > 0 && !provider.isNumFreeBuffersAvailable(count, access)) {
                provider.resetBuffers(access);
            }
        }
        long allocated = 0;
        for (int i = 0; i < objects.length; i++) {
            allocated += allocate(objects[i], batchSize, states[i], accesses[i]);
        }
        return allocated;
    }

    @Override
    public long allocate(Object object, long batchSize, DeviceBufferState state, Access access) {
        if (state.hasObjectBuffer() && (state.isLockedBuffer() || batchSize != 0 && state.getXPUBuffer().size() >= batchSize)) {
            if (batchSize != 0) {
                state.getXPUBuffer().setSizeSubRegion(batchSize);
            }
            return state.getXPUBuffer().getAllocatedSize();
        }
        TornadoInternalError.guarantee(!state.hasObjectBuffer() || batchSize != 0, "A device memory leak might be occurring.");
        if (state.hasObjectBuffer()) {
            state.getXPUBuffer().markAsFreeBuffer();
        }
        var buffer = createDeviceBuffer(object, batchSize, access);
        // The state takes the buffer only once it is allocated.
        buffer.allocate(object, batchSize, access);
        state.setXPUBuffer(buffer);
        return buffer.getAllocatedSize();
    }

    @Override
    public synchronized long deallocate(DeviceBufferState state) {
        if (state.isLockedBuffer()) {
            return 0;
        }
        long freed = 0;
        state.getXPUBuffer().markAsFreeBuffer();
        if (RuntimeFlags.DEALLOCATE_BUFFERS.get()) {
            freed = state.getXPUBuffer().deallocate();
        }
        state.setContents(false);
        state.setXPUBuffer(null);
        return freed;
    }

    @Override
    public List<Integer> ensurePresent(long executionPlanId, Object object, DeviceBufferState state, int[] events, long batchSize, long offset) {
        return state.hasContent() ? null : streamIn(executionPlanId, object, batchSize, offset, state, events);
    }

    @Override
    public List<Integer> streamIn(long executionPlanId, Object object, long batchSize, long offset, DeviceBufferState state, int[] events) {
        state.setContents(true);
        return new ArrayList<>(state.getXPUBuffer().enqueueWrite(executionPlanId, object, batchSize, offset, events, events == null));
    }

    @Override
    public int streamOut(long executionPlanId, Object object, long offset, DeviceBufferState state, int[] events) {
        TornadoInternalError.guarantee(state.hasObjectBuffer(), "invalid variable");
        boolean returnEvent = events != null || ProfilerActivation.isEnabled();
        return state.getXPUBuffer().enqueueRead(executionPlanId, object, offset, events, returnEvent);
    }

    @Override
    public int streamOutBlocking(long executionPlanId, Object object, long hostOffset, DeviceBufferState state, int[] events) {
        TornadoInternalError.guarantee(state.hasObjectBuffer(), "invalid variable");
        return state.getXPUBuffer().read(executionPlanId, object, hostOffset, state.getPartialCopySize(), events, events == null);
    }

    @Override
    public void mapDeviceRegion(long executionPlanId, Object destArray, Object srcArray, DeviceBufferState source, DeviceBufferState destination, long offset) {
        destination.getXPUBuffer().mapOnDeviceMemoryRegion(executionPlanId, source.getXPUBuffer(), offset);
    }

    // ------------------------------------------------------------------- synchronisation

    @Override
    public void sync(long executionPlanId) {
        context.sync(executionPlanId);
    }

    @Override
    public void flush(long executionPlanId) {
        // PJRT starts work when it gets it.
    }

    @Override
    public int enqueueBarrier(long executionPlanId) {
        return context.enqueueBarrier(executionPlanId, EventDescriptor.DESC_SYNC_BARRIER);
    }

    @Override
    public int enqueueBarrier(long executionPlanId, int[] events) {
        return enqueueBarrier(executionPlanId);
    }

    @Override
    public int enqueueMarker(long executionPlanId) {
        return context.enqueueBarrier(executionPlanId, EventDescriptor.DESC_SYNC_MARKER);
    }

    @Override
    public int enqueueMarker(long executionPlanId, int[] events) {
        return enqueueMarker(executionPlanId);
    }

    @Override
    public Event resolveEvent(long executionPlanId, int event) {
        return context.resolveEvent(executionPlanId, event);
    }

    @Override
    public void flushEvents(long executionPlanId) {
        context.flushEvents(executionPlanId);
    }

    @Override
    public void dumpEvents(long executionPlanId) {
        context.dumpEvents();
    }

    @Override
    public void clean() {
        context.getRegisteredPlanIds().forEach(context::reset);
        ProfilerActivation.disableFromApi();
    }

    @Override
    public void ensureLoaded(long executionPlanId) {
        // The client prepared the device.
    }

    @Override
    public void enableThreadSharing() {
        // Threads share the device context.
    }

    // ------------------------------------------------------------------- what the device is

    @Override
    public TPUDeviceContext getDeviceContext() {
        return context;
    }

    @Override
    public TPUDevice getPhysicalDevice() {
        return context.getDevice();
    }

    @Override
    public TornadoMemoryProvider getMemoryProvider() {
        return context.getMemoryManager();
    }

    @Override
    public String getDeviceName() {
        return context.getDeviceName();
    }

    @Override
    public String getDescription() {
        return context.getDevice().getDeviceName() + " ACCELERATOR (available)";
    }

    @Override
    public String getPlatformName() {
        return context.client().platformName();
    }

    @Override
    public TornadoDeviceType getDeviceType() {
        return TornadoDeviceType.ACCELERATOR;
    }

    @Override
    public long getMaxAllocMemory() {
        return context.getDevice().getDeviceMaxAllocationSize();
    }

    @Override
    public long getMaxGlobalMemory() {
        return context.getDevice().getDeviceGlobalMemorySize();
    }

    @Override
    public long getDeviceLocalMemorySize() {
        return context.getDevice().getDeviceLocalMemorySize();
    }

    @Override
    public long[] getDeviceMaxWorkgroupDimensions() {
        return context.getDevice().getDeviceMaxWorkItemSizes();
    }

    @Override
    public String getDeviceOpenCLCVersion() {
        return "N/A";
    }

    @Override
    public Object getDeviceInfo() {
        return context.getDevice().getDeviceInfo();
    }

    @Override
    public int getBackendIndex() {
        return TornadoCoreRuntime.getTornadoRuntime().getBackendIndex(TPUBackendImpl.class);
    }

    @Override
    public TornadoVMBackendType getTornadoVMBackend() {
        return TornadoVMBackendType.TPU;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TPUTornadoDevice device && device.context == context;
    }

    @Override
    public int hashCode() {
        return context.hashCode();
    }

    @Override
    public String toString() {
        return " [" + getPlatformName() + "] -- " + context.getDevice().getDeviceName();
    }
}
