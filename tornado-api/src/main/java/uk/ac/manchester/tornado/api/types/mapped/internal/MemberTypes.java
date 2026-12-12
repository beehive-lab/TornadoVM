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
package uk.ac.manchester.tornado.api.types.mapped.internal;

import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.Optional;

import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.mapped.layout.MemberType;
import uk.ac.manchester.tornado.api.types.vectors.Double16;
import uk.ac.manchester.tornado.api.types.vectors.Double2;
import uk.ac.manchester.tornado.api.types.vectors.Double4;
import uk.ac.manchester.tornado.api.types.vectors.Double8;
import uk.ac.manchester.tornado.api.types.vectors.Float16;
import uk.ac.manchester.tornado.api.types.vectors.Float2;
import uk.ac.manchester.tornado.api.types.vectors.Float4;
import uk.ac.manchester.tornado.api.types.vectors.Float8;
import uk.ac.manchester.tornado.api.types.vectors.Half16;
import uk.ac.manchester.tornado.api.types.vectors.Half2;
import uk.ac.manchester.tornado.api.types.vectors.Half4;
import uk.ac.manchester.tornado.api.types.vectors.Half8;
import uk.ac.manchester.tornado.api.types.vectors.Int16;
import uk.ac.manchester.tornado.api.types.vectors.Int2;
import uk.ac.manchester.tornado.api.types.vectors.Int4;
import uk.ac.manchester.tornado.api.types.vectors.Int8;

/**
 * The Java types a member can hold by value, and how the host reads and writes them: primitives,
 * {@link HalfFloat}, and the TornadoVM vector types of 2, 4, 8 or 16 lanes. Three-lane vectors are left out:
 * they are 12 bytes in Java and 16 in OpenCL and CUDA.
 */
public final class MemberTypes {

    private record VectorAccess(MemberType.Vector type, Class<?> lane, MethodHandle create, MethodHandle get, MethodHandle set) {
    }

    private static final Map<Class<?>, MemberType> VALUES;
    private static final Map<Class<?>, VectorAccess> VECTORS;

    static {
        var primitives = Map.<Class<?>, MemberType> of(boolean.class, primitive("Z", 1), byte.class, primitive("B", 1), short.class, primitive("S", 2), char.class, primitive("C", 2), int.class,
                primitive("I", 4), long.class, primitive("J", 8), float.class, primitive("F", 4), double.class, primitive("D", 8));
        var vectors = new java.util.HashMap<Class<?>, VectorAccess>();
        Class<?>[][] byLane = { { float.class, Float2.class, Float4.class, Float8.class, Float16.class }, //
                { int.class, Int2.class, Int4.class, Int8.class, Int16.class }, //
                { double.class, Double2.class, Double4.class, Double8.class, Double16.class }, //
                { HalfFloat.class, Half2.class, Half4.class, Half8.class, Half16.class } };
        var half = new MemberType.Half();
        for (var row : byLane) {
            var lane = row[0];
            var laneType = lane == HalfFloat.class ? half : primitives.get(lane);
            for (int k = 1; k < row.length; k++) {
                vectors.put(row[k], vector(row[k], lane, laneType, 1 << k));
            }
        }
        var values = new java.util.HashMap<Class<?>, MemberType>(primitives);
        values.put(HalfFloat.class, half);
        vectors.forEach((c, v) -> values.put(c, v.type()));
        VALUES = Map.copyOf(values);
        VECTORS = Map.copyOf(vectors);
    }

    private MemberTypes() {
    }

    private static MemberType primitive(String descriptor, long size) {
        return new MemberType.Primitive(descriptor, size);
    }

