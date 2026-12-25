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

import java.lang.foreign.MemorySegment;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import uk.ac.manchester.tornado.api.TornadoDeviceContext;
import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.TornadoMemoryProvider;
import uk.ac.manchester.tornado.api.options.RuntimeFlags;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.drivers.common.TornadoBufferProvider;
import uk.ac.manchester.tornado.drivers.common.mm.DeviceBufferOperations;
import uk.ac.manchester.tornado.drivers.common.utils.EventDescriptor;
import uk.ac.manchester.tornado.drivers.tpu.pjrt.PjrtClient;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloArguments;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloKernel;

/**
 * What the driver keeps for one device: its buffers, the modules compiled for it, and the installed
 * kernels and events of each execution plan. PJRT orders work by the buffers it uses, so there are no
 * queues: a launch returns at once, and a copy to the host waits for the launches it depends on.
 */
public final class TPUDeviceContext implements TornadoDeviceContext, DeviceBufferOperations {

    /** Events of a plan that can still be asked for; waiting for older ones frees them. */
    private static final int EVENT_WINDOW = 1024;

    /** Compiled modules kept. */
    private static final int MODULES = 1024;

    /**
     * A module, which depends on the kernel, the grid and the arrays.
     */
    record ModuleKey(String kernel, List<Long> global, List<Long> local, HloArguments arguments, boolean strictFloatingPoint) {
    }

    /** A module on the device; {@code executable} is 0 for a kernel that writes nothing. */
    record Module(HloKernel kernel, long executable) {
    }

    private static final class Plan {
        final Map<String, TPUInstalledCode> code = new HashMap<>();
        final LinkedHashMap<Integer, TPUEvent> events = new LinkedHashMap<>();
        int nextEvent;
    }

    private final PjrtClient client;
    private final TPUDevice device;
    private final TornadoBufferProvider bufferProvider;
    private final Map<Long, Plan> plans = new ConcurrentHashMap<>();
    private final Set<Long> resetPlans = Collections.synchronizedSet(new HashSet<>());
    private final Map<Long, DeviceBuffer> buffers = new HashMap<>();
    private long nextBuffer = 1;
    private final LinkedHashMap<ModuleKey, Module> modules = new LinkedHashMap<>(16, 0.75f, true);

    TPUDeviceContext(PjrtClient client, TPUDevice device) {
        this.client = client;
        this.device = device;
        this.bufferProvider = new TPUBufferProvider(this);
    }

    PjrtClient client() {
        return client;
    }

    // ------------------------------------------------------------------- buffers

    synchronized long createBuffer(long bytes) {
        buffers.put(nextBuffer, new DeviceBuffer(client, device.handle(), bytes));
        return nextBuffer++;
    }

    synchronized void releaseBuffer(long id) {
        buffer(id).free();
        buffers.remove(id);
    }

    synchronized DeviceBuffer buffer(long id) {
        var buffer = buffers.get(id);
        if (buffer == null) {
            throw new TornadoRuntimeException("[ERROR] No device buffer " + id);
        }
        return buffer;
    }

    private synchronized int read(long executionPlanId, long bufferId, long offset, long bytes, MemorySegment host, long hostOffset) {
        long start = System.nanoTime();
        buffer(bufferId).read(offset, host.asSlice(hostOffset, bytes));
        return register(executionPlanId, new TPUEvent(EventDescriptor.DESC_READ_SEGMENT.getNameDescription(), start));
    }

    private synchronized int write(long executionPlanId, long bufferId, long offset, long bytes, MemorySegment host, long hostOffset) {
        long start = System.nanoTime();
        buffer(bufferId).write(offset, host.asSlice(hostOffset, bytes));
        return register(executionPlanId, new TPUEvent(EventDescriptor.DESC_WRITE_SEGMENT.getNameDescription(), start));
    }

