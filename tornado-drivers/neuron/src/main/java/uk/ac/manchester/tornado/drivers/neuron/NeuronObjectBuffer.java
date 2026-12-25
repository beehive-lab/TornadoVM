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

import java.lang.reflect.Array;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.drivers.common.tc.TensorFields;
import uk.ac.manchester.tornado.runtime.common.FieldLayout;

/** An object on a NeuronCore: a {@link NeuronBuffer} for each of its fields. */
public final class NeuronObjectBuffer implements XPUBuffer {

    private final NeuronDeviceContext deviceContext;
    private final Map<String, NeuronBuffer> fields = new LinkedHashMap<>();

    public NeuronObjectBuffer(NeuronDeviceContext deviceContext) {
        this.deviceContext = deviceContext;
    }

    /** The host array a field is copied from and to: a primitive field has one of one element. */
    private static Object host(TensorFields.Slot slot) {
        if (slot.array() != null) {
            return slot.array();
        }
        var type = slot.field().getType();
        var value = FieldLayout.get(slot.field(), slot.owner());
        if (type == boolean.class) {
            return new byte[] { (byte) ((boolean) value ? 1 : 0) };
        }
        if (type == double.class) {
            return new long[] { Double.doubleToRawLongBits((double) value) };
        }
        var one = Array.newInstance(type, 1);
        Array.set(one, 0, value);
        return one;
    }

    /** The buffer of the field at {@code path}. */
    NeuronBuffer field(String path) {
        var buffer = fields.get(path);
        if (buffer == null) {
            throw new TornadoRuntimeException("[ERROR] The object on the device has no field " + path);
        }
        return buffer;
    }

    /** The buffer for the field {@code slot}, whose array has to be as long as when it was allocated. */
    private NeuronBuffer bufferOf(TensorFields.Slot slot, Object host) {
        var buffer = field(slot.path());
        if (!buffer.isAsLargeAs(host)) {
            throw new TornadoRuntimeException("[ERROR] The array in field " + slot.path() + " has another length than when the object was allocated on the device");
        }
        return buffer;
    }

    @Override
    public void allocate(Object reference, long batchSize, Access access) {
        if (batchSize > 0) {
            throw new TornadoRuntimeException("[ERROR] Objects cannot be processed in batches on the Neuron backend");
        }
        try {
            for (var slot : TensorFields.of(reference)) {
                var host = host(slot);
                var buffer = new NeuronBuffer(deviceContext, host);
                buffer.allocate(host, 0, access);
                fields.put(slot.path(), buffer);
            }
        } catch (RuntimeException e) {
            markAsFreeBuffer();
            throw e;
        }
    }

    @Override
    public Object kernelArgument() {
        return this;
    }

    @Override
    public long toBuffer() {
        return fields.values().stream().mapToLong(NeuronBuffer::toBuffer).findFirst().orElse(0);
    }

    @Override
    public void setBuffer(XPUBufferWrapper bufferWrapper) {
        throw new TornadoRuntimeException("[ERROR] The Neuron backend does not place objects inside another buffer");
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
        int event = deviceContext.lastEvent();
        for (var slot : TensorFields.of(reference)) {
            var host = host(slot);
            event = bufferOf(slot, host).read(executionPlanId, host, 0, 0, events, useDeps);
            if (slot.array() == null) {
                var value = Array.get(host, 0);
                FieldLayout.set(slot.field(), slot.owner(), switch (slot.field().getType().getName()) {
                    case "boolean" -> (byte) value != 0;
                    case "double" -> Double.longBitsToDouble((long) value);
                    default -> value;
                });
            }
        }
        return event;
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
        return TensorFields.of(reference).stream().flatMap(slot -> {
            var host = host(slot);
            return bufferOf(slot, host).enqueueWrite(executionPlanId, host, 0, 0, events, useDeps).stream();
        }).toList();
    }

    @Override
    public void markAsFreeBuffer() {
        fields.values().forEach(NeuronBuffer::markAsFreeBuffer);
    }

    @Override
    public long deallocate() {
        return fields.values().stream().mapToLong(NeuronBuffer::deallocate).sum();
    }

    @Override
    public long size() {
        return fields.values().stream().mapToLong(NeuronBuffer::size).sum();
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
        return 1;
    }
}
