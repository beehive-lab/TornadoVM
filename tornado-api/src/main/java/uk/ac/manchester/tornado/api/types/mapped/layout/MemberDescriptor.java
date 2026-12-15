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
package uk.ac.manchester.tornado.api.types.mapped.layout;

/**
 * One accessor method of a mapped interface and where its member is. The member is {@code offset} bytes past
 * the start of segment {@code segment} of the buffer (for the buffer's own accessors) or past the start of
 * the struct (for a struct's, whose segment is always 0).
 *
 * @param name
 *     the method's name, which is the member's name
 * @param methodDescriptor
 *     the method's JVM descriptor, {@code "(J)F"}: with {@code name}, it identifies the method
 * @param stride
 *     the bytes between elements of an array member; 0 otherwise
 * @param length
 *     the element count of an array member; {@link #VARIABLE} for a variable-length array; 0 otherwise
 */
public record MemberDescriptor(String name, String methodDescriptor, Access access, MemberType type, int segment, long offset, long stride, long length, Role role) {

    /** {@link #length()} of a variable-length array, whose count is stored in the allocation. */
    public static final long VARIABLE = -1;

    /** The shape of an accessor method. */
    public enum Access {
        /** {@code T x()}. */
        GET,
        /** {@code void x(T)}. */
        SET,
        /** {@code T x(long)}: an element of an array member. */
        GET_AT,
        /** {@code void x(long, T)}. */
        SET_AT,
        /** {@code S x()}: a nested struct or union. */
        VIEW,
        /** {@code S x(long)}: a struct element of an array member. */
        VIEW_AT;

        public boolean indexed() {
            return this == GET_AT || this == SET_AT || this == VIEW_AT;
        }
    }

    /** What else the schema says about the member. */
    public enum Role {
        PLAIN,
        /** A length field of a variable-length array: written by allocation, fixed afterwards. */
        LENGTH,
        /** Declared with {@code atomic(name)}: an {@code int} counter updated atomically on devices. */
        ATOMIC
    }

    /** {@code name + methodDescriptor}: how a compiler finds the accessor called. */
    public String key() {
        return name + methodDescriptor;
    }
}
