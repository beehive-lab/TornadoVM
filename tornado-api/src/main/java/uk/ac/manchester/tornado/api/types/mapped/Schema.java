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

import java.lang.foreign.GroupLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import uk.ac.manchester.tornado.api.types.arrays.ByteArray;

/**
 * The layout of a {@link MappedBuffer} interface, declared with the vocabulary of HAT's schema builder:
 *
 * <pre>{@code
 * interface Universe extends MappedBuffer {
 *     int length();
 *     Body body(long i);
 *     interface Body extends MappedStruct { float x(); void x(float v); ... }
 *     Schema<Universe> SCHEMA = Schema.of(Universe.class,
 *             u -> u.arrayLen("length").array("body", b -> b.fields("x", "y", "z", "vx", "vy", "vz")));
 * }
 * Universe u = Universe.SCHEMA.allocate(n);
 * }</pre>
 *
 * Members are laid out in the order given, with no padding added ({@link MappedLayout}). The buffer may hold
 * several variable-length arrays ({@code arrayLen}), anywhere among its own members. One schema per
 * interface: TornadoVM's compiler finds it by the kernel parameter's type.
 */
public final class Schema<T extends MappedBuffer> {

    private final Class<T> type;
    private final MappedLayout layout;

    private Schema(Class<T> type, MappedLayout layout) {
        this.type = type;
        this.layout = layout;
    }

    /** The schema of {@code type}; {@code members} declares its members in memory order. */
    public static <T extends MappedBuffer> Schema<T> of(Class<T> type, Consumer<Builder> members) {
        if (!type.isInterface()) {
            throw new IllegalArgumentException(type.getName() + " must be an interface");
        }
        var builder = new NodeBuilder(type);
        members.accept(builder);
        var schema = new Schema<>(type, MappedLayout.of(type, builder.nodes));
        Mapped.register(schema);
        return schema;
    }

    public Class<T> type() {
        return type;
    }

    public MappedLayout mappedLayout() {
        return layout;
    }

    /** The FFM layout of an allocation with these array lengths. */
    public GroupLayout layout(long... arrayLengths) {
        return layout.groupLayout(arrayLengths);
    }

    /**
     * A new, zero-filled allocation. {@code arrayLengths} are the values of the length fields of the
     * variable-length arrays, in memory order ({@link MappedLayout#lengthFields()}), which are stored in it;
     * none without such arrays.
     */
    public T allocate(long... arrayLengths) {
        var array = new ByteArray(layout.byteSize(arrayLengths));
        var data = array.getSegment();
        data.fill((byte) 0);
        var bases = layout.bases(layout.counts(arrayLengths));
        int k = 0;
        for (var v : layout.variables()) {
            for (var field : v.lengthFields()) {
                MappedObjects.writeLength(field, data, bases[field.segment()] + field.offset(), arrayLengths[k++]);
            }
        }
        return wrap(array);
    }

    /** The buffer over existing memory: {@code array}'s bytes are the layout, length fields included. */
    public T wrap(ByteArray array) {
        return MappedObjects.buffer(this, array);
    }

    // ------------------------------------------------------------------ builder

    /** Declares members in memory order; the names are those of the interface's accessors. */
    public interface Builder {
        /** A value member ({@code T} a primitive, {@code HalfFloat} or a vector type such as {@code Float4}), {@code T name()} / {@code void name(T)}. */
        Builder field(String name);

        Builder fields(String... names);

        /** A nested struct or union, {@code S name()} with {@code S} a {@link MappedStruct} or {@link MappedUnion}; {@code struct} declares its members. */
        Builder field(String name, Consumer<Builder> struct);

        /** Two members of one struct or union type, declared once: {@code fields("left", "right", s -> ...)}. */
        Builder fields(String name1, String name2, Consumer<Builder> struct);

        /** {@link #field(String, Consumer)} for a struct, by HAT's other name. */
        default Builder struct(String name, Consumer<Builder> struct) {
            return field(name, struct);
        }

        /** {@link #field(String, Consumer)} for a {@link MappedUnion}, by HAT's other name. */
        default Builder union(String name, Consumer<Builder> union) {
            return field(name, union);
        }

        /** Unused bytes, to align what follows. */
        Builder pad(int bytes);

        /** A fixed-length array of primitives, {@code T name(long)} / {@code void name(long, T)}. */
        Builder array(String name, long length);

        /** A fixed-length array of structs, {@code S name(long)}. */
        Builder array(String name, long length, Consumer<Builder> element);

        /**
         * A variable-length array of the buffer (not of a struct); its count is the product of these fields
         * (declared here if not yet) times the stride, and {@link Schema#allocate} sets them. Members after
         * it are placed after its last element.
         */
        ArrayBuilder arrayLen(String... lengthFields);
    }

