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
package uk.ac.manchester.tornado.drivers.webgpu.mm;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.exceptions.TornadoMemoryException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.HostMemory;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.drivers.webgpu.WebGpuDeviceContext;
import uk.ac.manchester.tornado.runtime.common.FieldLayout;

/**
 * The copy of an object with fields: one buffer that holds the object, laid out as {@link FieldLayout}
 * describes, followed by the arrays and objects its fields refer to.
 */
public final class WebGpuObjectBuffer implements XPUBuffer {

    private final WebGpuDeviceContext context;
    private final Access access;
    private long buffer;
    private long bytes;

    public WebGpuObjectBuffer(WebGpuDeviceContext context, Access access) {
        this.context = context;
        this.access = access;
    }

    /** What to do with each part of an object's copy; positions are offsets in the buffer. */
    private interface Visitor {

        void primitive(Field field, Object owner, long position);

        /** A field that refers to the copy at {@code target}. {@code length} is an array's element count, else -1. */
        void reference(long position, long owner, long target, long length);

        void array(Object array, MemorySegment contents, long position);
    }

    /** Visits the copy of {@code object} at {@code base}, and returns the offset of its end. */
    private static long visit(Object object, long base, Set<Object> enclosing, Visitor visitor) {
        if (!enclosing.add(object)) {
            throw new TornadoRuntimeException("[ERROR] An object that refers back to itself cannot be copied to a device: " + object.getClass().getName());
        }
        var layout = FieldLayout.of(object.getClass());
        long end = base + layout.size();
        for (var field : layout.fields(true)) {
            long position = base + layout.offset(field);
            if (field.getType().isPrimitive()) {
                visitor.primitive(field, object, position);
                continue;
            }
            var value = FieldLayout.get(field, object);
            var contents = value == null ? null : contents(value);
            if (contents != null) {
                visitor.reference(position, base, end, FieldLayout.isArray(field.getType()) ? FieldLayout.arrayLength(value) : -1);
                visitor.array(value, contents, end);
                end += FieldLayout.alignToReference(contents.byteSize());
            } else if (value != null && !value.getClass().isArray()) {
                visitor.reference(position, base, end, -1);
                end = visit(value, end, enclosing, visitor);
            }
        }
        enclosing.remove(object);
        return end;
    }

    private static MemorySegment contents(Object value) {
        return switch (value) {
            case TornadoNativeArray array -> array.getSegment();
            case int[] array -> MemorySegment.ofArray(array);
            case float[] array -> MemorySegment.ofArray(array);
            case long[] array -> MemorySegment.ofArray(array);
            case double[] array -> MemorySegment.ofArray(array);
            case short[] array -> MemorySegment.ofArray(array);
            case char[] array -> MemorySegment.ofArray(array);
            case byte[] array -> MemorySegment.ofArray(array);
            default -> null;
        };
    }

    private static long visit(Object object, Visitor visitor) {
        return visit(object, 0, Collections.newSetFromMap(new IdentityHashMap<>()), visitor);
    }

    private static final Visitor MEASURE = new Visitor() {
        @Override
        public void primitive(Field field, Object owner, long position) {
            // the layout has its size
        }

        @Override
        public void reference(long position, long owner, long target, long length) {
            // the layout has its size
        }

        @Override
        public void array(Object array, MemorySegment contents, long position) {
            // visit() adds its size
        }
    };

    private record Writer(MemorySegment image) implements Visitor {

        @Override
        public void primitive(Field field, Object owner, long position) {
            switch (FieldLayout.get(field, owner)) {
                case Integer value -> image.set(ValueLayout.JAVA_INT_UNALIGNED, position, value);
                case Float value -> image.set(ValueLayout.JAVA_FLOAT_UNALIGNED, position, value);
                case Long value -> image.set(ValueLayout.JAVA_LONG_UNALIGNED, position, value);
                case Double value -> image.set(ValueLayout.JAVA_DOUBLE_UNALIGNED, position, value);
                case Short value -> image.set(ValueLayout.JAVA_SHORT_UNALIGNED, position, value);
                case Character value -> image.set(ValueLayout.JAVA_CHAR_UNALIGNED, position, value);
                case Byte value -> image.set(ValueLayout.JAVA_BYTE, position, value);
                case Boolean value -> image.set(ValueLayout.JAVA_BYTE, position, (byte) (value ? 1 : 0));
                default -> throw new TornadoRuntimeException("[ERROR] Unexpected value of field " + field);
            }
        }

        @Override
        public void reference(long position, long owner, long target, long length) {
            image.set(ValueLayout.JAVA_INT_UNALIGNED, position, (int) ((target - owner) / FieldLayout.REFERENCE_SCALE));
            if (length >= 0) {
                image.set(ValueLayout.JAVA_LONG_UNALIGNED, position + FieldLayout.ARRAY_LENGTH_OFFSET, length);
            }
        }

