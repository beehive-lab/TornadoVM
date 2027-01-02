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

import java.util.List;
import java.util.Optional;

/**
 * Where every accessor of one mapped interface reads and writes: the contract between a schema and whatever
 * compiles code against it. It holds names, JVM descriptors and numbers only (no {@code Class} or
 * {@code Method}), so a compiler can build it from any source that declares layouts: a TornadoVM schema
 * today, a HAT schema read from a code model tomorrow.
 *
 * <p>Variable-length arrays cut a buffer into <em>segments</em>: segment 0 starts at the allocation's first
 * byte, and segment {@code j + 1} right after the {@code j}-th variable-length array. Every member's offset
 * is relative to the start of its segment, so it is fixed; where a segment starts depends on the lengths
 * stored in the allocation.
 *
 * @param internalName
 *     the interface's JVM internal name, {@code "pkg/Outer$Inner"}
 * @param byteSize
 *     the bytes of a struct; for a buffer, of an allocation whose variable-length arrays are all empty
 * @param members
 *     every accessor method of the interface
 * @param variableArrays
 *     a buffer's variable-length arrays, in memory order (empty for a struct)
 * @param tailBytes
 *     the bytes of a buffer's last segment: 0 when a variable-length array ends the buffer
 */
public record LayoutDescriptor(String internalName, Kind kind, long byteSize, long alignment, List<MemberDescriptor> members, List<VariableArray> variableArrays, long tailBytes) {

    public enum Kind {
        BUFFER, STRUCT, UNION
    }

    public LayoutDescriptor {
        members = List.copyOf(members);
        variableArrays = List.copyOf(variableArrays);
    }

    public boolean isBuffer() {
        return kind == Kind.BUFFER;
    }

    /** The accessor {@code name} with JVM descriptor {@code methodDescriptor}. */
    public Optional<MemberDescriptor> member(String name, String methodDescriptor) {
        return members.stream().filter(m -> m.name().equals(name) && m.methodDescriptor().equals(methodDescriptor)).findFirst();
    }

    /** The getter of member {@code name} ({@link MemberDescriptor.Access#GET}). */
    public Optional<MemberDescriptor> getter(String name) {
        return members.stream().filter(m -> m.name().equals(name) && m.access() == MemberDescriptor.Access.GET).findFirst();
    }
}
