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

import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;

import uk.ac.manchester.tornado.api.types.mapped.Mapped;
import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;
import uk.ac.manchester.tornado.api.types.mapped.MappedLayout;
import uk.ac.manchester.tornado.tc.frontend.Frontend;
import uk.ac.manchester.tornado.tc.frontend.MappedType;

/**
 * The class source TC compiles tasks from: the task's class loader, with the layouts of interface-mapped
 * types ({@link Mapped}) so that kernels can take {@link MappedBuffer}s.
 */
final class TcSources {

    private TcSources() {
    }

    static Frontend.BytecodeSource of(ClassLoader loader) {
        return Frontend.BytecodeSource.withMappedTypes(Frontend.BytecodeSource.classLoader(loader), name -> mappedType(loader, name));
    }

    /** The mapped type {@code internalName}, from the schema registered for it. */
    static Optional<MappedType> mappedType(ClassLoader loader, String internalName) {
        Class<?> type;
        try {
            type = Class.forName(internalName.replace('/', '.'), false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            return Optional.empty();
        }
        return Mapped.layout(type).map(layout -> convert(type, layout));
    }

    private static MappedType convert(Class<?> type, MappedLayout layout) {
        var accessors = new HashMap<String, MappedType.Accessor>();
        boolean root = type == layout.root();
        for (var a : layout.accessors(type).values()) {
            var m = a.method();
            var key = m.getName() + MethodType.methodType(m.getReturnType(), m.getParameterTypes()).toMethodDescriptorString();
            if (root && layout.isLengthField(a) && a.kind() == MappedLayout.Kind.SET) {
                continue; // fixed by allocate(): a kernel calling it gets TC-E1019 (not an accessor)
            }
            if (root && a.kind() == MappedLayout.Kind.GET && layout.lengthFromSize() && layout.lengthFields().equals(List.of(m.getName()))) {
                // The one length field of the one variable-length array, which ends the buffer: (allocation
                // size - array offset) / bytes per unit, known wherever the allocation's size is.
                long unit = layout.variableStride() * layout.variableUnit();
                accessors.put(key, new MappedType.Accessor(MappedType.Kind.LENGTH, element(a.type()), layout.variableOffset(), unit));
                continue;
            }
            accessors.put(key, accessor(a));
        }
        var variables = new ArrayList<MappedType.Variable>();
        if (root) {
            for (var v : layout.variables()) {
                variables.add(new MappedType.Variable(v.offset(), v.elementBytes(), v.unit(), v.lengthFields().stream().map(TcSources::accessor).toList()));
            }
        }
        return new MappedType(type.getName().replace('.', '/'), MappedBuffer.class.isAssignableFrom(type), accessors, variables);
    }

    private static MappedType.Accessor accessor(MappedLayout.Accessor a) {
        return new MappedType.Accessor(MappedType.Kind.valueOf(a.kind().name()), element(a.type()), a.segment(), a.offset(), a.stride());
    }

    /** The field descriptor of a member type: {@code F}, {@code Luk/.../HalfFloat;}, {@code Lpkg/S;}. */
    private static String element(Class<?> type) {
        return type.isPrimitive() ? MethodType.methodType(type).toMethodDescriptorString().substring(2) : "L" + type.getName().replace('.', '/') + ";";
    }
}
