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
package uk.ac.manchester.tornado.unittests.mapped;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.foreign.MemoryLayout;
import java.lang.foreign.ValueLayout;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.mapped.Mapped;
import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;
import uk.ac.manchester.tornado.api.types.mapped.MappedStruct;
import uk.ac.manchester.tornado.api.types.mapped.Schema;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Interface-mapped data types ({@link MappedBuffer}): layouts, host accessors, and kernels
 * that read and write them through accessors.
 *
 * <p>
 * How to run:
 *
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.mapped.TestMappedTypes
 * </code>
 */
public class TestMappedTypes extends TornadoTestBase {

    /** NBody bodies, array of structs: the same declaration as HAT's Universe, with a mass. */
    public interface Universe extends MappedBuffer {
        int length();

        Body body(long i);

        interface Body extends MappedStruct {
            float x();

            void x(float v);

            float y();

            void y(float v);

            float z();

            void z(float v);

            float m();

            void m(float v);

            float vx();

            void vx(float v);

            float vy();

            void vy(float v);

            float vz();

            void vz(float v);
        }

        Schema<Universe> SCHEMA = Schema.of(Universe.class, u -> u.arrayLen("length").array("body", b -> b.fields("x", "y", "z", "m", "vx", "vy", "vz")));
    }

    /** Fixed layout: scalars of several widths, a nested struct, a fixed-length array, explicit padding. */
    public interface Record extends MappedBuffer {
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

    public interface Misaligned extends MappedBuffer {
        byte a();

        int b();
    }

    // ------------------------------------------------------------------ layouts and host accessors

    @Test
    public void testLayoutOffsets() {
        var layout = Record.SCHEMA.layout();
        assertEquals(0, layout.byteOffset(MemoryLayout.PathElement.groupElement("flag")));
        assertEquals(2, layout.byteOffset(MemoryLayout.PathElement.groupElement("id")));
        assertEquals(4, layout.byteOffset(MemoryLayout.PathElement.groupElement("count")));
        assertEquals(8, layout.byteOffset(MemoryLayout.PathElement.groupElement("total")));
        assertEquals(20, layout.byteOffset(MemoryLayout.PathElement.groupElement("origin"), MemoryLayout.PathElement.groupElement("y")));
        assertEquals(24, layout.byteOffset(MemoryLayout.PathElement.groupElement("weights")));
        assertEquals(56, layout.byteSize());
        var universe = Universe.SCHEMA.layout(10);
        assertEquals(4, universe.byteOffset(MemoryLayout.PathElement.groupElement("body")));
        assertEquals(4 + 10 * 28, universe.byteSize());
    }

    @Test
    public void testMisalignedMemberNamesThePad() {
        var e = assertThrows(IllegalArgumentException.class, () -> Schema.of(Misaligned.class, s -> s.fields("a", "b")));
        assertTrue(e.getMessage().contains("pad(3)"), e.getMessage());
    }

    @Test
    public void testHostAccessorsReadTheLayout() {
        Record r = Record.SCHEMA.allocate();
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
        assertThrows(IndexOutOfBoundsException.class, () -> r.weights(8));
        Universe u = Universe.SCHEMA.allocate(5);
        assertEquals(5, u.length());
        u.body(4).vz(3f);
        assertEquals(3f, Mapped.segment(u).get(ValueLayout.JAVA_FLOAT_UNALIGNED, 4 + 4 * 28 + 24));
        assertThrows(IndexOutOfBoundsException.class, () -> u.body(5));
    }

    // ------------------------------------------------------------------ kernels

    public static void fill(Record in, Record out) {
        for (@Parallel int i = 0; i < 8; i++) {
            out.weights(i, in.weights(i) * in.origin().x() + in.count());
            if (i == 0) {
                out.flag((byte) (in.flag() + 1));
                out.id((short) (in.id() * 2));
                out.count(in.count() - 1);
                out.total(in.total() * 3);
                out.origin().x(in.origin().y());
                out.origin().y(in.origin().x());
            }
        }
    }

    @Test
    public void testScalarsStructsAndFixedArrays() throws TornadoExecutionPlanException {
        Record in = Record.SCHEMA.allocate();
        Record out = Record.SCHEMA.allocate();
        in.flag((byte) 126);
        in.id((short) -300);
        in.count(5);
        in.total(1.5);
        in.origin().x(2f);
        in.origin().y(-1f);
        for (int i = 0; i < 8; i++) {
            in.weights(i, i);
        }
        TaskGraph graph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, in) //
                .task("t0", TestMappedTypes::fill, in, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.execute();
        }
        assertEquals((byte) 127, out.flag());
        assertEquals((short) -600, out.id());
        assertEquals(4, out.count());
        assertEquals(4.5, out.total());
        assertEquals(-1f, out.origin().x());
        assertEquals(2f, out.origin().y());
        for (int i = 0; i < 8; i++) {
            assertEquals(i * 2f + 5, out.weights(i), "weights[" + i + "]");
        }
    }

    static float xOf(Universe.Body b) {
        return b.x();
    }

    /** A view passed to a helper method: kernels keep views as offsets only, so this is refused (TC-E1019). */
    public static void escaping(Universe in, Universe out) {
        for (@Parallel int i = 0; i < in.length(); i++) {
            out.body(i).x(xOf(in.body(i)));
        }
    }

