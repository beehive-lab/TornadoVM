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
package uk.ac.manchester.tornado.drivers.neuron;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.reflect.Array;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.exceptions.TornadoMemoryException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.HostMemory;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.drivers.common.tc.TensorFields;
import uk.ac.manchester.tornado.drivers.neuron.ffm.NeuronRuntimeAPI;

/**
 * An array on a NeuronCore. A program cannot write a tensor it reads, so an array a kernel updates has
 * two tensors: the program reads one and writes the other, and then they change places.
 */
public final class NeuronBuffer implements XPUBuffer {

    private final NeuronDeviceContext deviceContext;
    private final int elementSize;
    private long tensor;
    private long spare;
    private long bytes;
    private long released;
    /** The buffer whose memory from byte {@link #regionStart} on this one stands for, or null. */
    private NeuronBuffer region;
    private long regionStart;

    /** Stands for a {@code KernelContext}, which has nothing on the device. */
    public static NeuronBuffer empty(NeuronDeviceContext deviceContext) {
        return new NeuronBuffer(deviceContext, 0);
    }

    /** Whether {@code object} is an array this backend can place on a device: a TornadoVM array or a Java array of primitives. */
    public static boolean accepts(Object object) {
        return object instanceof TornadoNativeArray array && !array.isDeviceView() || object.getClass().isArray() && object.getClass().getComponentType().isPrimitive() || TensorFields.isVector(object)
                || object instanceof AtomicInteger;
    }

    public NeuronBuffer(NeuronDeviceContext deviceContext, Object object) {
        this(deviceContext, elementSize(object));
    }

    private NeuronBuffer(NeuronDeviceContext deviceContext, int elementSize) {
        this.deviceContext = deviceContext;
        this.elementSize = elementSize;
    }

    private static int elementSize(Object object) {
        return object instanceof TornadoNativeArray array ? array.getElementSize() : object instanceof AtomicInteger ? Integer.BYTES
                : (int) (hostSegment(object).byteSize() / Math.max(1, Array.getLength(TensorFields.isVector(object) ? TensorFields.lanes(object) : object)));
    }

    private static MemorySegment hostSegment(Object object) {
        return switch (object) {
            case TornadoNativeArray array -> array.getSegment();
            case float[] array -> MemorySegment.ofArray(array);
            case int[] array -> MemorySegment.ofArray(array);
            case long[] array -> MemorySegment.ofArray(array);
            case short[] array -> MemorySegment.ofArray(array);
            case char[] array -> MemorySegment.ofArray(array);
            case byte[] array -> MemorySegment.ofArray(array);
            case double[] array -> MemorySegment.ofArray(array);
            case AtomicInteger counter -> MemorySegment.ofArray(new int[] { counter.get() });
            case Object vector when TensorFields.isVector(vector) -> hostSegment(TensorFields.lanes(vector));
            default -> throw new TornadoRuntimeException("[ERROR] The Neuron backend cannot copy a " + object.getClass().getName());
        };
    }

    @Override
    public void allocate(Object reference, long batchSize, Access access) {
        bytes = size(reference, batchSize);
        tensor = NeuronRuntimeAPI.allocateTensor(deviceContext.getDevice().core(), bytes);
    }

    /** A batch holds the next part of the array. The runtime has no empty tensors: an empty array gets one element. */
    private long size(Object reference, long batchSize) {
        return batchSize > 0 ? batchSize : Math.max(elementSize, hostSegment(reference).byteSize());
    }

    /** Whether {@code reference} is as large as what this buffer was allocated for. */
    boolean isAsLargeAs(Object reference) {
        return bytes == size(reference, 0);
    }

    /** Whether this buffer has the size that {@code reference}, or a batch of it, needs. */
    public boolean holds(Object reference, long batchSize) {
        return tensor != 0 && bytes == size(reference, batchSize);
    }

    /** The tensor that holds the array, for a program to read. */
    long input() {
        if (region != null) {
            copy(region.tensor(), regionStart, tensor(), 0);
        }
        return tensor();
    }

    /** Makes what a program wrote to the array visible to the buffer it is a region of. */
    void written() {
        if (region != null) {
            copy(tensor(), 0, region.tensor(), regionStart);
        }
    }

    /** Whether a store to one of the two buffers may change the other. */
    boolean overlaps(NeuronBuffer other) {
        return this == other || region == other || other.region == this || region != null && region == other.region;
    }

    /** Copies this array's size through host memory: the runtime does not copy between tensors. */
    private void copy(long from, long fromOffset, long to, long toOffset) {
        try (var arena = Arena.ofConfined()) {
            var data = arena.allocate(bytes, Long.BYTES);
            NeuronRuntimeAPI.readTensor(from, data, fromOffset, bytes);
            NeuronRuntimeAPI.writeTensor(to, data, toOffset, bytes);
        }
    }

