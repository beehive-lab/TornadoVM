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
package uk.ac.manchester.tornado.drivers.webgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import uk.ac.manchester.tornado.api.TornadoDeviceContext;
import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.exceptions.TornadoOutOfMemoryException;
import uk.ac.manchester.tornado.api.memory.TornadoMemoryProvider;
import uk.ac.manchester.tornado.api.options.RuntimeFlags;
import uk.ac.manchester.tornado.drivers.common.mm.AtomicsRegion;
import uk.ac.manchester.tornado.drivers.common.mm.DeviceBufferOperations;
import uk.ac.manchester.tornado.drivers.webgpu.ffm.WgpuAPI;
import uk.ac.manchester.tornado.drivers.webgpu.mm.WebGpuBufferProvider;
import uk.ac.manchester.tornado.runtime.EmptyEvent;
import uk.ac.manchester.tornado.runtime.TornadoCoreRuntime;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * An open WebGPU device: its queue, its buffers and the code installed on it. Commands run in the order they
 * are given, whatever plan they are from, so nothing has to wait for the events of earlier ones. The monitor of
 * this object is held from a command's first WebGPU call to the check for its errors.
 */
public final class WebGpuDeviceContext implements TornadoDeviceContext, DeviceBufferOperations, AtomicsRegion {

    /** Events kept for the profiler before the oldest are forgotten. */
    private static final int EVENT_WINDOW = 4096;

    /** Large copies go in parts of this size, so that WebGPU's staging memory stays small. */
    private static final long COPY_BYTES = 64L << 20;

    /** WebGPU copies whole words. */
    private static final int WORD = Integer.BYTES;

    /** The least size of a buffer, and what sizes are rounded up to: no element type is larger. */
    private static final long BUFFER_GRANULE = 16;

    private static final long ATOMICS_BYTES = 1024;

    private static final long STORAGE = WgpuAPI.USAGE_STORAGE | WgpuAPI.USAGE_COPY_SRC | WgpuAPI.USAGE_COPY_DST;

    private record CodeKey(long executionPlanId, String taskId, String method) {
    }

    private record DeviceError(int type, String message) {
    }

    private final WebGpuTargetDevice device;
    private final int index;
    private final WebGpuBufferProvider bufferProvider;
    private final Map<CodeKey, WebGpuInstalledCode> code = new ConcurrentHashMap<>();
    private final Set<Long> plans = ConcurrentHashMap.newKeySet();
    private final Set<Long> resetPlans = ConcurrentHashMap.newKeySet();
    private final WebGpuEvent[] events = new WebGpuEvent[EVENT_WINDOW];
    private int nextEvent;
    private long handle;
    private long queue;
    private long atomics;
    private long staging;
    private long stagingBytes;
    private long querySet;
    private long queryBuffer;
    private volatile DeviceError error;

    WebGpuDeviceContext(WebGpuTargetDevice device, int index) {
        this.device = device;
        this.index = index;
        this.bufferProvider = new WebGpuBufferProvider(this);
    }

    /** Creates the WebGPU device, once. */
    synchronized void open() {
        if (handle != 0) {
            return;
        }
        var features = new ArrayList<Integer>();
        for (int feature : new int[] { WgpuAPI.FEATURE_SHADER_INT64, WgpuAPI.FEATURE_SHADER_F16, WgpuAPI.FEATURE_SUBGROUP, WgpuAPI.FEATURE_TIMESTAMP_QUERY }) {
            if (device.has(feature)) {
                features.add(feature);
            }
        }
        long opened = WgpuAPI.requestDevice(device.adapter(), features, (type, message) -> {
            if (error == null) {
                error = new DeviceError(type, message);
            }
        });
        check("Opening " + device.getDeviceName());
        if (opened == 0) {
            throw new WebGpuException("[ERROR] WebGPU did not open " + device.getDeviceName());
        }
        queue = WgpuAPI.queue(opened);
        handle = opened;
    }

    synchronized long handle() {
        open();
        return handle;
    }