    public interface ArrayBuilder {
        /** Elements per unit of the length fields (default 1). */
        ArrayBuilder stride(int k);

        /** Unused bytes between the length fields and the array, to align it. */
        ArrayBuilder pad(int bytes);

        Builder array(String name);

        Builder array(String name, Consumer<Builder> element);
    }

    private static final class NodeBuilder implements Builder {
        private final Class<?> type;
        private final List<MappedLayout.Node> nodes = new ArrayList<>();

        NodeBuilder(Class<?> type) {
            this.type = type;
        }

        private boolean declared(String name) {
            return nodes.stream().anyMatch(n -> n instanceof MappedLayout.Field f && f.name().equals(name));
        }

        @Override
        public Builder field(String name) {
            var memberType = MappedLayout.memberType(type, name);
            if (!MappedLayout.isValue(memberType)) {
                throw new IllegalArgumentException(type.getName() + "." + name + " is a struct: declare it with field(\"" + name + "\", s -> ...)");
            }
            nodes.add(new MappedLayout.Field(name, memberType));
            return this;
        }

        @Override
        public Builder fields(String... names) {
            for (var name : names) {
                field(name);
            }
            return this;
        }

        @Override
        public Builder field(String name, Consumer<Builder> struct) {
            nodes.add(structNode(name, struct));
            return this;
        }

        private MappedLayout.Struct structNode(String name, Consumer<Builder> members) {
            var memberType = MappedLayout.memberType(type, name);
            if (MappedLayout.isValue(memberType)) {
                throw new IllegalArgumentException(type.getName() + "." + name + " is a " + memberType.getSimpleName() + ", not a struct");
            }
            var inner = new NodeBuilder(memberType);
            members.accept(inner);
            return new MappedLayout.Struct(name, memberType, List.copyOf(inner.nodes));
        }

        @Override
        public Builder fields(String name1, String name2, Consumer<Builder> struct) {
            var first = structNode(name1, struct);
            var second = MappedLayout.memberType(type, name2);
            if (!second.equals(first.type())) {
                throw new IllegalArgumentException(type.getName() + ": fields " + name1 + " and " + name2 + " have different types (" + first.type().getSimpleName() + ", " + second.getSimpleName()
                        + ")");
            }
            nodes.add(first);
            nodes.add(new MappedLayout.Struct(name2, second, first.members()));
            return this;
        }

        @Override
        public Builder pad(int bytes) {
            if (bytes <= 0) {
                throw new IllegalArgumentException("pad(" + bytes + ")");
            }
            nodes.add(new MappedLayout.Pad(bytes));
            return this;
        }

        @Override
        public Builder array(String name, long length) {
            return addArray(name, length, List.of(), 1, null);
        }

        @Override
        public Builder array(String name, long length, Consumer<Builder> element) {
            return addArray(name, length, List.of(), 1, element);
        }

        private Builder addArray(String name, long length, List<String> lengthFields, long stride, Consumer<Builder> element) {
            if (length < 0 && length != MappedLayout.VARIABLE) {
                throw new IllegalArgumentException("array length " + length);
            }
            var memberType = MappedLayout.memberType(type, name);
            MappedLayout.Node elementNode = element == null ? new MappedLayout.Field(name, memberType) : structNode(name, element);
            if (element == null && !MappedLayout.isValue(memberType)) {
                throw new IllegalArgumentException(type.getName() + "." + name + " holds structs: declare it with array(\"" + name + "\", n, s -> ...)");
            }
            nodes.add(new MappedLayout.Array(name, length, lengthFields, stride, elementNode));
            return this;
        }

        @Override
        public ArrayBuilder arrayLen(String... lengthFields) {
            for (var f : lengthFields) {
                var t = MappedLayout.memberType(type, f);
                if (t != int.class && t != long.class) {
                    throw new IllegalArgumentException(type.getName() + "." + f + " is a length field: it must be int or long");
                }
                if (!declared(f)) {
                    field(f);
                }
            }
            var fields = List.of(lengthFields);
            return new ArrayBuilder() {
                private long stride = 1;

                @Override
                public ArrayBuilder stride(int k) {
                    if (k <= 0) {
                        throw new IllegalArgumentException("stride(" + k + ")");
                    }
                    stride = k;
                    return this;
                }

                @Override
                public ArrayBuilder pad(int bytes) {
                    NodeBuilder.this.pad(bytes);
                    return this;
                }

                @Override
                public Builder array(String name) {
                    return addArray(name, MappedLayout.VARIABLE, fields, stride, null);
                }

                @Override
                public Builder array(String name, Consumer<Builder> element) {
                    return addArray(name, MappedLayout.VARIABLE, fields, stride, element);
                }
            };
        }
    }
}