    @Test
    public void testEscapingViewIsRefused() {
        Universe in = universe(64);
        Universe out = Universe.SCHEMA.allocate(64);
        TaskGraph graph = new TaskGraph("s3") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, in) //
                .task("t0", TestMappedTypes::escaping, in, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        var e = assertThrows(Exception.class, () -> {
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
                plan.execute();
            }
        });
        var message = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) {
            message.append(t.getMessage()).append('\n');
        }
        assertTrue(message.toString().contains("TC-E1019"), message.toString());
    }

    static final float DT = 0.005f;
    static final float SOFTENING = 0.01f;

    /** One NBody step, mapped: positions and velocities by name. */
    public static void nBodyMapped(Universe in, Universe out) {
        for (@Parallel int i = 0; i < in.length(); i++) {
            var bi = in.body(i);
            float px = bi.x();
            float py = bi.y();
            float pz = bi.z();
            float ax = 0f;
            float ay = 0f;
            float az = 0f;
            for (int j = 0; j < in.length(); j++) {
                var bj = in.body(j);
                float dx = bj.x() - px;
                float dy = bj.y() - py;
                float dz = bj.z() - pz;
                float inv = 1.0f / (float) Math.sqrt(dx * dx + dy * dy + dz * dz + SOFTENING);
                float s = bj.m() * inv * inv * inv;
                ax += s * dx;
                ay += s * dy;
                az += s * dz;
            }
            var bo = out.body(i);
            float vx = bi.vx() + ax * DT;
            float vy = bi.vy() + ay * DT;
            float vz = bi.vz() + az * DT;
            bo.vx(vx);
            bo.vy(vy);
            bo.vz(vz);
            bo.x(px + vx * DT);
            bo.y(py + vy * DT);
            bo.z(pz + vz * DT);
            bo.m(bi.m());
        }
    }

    /** The same step over the same bytes, flattened by hand: 7 floats per body after a 4-byte length. */
    public static void nBodyFlat(FloatArray in, FloatArray out, int n) {
        for (@Parallel int i = 0; i < n; i++) {
            int b = 1 + 7 * i;
            float px = in.get(b);
            float py = in.get(b + 1);
            float pz = in.get(b + 2);
            float ax = 0f;
            float ay = 0f;
            float az = 0f;
            for (int j = 0; j < n; j++) {
                int c = 1 + 7 * j;
                float dx = in.get(c) - px;
                float dy = in.get(c + 1) - py;
                float dz = in.get(c + 2) - pz;
                float inv = 1.0f / (float) Math.sqrt(dx * dx + dy * dy + dz * dz + SOFTENING);
                float s = in.get(c + 3) * inv * inv * inv;
                ax += s * dx;
                ay += s * dy;
                az += s * dz;
            }
            float vx = in.get(b + 4) + ax * DT;
            float vy = in.get(b + 5) + ay * DT;
            float vz = in.get(b + 6) + az * DT;
            out.set(b + 4, vx);
            out.set(b + 5, vy);
            out.set(b + 6, vz);
            out.set(b, px + vx * DT);
            out.set(b + 1, py + vy * DT);
            out.set(b + 2, pz + vz * DT);
            out.set(b + 3, in.get(b + 3));
        }
    }

    static Universe universe(int n) {
        Universe u = Universe.SCHEMA.allocate(n);
        var r = new java.util.Random(42);
        for (int i = 0; i < n; i++) {
            var b = u.body(i);
            b.x(r.nextFloat() * 2 - 1);
            b.y(r.nextFloat() * 2 - 1);
            b.z(r.nextFloat() * 2 - 1);
            b.m(r.nextFloat() + 0.5f);
            b.vx(r.nextFloat() * 0.1f);
            b.vy(r.nextFloat() * 0.1f);
            b.vz(r.nextFloat() * 0.1f);
        }
        return u;
    }

    /** The universe's bytes as floats (the int length field read as its bits). */
    static FloatArray asFloats(Universe u) {
        var data = Mapped.segment(u);
        var f = new FloatArray((int) (data.byteSize() / 4));
        for (int i = 0; i < f.getSize(); i++) {
            f.set(i, data.get(ValueLayout.JAVA_FLOAT_UNALIGNED, 4L * i));
        }
        return f;
    }

    @Test
    public void testNBodyMatchesHandFlattenedKernel() throws TornadoExecutionPlanException {
        final int n = 2048;
        Universe in = universe(n);
        Universe out = Universe.SCHEMA.allocate(n);
        TaskGraph mapped = new TaskGraph("s1") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, in) //
                .task("t0", TestMappedTypes::nBodyMapped, in, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(mapped.snapshot())) {
            plan.execute();
        }

        FloatArray flatIn = asFloats(in);
        FloatArray flatOut = new FloatArray(flatIn.getSize());
        TaskGraph flat = new TaskGraph("s2") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, flatIn) //
                .task("t0", TestMappedTypes::nBodyFlat, flatIn, flatOut, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, flatOut);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(flat.snapshot())) {
            plan.execute();
        }

        // Device results: bit-identical to the hand-flattened kernel.
        var got = asFloats(out);
        for (int i = 1; i < got.getSize(); i++) {
            assertEquals(Float.floatToRawIntBits(flatOut.get(i)), Float.floatToRawIntBits(got.get(i)), "float " + i);
        }
        // And close to the same step on the JVM, through the host accessors.
        Universe ref = Universe.SCHEMA.allocate(n);
        nBodyMapped(in, ref);
        for (int i = 0; i < n; i++) {
            assertEquals(ref.body(i).x(), out.body(i).x(), 1e-4f, "x of body " + i);
            assertEquals(ref.body(i).vz(), out.body(i).vz(), 1e-3f, "vz of body " + i);
        }
    }
}
