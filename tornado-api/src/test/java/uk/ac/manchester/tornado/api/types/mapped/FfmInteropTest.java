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

import java.lang.foreign.Arena;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

import org.junit.jupiter.api.Test;

/**
 * The layout is plain FFM: the same bytes whether a buffer lives in a TornadoVM array or in memory from an
 * {@link Arena}, and {@link Schema#layout} is the {@code GroupLayout} an FFM programmer would write.
 */
class FfmInteropTest {

    @Test
    void theGroupLayoutIsTheHandWrittenOne() {
        var expected = MemoryLayout.structLayout( //
                ValueLayout.JAVA_BYTE.withName("flag"), MemoryLayout.paddingLayout(1), ValueLayout.JAVA_SHORT.withName("id"), ValueLayout.JAVA_INT.withName("count"), //
                ValueLayout.JAVA_DOUBLE.withName("total"), //
                MemoryLayout.structLayout(ValueLayout.JAVA_FLOAT.withName("x"), ValueLayout.JAVA_FLOAT.withName("y")).withName("origin"), //
                MemoryLayout.sequenceLayout(8, ValueLayout.JAVA_FLOAT).withName("weights")).withName("Record");
        assertEquals(expected, SchemaLayoutTest.Record.SCHEMA.layout());
    }

    @Test
    void anArenaBufferHasTheSameBytesAsAByteArrayBuffer() {
        try (var arena = Arena.ofConfined()) {
            var inArena = HatSchemas.ComplexArray.schema.allocate(arena, 5);
            var inArray = HatSchemas.ComplexArray.schema.allocate(5);
            for (var buffer : new HatSchemas.ComplexArray[] { inArena, inArray }) {
                for (int i = 0; i < 5; i++) {
                    buffer.complex(i).real(i);
                    buffer.complex(i).imag(-i);
                }
            }
            assertEquals(-1, Mapped.segment(inArena).mismatch(Mapped.segment(inArray)));
            assertEquals(0, Mapped.segment(inArena).address() % 16);
            assertTrue(Mapped.isBuffer(inArena));
            // Tasks take TornadoVM arrays: copy the bytes into one.
            var e = assertThrows(IllegalArgumentException.class, () -> Mapped.byteArray(inArena));
            assertTrue(e.getMessage().contains("Schema.allocate(long...)"), e.getMessage());
            Mapped.segment(inArray).fill((byte) 0);
            MemorySegment.copy(Mapped.segment(inArena), 0, Mapped.segment(inArray), 0, Mapped.segment(inArena).byteSize());
            assertEquals(-4f, inArray.complex(4).imag());
        }
    }

    @Test
    void wrappingMemoryWrittenThroughTheGroupLayout() {
        // Offsets from the GroupLayout, written with plain ValueLayouts: the same on JDK 21 (FFM preview) and 22+.
        var layout = HatSchemas.F32Array.schema.layout(4);
        long length = layout.byteOffset(MemoryLayout.PathElement.groupElement("length"));
        long element3 = layout.byteOffset(MemoryLayout.PathElement.groupElement("array"), MemoryLayout.PathElement.sequenceElement(3));
        try (var arena = Arena.ofConfined()) {
            var segment = arena.allocate(layout);
            segment.set(ValueLayout.JAVA_INT, length, 4);
            segment.set(ValueLayout.JAVA_FLOAT, element3, 2.5f);
            var a = HatSchemas.F32Array.schema.wrap(segment);
            assertEquals(4, a.length());
            assertEquals(2.5f, a.array(3));
            assertThrows(IndexOutOfBoundsException.class, () -> a.array(4));
        }
    }

    @Test
    void wrappedMemoryMustHoldTheLayout() {
        try (var arena = Arena.ofConfined()) {
            var tooSmall = arena.allocate(8, 16);
            tooSmall.set(ValueLayout.JAVA_INT, 0, 4);
            var e = assertThrows(MappedSchemaException.class, () -> HatSchemas.F32Array.schema.wrap(tooSmall));
            assertTrue(e.getMessage().contains("too few"), e.getMessage());
            var misaligned = arena.allocate(64, 16).asSlice(2);
            var f = assertThrows(MappedSchemaException.class, () -> HostAccessorTest.Particles.SCHEMA.wrap(misaligned));
            assertTrue(f.getMessage().contains("16-byte aligned"), f.getMessage());
        }
        // Heap memory: the host reads it at any alignment.
        var heap = MemorySegment.ofArray(new byte[4 + 4 * 4]);
        heap.set(ValueLayout.JAVA_INT_UNALIGNED, 0, 4);
        assertEquals(4, HatSchemas.F32Array.schema.wrap(heap).length());
    }
}
