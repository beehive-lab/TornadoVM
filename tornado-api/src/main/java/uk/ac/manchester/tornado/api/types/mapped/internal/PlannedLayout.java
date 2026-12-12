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

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;

import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;
import uk.ac.manchester.tornado.api.types.mapped.MappedSchemaException;
import uk.ac.manchester.tornado.api.types.mapped.layout.LayoutDescriptor;

/**
 * A schema's layout, placed by {@link LayoutPlanner}: the accessors of the buffer and of every struct type in
 * it, bound to their members, and the arithmetic of segments. The host accessors read it; compilers read its
 * {@link #descriptor descriptors}.
 *
 * @param members
 *     the declarations, in memory order
 * @param tailSize
 *     the bytes of the last segment
 */
public record PlannedLayout(Class<? extends MappedBuffer> root, List<Nodes.Node> members, Map<Class<?>, Map<Method, Accessor>> accessors, Map<Class<?>, LayoutDescriptor> descriptors,
        List<Variable> variables, long tailSize, long alignment) {

    /**
     * The {@code j}-th variable-length array: it starts {@code offset} bytes into segment {@code j}, holds
     * {@code unit} x the product of its length fields elements of {@code elementBytes} each, and segment
     * {@code j + 1} starts after it.
     */
    public record Variable(String name, int segment, long offset, long elementBytes, long unit, List<Accessor> lengthFields) {
        public Variable {
            lengthFields = List.copyOf(lengthFields);
        }
    }

    public PlannedLayout {
        members = List.copyOf(members);
        accessors = Map.copyOf(accessors);
        descriptors = Map.copyOf(descriptors);
        variables = List.copyOf(variables);
    }

    /** The interfaces with accessors: the buffer and every struct type in it. */
    public Set<Class<?>> interfaces() {
        return accessors.keySet();
    }

    /** The accessors of {@code type}, by method; empty for a type not in this layout. */
    public Map<Method, Accessor> accessors(Class<?> type) {
        return accessors.getOrDefault(type, Map.of());
    }

    public LayoutDescriptor descriptor(Class<?> type) {
        return descriptors.get(type);
    }

    /** The names of the length fields of all variable-length arrays, in order: what allocation takes values for. */
    public List<String> lengthFieldNames() {
        return variables.stream().flatMap(v -> v.lengthFields().stream()).map(a -> a.method().getName()).toList();
    }

    public int lengthFieldCount() {
        return variables.stream().mapToInt(v -> v.lengthFields().size()).sum();
    }

    /** The bytes of an allocation with these length-field values: exactly the layout. */
    public long byteSize(long... lengths) {
        var bases = bases(counts(lengths));
        return bases[bases.length - 1] + tailSize;
    }

    /** The element count of each variable-length array for these length-field values. */
    public long[] counts(long... lengths) {
        if (lengths.length != lengthFieldCount()) {
            throw new MappedSchemaException(variables.isEmpty() ? root.getName() + " has no variable-length array: it takes no lengths"
                    : root.getName() + " needs " + lengthFieldCount() + " length(s), for " + lengthFieldNames() + ", got " + lengths.length);
        }
        var counts = new long[variables.size()];
        int k = 0;
        for (int j = 0; j < counts.length; j++) {
            long count = variables.get(j).unit();
            for (int f = 0; f < variables.get(j).lengthFields().size(); f++) {
                long n = lengths[k++];
                if (n < 0) {
                    throw new MappedSchemaException("negative array length " + n);
                }
                count = Math.multiplyExact(count, n);
            }
            counts[j] = count;
        }
        return counts;
    }

    /** Where each segment starts, for these element counts: {@code bases[0] == 0}, one more than there are arrays. */
    public long[] bases(long[] counts) {
        var bases = new long[variables.size() + 1];
        for (int j = 0; j < variables.size(); j++) {
            var v = variables.get(j);
            bases[j + 1] = Math.addExact(bases[j] + v.offset(), Math.multiplyExact(counts[j], v.elementBytes()));
        }
        return bases;
    }
}
