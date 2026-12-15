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

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.GroupLayout;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.PaddingLayout;
import java.lang.foreign.SequenceLayout;
import java.lang.foreign.UnionLayout;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * HAT's own schemas, declared as TornadoVM mapped types, lay out byte for byte as HAT lays them out. The
 * expected layouts ({@code hat-layouts.txt}) were printed from HAT's {@code BoundSchema} at a recorded
 * Babylon commit, so the check needs no Babylon JDK.
 */
class HatLayoutCompatibilityTest {

    record Case(String name, Schema<?> schema, long[] lengths) {
        @Override
        public String toString() {
            return name + Arrays.toString(lengths);
        }
    }

    static Case[] cases() {
        return new Case[] { //
                new Case("F32Array", HatSchemas.F32Array.schema, new long[] { 10 }), //
                new Case("F32ArrayPadded", HatSchemas.F32ArrayPadded.schema, new long[] { 10 }), //
                new Case("S32Array2D", HatSchemas.S32Array2D.schema, new long[] { 7, 5 }), //
                new Case("S32RGBAImage", HatSchemas.S32RGBAImage.schema, new long[] { 7, 5 }), //
                new Case("CellGrid", HatSchemas.CellGrid.schema, new long[] { 7, 5 }), //
                new Case("ComplexArray", HatSchemas.ComplexArray.schema, new long[] { 9 }), //
                new Case("ResultTable", HatSchemas.ResultTable.schema, new long[] { 6 }), //
                new Case("Cascade", HatSchemas.Cascade.schema, new long[] { 3, 2, 4 }) };
    }

    @ParameterizedTest
    @MethodSource("cases")
    void layoutIsHats(Case c) throws IOException {
        var expected = hatLayouts().get(c.name());
        var layout = c.schema().layout(c.lengths());
        var actual = new StringBuilder("size=" + layout.byteSize() + "\n");
        walk("", layout, 0, actual);
        assertEquals(expected, actual.toString());
        assertEquals(layout.byteSize(), c.schema().byteSize(c.lengths()));
    }

    /** The same walk as the program that printed HAT's layouts. */
    static void walk(String path, MemoryLayout l, long base, StringBuilder out) {
        if (l instanceof GroupLayout g) {
            long off = 0;
            for (var m : g.memberLayouts()) {
                long at = g instanceof UnionLayout ? 0 : off;
                if (!(m instanceof PaddingLayout)) {
                    walk(path + "." + m.name().orElse("?"), m, base + at, out);
                }
                if (!(g instanceof UnionLayout)) {
                    off += m.byteSize();
                }
            }
        } else if (l instanceof SequenceLayout s) {
            out.append(path).append(" @").append(base).append(" x").append(s.elementCount()).append(" stride ").append(s.elementLayout().byteSize()).append('\n');
            if (s.elementLayout() instanceof GroupLayout) {
                walk(path + "[]", s.elementLayout(), base, out);
            }
        } else {
            out.append(path).append(" @").append(base).append(" ").append(l.byteSize()).append('\n');
        }
    }

    /** By schema name: {@code size=N} then one line per member. */
    static Map<String, String> hatLayouts() throws IOException {
        String text;
        try (InputStream in = HatLayoutCompatibilityTest.class.getResourceAsStream("hat-layouts.txt")) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        var out = new LinkedHashMap<String, String>();
        String name = null;
        var body = new StringBuilder();
        for (var line : text.split("\n")) {
            if (line.startsWith("#") && !line.startsWith("###")) {
                continue;
            }
            if (line.startsWith("### ")) {
                if (name != null) {
                    out.put(name, body.toString());
                }
                var parts = line.substring(4).split(" ");
                name = parts[0];
                body = new StringBuilder(line.substring(line.indexOf("size=")) + "\n");
            } else if (!line.isBlank()) {
                body.append(line).append('\n');
            }
        }
        out.put(name, body.toString());
        return out;
    }
}
