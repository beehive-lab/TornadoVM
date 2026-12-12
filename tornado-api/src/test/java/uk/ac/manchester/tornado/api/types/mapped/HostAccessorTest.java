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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.foreign.ValueLayout;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.vectors.Double2;
import uk.ac.manchester.tornado.api.types.vectors.Float4;
import uk.ac.manchester.tornado.api.types.vectors.Half2;
import uk.ac.manchester.tornado.api.types.vectors.Int2;

/** Host accessors read and write exactly the bytes the layout says. */
class HostAccessorTest {

    /** Members held by value: a {@link Float4} (16-byte aligned), a {@link HalfFloat} and a short. */
    interface Particles extends MappedBuffer {
        int count();

        Particle particle(long i);

        interface Particle extends MappedStruct {
            Float4 position();

            void position(Float4 v);

            HalfFloat charge();

            void charge(HalfFloat h);

            short tag();

            void tag(short t);
        }

        Schema<Particles> SCHEMA = Schema.of(Particles.class, p -> p.arrayLen("count").pad(12).array("particle", q -> q.fields("position", "charge", "tag").pad(12)));
    }

    interface Vectors extends MappedBuffer {
        Double2 d();

        void d(Double2 v);

        Int2 i();

        void i(Int2 v);

        Half2 h();

        void h(Half2 v);

        Schema<Vectors> SCHEMA = Schema.of(Vectors.class, v -> v.fields("d", "i", "h"));
    }

