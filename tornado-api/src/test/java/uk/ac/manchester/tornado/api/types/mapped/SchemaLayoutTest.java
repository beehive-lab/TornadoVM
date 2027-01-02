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

import java.lang.foreign.MemoryLayout.PathElement;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Where members go, and the errors a schema that does not fit its interface gives. */
class SchemaLayoutTest {

    /** Scalars of several widths, explicit padding, a nested struct and a fixed-length array. */
    interface Record extends MappedBuffer {
        byte flag();

        void flag(byte v);

        short id();

        void id(short v);

        int count();

        void count(int v);

        double total();

        void total(double v);

        Point origin();

        float weights(long i);

        void weights(long i, float v);

        interface Point extends MappedStruct {
            float x();

            void x(float v);

            float y();

            void y(float v);
        }

        Schema<Record> SCHEMA = Schema.of(Record.class, r -> r.field("flag").pad(1).field("id").field("count").field("total") //
                .field("origin", p -> p.fields("x", "y")).array("weights", 8));
    }

    /** Two variable-length arrays and a member after each: three segments. */
    interface Mesh extends MappedBuffer {
        int vertexCount();

        float vertex(long i);

        int faceCount();

        int face(long i);

        int checksum();

        void checksum(int v);

        Schema<Mesh> SCHEMA = Schema.of(Mesh.class, m -> m.arrayLen("vertexCount").stride(3).array("vertex").arrayLen("faceCount").stride(3).array("face").field("checksum"));
    }

    interface Wide extends MappedBuffer {
        int n();

        int i(long k);

        long l();
    }

    interface TooAligned extends MappedBuffer {
        uk.ac.manchester.tornado.api.types.vectors.Double8 d();
    }

    interface Misaligned extends MappedBuffer {
        byte a();

        int b();
    }

    interface AfterBytes extends MappedBuffer {
        int n();

        byte b(long i);

        double d();
    }

    interface Incomplete extends MappedBuffer {
        int a();

        int b();
    }

    interface WrongShape extends MappedBuffer {
        int a(long i);
    }

    interface Odd extends MappedBuffer {
        Element e(long i);

        interface Element extends MappedStruct {
            int a();

            byte b();
        }
    }

    interface Bits extends MappedBuffer {
        Word word();

        interface Word extends MappedUnion {
            int asInt();

            float asFloat();

            byte low();
        }

        Schema<Bits> SCHEMA = Schema.of(Bits.class, s -> s.field("word", w -> w.fields("asInt", "asFloat", "low")));
    }

    interface Counter extends MappedBuffer {
        float hits();
    }

    @Test
    void membersArePlacedInOrderWithoutPadding() {
        var layout = Record.SCHEMA.layout();
        assertEquals(0, layout.byteOffset(PathElement.groupElement("flag")));
        assertEquals(2, layout.byteOffset(PathElement.groupElement("id")));
        assertEquals(4, layout.byteOffset(PathElement.groupElement("count")));
        assertEquals(8, layout.byteOffset(PathElement.groupElement("total")));
        assertEquals(20, layout.byteOffset(PathElement.groupElement("origin"), PathElement.groupElement("y")));
        assertEquals(24, layout.byteOffset(PathElement.groupElement("weights")));
        assertEquals(56, layout.byteSize());
        assertEquals(56, Record.SCHEMA.byteSize());
        assertEquals(List.of(), Record.SCHEMA.lengthFields());
    }

    @Test
    void variableArraysCutTheBufferIntoSegments() {
        assertEquals(List.of("vertexCount", "faceCount"), Mesh.SCHEMA.lengthFields());
        // vertexCount, 3 x 5 floats: the next segment starts at 64; faceCount, 3 x 2 ints: at 92; checksum.
        var layout = Mesh.SCHEMA.layout(5, 2);
        assertEquals(64, layout.byteOffset(PathElement.groupElement("faceCount")));
        assertEquals(92, layout.byteOffset(PathElement.groupElement("checksum")));
        assertEquals(96, layout.byteSize());
        assertEquals(96, Mesh.SCHEMA.byteSize(5, 2));
        assertEquals(12, Mesh.SCHEMA.byteSize(0, 0));
        var e = assertThrows(MappedSchemaException.class, () -> Schema.of(Wide.class, w -> w.arrayLen("n").array("i").field("l")));
        assertTrue(e.getMessage().contains("after which only 4-byte alignment is certain"), e.getMessage());
    }

