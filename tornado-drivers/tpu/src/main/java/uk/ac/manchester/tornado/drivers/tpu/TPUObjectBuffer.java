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

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.drivers.common.tc.TensorFields;
import uk.ac.manchester.tornado.runtime.common.FieldLayout;

/**
 * An object on a TPU: a buffer for each of its fields, and for those of the objects it holds. An
 * {@code AtomicInteger} is an array of one {@code int}, with the path of an argument that has no fields.
 */
final class TPUObjectBuffer implements XPUBuffer {

    /** The path of an argument that is an array itself. */
    static final String WHOLE = "";

    /** {@code array} holds what is copied; {@code store} then puts it in the field, if that is not the array itself. */
    private record Part(String path, Object array, Runnable store) {
    }

    private record Held(XPUBuffer buffer, long length) {
    }

    private final Function<Object, XPUBuffer> arrayBuffers;
    private final Map<String, Held> fields = new LinkedHashMap<>();

    /** @param arrayBuffers makes the buffer, not allocated yet, for an array */
    TPUObjectBuffer(Function<Object, XPUBuffer> arrayBuffers) {
        this.arrayBuffers = arrayBuffers;
    }

    static boolean accepts(Object object) {
        return object instanceof AtomicInteger || TensorFields.isObject(object);
    }

    private static List<Part> parts(Object object) {
        if (object instanceof AtomicInteger counter) {
            var value = new int[] { counter.get() };
            return List.of(new Part(WHOLE, value, () -> counter.set(value[0])));
        }
        return TensorFields.of(object).stream().map(TPUObjectBuffer::part).toList();
    }

    private static Part part(TensorFields.Slot slot) {
        if (slot.array() != null) {
            return new Part(slot.path(), slot.array(), () -> { });
        }
        var array = primitive(slot);
        return new Part(slot.path(), array, () -> {
            var value = Array.get(array, 0);
            FieldLayout.set(slot.field(), slot.owner(), slot.field().getType() == boolean.class ? (Object) ((byte) value != 0) : value);
        });
    }

    /** The value of a primitive field as an array of one element; a {@code boolean} is a byte. */
    static Object primitive(TensorFields.Slot slot) {
        var value = FieldLayout.get(slot.field(), slot.owner());
        if (value instanceof Boolean flag) {
            return new byte[] { (byte) (flag ? 1 : 0) };
        }
        var array = Array.newInstance(slot.field().getType(), 1);
        Array.set(array, 0, value);
        return array;
    }

    /** The buffer of the field at {@code path}. */
    long field(String path) {
        return held(path).buffer().toBuffer();
    }

    private Held held(String path) {
        var held = fields.get(path);
        if (held == null) {
            throw new TornadoRuntimeException("[ERROR] The object on the device has no field " + path);
        }
        return held;
    }

    /** The buffer for {@code part}, whose array has to be as long as when it was allocated. */
    private XPUBuffer bufferOf(Part part) {
        var held = held(part.path());
        long length = FieldLayout.arrayLength(part.array());
        if (length != held.length()) {
            throw new TornadoRuntimeException("[ERROR] The array in field " + part.path() + " had " + held.length() + " elements when the object was allocated on the device, and now has " + length);
        }
        return held.buffer();
    }

    @Override
    public void allocate(Object object, long batchSize, Access access) {
        if (batchSize > 0) {
            throw new TornadoRuntimeException("[ERROR] Objects cannot be processed in batches on the TPU backend");
        }
        try {
            for (var part : parts(object)) {
                var buffer = arrayBuffers.apply(part.array());
                buffer.allocate(part.array(), 0, access);
                fields.put(part.path(), new Held(buffer, FieldLayout.arrayLength(part.array())));
            }
        } catch (RuntimeException e) {
            markAsFreeBuffer();
            throw e;
        }
    }

    @Override
    public void markAsFreeBuffer() {
        fields.values().forEach(held -> held.buffer().markAsFreeBuffer());
    }

    @Override
    public long deallocate() {
        return fields.values().stream().mapToLong(held -> held.buffer().deallocate()).sum();
    }

    @Override
    public void read(long executionPlanId, Object object) {
        read(executionPlanId, object, 0, 0, null, false);
    }

    @Override
    public int read(long executionPlanId, Object object, long hostOffset, long partialReadSize, int[] events, boolean useDeps) {
        int event = -1;
        for (var part : parts(object)) {
            event = bufferOf(part).read(executionPlanId, part.array(), 0, 0, events, useDeps);
            part.store().run();
        }
        return event;
    }

    @Override
    public int enqueueRead(long executionPlanId, Object object, long hostOffset, int[] events, boolean useDeps) {
        return read(executionPlanId, object, hostOffset, 0, events, useDeps);
    }

    @Override
    public void write(long executionPlanId, Object object) {
        parts(object).forEach(part -> bufferOf(part).write(executionPlanId, part.array()));
    }

    @Override
    public List<Integer> enqueueWrite(long executionPlanId, Object object, long batchSize, long hostOffset, int[] events, boolean useDeps) {
        var written = new ArrayList<Integer>();
        for (var part : parts(object)) {
            var ids = bufferOf(part).enqueueWrite(executionPlanId, part.array(), 0, 0, events, useDeps);
            if (ids != null) {
                written.addAll(ids);
            }
        }
        return written;
    }

    @Override
    public Object kernelArgument() {
        return this;
    }

    @Override
    public long toBuffer() {
        return fields.values().stream().mapToLong(held -> held.buffer().toBuffer()).findFirst().orElse(0);
    }

    @Override
    public void setBuffer(XPUBufferWrapper wrapper) {
        throw new TornadoRuntimeException("[ERROR] The TPU backend does not place an object inside another buffer");
    }

    @Override
    public long getBufferOffset() {
        return 0;
    }

    @Override
    public long size() {
        return fields.values().stream().mapToLong(held -> held.buffer().size()).sum();
    }

    @Override
    public void setSizeSubRegion(long batchSize) {
        // Only batches use parts of a buffer.
    }

    @Override
    public long getSizeSubRegionSize() {
        return 0;
    }

    @Override
    public void mapOnDeviceMemoryRegion(long executionPlanId, XPUBuffer source, long offset) {
        throw new TornadoRuntimeException("[ERROR] Mapping device memory regions is not supported on the TPU backend");
    }

    @Override
    public int getSizeOfType() {
        return 1;
    }
}