    @Test
    void scalarsStructsAndArraysAreTheirBytes() {
        var r = SchemaLayoutTest.Record.SCHEMA.allocate();
        r.flag((byte) -3);
        r.id((short) 1234);
        r.count(77);
        r.total(2.5);
        r.origin().y(9.5f);
        r.weights(7, 1.25f);
        var data = Mapped.segment(r);
        assertEquals(-3, data.get(ValueLayout.JAVA_BYTE, 0));
        assertEquals(1234, data.get(ValueLayout.JAVA_SHORT_UNALIGNED, 2));
        assertEquals(77, data.get(ValueLayout.JAVA_INT_UNALIGNED, 4));
        assertEquals(2.5, data.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, 8));
        assertEquals(9.5f, data.get(ValueLayout.JAVA_FLOAT_UNALIGNED, 20));
        assertEquals(1.25f, data.get(ValueLayout.JAVA_FLOAT_UNALIGNED, 24 + 7 * 4));
        assertEquals(9.5f, r.origin().y());
        assertEquals(1.25f, r.weights(7));
        assertThrows(IndexOutOfBoundsException.class, () -> r.weights(8));
        assertThrows(IndexOutOfBoundsException.class, () -> r.weights(-1));
    }

    @Test
    void segmentsFollowTheStoredLengths() {
        int features = 5;
        int stages = 3;
        int trees = 4;
        var c = HatSchemas.Cascade.schema.allocate(features, stages, trees);
        assertEquals(features, c.featureCount());
        assertEquals(stages, c.stageCount());
        assertEquals(trees, c.treeCount());
        var data = Mapped.segment(c);
        long trees0 = 12 + 48 * features + 4 + 12L * stages;
        c.tree(3).featureCount((short) 77);
        assertEquals(77, data.get(ValueLayout.JAVA_SHORT_UNALIGNED, trees0 + 4 + 3 * 8 + 6));
        c.stage(2).threshold(1.5f);
        assertEquals(1.5f, data.get(ValueLayout.JAVA_FLOAT_UNALIGNED, 12 + 48 * features + 4 + 2 * 12 + 4));
        assertThrows(IndexOutOfBoundsException.class, () -> c.stage(3));
        assertThrows(IndexOutOfBoundsException.class, () -> c.feature(0).rect(3));
        // A copy of the bytes finds the same segments from the lengths stored in it.
        var copy = HatSchemas.Cascade.schema.wrap(Mapped.byteArray(c));
        assertEquals(77, copy.tree(3).featureCount());
    }

    @Test
    void unionMembersAliasEachOther() {
        var c = HatSchemas.Cascade.schema.allocate(5, 1, 1);
        var right = c.feature(4).right();
        right.anon().featureId(Float.floatToRawIntBits(-2.25f));
        assertEquals(-2.25f, right.anon().value());
        right.hasValue(true);
        var data = Mapped.segment(c);
        assertEquals(1, data.get(ValueLayout.JAVA_BYTE, 12 + 48 * 4 + 16));
        assertEquals(-2.25f, data.get(ValueLayout.JAVA_FLOAT_UNALIGNED, 12 + 48 * 4 + 16 + 4));
    }

    @Test
    void valueMembersAreLaidOutLikeDeviceTypes() {
        var p = Particles.SCHEMA.allocate(3);
        p.particle(1).position(new Float4(1, 2, 3, 4));
        p.particle(1).charge(new HalfFloat(0.5f));
        var data = Mapped.segment(p);
        assertEquals(16 + 3 * 32, data.byteSize());
        assertEquals(3f, data.get(ValueLayout.JAVA_FLOAT_UNALIGNED, 16 + 32 + 8));
        assertEquals(new HalfFloat(0.5f).getHalfFloatValue(), data.get(ValueLayout.JAVA_SHORT_UNALIGNED, 16 + 32 + 16));
        assertEquals(4f, p.particle(1).position().getW());
        assertEquals(0.5f, p.particle(1).charge().getFloat32());

        var v = Vectors.SCHEMA.allocate();
        v.d(new Double2(1, 8));
        v.i(new Int2(-1, 9));
        v.h(new Half2(new HalfFloat(1.5f), new HalfFloat(-2f)));
        assertEquals(8.0, v.d().get(1));
        assertEquals(9, v.i().get(1));
        assertEquals(-2f, v.h().get(1).getFloat32());
        var bytes = Mapped.segment(v);
        assertEquals(9, bytes.get(ValueLayout.JAVA_INT_UNALIGNED, 16 + 4));
        assertEquals(new HalfFloat(1.5f).getHalfFloatValue(), bytes.get(ValueLayout.JAVA_SHORT_UNALIGNED, 24));
    }

    @Test
    void lengthFieldsAreFixedByAllocation() {
        var g = HatSchemas.CellGrid.schema.allocate(7, 5);
        assertEquals(7, g.width());
        assertEquals(5, g.height());
        assertEquals(8 + 2 * 7 * 5, Mapped.segment(g).byteSize());
        assertThrows(IndexOutOfBoundsException.class, () -> g.cell(70));
        // Fields that are not length fields stay writable.
        var c = HatSchemas.Cascade.schema.allocate(1, 1, 1);
        c.width(3);
        assertEquals(3, c.width());
    }

    interface Sized extends MappedBuffer {
        int n();

        void n(int v);

        float x(long i);

        Schema<Sized> SCHEMA = Schema.of(Sized.class, s -> s.arrayLen("n").array("x"));
    }

    @Test
    void aLengthFieldSetterIsRefused() {
        var s = Sized.SCHEMA.allocate(4);
        var e = assertThrows(UnsupportedOperationException.class, () -> s.n(5));
        assertTrue(e.getMessage().contains("set by allocate()"), e.getMessage());
        assertEquals(4, s.n());
    }

    @Test
    void defaultMethodsRunOverTheAccessors() {
        var t = HatSchemas.ResultTable.schema.allocate(4);
        assertEquals(0, t.atomicResultTableCountInc());
        assertEquals(1, t.atomicResultTableCountInc());
        assertEquals(2, t.atomicResultTableCount());
        var a = HatSchemas.S32Array2D.schema.allocate(3, 2);
        a.array(1 * 3 + 2, 42);
        assertEquals(42, a.get(2, 1));
    }

    @Test
    void viewsAreEqualWhenTheyAreTheSameBytes() {
        var u = HatSchemas.ComplexArray.schema.allocate(4);
        assertEquals(u.complex(2), u.complex(2));
        assertEquals(u.complex(2).hashCode(), u.complex(2).hashCode());
        assertNotEquals(u.complex(2), u.complex(3));
        assertTrue(Mapped.isBuffer(u));
        assertTrue(!Mapped.isBuffer(u.complex(0)));
        assertTrue(!Mapped.isBuffer("not mapped"));
    }
}
