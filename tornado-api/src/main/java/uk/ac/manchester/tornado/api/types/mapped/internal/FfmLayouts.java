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

import java.lang.foreign.GroupLayout;
import java.lang.foreign.MemoryLayout;
import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.api.types.mapped.MappedUnion;

/** The FFM {@link GroupLayout} of a placed schema: members named after their accessors. */
public final class FfmLayouts {

    private FfmLayouts() {
    }

    /** The layout of an allocation of {@code layout} with these length-field values. */
    public static GroupLayout of(PlannedLayout layout, long... lengths) {
        var counts = layout.counts(lengths);
        return (GroupLayout) MemoryLayout.structLayout(layouts(layout.members(), counts, new int[1])).withName(layout.root().getSimpleName());
    }

    private static MemoryLayout[] layouts(List<Nodes.Node> nodes, long[] counts, int[] next) {
        var out = new ArrayList<MemoryLayout>();
        for (var node : nodes) {
            out.add(switch (node) {
                case Nodes.Pad p -> MemoryLayout.paddingLayout(p.bytes());
                case Nodes.Field f -> MemberTypes.memoryLayout(MemberTypes.require(f.type())).withName(f.name());
                case Nodes.Struct s -> structOrUnion(s, counts).withName(s.name());
                case Nodes.Array a -> {
                    var element = switch (a.element()) {
                        case Nodes.Field f -> MemberTypes.memoryLayout(MemberTypes.require(f.type()));
                        case Nodes.Struct s -> structOrUnion(s, counts);
                        default -> throw new IllegalStateException(a.element().toString());
                    };
                    yield MemoryLayout.sequenceLayout(a.length() == Nodes.VARIABLE ? counts[next[0]++] : a.length(), element).withName(a.name());
                }
            });
        }
        return out.toArray(MemoryLayout[]::new);
    }

    private static MemoryLayout structOrUnion(Nodes.Struct s, long[] counts) {
        var inner = layouts(s.members(), counts, new int[1]);
        return MappedUnion.class.isAssignableFrom(s.type()) ? MemoryLayout.unionLayout(inner) : MemoryLayout.structLayout(inner);
    }
}
