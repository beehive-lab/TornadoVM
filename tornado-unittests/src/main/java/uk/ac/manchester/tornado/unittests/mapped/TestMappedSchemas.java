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

import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.ValueLayout;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.mapped.Mapped;
import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;
import uk.ac.manchester.tornado.api.types.mapped.MappedStruct;
import uk.ac.manchester.tornado.api.types.mapped.MappedUnion;
import uk.ac.manchester.tornado.api.types.mapped.Schema;
import uk.ac.manchester.tornado.api.types.vectors.Float4;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * HAT's example schemas declared as {@link MappedBuffer}s: {@code F32Array}, Life's {@code CellGrid}
 * (two length fields, a stride), Viola-Jones' {@code Cascade} (three variable-length arrays with members
 * between them, unions, booleans), and members held by value ({@link HalfFloat}, {@link Float4}). The
 * interface bodies are HAT's, with {@code MappedBuffer}/{@code MappedStruct}/{@code MappedUnion} in place of
 * {@code Buffer}/{@code Struct}/{@code Union}. Every kernel is checked against the same method run on the JVM
 * through the host accessors.
 *
 * <p>
 * How to run:
 *
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.mapped.TestMappedSchemas
 * </code>
 */
public class TestMappedSchemas extends TornadoTestBase {

    /** hat.buffer.F32Array. */
    public interface F32Array extends MappedBuffer {
        int length();

        float array(long idx);

        void array(long idx, float f);

        Schema<F32Array> SCHEMA = Schema.of(F32Array.class, a -> a.arrayLen("length").array("array"));
    }

    /** life.CellGrid: two buffers of width x height cells, the generation read and the one written. */
    public interface CellGrid extends MappedBuffer {
        byte ALIVE = (byte) 0xff;
        byte DEAD = 0x00;

        int width();

        int height();

        byte cell(long idx);

        void cell(long idx, byte b);

        Schema<CellGrid> SCHEMA = Schema.of(CellGrid.class, lifeData -> lifeData.arrayLen("width", "height").stride(2).array("cell"));
    }

    /** violajones.ifaces.Cascade, the accessors and schema as HAT declares them. */
    public interface Cascade extends MappedBuffer {
        interface Feature extends MappedStruct {
            interface Rect extends MappedStruct {
                byte x();

                byte y();

                byte width();

                byte height();

                float weight();

                void x(byte x);

                void y(byte y);

                void width(byte width);

                void height(byte height);

                void weight(float height);
            }

            interface LinkOrValue extends MappedStruct {
                interface Anon extends MappedUnion {
                    int featureId();

                    float value();

                    void featureId(int featureId);

                    void value(float value);
                }

                boolean hasValue();

                void hasValue(boolean hasValue);

                Feature.LinkOrValue.Anon anon();
            }

            int id();

            float threshold();

            void id(int id);

            void threshold(float threshold);

            Feature.LinkOrValue left();

            Feature.LinkOrValue right();

            Feature.Rect rect(long idx);
        }

        interface Stage extends MappedStruct {
            int id();

            void id(int id);

            float threshold();

            short firstTreeId();

            short treeCount();

            void threshold(float threshold);

            void firstTreeId(short firstTreeId);

            void treeCount(short treeCount);
        }

        interface Tree extends MappedStruct {
            int id();

            void id(int id);

            void firstFeatureId(short firstFeatureId);

            void featureCount(short featureCount);

            short firstFeatureId();

            short featureCount();
        }

        int width();

        void width(int width);

        int height();

        void height(int height);

        int featureCount();

        Feature feature(long idx);

        int stageCount();

        Stage stage(long idx);

        int treeCount();

        Tree tree(long idx);

        Schema<Cascade> schema = Schema.of(Cascade.class, c -> c //
                .fields("width", "height") //
                .arrayLen("featureCount").array("feature", feature -> feature //
                        .fields("id", "threshold") //
                        .fields("left", "right", linkOrValue -> linkOrValue //
                                .field("hasValue") //
                                .pad(3) //
                                .field("anon", anon -> anon.fields("featureId", "value"))) //
                        .array("rect", 3, rect -> rect.fields("x", "y", "width", "height", "weight"))) //
                .arrayLen("stageCount").array("stage", stage -> stage.fields("id", "threshold", "firstTreeId", "treeCount")) //
                .arrayLen("treeCount").array("tree", tree -> tree.fields("id", "firstFeatureId", "featureCount")));
    }