    /** Throws the first error WebGPU reported since the last check. */
    void check(String action) {
        var reported = error;
        if (reported != null) {
            error = null;
            var message = "[ERROR] " + action + " failed: " + reported.message();
            throw reported.type() == WgpuAPI.ERROR_OUT_OF_MEMORY ? new TornadoOutOfMemoryException(message) : new WebGpuException(message);
        }
    }

    /** Ends the encoder and submits its commands, unless there was an error: submitting invalid commands ends the process. */
    void submit(String action, long encoder) {
        long commands = WgpuAPI.finish(encoder);
        try {
            check(action);
            WgpuAPI.submit(queue, commands);
        } finally {
            WgpuAPI.releaseCommandBuffer(commands);
        }
        check(action);
    }

    /** Waits for every command. */
    public synchronized void finish() {
        if (handle != 0) {
            WgpuAPI.poll(handle, true);
            check("Waiting for the device");
        }
    }

    synchronized int record(String name, long queued, long start, long end) {
        int id = nextEvent;
        events[id % EVENT_WINDOW] = new WebGpuEvent(this, name, queued, start, end);
        nextEvent = (nextEvent + 1) & Integer.MAX_VALUE;
        return id;
    }

    public synchronized Event event(int id) {
        return id < 0 || events[id % EVENT_WINDOW] == null ? new EmptyEvent() : events[id % EVENT_WINDOW];
    }

    public synchronized int lastEvent() {
        return nextEvent - 1;
    }

    // Memory

    /** A buffer for the data of kernels. WebGPU sets it to zero. */
    public synchronized long createBuffer(long bytes) {
        return createBuffer(bytes, STORAGE);
    }

    synchronized long createBuffer(long bytes, long usage) {
        long buffer = WgpuAPI.createBuffer(handle(), (bytes + BUFFER_GRANULE - 1) / BUFFER_GRANULE * BUFFER_GRANULE, usage);
        try {
            check("Allocating " + bytes + " bytes");
        } catch (RuntimeException e) {
            WgpuAPI.releaseBuffer(buffer);
            throw e;
        }
        return buffer;
    }

    public synchronized void releaseBuffer(long buffer) {
        WgpuAPI.releaseBuffer(buffer);
        WgpuAPI.poll(handle, false);
    }

    /** Copies host memory to a buffer. {@code offset} is a multiple of 4; up to 3 bytes after the copied ones are set to zero. */
    synchronized int write(long buffer, long offset, MemorySegment host, long bytes) {
        long queued = System.nanoTime();
        handle();
        long start = System.nanoTime();
        long whole = bytes / WORD * WORD;
        for (long done = 0; done < whole; done += COPY_BYTES) {
            long part = Math.min(COPY_BYTES, whole - done);
            var data = host.asSlice(done, part);
            if (data.isNative()) {
                WgpuAPI.writeBuffer(queue, buffer, offset + done, data, part);
            } else {
                try (var arena = Arena.ofConfined()) {
                    WgpuAPI.writeBuffer(queue, buffer, offset + done, arena.allocate(part, Long.BYTES).copyFrom(data), part);
                }
            }
            if (part == COPY_BYTES) {
                WgpuAPI.submit(queue, 0);
                WgpuAPI.poll(handle, false);
            }
        }
        if (whole < bytes) {
            try (var arena = Arena.ofConfined()) {
                var last = arena.allocate(WORD, WORD);
                MemorySegment.copy(host, whole, last, 0, bytes - whole);
                WgpuAPI.writeBuffer(queue, buffer, offset + whole, last, WORD);
            }
        }
        check("Copying " + bytes + " bytes to the device");
        return record("writeBuffer", queued, start, System.nanoTime());
    }

