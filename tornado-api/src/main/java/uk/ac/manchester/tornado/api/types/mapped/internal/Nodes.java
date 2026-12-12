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
package uk.ac.manchester.tornado.api.types.mapped.internal;

import java.util.List;

/** The declarations a schema builder records, in memory order. */
public final class Nodes {

    /** {@link Array#length()} of a variable-length array. */
    public static final long VARIABLE = -1;

    private Nodes() {
    }

    public sealed interface Node permits Field, Struct, Pad, Array {
    }

    /** A value member; {@code atomic} when declared with {@code atomic(name)}. */
    public record Field(String name, Class<?> type, boolean atomic) implements Node {
    }

    public record Struct(String name, Class<?> type, List<Node> members) implements Node {
        public Struct {
            members = List.copyOf(members);
        }
    }

    public record Pad(long bytes) implements Node {
    }

    /** {@code length} is {@link #VARIABLE} for a variable-length array, whose count is {@code unit} x the length fields. */
    public record Array(String name, long length, List<String> lengthFields, long unit, Node element) implements Node {
        public Array {
            lengthFields = List.copyOf(lengthFields);
        }
    }
}
