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
package uk.ac.manchester.tornado.api.types.mapped;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.Objects;

import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;

/**
 * Host objects of mapped interfaces: a {@link Proxy} whose handler reads and writes the allocation at the
 * offsets of the {@link MappedLayout}. Indexed accessors are bounds-checked. This implementation works on
 * every JDK TornadoVM supports; a class generated with the Class-File API (JDK 24+) can replace it without
 * changing anything else, since kernels never run it.
 */
final class MappedObjects {

    private MappedObjects() {
    }

    /**
     * The handler of a buffer or struct view: the allocation, where this object starts in it, where each
     * segment of the buffer starts ({@link MappedLayout}) and the element count of each variable-length array.
     */
    record Handler(Schema<?> schema, ByteArray array, MemorySegment data, long base, Map<Method, MappedLayout.Accessor> table, long[] bases, long[] counts) implements InvocationHandler {

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            var a = table.get(method);
            if (a == null) {
                return switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(data) * 31 + Long.hashCode(base);
                    case "equals" -> args[0] != null && Proxy.isProxyClass(args[0].getClass()) && Proxy.getInvocationHandler(args[0]) instanceof Handler h && h.data == data && h.base == base;
                    case "toString" -> method.getDeclaringClass() == Object.class ? schema.type().getSimpleName() + "@" + base : InvocationHandler.invokeDefault(proxy, method, args);
                    default -> {
                        if (method.isDefault()) {
                            yield InvocationHandler.invokeDefault(proxy, method, args);
                        }
                        throw new UnsupportedOperationException(method.toString());
                    }
                };
            }
            long at = base + bases[a.segment()] + a.offset();
            return switch (a.kind()) {
                case GET -> get(a.type(), at);
                case SET -> {
                    if (schema.mappedLayout().isLengthField(a)) {
                        throw new UnsupportedOperationException(method.getName() + " is a length field of " + schema.type().getSimpleName() + ": it is set by allocate() and fixes the layout");
                    }
                    set(a.type(), at, args[0]);
                    yield null;
                }
                case GET_AT -> get(a.type(), element(a, at, (long) args[0]));
                case SET_AT -> {
                    set(a.type(), element(a, at, (long) args[0]), args[1]);
                    yield null;
                }
                case VIEW -> view(a.type(), at);
                case VIEW_AT -> view(a.type(), element(a, at, (long) args[0]));
            };
        }

        private long element(MappedLayout.Accessor a, long at, long index) {
            Objects.checkIndex(index, a.length() == MappedLayout.VARIABLE ? counts[a.variable()] : a.length());
            return at + index * a.stride();
        }

        private Object view(Class<?> type, long at) {
            var layout = schema.mappedLayout();
            return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, new Handler(schema, array, data, at, layout.accessors(type), STRUCT_BASES, counts));
        }

        private Object get(Class<?> type, long at) {
            if (type == HalfFloat.class) {
                return new HalfFloat(data.get(ValueLayout.JAVA_SHORT_UNALIGNED, at));
            }
            var vector = MappedLayout.VectorMember.of(type);
            if (vector != null) {
                try {
                    var v = type.getConstructor().newInstance();
                    var set = type.getMethod("set", int.class, vector.lane());
                    long lane = MappedLayout.sizeOf(vector.lane());
                    for (int i = 0; i < vector.lanes(); i++) {
                        set.invoke(v, i, get(vector.lane(), at + i * lane));
                    }
                    return v;
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("cannot build a " + type.getName(), e);
                }
            }
            return switch (type.getName()) {
                case "boolean" -> data.get(ValueLayout.JAVA_BOOLEAN, at);
                case "byte" -> data.get(ValueLayout.JAVA_BYTE, at);
                case "short" -> data.get(ValueLayout.JAVA_SHORT_UNALIGNED, at);
                case "char" -> data.get(ValueLayout.JAVA_CHAR_UNALIGNED, at);
                case "int" -> data.get(ValueLayout.JAVA_INT_UNALIGNED, at);
                case "long" -> data.get(ValueLayout.JAVA_LONG_UNALIGNED, at);
                case "float" -> data.get(ValueLayout.JAVA_FLOAT_UNALIGNED, at);
                case "double" -> data.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, at);
                default -> throw new IllegalStateException(type.getName());
            };
        }

        private void set(Class<?> type, long at, Object v) {
            if (type == HalfFloat.class) {
                data.set(ValueLayout.JAVA_SHORT_UNALIGNED, at, ((HalfFloat) v).getHalfFloatValue());
                return;
            }
            var vector = MappedLayout.VectorMember.of(type);
            if (vector != null) {
                try {
                    var get = type.getMethod("get", int.class);
                    long lane = MappedLayout.sizeOf(vector.lane());
                    for (int i = 0; i < vector.lanes(); i++) {
                        set(vector.lane(), at + i * lane, get.invoke(v, i));
                    }
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("cannot read a " + type.getName(), e);
                }
                return;
            }
            switch (type.getName()) {
                case "boolean" -> data.set(ValueLayout.JAVA_BOOLEAN, at, (boolean) v);
                case "byte" -> data.set(ValueLayout.JAVA_BYTE, at, (byte) v);
                case "short" -> data.set(ValueLayout.JAVA_SHORT_UNALIGNED, at, (short) v);
                case "char" -> data.set(ValueLayout.JAVA_CHAR_UNALIGNED, at, (char) v);
                case "int" -> data.set(ValueLayout.JAVA_INT_UNALIGNED, at, (int) v);
                case "long" -> data.set(ValueLayout.JAVA_LONG_UNALIGNED, at, (long) v);
                case "float" -> data.set(ValueLayout.JAVA_FLOAT_UNALIGNED, at, (float) v);
                case "double" -> data.set(ValueLayout.JAVA_DOUBLE_UNALIGNED, at, (double) v);
                default -> throw new IllegalStateException(type.getName());
            }
        }
    }

    /** A struct's members are all in its one segment, at offsets from the struct's start. */
    private static final long[] STRUCT_BASES = { 0 };

    static <T extends MappedBuffer> T buffer(Schema<T> schema, ByteArray array) {
        var layout = schema.mappedLayout();
        var data = array.getSegment();
        // Segment by segment: a variable-length array's length fields are before it, so where they are is known.
        var variables = layout.variables();
        var counts = new long[variables.size()];
        var bases = new long[variables.size() + 1];
        for (int j = 0; j < variables.size(); j++) {
            var v = variables.get(j);
            long count = v.unit();
            for (var field : v.lengthFields()) {
                long at = bases[field.segment()] + field.offset();
                if (at + MappedLayout.sizeOf(field.type()) > data.byteSize()) {
                    throw new IllegalArgumentException(data.byteSize() + " bytes are too few for " + schema.type().getName() + ": its length field " + field.method().getName() + " is at byte " + at);
                }
                long n = readLength(field, data, at);
                if (n < 0) {
                    throw new IllegalArgumentException(schema.type().getName() + "." + field.method().getName() + " is " + n);
                }
                count = Math.multiplyExact(count, n);
            }
            counts[j] = count;
            bases[j + 1] = Math.addExact(bases[j] + v.offset(), Math.multiplyExact(count, v.elementBytes()));
        }
        long needed = layout.byteSize(lengths(layout, data, bases));
        if (data.byteSize() < needed) {
            throw new IllegalArgumentException(data.byteSize() + " bytes are too few for " + schema.type().getName() + " (" + needed + " needed)");
        }
        var type = schema.type();
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, new Handler(schema, array, data, 0, layout.accessors(type), bases, counts)));
    }

    private static long[] lengths(MappedLayout layout, MemorySegment data, long[] bases) {
        return layout.variables().stream().flatMap(v -> v.lengthFields().stream()).mapToLong(f -> readLength(f, data, bases[f.segment()] + f.offset())).toArray();
    }

    static void writeLength(MappedLayout.Accessor field, MemorySegment data, long at, long value) {
        if (field.type() == int.class) {
            data.set(ValueLayout.JAVA_INT_UNALIGNED, at, Math.toIntExact(value));
        } else {
            data.set(ValueLayout.JAVA_LONG_UNALIGNED, at, value);
        }
    }

    static long readLength(MappedLayout.Accessor field, MemorySegment data, long at) {
        return field.type() == int.class ? data.get(ValueLayout.JAVA_INT_UNALIGNED, at) : data.get(ValueLayout.JAVA_LONG_UNALIGNED, at);
    }

    /** The handler of a mapped object made here, or null. */
    static Handler handler(Object object) {
        if (object != null && Proxy.isProxyClass(object.getClass()) && Proxy.getInvocationHandler(object) instanceof Handler h) {
            return h;
        }
        return null;
    }
}