    /** Copies a buffer to host memory, after the commands before it. */
    synchronized int read(long buffer, long offset, MemorySegment host, long bytes) {
        long queued = System.nanoTime();
        long start = queued;
        long skip = offset % WORD;
        for (long done = 0; done < bytes;) {
            long from = offset + done - (done == 0 ? skip : 0);
            long before = done == 0 ? skip : 0;
            long part = Math.min(COPY_BYTES - before, bytes - done);
            long copied = (before + part + WORD - 1) / WORD * WORD;
            reserveStaging(copied);
            long encoder = WgpuAPI.createCommandEncoder(handle());
            WgpuAPI.copyBuffer(encoder, buffer, from, staging, 0, copied);
            submit("Copying " + bytes + " bytes to the host", encoder);
            if (done == 0) {
                start = System.nanoTime();
            }
            long target = done;
            readStaging(staging, copied, mapped -> MemorySegment.copy(mapped, before, host, target, part));
            done += part;
        }
        return record("readBuffer", queued, start, System.nanoTime());
    }

    private void readStaging(long buffer, long bytes, Consumer<MemorySegment> reader) {
        var mapped = WgpuAPI.map(handle, buffer, bytes);
        check("Reading from the device");
        if (mapped == null) {
            throw new WebGpuException("[ERROR] WebGPU could not map a buffer to read it");
        }
        try {
            reader.accept(mapped);
        } finally {
            WgpuAPI.unmap(buffer);
        }
    }

    private void reserveStaging(long bytes) {
        if (stagingBytes < bytes) {
            long larger = Math.min(COPY_BYTES, Math.max(bytes, 2 * stagingBytes));
            long buffer = createBuffer(larger, WgpuAPI.USAGE_MAP_READ | WgpuAPI.USAGE_COPY_DST);
            if (staging != 0) {
                WgpuAPI.releaseBuffer(staging);
            }
            staging = buffer;
            stagingBytes = larger;
        }
    }

    // Kernels

    /** Dispatches a pipeline. When {@code timed}, waits for it and returns the nanoseconds it ran on the GPU, else 0. */
    synchronized long dispatch(String name, long pipeline, long bindGroup, int[] groups, boolean timed) {
        boolean query = timed && device.has(WgpuAPI.FEATURE_TIMESTAMP_QUERY);
        if (query && querySet == 0) {
            querySet = WgpuAPI.createTimestampQuerySet(handle(), 2);
            queryBuffer = createBuffer(2 * Long.BYTES, WgpuAPI.USAGE_QUERY_RESOLVE | WgpuAPI.USAGE_COPY_SRC);
        }
        long encoder = WgpuAPI.createCommandEncoder(handle());
        WgpuAPI.dispatch(encoder, pipeline, bindGroup, groups[0], groups[1], groups[2], query ? querySet : 0);
        long start = System.nanoTime();
        submit("Kernel " + name, encoder);
        if (query) {
            // On Metal the queries keep their old values until the dispatch has finished.
            finish();
            reserveStaging(2 * Long.BYTES);
            long resolve = WgpuAPI.createCommandEncoder(handle());
            WgpuAPI.resolveQuerySet(resolve, querySet, 2, queryBuffer);
            WgpuAPI.copyBuffer(resolve, queryBuffer, 0, staging, 0, 2 * Long.BYTES);
            submit("Timing kernel " + name, resolve);
            var ticks = new long[1];
            readStaging(staging, 2 * Long.BYTES, mapped -> ticks[0] = mapped.get(ValueLayout.JAVA_LONG_UNALIGNED, Long.BYTES) - mapped.get(ValueLayout.JAVA_LONG_UNALIGNED, 0));
            return Math.max(0, (long) (ticks[0] * (double) WgpuAPI.timestampPeriod(queue)));
        }
        if (timed) {
            finish();
            return System.nanoTime() - start;
        }
        return 0;
    }

    public void install(long executionPlanId, String taskId, String method, WebGpuInstalledCode installed) {
        plans.add(executionPlanId);
        var previous = code.put(new CodeKey(executionPlanId, taskId, method), installed);
        if (previous != null && previous != installed) {
            previous.invalidate();
        }
    }

    public WebGpuInstalledCode installed(long executionPlanId, String taskId, String method) {
        var installed = code.get(new CodeKey(executionPlanId, taskId, method));
        return installed != null && installed.isValid() ? installed : null;
    }

    // The atomics region

