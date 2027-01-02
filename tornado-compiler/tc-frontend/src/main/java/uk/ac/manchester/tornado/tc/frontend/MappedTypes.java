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

import java.util.HashMap;
import java.util.List;
import java.util.Optional;

/**
 * Builds {@link MappedType}s from what a schema declares, and decides how the frontend compiles each
 * accessor. Any source of layouts uses it the same way: TornadoVM's schemas (through the driver's class
 * source) and, later, HAT's schemas read from code models.
 *
 * <p>The decisions are the frontend's, not the schema's:
 * <ul>
 * <li>a length field's setter is not an accessor: the allocation fixes it, so a kernel calling it gets
 * TC-E1019;</li>
 * <li>when a buffer's one variable-length array ends it and has one length field, that field's getter is
 * {@link MappedType.Kind#LENGTH}: computed from the allocation's size, which TC specialises, so a loop
 * bounded by it has a constant bound.</li>
 * </ul>
 */
public final class MappedTypes {

    private MappedTypes() {
    }

    /**
     * An accessor method and where its member is, as the schema says.
     *
     * @param kind
     *     the shape of the method: {@code GET}, {@code SET}, {@code GET_AT}, {@code SET_AT}, {@code VIEW} or
     *     {@code VIEW_AT} (never {@code LENGTH}, which is a decision of {@link MappedTypes})
     * @param element
     *     the member's field descriptor
     * @param lengthField
     *     whether the member holds the length of a variable-length array
     */
    public record Member(String name, String methodDescriptor, MappedType.Kind kind, String element, int segment, long offset, long stride, boolean lengthField) {
        public Member {
            if (kind == MappedType.Kind.LENGTH) {
                throw new IllegalArgumentException("LENGTH is decided by MappedTypes, not declared");
            }
        }

        MappedType.Accessor accessor() {
            return new MappedType.Accessor(kind, element, segment, offset, stride);
        }
    }

    /**
     * A variable-length array: {@code offset} bytes into its segment, {@code unit} x the product of the
     * named length fields elements of {@code elementBytes} each.
     */
    public record Array(long offset, long elementBytes, long unit, List<String> lengthFields) {
        public Array {
            lengthFields = List.copyOf(lengthFields);
        }
    }

    /**
     * A buffer type.
     *
     * @param tailBytes
     *     the bytes after the last variable-length array (0 when one ends the buffer)
     */
    public static MappedType buffer(String internalName, List<Member> members, List<Array> arrays, long tailBytes) {
        boolean fromSize = arrays.size() == 1 && tailBytes == 0 && arrays.get(0).lengthFields().size() == 1;
        Optional<String> sizedLength = fromSize ? Optional.of(arrays.get(0).lengthFields().get(0)) : Optional.empty();
        var accessors = new HashMap<String, MappedType.Accessor>();
        for (var m : members) {
            if (m.lengthField() && m.kind() == MappedType.Kind.SET) {
                continue;
            }
            if (m.kind() == MappedType.Kind.GET && sizedLength.filter(m.name()::equals).isPresent()) {
                var array = arrays.get(0);
                accessors.put(m.name() + m.methodDescriptor(), new MappedType.Accessor(MappedType.Kind.LENGTH, m.element(), array.offset(), array.elementBytes() * array.unit()));
                continue;
            }
            accessors.put(m.name() + m.methodDescriptor(), m.accessor());
        }
        var variables = arrays.stream() //
                .map(a -> new MappedType.Variable(a.offset(), a.elementBytes(), a.unit(), a.lengthFields().stream().map(f -> getter(internalName, members, f)).toList())) //
                .toList();
        return new MappedType(internalName, true, accessors, variables);
    }

    /** A struct or union type: its members are at offsets from its start. */
    public static MappedType struct(String internalName, List<Member> members) {
        var accessors = new HashMap<String, MappedType.Accessor>();
        for (var m : members) {
            accessors.put(m.name() + m.methodDescriptor(), m.accessor());
        }
        return new MappedType(internalName, false, accessors, List.of());
    }

    private static MappedType.Accessor getter(String internalName, List<Member> members, String field) {
        return members.stream().filter(m -> m.name().equals(field) && m.kind() == MappedType.Kind.GET).findFirst().map(Member::accessor)
                .orElseThrow(() -> new IllegalArgumentException(internalName + ": no getter for length field " + field));
    }
}