    /** Members held by value: a {@link Float4} (16-byte aligned), a {@link HalfFloat} and a short. */
    public interface Particles extends MappedBuffer {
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

    public interface AfterBytes extends MappedBuffer {
        int n();

        byte b(long i);

        double d();
    }

    // ------------------------------------------------------------------ layouts and host accessors

    @Test
    public void testCascadeLayout() {
        int features = 5;
        int stages = 3;
        int trees = 4;
        var layout = Cascade.schema.layout(features, stages, trees);
        assertEquals(8, layout.byteOffset(PathElement.groupElement("featureCount")));
        assertEquals(12, layout.byteOffset(PathElement.groupElement("feature")));
        // Feature: id, threshold, left and right (bool, pad 3, union of 4), three 8-byte rects.
        assertEquals(48, layout.select(PathElement.groupElement("feature"), PathElement.sequenceElement()).byteSize());
        assertEquals(12 + 48 * features, layout.byteOffset(PathElement.groupElement("stageCount")));
        assertEquals(12 + 48 * features + 4, layout.byteOffset(PathElement.groupElement("stage")));
        long trees0 = 12 + 48 * features + 4 + 12L * stages;
        assertEquals(trees0, layout.byteOffset(PathElement.groupElement("treeCount")));
        assertEquals(trees0 + 4 + 8L * trees, layout.byteSize());

        Cascade c = Cascade.schema.allocate(features, stages, trees);
        assertEquals(layout.byteSize(), Mapped.segment(c).byteSize());
        assertEquals(features, c.featureCount());
        assertEquals(stages, c.stageCount());
        assertEquals(trees, c.treeCount());
        var data = Mapped.segment(c);
        c.tree(3).featureCount((short) 77);
        assertEquals(77, data.get(ValueLayout.JAVA_SHORT_UNALIGNED, trees0 + 4 + 3 * 8 + 6));
        c.stage(2).threshold(1.5f);
        assertEquals(1.5f, data.get(ValueLayout.JAVA_FLOAT_UNALIGNED, 12 + 48 * features + 4 + 2 * 12 + 4));
        // The union: both members are its first four bytes.
        var right = c.feature(4).right();
        right.anon().featureId(Float.floatToRawIntBits(-2.25f));
        assertEquals(-2.25f, right.anon().value());
        right.hasValue(true);
        assertEquals(1, data.get(ValueLayout.JAVA_BYTE, 12 + 48 * 4 + 16));
        assertEquals(-2.25f, data.get(ValueLayout.JAVA_FLOAT_UNALIGNED, 12 + 48 * 4 + 16 + 4));
        assertThrows(IndexOutOfBoundsException.class, () -> c.stage(3));
        assertThrows(IndexOutOfBoundsException.class, () -> c.feature(0).rect(3));
        // A wrapped copy of the bytes finds the same segments.
        var copy = Cascade.schema.wrap(Mapped.byteArray(c));
        assertEquals(77, copy.tree(3).featureCount());
    }

    @Test
    public void testCellGridAndValueMembersLayout() {
        CellGrid g = CellGrid.SCHEMA.allocate(7, 5);
        assertEquals(7, g.width());
        assertEquals(5, g.height());
        assertEquals(8 + 2 * 7 * 5, Mapped.segment(g).byteSize());
        assertThrows(IndexOutOfBoundsException.class, () -> g.cell(70));

        var layout = Particles.SCHEMA.layout(3);
        assertEquals(16, layout.byteOffset(PathElement.groupElement("particle")));
        assertEquals(16 + 3 * 32, layout.byteSize());
        Particles p = Particles.SCHEMA.allocate(3);
        p.particle(1).position(new Float4(1, 2, 3, 4));
        p.particle(1).charge(new HalfFloat(0.5f));
        var data = Mapped.segment(p);
        assertEquals(3f, data.get(ValueLayout.JAVA_FLOAT_UNALIGNED, 16 + 32 + 8));
        assertEquals(new HalfFloat(0.5f).getHalfFloatValue(), data.get(ValueLayout.JAVA_SHORT_UNALIGNED, 16 + 32 + 16));
        assertEquals(4f, p.particle(1).position().getW());
        assertEquals(0.5f, p.particle(1).charge().getFloat32());
    }

