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

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;
import uk.ac.manchester.tornado.api.types.mapped.MappedStruct;

/**
 * Which layout gives each mapped interface its accessors: the buffer's schema, and for a struct type the
 * layout of the buffer it is in. One schema per buffer interface, since compilers find the layout by a
 * parameter's type; a struct type shared by two buffers must be laid out the same in both.
 */
public final class SchemaRegistry {

    private static final SchemaRegistry GLOBAL = new SchemaRegistry();

    private final ConcurrentHashMap<Class<?>, PlannedLayout> layouts = new ConcurrentHashMap<>();

    /** The registry that {@code Schema.of} registers in and compilers read. */
    public static SchemaRegistry global() {
        return GLOBAL;
    }

    public synchronized void register(PlannedLayout layout) {
        var root = layout.root();
        if (layouts.containsKey(root)) {
            throw new IllegalStateException(root.getName() + " already has a schema: one per interface");
        }
        for (var type : layout.interfaces()) {
            var other = layouts.get(type);
            if (type != root && other != null && !other.descriptor(type).equals(layout.descriptor(type))) {
                throw new IllegalStateException(type.getName() + " is laid out differently in " + other.root().getName() + " and " + root.getName());
            }
        }
        layouts.put(root, layout);
        for (var type : layout.interfaces()) {
            layouts.putIfAbsent(type, layout);
        }
    }

    /**
     * The layout giving {@code type}'s accessors. Initialises {@code type} if it has none yet, so that a schema
     * held in a constant of the interface is registered.
     */
    public Optional<PlannedLayout> lookup(Class<?> type) {
        if (!MappedBuffer.class.isAssignableFrom(type) && !MappedStruct.class.isAssignableFrom(type)) {
            return Optional.empty();
        }
        // A schema is usually a constant of its buffer interface, and struct interfaces are usually nested in
        // it: initialise the type, then the interfaces enclosing it, until one registers the layout.
        for (Class<?> c = type; c != null; c = c.getDeclaringClass()) {
            var layout = layouts.get(type);
            if (layout != null) {
                return Optional.of(layout);
            }
            try {
                Class.forName(c.getName(), true, c.getClassLoader());
            } catch (ClassNotFoundException | LinkageError e) {
                return Optional.empty();
            }
        }
        return Optional.ofNullable(layouts.get(type));
    }
}
