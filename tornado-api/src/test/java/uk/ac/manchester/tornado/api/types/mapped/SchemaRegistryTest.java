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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** One layout per mapped interface, found from the type alone. */
class SchemaRegistryTest {

    interface Once extends MappedBuffer {
        int a();

        Schema<Once> SCHEMA = Schema.of(Once.class, s -> s.field("a"));
    }

    interface Shared extends MappedStruct {
        int v();
    }

    interface First extends MappedBuffer {
        Shared s();

        Schema<First> SCHEMA = Schema.of(First.class, b -> b.field("s", s -> s.field("v")));
    }

    interface Second extends MappedBuffer {
        long pad();

        Shared s();
    }

    /** Never referenced before {@link #aSchemaInAConstantIsFoundFromTheType}, so its schema is not registered until then. */
    interface Lazy extends MappedBuffer {
        int a();

        Schema<Lazy> SCHEMA = Schema.of(Lazy.class, s -> s.field("a"));
    }

    @Test
    void anInterfaceHasOneSchema() {
        assertEquals(4, Once.SCHEMA.byteSize());
        var e = assertThrows(IllegalStateException.class, () -> Schema.of(Once.class, s -> s.field("a")));
        assertTrue(e.getMessage().contains("already has a schema"), e.getMessage());
    }

    @Test
    void aSharedStructHasOneLayout() {
        assertEquals(0, First.SCHEMA.descriptor().member("s", "()Luk/ac/manchester/tornado/api/types/mapped/SchemaRegistryTest$Shared;").orElseThrow().offset());
        var e = assertThrows(IllegalStateException.class, () -> Schema.of(Second.class, b -> b.field("pad").field("s", s -> s.pad(4).field("v"))));
        assertTrue(e.getMessage().contains("laid out differently"), e.getMessage());
    }

    @Test
    void aSchemaInAConstantIsFoundFromTheType() {
        var d = Mapped.descriptor(Lazy.class);
        assertTrue(d.isPresent());
        assertEquals(4, d.get().byteSize());
    }
}
