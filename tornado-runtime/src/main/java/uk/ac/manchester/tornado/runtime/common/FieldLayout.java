/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.runtime.common;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;

/**
 * The layout of an object's copy in device memory. TornadoVM owns it: it does not follow the JVM's
 * object layout, so it needs neither JVMCI nor {@code Unsafe}, and it is the same on every JDK and VM.
 *
 * <ul>
 * <li>A {@value #HEADER_BYTES}-byte header; the runtime zeroes the 8 bytes at {@value #HUB_OFFSET}.</li>
 * <li>Then the superclass's fields, then the class's own: each class's fields in decreasing size,
 * then by name, each aligned to its size (at most 8).</li>
 * <li>A reference takes {@value #REFERENCE_BYTES} bytes: the offset of the referenced object's copy
 * from this object's copy, divided by {@value #REFERENCE_SCALE}.</li>
 * <li>A reference to an array (a Java array or a TornadoVM native array) takes {@value #ARRAY_FIELD_BYTES}
 * bytes, 8-aligned: the reference, then the array's element count as a {@code long}
 * {@value #ARRAY_LENGTH_OFFSET} bytes in. This is where a kernel finds the length of an array it reads
 * from a field.</li>
 * <li>The object's size is the end of its last field, rounded up to 8 bytes.</li>
 * </ul>
 *
 * Field values are read and written through {@link VarHandle}s.
 */
public final class FieldLayout {

    public static final int HEADER_BYTES = 16;
    public static final int HUB_OFFSET = 8;
    public static final int REFERENCE_BYTES = 4;
    public static final int REFERENCE_SCALE = 8;
    public static final int ARRAY_FIELD_BYTES = 16;
    public static final int ARRAY_LENGTH_OFFSET = 8;

    private static final ClassValue<FieldLayout> LAYOUTS = new ClassValue<>() {
        @Override
        protected FieldLayout computeValue(Class<?> type) {
            return new FieldLayout(type);
        }
    };

    private static final Map<Field, VarHandle> HANDLES = new ConcurrentHashMap<>();

    private final Field[] all;
    private final Field[] own;
    private final Map<Field, Integer> offsets;
    private final int end;

    private FieldLayout(Class<?> type) {
        FieldLayout parent = type.getSuperclass() == null ? null : of(type.getSuperclass());
        offsets = new HashMap<>();
        List<Field> fields = new ArrayList<>();
        int position = HEADER_BYTES;
        if (parent != null) {
            offsets.putAll(parent.offsets);
            fields.addAll(Arrays.asList(parent.all));
            position = parent.end;
        }
        List<Field> declared = Arrays.stream(type.getDeclaredFields()) //
                .filter(field -> !Modifier.isStatic(field.getModifiers())) //
                .sorted(Comparator.comparingInt(FieldLayout::sizeOf).reversed().thenComparing(Field::getName)) //
                .toList();
        for (Field field : declared) {
            int size = sizeOf(field);
            int alignment = Math.min(size, Long.BYTES);
            position = (position + alignment - 1) / alignment * alignment;
            offsets.put(field, position);
            position += size;
        }
        fields.addAll(declared);
        all = fields.toArray(Field[]::new);
        own = declared.toArray(Field[]::new);
        end = position;
    }

    /**
     * Rounds a byte count up to a multiple of {@value #REFERENCE_SCALE}: a field's copy must start at such an
     * offset from the object's copy, or the scaled reference to it cannot reach it.
     */
    public static long alignToReference(long bytes) {
        return (bytes + REFERENCE_SCALE - 1) & -REFERENCE_SCALE;
    }

    public static FieldLayout of(Class<?> type) {
        return LAYOUTS.get(type);
    }

    /** Instance fields in layout order: with the superclasses' fields first, or only the class's own. */
    public Field[] fields(boolean includeSuperClasses) {
        return (includeSuperClasses ? all : own).clone();
    }

    /** Offset of {@code field} (declared by this class or a superclass) in the device copy. */
    public int offset(Field field) {
        if (offsets.get(field) instanceof Integer offset) {
            return offset;
        }
        throw new TornadoRuntimeException("field " + field + " is not in the layout");
    }

    /** Size of the device copy in bytes. */
    public int size() {
        return (end + 7) & ~7;
    }

    /** Bytes {@code field} takes in a device copy. */
    public static int sizeOf(Field field) {
        Class<?> type = field.getType();
        if (type.isPrimitive()) {
            return JavaKind.fromJavaClass(type).getByteCount();
        }
        return isArray(type) ? ARRAY_FIELD_BYTES : REFERENCE_BYTES;
    }

    /**
     * Writes reference {@code field} of {@code object} at the buffer's position: the offset of the
     * referenced copy from the object's copy ({@code relativeOffset}), scaled, and for an array its length.
     */
    public static void putReference(ByteBuffer buffer, Field field, Object object, long relativeOffset) {
        int slot = buffer.position();
        buffer.putInt((int) (relativeOffset / REFERENCE_SCALE));
        if (isArray(field.getType())) {
            buffer.putLong(slot + ARRAY_LENGTH_OFFSET, arrayLength(get(field, object)));
        }
    }

    /** Whether a field of this type holds an array, and so carries the array's length in its slot. */
    public static boolean isArray(Class<?> type) {
        return type.isArray() || TornadoNativeArray.class.isAssignableFrom(type);
    }

    /** The element count of an array held in a field: a Java array or a TornadoVM native array. */
    public static long arrayLength(Object array) {
        return array instanceof TornadoNativeArray nativeArray ? nativeArray.getSizeLong() : java.lang.reflect.Array.getLength(array);
    }

    /** Reads {@code field} of {@code object}. */
    public static Object get(Field field, Object object) {
        return handle(field).get(object);
    }

    /**
     * Writes {@code value}, boxed, to {@code field} of {@code object}. A final field that already
     * holds {@code value} is left alone: a kernel cannot assign a final field, so copying an object back
     * from a device finds its final fields unchanged, and writing them anyway is final-field mutation
     * (JEP 500: a warning on JDK 26 and later, an error once it is denied by default, and never
     * possible in a record or hidden class).
     */
    public static void set(Field field, Object object, Object value) {
        if (Modifier.isFinal(field.getModifiers())) {
            if (Objects.equals(get(field, object), value)) {
                return;
            }
            // A VarHandle cannot write a final field; deep reflection still can (not in a record or hidden class).
            try {
                field.setAccessible(true);
                field.set(object, value);
            } catch (IllegalAccessException | RuntimeException e) {
                throw new TornadoRuntimeException("cannot write final field " + field + ": " + e);
            }
            return;
        }
        handle(field).set(object, value);
    }

    private static VarHandle handle(Field field) {
        return HANDLES.computeIfAbsent(field, f -> {
            Class<?> owner = f.getDeclaringClass();
            // This module must read the owner's module (an application class is usually unnamed); the
            // owner's package must be open to it, as for reflection.
            FieldLayout.class.getModule().addReads(owner.getModule());
            try {
                return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).unreflectVarHandle(f).withInvokeBehavior();
            } catch (IllegalAccessException e) {
                throw new TornadoRuntimeException("cannot access field " + f + " (open its package to tornado.runtime): " + e);
            }
        });
    }
}