    private static VectorAccess vector(Class<?> c, Class<?> lane, MemberType laneType, int lanes) {
        try {
            var lookup = MethodHandles.lookup();
            return new VectorAccess(new MemberType.Vector(descriptor(c), laneType, lanes), lane, lookup.findConstructor(c, MethodType.methodType(void.class)),
                    lookup.findVirtual(c, "get", MethodType.methodType(lane, int.class)), lookup.findVirtual(c, "set", MethodType.methodType(void.class, int.class, lane)));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The member type of a value class, or empty if {@code c} cannot be held by value. */
    public static Optional<MemberType> value(Class<?> c) {
        return Optional.ofNullable(VALUES.get(c));
    }

    public static boolean isValue(Class<?> c) {
        return VALUES.containsKey(c);
    }

    public static MemberType require(Class<?> c) {
        return value(c).orElseThrow(() -> new IllegalStateException("not a value member type: " + c.getName()));
    }

    /** The JVM field descriptor of {@code c}. */
    public static String descriptor(Class<?> c) {
        return c.describeConstable().orElseThrow().descriptorString();
    }

    // ------------------------------------------------------------------ host access

    /** The value of type {@code c} at byte {@code at} of {@code data}. */
    public static Object read(Class<?> c, MemorySegment data, long at) {
        var vector = VECTORS.get(c);
        if (vector != null) {
            try {
                var v = vector.create().invoke();
                long laneBytes = vector.type().lane().byteSize();
                for (int i = 0; i < vector.type().lanes(); i++) {
                    vector.set().invoke(v, i, read(vector.lane(), data, at + i * laneBytes));
                }
                return v;
            } catch (Throwable e) {
                throw new IllegalStateException("cannot build a " + c.getName(), e);
            }
        }
        if (c == HalfFloat.class) {
            return new HalfFloat(data.get(ValueLayout.JAVA_SHORT_UNALIGNED, at));
        }
        return switch (require(c).descriptor()) {
            case "Z" -> data.get(ValueLayout.JAVA_BOOLEAN, at);
            case "B" -> data.get(ValueLayout.JAVA_BYTE, at);
            case "S" -> data.get(ValueLayout.JAVA_SHORT_UNALIGNED, at);
            case "C" -> data.get(ValueLayout.JAVA_CHAR_UNALIGNED, at);
            case "I" -> data.get(ValueLayout.JAVA_INT_UNALIGNED, at);
            case "J" -> data.get(ValueLayout.JAVA_LONG_UNALIGNED, at);
            case "F" -> data.get(ValueLayout.JAVA_FLOAT_UNALIGNED, at);
            case "D" -> data.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, at);
            default -> throw new IllegalStateException(c.getName());
        };
    }

    /** Writes {@code value}, of type {@code c}, at byte {@code at} of {@code data}. */
    public static void write(Class<?> c, MemorySegment data, long at, Object value) {
        var vector = VECTORS.get(c);
        if (vector != null) {
            try {
                long laneBytes = vector.type().lane().byteSize();
                for (int i = 0; i < vector.type().lanes(); i++) {
                    write(vector.lane(), data, at + i * laneBytes, vector.get().invoke(value, i));
                }
                return;
            } catch (Throwable e) {
                throw new IllegalStateException("cannot read a " + c.getName(), e);
            }
        }
        if (c == HalfFloat.class) {
            data.set(ValueLayout.JAVA_SHORT_UNALIGNED, at, ((HalfFloat) value).getHalfFloatValue());
            return;
        }
        switch (require(c).descriptor()) {
            case "Z" -> data.set(ValueLayout.JAVA_BOOLEAN, at, (boolean) value);
            case "B" -> data.set(ValueLayout.JAVA_BYTE, at, (byte) value);
            case "S" -> data.set(ValueLayout.JAVA_SHORT_UNALIGNED, at, (short) value);
            case "C" -> data.set(ValueLayout.JAVA_CHAR_UNALIGNED, at, (char) value);
            case "I" -> data.set(ValueLayout.JAVA_INT_UNALIGNED, at, (int) value);
            case "J" -> data.set(ValueLayout.JAVA_LONG_UNALIGNED, at, (long) value);
            case "F" -> data.set(ValueLayout.JAVA_FLOAT_UNALIGNED, at, (float) value);
            case "D" -> data.set(ValueLayout.JAVA_DOUBLE_UNALIGNED, at, (double) value);
            default -> throw new IllegalStateException(c.getName());
        }
    }

    // ------------------------------------------------------------------ FFM

    /** The FFM layout of a value member: naturally aligned, a vector to its whole size. */
    public static MemoryLayout memoryLayout(MemberType type) {
        return switch (type) {
            case MemberType.Half h -> ValueLayout.JAVA_SHORT;
            case MemberType.Vector v -> MemoryLayout.sequenceLayout(v.lanes(), memoryLayout(v.lane())).withByteAlignment(v.byteSize());
            case MemberType.Primitive p -> switch (p.descriptor()) {
                case "Z" -> ValueLayout.JAVA_BOOLEAN;
                case "B" -> ValueLayout.JAVA_BYTE;
                case "S" -> ValueLayout.JAVA_SHORT;
                case "C" -> ValueLayout.JAVA_CHAR;
                case "I" -> ValueLayout.JAVA_INT;
                case "J" -> ValueLayout.JAVA_LONG;
                case "F" -> ValueLayout.JAVA_FLOAT;
                case "D" -> ValueLayout.JAVA_DOUBLE;
                default -> throw new IllegalStateException(p.descriptor());
            };
            case MemberType.Struct s -> throw new IllegalArgumentException("a struct has no value layout: " + s.descriptor());
        };
    }
}
