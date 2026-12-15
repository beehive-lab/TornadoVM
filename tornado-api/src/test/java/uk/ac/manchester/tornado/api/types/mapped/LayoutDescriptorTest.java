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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.RecordComponent;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.types.mapped.layout.LayoutDescriptor;
import uk.ac.manchester.tornado.api.types.mapped.layout.MemberDescriptor;
import uk.ac.manchester.tornado.api.types.mapped.layout.MemberDescriptor.Access;
import uk.ac.manchester.tornado.api.types.mapped.layout.MemberDescriptor.Role;
import uk.ac.manchester.tornado.api.types.mapped.layout.MemberType;
import uk.ac.manchester.tornado.api.types.mapped.layout.VariableArray;

/** The layout contract compilers read: names, descriptors and numbers, as the schema places them. */
class LayoutDescriptorTest {

    private static MemberDescriptor member(LayoutDescriptor d, String name, String descriptor) {
        return d.member(name, descriptor).orElseThrow(() -> new AssertionError(name + descriptor + " not in " + d.members()));
    }

    @Test
    void aBufferDescribesItsAccessorsAndArrays() {
        var d = HatSchemas.ComplexArray.schema.descriptor();
        assertEquals(d, Mapped.descriptor(HatSchemas.ComplexArray.class).orElseThrow());
        assertEquals("uk/ac/manchester/tornado/api/types/mapped/HatSchemas$ComplexArray", d.internalName());
        assertEquals(LayoutDescriptor.Kind.BUFFER, d.kind());
        assertEquals(4, d.byteSize());
        assertEquals(0, d.tailBytes());
        assertEquals(List.of(new VariableArray("complex", 4, 8, 1, List.of("length"))), d.variableArrays());
        var length = member(d, "length", "()I");
        assertEquals(Role.LENGTH, length.role());
        assertEquals(Access.GET, length.access());
        var complex = member(d, "complex", "(J)Luk/ac/manchester/tornado/api/types/mapped/HatSchemas$ComplexArray$Complex;");
        assertEquals(Access.VIEW_AT, complex.access());
        assertEquals(new MemberType.Struct("Luk/ac/manchester/tornado/api/types/mapped/HatSchemas$ComplexArray$Complex;", false, 8, 4), complex.type());
        assertEquals(4, complex.offset());
        assertEquals(8, complex.stride());
        assertEquals(MemberDescriptor.VARIABLE, complex.length());
    }

    @Test
    void aStructDescribesOffsetsFromItsStart() {
        var d = Mapped.descriptor(HatSchemas.ComplexArray.Complex.class).orElseThrow();
        assertEquals(LayoutDescriptor.Kind.STRUCT, d.kind());
        assertEquals(8, d.byteSize());
        var imag = member(d, "imag", "(F)V");
        assertEquals(Access.SET, imag.access());
        assertEquals(new MemberType.Primitive("F", 4), imag.type());
        assertEquals(4, imag.offset());
        assertEquals(List.of(), d.variableArrays());
    }

    @Test
    void segmentsRolesAndUnions() {
        var d = HatSchemas.Cascade.schema.descriptor();
        assertEquals(List.of("feature", "stage", "tree"), d.variableArrays().stream().map(VariableArray::name).toList());
        assertEquals(0, d.tailBytes());
        var tree = member(d, "tree", "(J)Luk/ac/manchester/tornado/api/types/mapped/HatSchemas$Cascade$Tree;");
        assertEquals(2, tree.segment());
        assertEquals(4, tree.offset());
        assertEquals(Role.LENGTH, member(d, "treeCount", "()I").role());
        assertEquals(Role.PLAIN, member(d, "width", "(I)V").role());
        var anon = Mapped.descriptor(HatSchemas.Cascade.Feature.LinkOrValue.Anon.class).orElseThrow();
        assertEquals(LayoutDescriptor.Kind.UNION, anon.kind());
        assertTrue(anon.members().stream().allMatch(m -> m.offset() == 0));

        var table = HatSchemas.ResultTable.schema.descriptor();
        assertEquals(Role.ATOMIC, member(table, "atomicResultTableCount", "()I").role());
        assertEquals(Role.ATOMIC, member(table, "atomicResultTableCount", "(I)V").role());
        assertFalse(table.members().stream().anyMatch(m -> m.name().equals("atomicResultTableCountInc")), "default methods are not accessors");
    }

    @Test
    void valueTypesCarryTheirDeviceSize() {
        var particle = Mapped.descriptor(HostAccessorTest.Particles.Particle.class).orElseThrow();
        var position = member(particle, "position", "()Luk/ac/manchester/tornado/api/types/vectors/Float4;");
        assertEquals(new MemberType.Vector("Luk/ac/manchester/tornado/api/types/vectors/Float4;", new MemberType.Primitive("F", 4), 4), position.type());
        assertEquals(16, position.type().alignment());
        assertEquals(new MemberType.Half(), member(particle, "charge", "()Luk/ac/manchester/tornado/api/types/HalfFloat;").type());
    }

    @Test
    void theContractHoldsNoReflectionObjects() {
        var allowed = Set.of(String.class, long.class, int.class, boolean.class, List.class);
        for (var type : List.of(LayoutDescriptor.class, MemberDescriptor.class, VariableArray.class, MemberType.Primitive.class, MemberType.Vector.class, MemberType.Struct.class)) {
            for (RecordComponent c : type.getRecordComponents()) {
                var t = c.getType();
                assertTrue(allowed.contains(t) || t.getPackageName().equals(LayoutDescriptor.class.getPackageName()), type.getSimpleName() + "." + c.getName() + " is a " + t.getName());
            }
        }
    }

    @Test
    void anUnmappedTypeHasNoDescriptor() {
        assertTrue(Mapped.descriptor(String.class).isEmpty());
        assertTrue(Mapped.descriptor(MappedBuffer.class).isEmpty());
    }
}
