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

import java.util.List;
import java.util.Map;

/**
 * An interface-mapped type (tornado-api's {@code MappedBuffer} or {@code MappedStruct}) as the frontend
 * sees it: its accessor methods and where each reads or writes, relative to the object's start. A kernel
 * parameter of a buffer type arrives as the byte array holding it; accessors become loads and stores at
 * these offsets ({@link MappedAccessors}).
 *
 * @param internalName
 *     the interface, as {@code pkg/Outer$Inner}
 * @param buffer
 *     a buffer (a whole allocation, possible as a kernel parameter) rather than a struct
 * @param accessors
 *     by method name followed by its descriptor ({@code "x()F"})
 * @param variables
 *     a buffer's variable-length arrays, in memory order: the {@code j}-th ends segment {@code j}, and
 *     an accessor in segment {@code j + 1} is at an offset from where it ends (see tornado-api's
 *     {@code LayoutDescriptor}). Build one with {@link MappedTypes}
 */
public record MappedType(String internalName, boolean buffer, Map<String, Accessor> accessors, List<Variable> variables) {

    /**
     * {@code LENGTH}: the getter of the one length field of a buffer's variable-length array. In kernels it
     * is the allocation's size less {@code offset} (where the array starts), over {@code stride} (the bytes
     * per unit of the length), so it is known wherever the array's size is, like any array length.
     */
    public enum Kind {
        GET, SET, GET_AT, SET_AT, VIEW, VIEW_AT, LENGTH
    }

    /**
     * @param element
     *     the member's field descriptor: a primitive ({@code "F"}), {@code HalfFloat}, a vector type, or,
     *     for a view, the struct ({@code "Lpkg/S;"})
     * @param segment
     *     the segment of the buffer the member is in (0 for a struct's members)
     * @param offset
     *     the member's byte offset in its segment (element 0 of an array)
     * @param stride
     *     the bytes between array elements
     */
    public record Accessor(Kind kind, String element, int segment, long offset, long stride) {
        public Accessor(Kind kind, String element, long offset, long stride) {
            this(kind, element, 0, offset, stride);
        }
    }

    /**
     * A variable-length array: it starts {@code offset} bytes into its segment, and holds {@code unit} x
     * the product of its length fields (getters, of int or long fields) elements of {@code elementBytes} each.
     */
    public record Variable(long offset, long elementBytes, long unit, List<Accessor> lengthFields) {
        public Variable {
            lengthFields = List.copyOf(lengthFields);
        }
    }

    public MappedType(String internalName, boolean buffer, Map<String, Accessor> accessors) {
        this(internalName, buffer, accessors, List.of());
    }

    public MappedType {
        accessors = Map.copyOf(accessors);
        variables = List.copyOf(variables);
    }
}
