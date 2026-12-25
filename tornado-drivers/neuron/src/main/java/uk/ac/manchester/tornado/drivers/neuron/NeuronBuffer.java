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
import java.lang.reflect.Array;
import java.util.List;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.exceptions.TornadoMemoryException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.HostMemory;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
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

    /** Stands for a {@code KernelContext}, which has nothing on the device. */
    public static NeuronBuffer empty(NeuronDeviceContext deviceContext) {
        return new NeuronBuffer(deviceContext, 0);
    }

    /** Whether {@code object} is an array this backend can place on a device: a TornadoVM array or a Java array of primitives. */
    public static boolean accepts(Object object) {
        return object instanceof TornadoNativeArray array && !array.isDeviceView() || object.getClass().isArray() && object.getClass().getComponentType().isPrimitive();
    }

    public NeuronBuffer(NeuronDeviceContext deviceContext, Object object) {
        this(deviceContext, object instanceof TornadoNativeArray array ? array.getElementSize() : (int) (hostSegment(object).byteSize() / Math.max(1, Array.getLength(object))));
    }

    private NeuronBuffer(NeuronDeviceContext deviceContext, int elementSize) {
        this.deviceContext = deviceContext;
        this.elementSize = elementSize;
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
            default -> throw new TornadoRuntimeException("[ERROR] The Neuron backend cannot copy a " + object.getClass().getName());
        };
    }

    @Override
    public void allocate(Object reference, long batchSize, Access access) {
        if (batchSize > 0) {
            throw new TornadoRuntimeException("[ERROR] Batch processing is not supported on the Neuron backend");
        }
        bytes = hostSegment(reference).byteSize();
        if (bytes == 0) {
            throw new TornadoMemoryException("[ERROR] The Neuron backend cannot allocate an empty array");
        }
        tensor = NeuronRuntimeAPI.allocateTensor(deviceContext.getDevice().core(), bytes);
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
        long size = partialReadSize > 0 ? partialReadSize : bytes;
        var host = hostSegment(reference).asSlice(hostOffset, size);
        return deviceContext.run("readTensor", () -> {
            if (host.isNative()) {
                NeuronRuntimeAPI.readTensor(tensor(), host, offset, size);
            } else {
                try (var arena = Arena.ofConfined()) {
                    var copy = arena.allocate(size, Long.BYTES);
                    NeuronRuntimeAPI.readTensor(tensor(), copy, offset, size);
                    host.copyFrom(copy);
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
        var host = hostSegment(reference).asSlice(hostOffset, bytes);
        return List.of(deviceContext.run("writeTensor", () -> {
            if (host.isNative()) {
                NeuronRuntimeAPI.writeTensor(tensor(), host, 0, bytes);
            } else {
                try (var arena = Arena.ofConfined()) {
                    NeuronRuntimeAPI.writeTensor(tensor(), arena.allocate(bytes, Long.BYTES).copyFrom(host), 0, bytes);
                }
            }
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
        // only batches use sub-regions, and allocate() refuses them
    }

    @Override
    public long getSizeSubRegionSize() {
        return 0;
    }

    @Override
    public void mapOnDeviceMemoryRegion(long executionPlanId, XPUBuffer srcPointer, long offset) {
        throw new TornadoRuntimeException("[ERROR] mapOnDeviceMemoryRegion is not supported on the Neuron backend");
    }

    @Override
    public int getSizeOfType() {
        return elementSize;
    }
}
