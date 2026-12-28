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
package uk.ac.manchester.tornado.drivers.common.tc;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import uk.ac.manchester.tornado.api.internal.annotations.Payload;
import uk.ac.manchester.tornado.api.internal.annotations.Vector;
import uk.ac.manchester.tornado.api.types.arrays.BFloat16Array;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.runtime.common.FieldLayout;
import uk.ac.manchester.tornado.runtime.utils.TornadoUtils;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloArguments;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloType;

/**
 * The fields of an object argument for a tensor accelerator, which has no memory to lay an object out in: each
 * field is an array of its own, in the objects the object holds too. A vector ({@code Float4}) is the array of its lanes.
 */
public final class TensorFields {

    /** {@code field} of {@code owner}. {@code array} is the array it holds, or null for a primitive field. */
    public record Slot(String path, Object owner, Field field, Object array) {

        HloArguments.Field describe() {
            return array != null ? new HloArguments.Field(path, type(array), FieldLayout.arrayLength(array)) : new HloArguments.Field(path, type(field.getType()), 1);
        }
    }

    private TensorFields() {
    }

    /** Whether {@code object} is passed field by field. */
    public static boolean isObject(Object object) {
        return object != null && !FieldLayout.isArray(object.getClass()) && !isVector(object) && !object.getClass().getName().startsWith("java.");
    }

    public static boolean isVector(Object object) {
        return object.getClass().isAnnotationPresent(Vector.class);
    }

    /** The Java array that holds the lanes of a vector. */
    public static Object lanes(Object vector) {
        return TornadoUtils.getAnnotatedObjectFromField(vector, Payload.class);
    }

    /** The slots of {@code object}, in an order that depends on its class only. */
    public static List<Slot> of(Object object) {
        var slots = new ArrayList<Slot>();
        collect(object, "", slots, Collections.newSetFromMap(new IdentityHashMap<>()));
        return slots;
    }

    private static void collect(Object object, String prefix, List<Slot> slots, Set<Object> holders) {
        if (!holders.add(object)) {
            return; // an object that holds itself
        }
        for (var field : FieldLayout.of(object.getClass()).fields(true)) {
            var type = field.getType();
            var path = prefix + field.getName();
            if (type.isPrimitive()) {
                slots.add(new Slot(path, object, field, null));
                continue;
            }
            var value = FieldLayout.get(field, object);
            if (value == null) {
                continue;
            }
            if (isVector(value)) {
                slots.add(new Slot(path, object, field, lanes(value)));
            } else if (value instanceof TornadoNativeArray || value.getClass().isArray() && value.getClass().getComponentType().isPrimitive()) {
                slots.add(new Slot(path, object, field, value));
            } else if (isObject(value)) {
                collect(value, path + ".", slots, holders);
            }
        }
        holders.remove(object);
    }

    private static HloType type(Object array) {
        return switch (array) {
            case FloatArray a -> HloType.F32;
            case DoubleArray a -> HloType.F64;
            case HalfFloatArray a -> HloType.F16;
            case BFloat16Array a -> HloType.BF16;
            case TornadoNativeArray a -> switch (a.getElementSize()) {
                case 1 -> HloType.S8;
                case 2 -> HloType.S16;
                case 4 -> HloType.S32;
                default -> HloType.S64;
            };
            default -> type(array.getClass().getComponentType());
        };
    }

    private static HloType type(Class<?> primitive) {
        return switch (primitive.getName()) {
            case "float" -> HloType.F32;
            case "double" -> HloType.F64;
            case "byte", "boolean" -> HloType.S8;
            case "short", "char" -> HloType.S16;
            case "int" -> HloType.S32;
            default -> HloType.S64;
        };
    }
}
