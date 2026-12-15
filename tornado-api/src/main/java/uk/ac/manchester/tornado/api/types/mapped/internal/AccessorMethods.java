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

import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import uk.ac.manchester.tornado.api.types.mapped.MappedSchemaException;
import uk.ac.manchester.tornado.api.types.mapped.MappedStruct;
import uk.ac.manchester.tornado.api.types.mapped.layout.MemberDescriptor.Access;

/**
 * The accessor conventions of mapped interfaces (HAT's): {@code T x()} and {@code void x(T)} for a member,
 * {@code T x(long)} and {@code void x(long, T)} for an element of an array member, and {@code S x()} or
 * {@code S x(long)} returning a struct interface for a view.
 */
public final class AccessorMethods {

    private AccessorMethods() {
    }

    /** The methods of {@code type} that a schema must give a member for: abstract, neither default nor static. */
    public static List<Method> abstractMethods(Class<?> type) {
        var out = new ArrayList<Method>();
        for (var m : type.getMethods()) {
            if (Modifier.isAbstract(m.getModifiers()) && !m.isDefault() && !Modifier.isStatic(m.getModifiers())) {
                out.add(m);
            }
        }
        out.sort(Comparator.comparing(Method::toGenericString));
        return out;
    }

    /** The shape of an accessor method, or null if it is not one. */
    public static Access accessOf(Method m) {
        var p = m.getParameterTypes();
        boolean returns = m.getReturnType() != void.class;
        boolean struct = MappedStruct.class.isAssignableFrom(m.getReturnType()) && m.getReturnType().isInterface();
        boolean returnsValue = MemberTypes.isValue(m.getReturnType());
        if (p.length == 0 && returns) {
            return struct ? Access.VIEW : returnsValue ? Access.GET : null;
        }
        if (p.length == 1 && !returns) {
            return MemberTypes.isValue(p[0]) ? Access.SET : null;
        }
        if (p.length == 1 && p[0] == long.class && returns) {
            return struct ? Access.VIEW_AT : returnsValue ? Access.GET_AT : null;
        }
        if (p.length == 2 && p[0] == long.class && !returns) {
            return MemberTypes.isValue(p[1]) ? Access.SET_AT : null;
        }
        return null;
    }

    /** The member type an accessor reads or writes. */
    public static Class<?> memberTypeOf(Method m) {
        return switch (accessOf(m)) {
            case GET, GET_AT, VIEW, VIEW_AT -> m.getReturnType();
            case SET -> m.getParameterTypes()[0];
            case SET_AT -> m.getParameterTypes()[1];
        };
    }

    /** The type of member {@code name} of {@code type}, from its accessors. */
    public static Class<?> memberType(Class<?> type, String name) {
        for (var m : abstractMethods(type)) {
            if (m.getName().equals(name) && accessOf(m) != null) {
                return memberTypeOf(m);
            }
        }
        throw new MappedSchemaException(type.getName() + " has no accessor for member '" + name + "'");
    }

    /** The JVM descriptor of {@code m}, {@code "(J)F"}. */
    public static String methodDescriptor(Method m) {
        return MethodType.methodType(m.getReturnType(), m.getParameterTypes()).toMethodDescriptorString();
    }
}