    /** The tensor that holds the array. */
    long tensor() {
        if (tensor == 0) {
            throw new TornadoMemoryException("[ERROR] The device buffer has been released");
        }
        return tensor;
    }

    /** A second tensor for a program to write the array's new contents to; {@link #swap()} then makes it current. */
    long spare() {
        if (spare == 0) {
            spare = NeuronRuntimeAPI.allocateTensor(deviceContext.getDevice().core(), bytes);
        }
        return spare;
    }

    void swap() {
        long previous = tensor;
        tensor = spare;
        spare = previous;
    }

    @Override
    public Object kernelArgument() {
        return this;
    }

    @Override
    public long toBuffer() {
        return tensor;
    }

    @Override
    public void setBuffer(XPUBufferWrapper bufferWrapper) {
        throw new TornadoRuntimeException("[ERROR] The Neuron backend does not place arrays inside another buffer");
    }

    @Override
    public long getBufferOffset() {
        return 0;
    }

    @Override
    public void read(long executionPlanId, Object reference) {
        read(executionPlanId, reference, 0, 0, null, false);
    }

    @Override
    public int read(long executionPlanId, Object reference, long hostOffset, long partialReadSize, int[] events, boolean useDeps) {
        HostMemory.checkWritable(reference);
        // A partial copy reads the same region of the device and host arrays.
        long offset = partialReadSize > 0 ? hostOffset : 0;
        var whole = hostSegment(reference);
        long size = partialReadSize > 0 ? partialReadSize : Math.min(bytes, whole.byteSize() - hostOffset);
        var host = whole.asSlice(hostOffset, size);
        return deviceContext.run("readTensor", () -> {
            input();
            if (host.isNative()) {
                NeuronRuntimeAPI.readTensor(tensor(), host, offset, size);
            } else {
                try (var arena = Arena.ofConfined()) {
                    var copy = arena.allocate(size, Long.BYTES);
                    NeuronRuntimeAPI.readTensor(tensor(), copy, offset, size);
                    if (reference instanceof AtomicInteger counter) {
                        counter.set(copy.get(ValueLayout.JAVA_INT, 0));
                    } else {
                        host.copyFrom(copy);
                    }
                }
            }
        });
    }

    @Override
    public void write(long executionPlanId, Object reference) {
        enqueueWrite(executionPlanId, reference, 0, 0, null, false);
    }

    @Override
    public int enqueueRead(long executionPlanId, Object reference, long hostOffset, int[] events, boolean useDeps) {
        return read(executionPlanId, reference, hostOffset, 0, events, useDeps);
    }

    @Override
    public List<Integer> enqueueWrite(long executionPlanId, Object reference, long batchSize, long hostOffset, int[] events, boolean useDeps) {
        var whole = hostSegment(reference);
        long size = Math.min(bytes, whole.byteSize() - hostOffset);
        var host = whole.asSlice(hostOffset, size);
        return List.of(deviceContext.run("writeTensor", () -> {
            if (host.isNative()) {
                NeuronRuntimeAPI.writeTensor(tensor(), host, 0, size);
            } else {
                try (var arena = Arena.ofConfined()) {
                    NeuronRuntimeAPI.writeTensor(tensor(), arena.allocate(size, Long.BYTES).copyFrom(host), 0, size);
                }
            }
            written();
        }));
    }

    @Override
    public void markAsFreeBuffer() {
        if (tensor == 0) {
            // already released, by another task-graph of the plan that shares this buffer
            return;
        }
        NeuronRuntimeAPI.freeTensor(tensor);
        if (spare != 0) {
            NeuronRuntimeAPI.freeTensor(spare);
        }
        tensor = 0;
        spare = 0;
        region = null;
        released += bytes;
    }

    @Override
    public long deallocate() {
        long freed = released;
        released = 0;
        return freed;
    }

    @Override
    public long size() {
        return bytes;
    }

    @Override
    public void setSizeSubRegion(long batchSize) {
        // a buffer is allocated again when the batch size changes
    }

    @Override
    public long getSizeSubRegionSize() {
        return 0;
    }

    @Override
    public void mapOnDeviceMemoryRegion(long executionPlanId, XPUBuffer srcPointer, long offset) {
        if (!(srcPointer instanceof NeuronBuffer source) || source == this) {
            throw new TornadoRuntimeException("[ERROR] Only another array can be mapped to an array on the Neuron backend");
        }
        long start = offset * elementSize;
        if (start < 0 || start + bytes > source.bytes) {
            throw new TornadoRuntimeException("[ERROR] The region of " + bytes + " bytes at byte " + start + " is not inside the source array of " + source.bytes + " bytes");
        }
        region = source.region != null ? source.region : source;
        regionStart = start + source.regionStart;
    }

    @Override
    public int getSizeOfType() {
        return elementSize;
    }
}
