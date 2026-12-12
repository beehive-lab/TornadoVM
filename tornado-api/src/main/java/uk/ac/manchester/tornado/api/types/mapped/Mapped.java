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
import java.util.concurrent.ConcurrentHashMap;

import uk.ac.manchester.tornado.api.types.arrays.ByteArray;

/** Host-side helpers for mapped types, and the registry of their layouts the compiler reads. */
public final class Mapped {

    private static final ConcurrentHashMap<Class<?>, MappedLayout> LAYOUTS = new ConcurrentHashMap<>();

    private Mapped() {
    }

    static void register(Schema<?> schema) {
        var layout = schema.mappedLayout();
        var previous = LAYOUTS.putIfAbsent(schema.type(), layout);
        if (previous != null) {
            throw new IllegalStateException(schema.type().getName() + " already has a schema: one per interface");
        }
        for (var type : layout.interfaces()) {
            if (type != schema.type()) {
                // A struct type shared by two buffers must be laid out the same in both.
                var other = LAYOUTS.putIfAbsent(type, layout);
                if (other != null && !other.accessors(type).values().stream().map(a -> a.offset() + "/" + a.stride()).toList()
                        .equals(layout.accessors(type).values().stream().map(a -> a.offset() + "/" + a.stride()).toList())) {
                    throw new IllegalStateException(type.getName() + " is laid out differently in " + other.root().getName() + " and " + schema.type().getName());
                }
            }
        }
    }

    /**
     * The layout that gives {@code type}'s accessors: its schema for a buffer, the enclosing buffer's for a
     * struct. Initialises {@code type}, so a schema held in a constant of the interface is registered.
     */
    public static Optional<MappedLayout> layout(Class<?> type) {
        if (!MappedBuffer.class.isAssignableFrom(type) && !MappedStruct.class.isAssignableFrom(type)) {
            return Optional.empty();
        }
        var layout = LAYOUTS.get(type);
        if (layout == null) {
            try {
                Class.forName(type.getName(), true, type.getClassLoader());
            } catch (ClassNotFoundException e) {
                return Optional.empty();
            }
            layout = LAYOUTS.get(type);
        }
        return Optional.ofNullable(layout);
    }

    /** The TornadoVM array holding {@code buffer}: what tasks and transfers see. */
    public static ByteArray byteArray(MappedBuffer buffer) {
        var h = MappedObjects.handler(buffer);
        if (h == null) {
            throw new IllegalArgumentException(buffer.getClass().getName() + " was not made by a Schema");
        }
        return h.array();
    }

    /** The memory of {@code buffer}: its layout, without TornadoVM's array header. */
    public static MemorySegment segment(MappedBuffer buffer) {
        return byteArray(buffer).getSegment();
    }

    /** Whether {@code object} is a buffer made by a {@link Schema} (and not a struct view). */
    public static boolean isBuffer(Object object) {
        var h = MappedObjects.handler(object);
        return h != null && object instanceof MappedBuffer && h.base() == 0;
    }
}
