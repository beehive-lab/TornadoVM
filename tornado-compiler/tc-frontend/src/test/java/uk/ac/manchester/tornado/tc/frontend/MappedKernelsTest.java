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
package uk.ac.manchester.tornado.tc.frontend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.frontend.MappedType.Kind;
import uk.ac.manchester.tornado.tc.ir.IrPrinter;

/**
 * Interface-mapped types in the frontend, without a device or tornado-api's schemas: the layouts are given
 * by hand, as a schema would give them, and kernels are translated to TC-SSA.
 */
class MappedKernelsTest {

    static final String KERNELS = "uk/ac/manchester/tornado/tc/frontend/kernels/MappedKernels";

    private static MappedTypes.Member m(String name, String descriptor, Kind kind, String element, int segment, long offset, long stride) {
        return new MappedTypes.Member(name, descriptor, kind, element, segment, offset, stride, false);
    }

    private static MappedTypes.Member length(String name, String descriptor, Kind kind, int segment, long offset) {
        return new MappedTypes.Member(name, descriptor, kind, "I", segment, offset, 0, true);
    }

    /** HAT's F32Array: length at 0, then the floats. */
    static final MappedType F32_ARRAY = MappedTypes.buffer(KERNELS + "$F32Array", List.of( //
            length("length", "()I", Kind.GET, 0, 0), length("length", "(I)V", Kind.SET, 0, 0), //
            m("array", "(J)F", Kind.GET_AT, "F", 0, 4, 4), m("array", "(JF)V", Kind.SET_AT, "F", 0, 4, 4)), //
            List.of(new MappedTypes.Array(4, 4, 1, List.of("length"))), 0);

    static final String POINT = "L" + KERNELS + "$Points$Point;";

    static final MappedType POINTS = MappedTypes.buffer(KERNELS + "$Points", List.of( //
            length("count", "()I", Kind.GET, 0, 0), m("point", "(J)" + POINT, Kind.VIEW_AT, POINT, 0, 4, 8)), //
            List.of(new MappedTypes.Array(4, 8, 1, List.of("count"))), 0);

    static final MappedType POINT_STRUCT = MappedTypes.struct(KERNELS + "$Points$Point", List.of( //
            m("x", "()F", Kind.GET, "F", 0, 0, 0), m("x", "(F)V", Kind.SET, "F", 0, 0, 0), //
            m("y", "()F", Kind.GET, "F", 0, 4, 0), m("y", "(F)V", Kind.SET, "F", 0, 4, 0)));

    /** vertexCount, 3 x vertexCount floats | faceCount, 3 x faceCount ints | checksum. */
    static final MappedType MESH = MappedTypes.buffer(KERNELS + "$Mesh", List.of( //
            length("vertexCount", "()I", Kind.GET, 0, 0), m("vertex", "(J)F", Kind.GET_AT, "F", 0, 4, 4), //
            length("faceCount", "()I", Kind.GET, 1, 0), m("face", "(J)I", Kind.GET_AT, "I", 1, 4, 4), //
            m("checksum", "()I", Kind.GET, "I", 2, 0, 0), m("checksum", "(I)V", Kind.SET, "I", 2, 0, 0)), //
            List.of(new MappedTypes.Array(4, 4, 3, List.of("vertexCount")), new MappedTypes.Array(4, 4, 3, List.of("faceCount"))), 4);

    static final Map<String, MappedType> TYPES = Map.of(F32_ARRAY.internalName(), F32_ARRAY, POINTS.internalName(), POINTS, POINT_STRUCT.internalName(), POINT_STRUCT, MESH.internalName(),
            MESH);

    static Frontend.BytecodeSource source() {
        return Frontend.BytecodeSource.withMappedTypes(Frontend.BytecodeSource.classpath("target/test-classes"), name -> Optional.ofNullable(TYPES.get(name)));
    }

    private static Frontend.Result translate(String kernel) {
        return Frontend.translate(source(), KERNELS.replace('/', '.'), kernel, null);
    }

    private static String ir(String kernel) {
        var result = translate(kernel);
        assertTrue(result.function().isPresent(), result.diagnostics().toString());
        return new IrPrinter(false).printFunction(result.function().get());
    }

    // ------------------------------------------------------------------ policy

    @Test
    void theOneLengthOfABufferEndingInItsArrayComesFromTheSize() {
        var length = F32_ARRAY.accessors().get("length()I");
        assertEquals(new MappedType.Accessor(Kind.LENGTH, "I", 0, 4, 4), length);
        assertFalse(F32_ARRAY.accessors().containsKey("length(I)V"), "a length field's setter is not an accessor");
        assertEquals(1, F32_ARRAY.variables().size());
    }

    @Test
    void lengthsAreReadWhenSeveralArraysOrATailFollow() {
        assertEquals(Kind.GET, MESH.accessors().get("vertexCount()I").kind());
        assertEquals(Kind.GET, MESH.accessors().get("faceCount()I").kind());
        assertEquals(new MappedType.Accessor(Kind.GET, "I", 1, 0, 0), MESH.variables().get(1).lengthFields().get(0));
    }

    @Test
    void lengthIsNotDeclared() {
        assertThrows(IllegalArgumentException.class, () -> new MappedTypes.Member("n", "()I", Kind.LENGTH, "I", 0, 0, 0, true));
    }

    // ------------------------------------------------------------------ kernels

    @Test
    void accessorsBecomeByteArrayLoadsAndStores() {
        var text = ir("saxpy");
        assertFalse(text.contains("tornado.mapped"), "every accessor is lowered:\n" + text);
        assertTrue(text.contains("array.load"), text);
        assertTrue(text.contains("array.store"), text);
        assertTrue(text.contains("array<i8>"), text);
    }

    @Test
    void viewsAreOffsets() {
        var text = ir("swap");
        assertFalse(text.contains("tornado.mapped"), text);
        assertEquals(2, text.split("array\\.store", -1).length - 1, text);
    }

    @Test
    void segmentStartsAreComputedFromTheLengths() {
        var text = ir("checksum");
        assertFalse(text.contains("tornado.mapped"), text);
        // vertexCount and faceCount are read to find where segments 1 and 2 start.
        assertTrue(text.split("array\\.load", -1).length - 1 >= 3, text);
    }

    @Test
    void aLengthFieldCannotBeSet() {
        var result = translate("resize");
        assertTrue(result.function().isEmpty());
        assertEquals("TC-E1019", result.diagnostics().get(0).code(), result.diagnostics().toString());
    }

    @Test
    void aViewThatEscapesIsRefused() {
        var result = translate("escape");
        assertTrue(result.function().isEmpty());
        assertEquals("TC-E1019", result.diagnostics().get(0).code(), result.diagnostics().toString());
    }
}
