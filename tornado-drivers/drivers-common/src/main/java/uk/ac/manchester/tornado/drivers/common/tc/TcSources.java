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

import java.util.Optional;

import uk.ac.manchester.tornado.api.types.mapped.Mapped;
import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;
import uk.ac.manchester.tornado.api.types.mapped.layout.LayoutDescriptor;
import uk.ac.manchester.tornado.api.types.mapped.layout.MemberDescriptor;
import uk.ac.manchester.tornado.tc.frontend.Frontend;
import uk.ac.manchester.tornado.tc.frontend.MappedType;
import uk.ac.manchester.tornado.tc.frontend.MappedTypes;

/**
 * The class source TC compiles tasks from: the task's class loader, with the layouts of interface-mapped
 * types ({@link Mapped#descriptor}) so that kernels can take {@link MappedBuffer}s. It only translates the
 * layout contract into the frontend's terms; how accessors compile is decided in {@link MappedTypes}.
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
        return Mapped.descriptor(type).map(TcSources::convert);
    }

    static MappedType convert(LayoutDescriptor layout) {
        var members = layout.members().stream().map(TcSources::member).toList();
        if (!layout.isBuffer()) {
            return MappedTypes.struct(layout.internalName(), members);
        }
        var arrays = layout.variableArrays().stream().map(a -> new MappedTypes.Array(a.offset(), a.elementBytes(), a.unit(), a.lengthFields())).toList();
        return MappedTypes.buffer(layout.internalName(), members, arrays, layout.tailBytes());
    }

    private static MappedTypes.Member member(MemberDescriptor m) {
        return new MappedTypes.Member(m.name(), m.methodDescriptor(), MappedType.Kind.valueOf(m.access().name()), m.type().descriptor(), m.segment(), m.offset(), m.stride(),
                m.role() == MemberDescriptor.Role.LENGTH);
    }
}
