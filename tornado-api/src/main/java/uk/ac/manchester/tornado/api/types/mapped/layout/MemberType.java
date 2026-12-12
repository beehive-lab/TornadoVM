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
 * The type of a member, as a compiler sees it: its JVM field descriptor, its size and its alignment. Value
 * members are {@link Primitive}, {@link Half} or {@link Vector}; a {@link Struct} member is a view.
 *
 * <p>The hierarchy is sealed so that a compiler handles every case. A JEP 401 value class held by value
 * (flattened, as TornadoVM compiles value objects in kernels) would be one more case here.
 */
public sealed interface MemberType permits MemberType.Primitive, MemberType.Half, MemberType.Vector, MemberType.Struct {

    /** The JVM field descriptor: {@code "F"}, {@code "Luk/ac/manchester/tornado/api/types/HalfFloat;"}, {@code "Lpkg/S;"}. */
    String descriptor();

    long byteSize();

    long alignment();

    /** Whether the member is held by value (anything but a {@link Struct}). */
    default boolean isValue() {
        return !(this instanceof Struct);
    }

    /** A Java primitive, naturally aligned. {@code descriptor} is one of {@code ZBSCIJFD}. */
    record Primitive(String descriptor, long byteSize) implements MemberType {
        @Override
        public long alignment() {
            return byteSize;
        }
    }

    /** {@code HalfFloat}: IEEE 754 binary16, stored as its 16 bits. */
    record Half() implements MemberType {
        public static final String DESCRIPTOR = "Luk/ac/manchester/tornado/api/types/HalfFloat;";

        @Override
        public String descriptor() {
            return DESCRIPTOR;
        }

        @Override
        public long byteSize() {
            return 2;
        }

        @Override
        public long alignment() {
            return 2;
        }
    }

    /** A TornadoVM vector type ({@code Float4}, {@code Half8}, ...): {@code lanes} of {@code lane}, aligned to its whole size as OpenCL and CUDA align it. */
    record Vector(String descriptor, MemberType lane, int lanes) implements MemberType {
        @Override
        public long byteSize() {
            return lanes * lane.byteSize();
        }

        @Override
        public long alignment() {
            return byteSize();
        }
    }

    /** A nested struct or union interface, reached through a view. */
    record Struct(String descriptor, boolean union, long byteSize, long alignment) implements MemberType {
    }
}
