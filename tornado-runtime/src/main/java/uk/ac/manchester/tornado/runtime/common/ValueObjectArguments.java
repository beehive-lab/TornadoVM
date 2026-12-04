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

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;

/**
 * Host-side checks on value objects (JEP 401, preview in JDK 28) passed to kernels.
 *
 * <p>JEP 401 lets a variable or field whose type is a value class hold {@code null}: a value object
 * has no identity, but a reference to one is still nullable until null-restricted types arrive. The
 * TornadoVM compiler (TC) copies a value-object argument to the device field by field and computes
 * with the fields as plain values, so it has no representation for {@code null}. A null value-object
 * argument, or a null field inside one (a nested value object, a vector, a {@code HalfFloat} or an
 * enum), is therefore refused here, on the host, before the kernel is compiled or launched, with a
 * message that names the parameter and the field path.
 */
public final class ValueObjectArguments {

    /**
     * Whether a class is a value class: {@code Class.isValue()}, looked up reflectively because
     * TornadoVM is compiled for JDKs that do not have it (false on those).
     */
    private static final ClassValue<Boolean> IS_VALUE = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> c) {
            if (c.isPrimitive() || c.isArray()) {
                return false;
            }
            try {
                return (Boolean) Class.class.getMethod("isValue").invoke(c);
            } catch (ReflectiveOperationException | RuntimeException e) {
                return false;
            }
        }
    };

    private ValueObjectArguments() {
    }

    /** Whether {@code c} is a value class (always false before JDK 28 or without {@code --enable-preview}). */
    public static boolean isValueClass(Class<?> c) {
        return IS_VALUE.get(c);
    }

    /**
     * Checks the {@code arguments} of task {@code method}, whose declared types (with the receiver
     * first for an instance method) are {@code declared}.
     *
     * @throws TornadoRuntimeException
     *     for a null argument of a value-class parameter, or a null field of a value-object argument
     */
    public static void check(Method method, Class<?>[] declared, Object[] arguments) {
        for (int i = 0; i < arguments.length && i < declared.length; i++) {
            if (!isValueClass(declared[i])) {
                continue;
            }
            var task = method.getDeclaringClass().getSimpleName() + "." + method.getName();
            int parameter = Modifier.isStatic(method.getModifiers()) ? i : i - 1; // -1: the receiver
            var name = parameter < 0 ? "this" : method.getParameters()[parameter].getName();
            if (arguments[i] == null) {
                throw new TornadoRuntimeException("Task " + task + ": parameter " + name + " (value class " + declared[i].getName() + ") is null. "
                        + "A value object passed to a kernel is copied to the device field by field, so it cannot be null; pass a value object, and a separate flag if it can be absent");
            }
            checkFields(task, name, arguments[i]);
        }
    }

    private static void checkFields(String task, String path, Object value) {
        for (var c = value.getClass(); c != null && c != Object.class && c != Record.class; c = c.getSuperclass()) {
            for (var field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
                    continue;
                }
                var held = FieldLayout.get(field, value);
                var fieldPath = path + "." + field.getName();
                if (held == null) {
                    throw new TornadoRuntimeException("Task " + task + ": field " + fieldPath + " (" + field.getType().getName() + ") of a value-object argument is null. "
                            + "Kernels read value objects field by field and have no representation for null; give the field a value on the host");
                }
                if (isValueClass(held.getClass())) {
                    checkFields(task, fieldPath, held);
                }
            }
        }
    }
}