    @Test
    public void testMemberAfterVariableArrayMustStayAligned() {
        var e = assertThrows(IllegalArgumentException.class, () -> Schema.of(AfterBytes.class, s -> s.arrayLen("n").array("b").field("d")));
        assertTrue(e.getMessage().contains("follows the variable-length array 'b'"), e.getMessage());
    }

    // ------------------------------------------------------------------ kernels

    public static void saxpy(float alpha, F32Array x, F32Array y) {
        for (@Parallel int i = 0; i < x.length(); i++) {
            y.array(i, alpha * x.array(i) + y.array(i));
        }
    }

    @Test
    public void testF32Array() throws TornadoExecutionPlanException {
        final int n = 4096;
        F32Array x = F32Array.SCHEMA.allocate(n);
        F32Array y = F32Array.SCHEMA.allocate(n);
        for (int i = 0; i < n; i++) {
            x.array(i, i);
            y.array(i, 2 * i);
        }
        TaskGraph graph = new TaskGraph("p0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, y) //
                .task("t0", TestMappedSchemas::saxpy, 3f, x, y) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, y);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.execute();
        }
        for (int i = 0; i < n; i++) {
            assertEquals(5f * i, y.array(i), "y[" + i + "]");
        }
        assertEquals(n, y.length());
    }