        @Override
        public void array(Object array, MemorySegment contents, long position) {
            MemorySegment.copy(contents, 0, image, position, contents.byteSize());
        }
    }

    private record Reader(MemorySegment image) implements Visitor {

        @Override
        public void primitive(Field field, Object owner, long position) {
            FieldLayout.set(field, owner, switch (field.getType().getName()) {
                case "int" -> (Object) image.get(ValueLayout.JAVA_INT_UNALIGNED, position);
                case "float" -> image.get(ValueLayout.JAVA_FLOAT_UNALIGNED, position);
                case "long" -> image.get(ValueLayout.JAVA_LONG_UNALIGNED, position);
                case "double" -> image.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, position);
                case "short" -> image.get(ValueLayout.JAVA_SHORT_UNALIGNED, position);
                case "char" -> image.get(ValueLayout.JAVA_CHAR_UNALIGNED, position);
                case "byte" -> image.get(ValueLayout.JAVA_BYTE, position);
                default -> image.get(ValueLayout.JAVA_BYTE, position) != 0;
            });
        }

        @Override
        public void reference(long position, long owner, long target, long length) {
            // kernels cannot change references
        }

        @Override
        public void array(Object array, MemorySegment contents, long position) {
            if (array instanceof TornadoNativeArray) {
                HostMemory.writableAddress(contents);
            }
            MemorySegment.copy(image, position, contents, 0, contents.byteSize());
        }
    }

    /** Host memory for the whole copy, aligned to 8 bytes. */
    private static MemorySegment image(long bytes) {
        return MemorySegment.ofArray(new long[Math.toIntExact((bytes + Long.BYTES - 1) / Long.BYTES)]).asSlice(0, bytes);
    }

    @Override
    public void allocate(Object reference, long batchSize, Access access) {
        if (batchSize > 0) {
            throw new TornadoRuntimeException("[ERROR] Objects with fields cannot be processed in batches on the WebGPU backend");
        }
        bytes = visit(reference, MEASURE);
        buffer = context.getBufferProvider().getOrAllocateBufferWithSize(bytes, access);
    }

    @Override
    public void markAsFreeBuffer() {
        if (buffer != 0) {
            context.getBufferProvider().markBufferReleased(buffer, access);
            buffer = 0;
        }
    }

    @Override
    public long deallocate() {
        return context.getBufferProvider().deallocate(access);
    }

    @Override
    public long toBuffer() {
        if (buffer == 0) {
            throw new TornadoMemoryException("[ERROR] The device buffer has been released");
        }
        return buffer;
    }

    /** Refuses an object whose arrays are not those the buffer was allocated for: its copy has another layout. */
    private void checkSize(Object reference) {
        long needed = visit(reference, MEASURE);
        if (needed != bytes) {
            throw new TornadoRuntimeException("[ERROR] The arrays in the fields of " + reference.getClass().getName() + " changed size: its copy takes " + needed + " bytes, and its device buffer has "
                    + bytes);
        }
    }

    @Override
    public List<Integer> enqueueWrite(long executionPlanId, Object reference, long batchSize, long hostOffset, int[] events, boolean useDeps) {
        checkSize(reference);
        var image = image(bytes);
        visit(reference, new Writer(image));
        return List.of(context.enqueueWriteBuffer(executionPlanId, toBuffer(), 0, bytes, (long[]) image.heapBase().orElseThrow(), 0, null));
    }

    @Override
    public void write(long executionPlanId, Object reference) {
        enqueueWrite(executionPlanId, reference, 0, 0, null, false);
    }

    @Override
    public int read(long executionPlanId, Object reference, long hostOffset, long partialReadSize, int[] events, boolean useDeps) {
        checkSize(reference);
        var image = image(bytes);
        int event = context.readBuffer(executionPlanId, toBuffer(), 0, bytes, (long[]) image.heapBase().orElseThrow(), 0, null);
        visit(reference, new Reader(image));
        return useDeps ? event : -1;
    }

    @Override
    public void read(long executionPlanId, Object reference) {
        read(executionPlanId, reference, 0, 0, null, false);
    }

    @Override
    public int enqueueRead(long executionPlanId, Object reference, long hostOffset, int[] events, boolean useDeps) {
        return read(executionPlanId, reference, 0, 0, events, useDeps);
    }

    @Override
    public void setBuffer(XPUBufferWrapper wrapper) {
        throw new TornadoRuntimeException("[ERROR] The WebGPU backend does not place objects inside another buffer");
    }

    @Override
    public long getBufferOffset() {
        return 0;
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
        throw new TornadoRuntimeException("[ERROR] An object with fields cannot be a region of an array");
    }

    @Override
    public int getSizeOfType() {
        return 1;
    }
}
