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
import java.util.Optional;

import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.mapped.internal.HostAccessors;
import uk.ac.manchester.tornado.api.types.mapped.internal.SchemaRegistry;
import uk.ac.manchester.tornado.api.types.mapped.internal.Storage;
import uk.ac.manchester.tornado.api.types.mapped.layout.LayoutDescriptor;

/** Static helpers for mapped buffers and the layouts of mapped interfaces. */
public final class Mapped {

    private Mapped() {
    }

    /**
     * The layout giving {@code type}'s accessors: its schema's for a buffer, the enclosing buffer's for a
     * struct. Initialises {@code type}, so a schema held in a constant of the interface is registered.
     */
    public static Optional<LayoutDescriptor> descriptor(Class<?> type) {
        return SchemaRegistry.global().lookup(type).map(layout -> layout.descriptor(type));
    }

    /** The TornadoVM array holding {@code buffer}: what tasks and transfers see. */
    public static ByteArray byteArray(MappedBuffer buffer) {
        return storage(buffer).byteArray()
                .orElseThrow(() -> new IllegalArgumentException(buffer.getClass().getName() + " is in plain FFM memory, which tasks do not take: allocate it with Schema.allocate(long...)"));
    }

    /** The memory of {@code buffer}: its layout, from its first member. */
    public static MemorySegment segment(MappedBuffer buffer) {
        return storage(buffer).data();
    }

    /** Whether {@code object} is a buffer made by a {@link Schema} (and not a struct view). */
    public static boolean isBuffer(Object object) {
        return HostAccessors.get().isBuffer(object);
    }

    private static Storage storage(MappedBuffer buffer) {
        return HostAccessors.get().storage(buffer).orElseThrow(() -> new IllegalArgumentException(buffer.getClass().getName() + " was not made by a Schema"));
    }
}