    @Override
    public synchronized void allocateAtomicRegion() {
        if (atomics == 0) {
            atomics = createBuffer(ATOMICS_BYTES);
        }
    }

    @Override
    public synchronized long toAtomicAddress() {
        allocateAtomicRegion();
        return atomics;
    }

    // The device

    @Override
    public WebGpuTargetDevice getDevice() {
        return device;
    }

    @Override
    public TornadoMemoryProvider getMemoryManager() {
        return RuntimeFlags.DEVICE_MEMORY::get;
    }

    @Override
    public WebGpuBufferProvider getBufferProvider() {
        return bufferProvider;
    }

    @Override
    public boolean wasReset(long executionPlanId) {
        return resetPlans.contains(executionPlanId);
    }

    @Override
    public void reset(long executionPlanId) {
        code.entrySet().removeIf(entry -> {
            if (entry.getKey().executionPlanId() != executionPlanId) {
                return false;
            }
            entry.getValue().invalidate();
            return true;
        });
        plans.remove(executionPlanId);
        resetPlans.add(executionPlanId);
    }

    @Override
    public void setResetToFalse(long executionPlanId) {
        resetPlans.remove(executionPlanId);
    }

    @Override
    public boolean isFP64Supported() {
        return false;
    }

    @Override
    public boolean isCached(long executionPlanId, String methodName, SchedulableTask task) {
        return installed(executionPlanId, task.getId(), methodName) != null;
    }

    @Override
    public int getDeviceIndex() {
        return index;
    }

    @Override
    public int getDevicePlatform() {
        return 0;
    }

    @Override
    public String getDeviceName() {
        return "webgpu-0-" + index;
    }

    @Override
    public int getDriverIndex() {
        return TornadoCoreRuntime.getTornadoRuntime().getBackendIndex(WebGpuBackendImpl.class);
    }

    @Override
    public Set<Long> getRegisteredPlanIds() {
        return plans;
    }

    // The copies of DeviceBufferOperations: host offsets are in bytes

    private int read(long buffer, long offset, long bytes, MemorySegment host, long hostOffset) {
        return read(buffer, offset, host.asSlice(hostOffset, bytes), bytes);
    }

    private int write(long buffer, long offset, long bytes, MemorySegment host, long hostOffset) {
        return write(buffer, offset, host.asSlice(hostOffset, bytes), bytes);
    }

    private static MemorySegment memory(long address, long bytes) {
        return FFMSupport.asSegment(address, bytes);
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, byte[] array, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, byte[] array, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, byte[] array, long hostOffset, int[] waitEvents) {
        write(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, byte[] array, long hostOffset, int[] waitEvents) {
        return write(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        write(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, short[] array, long hostOffset, int[] waitEvents) {
        return write(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        write(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, char[] array, long hostOffset, int[] waitEvents) {
        return write(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        write(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, int[] array, long hostOffset, int[] waitEvents) {
        return write(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        write(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, long[] array, long hostOffset, int[] waitEvents) {
        return write(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        write(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, float[] array, long hostOffset, int[] waitEvents) {
        return write(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        write(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, double[] array, long hostOffset, int[] waitEvents) {
        return write(bufferId, offset, bytes, MemorySegment.ofArray(array), hostOffset);
    }

    @Override
    public int readBuffer(long executionPlanId, long bufferId, long offset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, memory(hostPointer + hostOffset, bytes), bytes);
    }

    @Override
    public int enqueueReadBuffer(long executionPlanId, long bufferId, long offset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        return read(bufferId, offset, memory(hostPointer + hostOffset, bytes), bytes);
    }

    @Override
    public void writeBuffer(long executionPlanId, long bufferId, long offset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        write(bufferId, offset, memory(hostPointer + hostOffset, bytes), bytes);
    }

    @Override
    public int enqueueWriteBuffer(long executionPlanId, long bufferId, long offset, long bytes, long hostPointer, long hostOffset, int[] waitEvents) {
        return write(bufferId, offset, memory(hostPointer + hostOffset, bytes), bytes);
    }
}