    @Override
    public TornadoBufferProvider getBufferProvider() {
        return bufferProvider;
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, byte[] array, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, byte[] array, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, byte[] array, long hostOffset, int[] waitEvents) {
        write(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, byte[] array, long hostOffset, int[] waitEvents) {
        return write(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        write(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        return write(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        write(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        return write(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        write(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        return write(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        write(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        return write(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        write(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        return write(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        write(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        return write(executionPlanId, bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, FFMSupport.asSegment(hostPointer, hostOffset + bytes), hostOffset);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        return read(executionPlanId, bufferId, offset, bytes, FFMSupport.asSegment(hostPointer, hostOffset + bytes), hostOffset);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        write(executionPlanId, bufferId, offset, bytes, FFMSupport.asSegment(hostPointer, hostOffset + bytes), hostOffset);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        return write(executionPlanId, bufferId, offset, bytes, FFMSupport.asSegment(hostPointer, hostOffset + bytes), hostOffset);
    }

    // ------------------------------------------------------------------- modules and installed kernels

    /** The module for {@code key}, emitted and compiled when it is not there yet. */
    synchronized Module module(ModuleKey key, Supplier<HloKernel> emitter) {
        var module = modules.get(key);
        if (module == null) {
            var kernel = emitter.get();
            module = new Module(kernel, kernel.outputs().isEmpty() ? 0 : client.compile(kernel.proto(), device.handle()));
            modules.put(key, module);
            if (modules.size() > MODULES) {
                var eldest = modules.pollFirstEntry().getValue();
                if (eldest.executable() != 0) {
                    client.destroyExecutable(eldest.executable());
                }
            }
        }
        return module;
    }

    void install(long executionPlanId, String taskId, String entryPoint, TPUInstalledCode code) {
        synchronized (this) {
            plan(executionPlanId).code.put(taskId + "-" + entryPoint, code);
        }
    }

    synchronized TPUInstalledCode getInstalledCode(long executionPlanId, String taskId, String entryPoint) {
        return plan(executionPlanId).code.get(taskId + "-" + entryPoint);
    }

    @Override
    public boolean isCached(long executionPlanId, String methodName, SchedulableTask task) {
        return getInstalledCode(executionPlanId, task.getId(), methodName) != null;
    }

    // ------------------------------------------------------------------- plans and events

    private Plan plan(long executionPlanId) {
        return plans.computeIfAbsent(executionPlanId, id -> new Plan());
    }

    synchronized int register(long executionPlanId, TPUEvent event) {
        var plan = plan(executionPlanId);
        int id = plan.nextEvent++;
        plan.events.put(id, event);
        if (plan.events.size() > EVENT_WINDOW) {
            plan.events.pollFirstEntry().getValue().waitOn();
        }
        return id;
    }

    /** Waits for the plan's launches; throws what the first that failed did. */
    void sync(long executionPlanId) {
        List<TPUEvent> pending;
        synchronized (this) {
            pending = List.copyOf(plan(executionPlanId).events.values());
        }
        pending.forEach(TPUEvent::waitOn);
    }

    /** An event for a point after all of the plan's work so far. */
    int enqueueBarrier(long executionPlanId, EventDescriptor kind) {
        long start = System.nanoTime();
        sync(executionPlanId);
        return register(executionPlanId, new TPUEvent(kind.getNameDescription(), start));
    }

    synchronized Event resolveEvent(long executionPlanId, int event) {
        var known = plan(executionPlanId).events.get(event);
        return known != null ? known : new TPUEvent(EventDescriptor.EVENT_NONE.getNameDescription(), System.nanoTime());
    }

    void flushEvents(long executionPlanId) {
        sync(executionPlanId);
        synchronized (this) {
            plan(executionPlanId).events.clear();
        }
    }

    synchronized void dumpEvents() {
        plans.forEach((id, plan) -> {
            System.out.printf("Found %d events of execution plan %d on device %s:%n", plan.events.size(), id, getDeviceName());
            plan.events.values().forEach(e -> System.out.printf("%s: queued %d, started %d, ended %d%n", e.getName(), e.getQueuedTime(), e.getStartTime(), e.getEndTime()));
        });
    }

    @Override
    public void reset(long executionPlanId) {
        if (plans.containsKey(executionPlanId)) {
            flushEvents(executionPlanId);
            plans.remove(executionPlanId);
        }
        resetPlans.add(executionPlanId);
    }

    @Override
    public boolean wasReset(long executionPlanId) {
        return resetPlans.contains(executionPlanId);
    }

    @Override
    public void setResetToFalse(long executionPlanId) {
        resetPlans.remove(executionPlanId);
    }

    @Override
    public Set<Long> getRegisteredPlanIds() {
        return Set.copyOf(plans.keySet());
    }

    // ------------------------------------------------------------------- the device

    @Override
    public TPUDevice getDevice() {
        return device;
    }

    TPUTornadoDevice toDevice() {
        return new TPUTornadoDevice(this);
    }

    @Override
    public TornadoMemoryProvider getMemoryManager() {
        return RuntimeFlags.DEVICE_MEMORY::get;
    }

    @Override
    public boolean isFP64Supported() {
        return true;
    }

    @Override
    public int getDeviceIndex() {
        return device.index();
    }

    @Override
    public int getDevicePlatform() {
        return 0;
    }

    @Override
    public String getDeviceName() {
        return "tpu-0-" + device.index();
    }

    @Override
    public int getDriverIndex() {
        return TornadoRuntimeProvider.getTornadoRuntime().getBackendIndex(TPUBackendImpl.class);
    }
}