    @Test
    void unionMembersShareTheFirstByte() {
        var layout = Bits.SCHEMA.layout();
        assertEquals(4, layout.byteSize());
        assertEquals(0, layout.byteOffset(PathElement.groupElement("word"), PathElement.groupElement("asFloat")));
        assertEquals(0, layout.byteOffset(PathElement.groupElement("word"), PathElement.groupElement("low")));
    }

    @Test
    void aMisalignedMemberNamesThePad() {
        var e = assertThrows(MappedSchemaException.class, () -> Schema.of(Misaligned.class, s -> s.fields("a", "b")));
        assertTrue(e.getMessage().contains("pad(3)"), e.getMessage());
    }

    @Test
    void aMemberAfterAVariableArrayMustStayAligned() {
        var e = assertThrows(MappedSchemaException.class, () -> Schema.of(AfterBytes.class, s -> s.arrayLen("n").array("b").field("d")));
        assertTrue(e.getMessage().contains("follows the variable-length array 'b'"), e.getMessage());
    }

    @Test
    void structElementsMustKeepTheirAlignment() {
        var e = assertThrows(MappedSchemaException.class, () -> Schema.of(Odd.class, s -> s.array("e", 4, x -> x.fields("a", "b"))));
        assertTrue(e.getMessage().contains("add pad(3) at the end of the element"), e.getMessage());
    }

    @Test
    void everyAccessorNeedsAMember() {
        var e = assertThrows(MappedSchemaException.class, () -> Schema.of(Incomplete.class, s -> s.field("a")));
        assertTrue(e.getMessage().contains("gives no member for [b"), e.getMessage());
    }

    @Test
    void accessorShapesMatchTheDeclaration() {
        var e = assertThrows(MappedSchemaException.class, () -> Schema.of(WrongShape.class, s -> s.field("a")));
        assertTrue(e.getMessage().contains("does not fit a member: use T a() and void a(T)"), e.getMessage());
        var f = assertThrows(MappedSchemaException.class, () -> Schema.of(Bits.class, s -> s.field("word", w -> w.field("asInt").pad(4).field("asFloat").field("low"))));
        assertTrue(f.getMessage().contains("is a union"), f.getMessage());
    }

    @Test
    void aMemberCannotNeedMoreAlignmentThanABufferHas() {
        var e = assertThrows(MappedSchemaException.class, () -> Schema.of(TooAligned.class, s -> s.field("d")));
        assertTrue(e.getMessage().contains("needs 64-byte alignment, but a buffer is only certain to start 16-byte aligned"), e.getMessage());
    }

    @Test
    void anAtomicMustBeAnInt() {
        var e = assertThrows(MappedSchemaException.class, () -> Schema.of(Counter.class, s -> s.atomic("hits")));
        assertTrue(e.getMessage().contains("must be an int"), e.getMessage());
    }

    @Test
    void allocationTakesOneLengthPerLengthField() {
        var e = assertThrows(MappedSchemaException.class, () -> Mesh.SCHEMA.allocate(5));
        assertTrue(e.getMessage().contains("needs 2 length(s), for [vertexCount, faceCount], got 1"), e.getMessage());
        var f = assertThrows(MappedSchemaException.class, () -> Record.SCHEMA.allocate(1));
        assertTrue(f.getMessage().contains("takes no lengths"), f.getMessage());
        assertThrows(MappedSchemaException.class, () -> Mesh.SCHEMA.allocate(-1, 0));
    }
}