    /** One generation of Life: reads the cells of buffer {@code from}, writes buffer {@code to}. */
    public static void life(CellGrid grid, int from, int to, int size) {
        for (@Parallel int i = 0; i < size; i++) {
            int w = grid.width();
            int h = grid.height();
            int x = i % w;
            int y = i / w;
            long read = (long) from * w * h;
            int neighbours = 0;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx;
                    int ny = y + dy;
                    if ((dx != 0 || dy != 0) && nx >= 0 && nx < w && ny >= 0 && ny < h && grid.cell(read + (long) ny * w + nx) == CellGrid.ALIVE) {
                        neighbours++;
                    }
                }
            }
            boolean alive = grid.cell(read + i) == CellGrid.ALIVE;
            grid.cell((long) to * w * h + i, (neighbours == 3 || (alive && neighbours == 2)) ? CellGrid.ALIVE : CellGrid.DEAD);
        }
    }

    static CellGrid seededGrid(int w, int h) {
        CellGrid g = CellGrid.SCHEMA.allocate(w, h);
        var r = new java.util.Random(7);
        for (int i = 0; i < w * h; i++) {
            g.cell(i, r.nextInt(3) == 0 ? CellGrid.ALIVE : CellGrid.DEAD);
        }
        return g;
    }

    @Test
    public void testLifeCellGrid() throws TornadoExecutionPlanException {
        final int w = 96;
        final int h = 64;
        final int generations = 6; // three executions of two generations
        CellGrid grid = seededGrid(w, h);
        TaskGraph graph = new TaskGraph("p1") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, grid) //
                .task("t0", TestMappedSchemas::life, grid, 0, 1, w * h) //
                .task("t1", TestMappedSchemas::life, grid, 1, 0, w * h) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, grid);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            for (int e = 0; e < generations / 2; e++) {
                plan.execute();
            }
        }
        CellGrid ref = seededGrid(w, h);
        for (int g = 0; g < generations; g++) {
            life(ref, g % 2, 1 - g % 2, w * h);
        }
        int alive = 0;
        for (int i = 0; i < 2 * w * h; i++) {
            assertEquals(ref.cell(i), grid.cell(i), "cell " + i);
            alive += grid.cell(i) == CellGrid.ALIVE ? 1 : 0;
        }
        assertTrue(alive > 0, "the grid died out: a weak test");
    }

    /**
     * Walks the cascade like a classifier: per tree, its features (unions read by a boolean, rects of
     * bytes), then a stage; writes each tree's id. Stages and trees are after variable-length arrays.
     */
    public static void scoreTrees(Cascade c, FloatArray out, int trees) {
        for (@Parallel int t = 0; t < trees; t++) {
            var tree = c.tree(t);
            int first = tree.firstFeatureId();
            int count = tree.featureCount();
            float sum = 0f;
            for (int f = first; f < first + count; f++) {
                var feature = c.feature(f);
                float left = feature.left().hasValue() ? feature.left().anon().value() : feature.left().anon().featureId();
                float right = feature.right().hasValue() ? feature.right().anon().value() : feature.right().anon().featureId();
                float rects = 0f;
                for (int r = 0; r < 3; r++) {
                    var rect = feature.rect(r);
                    rects += (rect.x() + rect.y() * rect.width() - rect.height()) * rect.weight();
                }
                sum += feature.threshold() * left - right + rects;
            }
            var stage = c.stage(t % c.stageCount());
            out.set(t, sum + stage.threshold() + stage.firstTreeId() + c.width() - c.height());
            tree.id(tree.id() + 1000 + c.featureCount());
        }
    }

    static Cascade cascade(int features, int stages, int trees) {
        Cascade c = Cascade.schema.allocate(features, stages, trees);
        c.width(24);
        c.height(-24);
        var r = new java.util.Random(11);
        for (int f = 0; f < features; f++) {
            var feature = c.feature(f);
            feature.id(f);
            feature.threshold(r.nextFloat() - 0.5f);
            for (var link : new Cascade.Feature.LinkOrValue[] { feature.left(), feature.right() }) {
                if (r.nextBoolean()) {
                    link.hasValue(true);
                    link.anon().value(r.nextFloat() * 4 - 2);
                } else {
                    link.anon().featureId(r.nextInt(features));
                }
            }
            for (int k = 0; k < 3; k++) {
                var rect = feature.rect(k);
                rect.x((byte) r.nextInt(-128, 128));
                rect.y((byte) r.nextInt(24));
                rect.width((byte) r.nextInt(24));
                rect.height((byte) r.nextInt(24));
                rect.weight(r.nextFloat() * 2 - 1);
            }
        }
        for (int s = 0; s < stages; s++) {
            c.stage(s).id(s);
            c.stage(s).threshold(r.nextFloat());
            c.stage(s).firstTreeId((short) (s * 100));
        }
        for (int t = 0; t < trees; t++) {
            var tree = c.tree(t);
            tree.id(t);
            tree.firstFeatureId((short) r.nextInt(features - 8));
            tree.featureCount((short) r.nextInt(1, 8));
        }
        return c;
    }

    @Test
    public void testCascadeKernel() throws TornadoExecutionPlanException {
        final int features = 200;
        final int stages = 7;
        final int trees = 300;
        Cascade c = cascade(features, stages, trees);
        FloatArray out = new FloatArray(trees);
        TaskGraph graph = new TaskGraph("p2") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, c) //
                .task("t0", TestMappedSchemas::scoreTrees, c, out, trees) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c, out);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.execute();
        }
        Cascade ref = cascade(features, stages, trees);
        FloatArray expected = new FloatArray(trees);
        scoreTrees(ref, expected, trees);
        for (int t = 0; t < trees; t++) {
            assertEquals(expected.get(t), out.get(t), Math.abs(expected.get(t)) * 1e-5f + 1e-4f, "score of tree " + t);
            assertEquals(ref.tree(t).id(), c.tree(t).id(), "id of tree " + t);
        }
    }

    /** Value members: a Float4 position moved by a HalfFloat charge, in place. */
    public static void push(Particles p) {
        for (@Parallel int i = 0; i < p.count(); i++) {
            var q = p.particle(i);
            float c = q.charge().getFloat32();
            q.position(Float4.add(q.position(), new Float4(c, 2 * c, 3 * c, 0f)));
            q.charge(new HalfFloat(c * 0.5f));
            q.tag((short) (q.tag() + i));
        }
    }

    static Particles particles(int n) {
        Particles p = Particles.SCHEMA.allocate(n);
        for (int i = 0; i < n; i++) {
            var q = p.particle(i);
            q.position(new Float4(i, -i, 0.5f * i, 1f));
            q.charge(new HalfFloat((i % 17) * 0.25f));
            q.tag((short) (i * 3));
        }
        return p;
    }

    @Test
    public void testHalfFloatAndFloat4Members() throws TornadoExecutionPlanException {
        final int n = 1024;
        Particles p = particles(n);
        TaskGraph graph = new TaskGraph("p3") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, p) //
                .task("t0", TestMappedSchemas::push, p) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, p);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.execute();
        }
        Particles ref = particles(n);
        push(ref);
        var got = Mapped.segment(p);
        var want = Mapped.segment(ref);
        for (long b = 0; b < want.byteSize(); b++) {
            assertEquals(want.get(ValueLayout.JAVA_BYTE, b), got.get(ValueLayout.JAVA_BYTE, b), "byte " + b);
        }
    }
}
