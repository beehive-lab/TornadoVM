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
package uk.ac.manchester.tornado.tc.frontend;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import uk.ac.manchester.tornado.tc.frontend.classfile.ClassFile;
import uk.ac.manchester.tornado.tc.ir.Type;

/**
 * Java value classes (JEP 401, a preview feature from Java 28) as kernels see them. A value object
 * has no identity and its fields are final and strictly initialized (JEP 539, {@code ACC_STRICT_INIT}):
 * it is fully described by its field values, so a kernel may create one, read its fields, call its
 * methods and compare it with {@code ==} (whether two value objects are indistinguishable), and the
 * frontend scalarizes it into its fields after inlining
 * ({@link ValueObjects}).
 *
 * <p>Only what that model covers is accepted: a concrete value class that extends {@code Object} or
 * {@code Record} directly, whose instance fields are primitives, {@code HalfFloat}s, TornadoVM
 * vector types, enums or other such value classes. Anything else that is a value class is
 * {@link Unsupported}.</p>
 */
final class ValueClasses {

    /** A value class and its instance fields as declared (the descriptors give their memory widths). */
    record ValueClass(Type.ValueType type, List<ClassFile.Field> fields) {
    }

    /** A value class the kernel model does not cover yet; the message says why. */
    static final class Unsupported extends RuntimeException {
        Unsupported(String message) {
            super(message, null, false, false);
        }
    }

    private ValueClasses() {
    }

    /**
     * The value class {@code internalName}, or empty for an identity class, an interface or a class
     * that cannot be read. JDK and TornadoVM API classes are never looked up: the frontend binds them.
     */
    static Optional<ValueClass> of(Frontend.BytecodeSource source, String internalName) {
        return of(source, internalName, new java.util.LinkedHashSet<>());
    }

    /** {@code enclosing}: the value classes whose fields are being typed (a value class may not contain itself). */
    private static Optional<ValueClass> of(Frontend.BytecodeSource source, String internalName, java.util.Set<String> enclosing) {
        if (internalName.startsWith("java/") || internalName.startsWith("jdk/") || internalName.startsWith("sun/") || internalName.startsWith("uk/ac/manchester/tornado/api/")
                || internalName.startsWith("[")) {
            return Optional.empty();
        }
        var parsed = source.classFile(internalName);
        if (parsed.isEmpty() || !parsed.get().isValueClass()) {
            return Optional.empty();
        }
        var cf = parsed.get();
        var name = internalName.replace('/', '.');
        if (cf.isAbstract()) {
            throw new Unsupported("abstract value class " + name + " is not supported in kernels yet");
        }
        var superName = cf.superName().orElse("java/lang/Object");
        if (!superName.equals("java/lang/Object") && !superName.equals("java/lang/Record")) {
            throw new Unsupported("value class " + name + " extends " + superName.replace('/', '.')
                    + ": only value classes that extend Object directly, and value records, are supported in kernels yet");
        }
        if (!enclosing.add(internalName)) {
            throw new Unsupported("value class " + name + " contains itself (through " + String.join(", ", enclosing).replace('/', '.') + "): a kernel value object must be finite");
        }
        var fields = new ArrayList<Type.ValueType.Field>();
        for (var field : cf.instanceFields()) {
            fields.add(new Type.ValueType.Field(field.name(), fieldType(source, name, field, enclosing)));
        }
        enclosing.remove(internalName);
        return Optional.of(new ValueClass(new Type.ValueType(name, fields), cf.instanceFields()));
    }

    private static Type fieldType(Frontend.BytecodeSource source, String owner, ClassFile.Field field, java.util.Set<String> enclosing) {
        var descriptor = field.descriptor();
        if (descriptor.startsWith("L") && source.enumInfo(descriptor.substring(1, descriptor.length() - 1)).isPresent()) {
            return Type.I32; // an enum is its ordinal
        }
        var type = Bindings.type(descriptor);
        // Primitives, HalfFloat and vectors; not boxes (Bindings types them as their primitive, but a
        // field of a boxed type may hold null).
        boolean primitive = descriptor.length() == 1 && (type instanceof Type.IntType || type instanceof Type.FloatType);
        if (primitive || descriptor.equals("L" + Bindings.HALF_FLOAT + ";") || type instanceof Type.VectorType) {
            return type;
        }
        if (descriptor.startsWith("L")) {
            var nested = of(source, descriptor.substring(1, descriptor.length() - 1), enclosing);
            if (nested.isPresent()) {
                return nested.get().type(); // a value object inside a value object: its fields, in turn
            }
        }
        throw new Unsupported("field " + owner + "." + field.name() + " of type " + descriptor
                + " is not supported in a kernel value class: use primitives, HalfFloat, TornadoVM vector types, enums or value classes");
    }
}
