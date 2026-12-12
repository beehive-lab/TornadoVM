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

import java.lang.foreign.Arena;
import java.lang.foreign.GroupLayout;
import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.function.Consumer;

import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.mapped.internal.Allocations;
import uk.ac.manchester.tornado.api.types.mapped.internal.FfmLayouts;
import uk.ac.manchester.tornado.api.types.mapped.internal.HostAccessors;
import uk.ac.manchester.tornado.api.types.mapped.internal.LayoutPlanner;
import uk.ac.manchester.tornado.api.types.mapped.internal.PlannedLayout;
import uk.ac.manchester.tornado.api.types.mapped.internal.SchemaBuilder;
import uk.ac.manchester.tornado.api.types.mapped.internal.SchemaRegistry;
import uk.ac.manchester.tornado.api.types.mapped.internal.Storage;
import uk.ac.manchester.tornado.api.types.mapped.layout.LayoutDescriptor;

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
 * <p>Members are laid out in the order given, with no padding added: a misaligned member is an error that
 * names the {@code pad(n)} to add, so layouts are byte-identical to HAT's. A buffer may hold several
 * variable-length arrays ({@code arrayLen}), anywhere among its own members.
 *
 * <p>The layout is plain FFM: {@link #layout(long...)} is its {@link GroupLayout}, and a buffer can live in a
 * TornadoVM {@link ByteArray} ({@link #allocate(long...)}, what tasks take) or in any
 * {@link MemorySegment} ({@link #allocate(Arena, long...)}, {@link #wrap(MemorySegment)}, host only).
 *
 * <p>One schema per interface: TornadoVM's compiler finds it by a kernel parameter's type, through
 * {@link Mapped#descriptor(Class)}.
 */
public final class Schema<T extends MappedBuffer> {

    private final Class<T> type;
    private final PlannedLayout layout;

    private Schema(Class<T> type, PlannedLayout layout) {
        this.type = type;
        this.layout = layout;
    }

    /** The schema of {@code type}; {@code members} declares its members in memory order. */
    public static <T extends MappedBuffer> Schema<T> of(Class<T> type, Consumer<Builder> members) {
        if (!type.isInterface()) {
            throw new MappedSchemaException(type.getName() + " must be an interface");
        }
        var builder = new SchemaBuilder(type);
        members.accept(builder);
        var layout = LayoutPlanner.plan(type, builder.nodes());
        SchemaRegistry.global().register(layout);
        return new Schema<>(type, layout);
    }

    public Class<T> type() {
        return type;
    }

    /** What compilers and tools read: every accessor of the buffer and where its member is. */
    public LayoutDescriptor descriptor() {
        return layout.descriptor(type);
    }

    /** The names of the length fields of the variable-length arrays, in memory order: what {@link #allocate} takes values for. */
    public List<String> lengthFields() {
        return layout.lengthFieldNames();
    }

    /** The bytes of an allocation with these length-field values. */
    public long byteSize(long... lengths) {
        return layout.byteSize(lengths);
    }

    /** The FFM layout of an allocation with these length-field values, members named after their accessors. */
    public GroupLayout layout(long... lengths) {
        return FfmLayouts.of(layout, lengths);
    }

    /**
     * A new, zero-filled buffer in a TornadoVM {@link ByteArray}: pass it to tasks and transfers.
     * {@code lengths} are the values of the length fields of the variable-length arrays, in memory order
     * ({@link #lengthFields()}), which are stored in it; none without such arrays.
     */
    public T allocate(long... lengths) {
        return buffer(Allocations.byteArray(layout, lengths));
    }

    /** A new, zero-filled buffer in memory from {@code arena}: host only, for FFM code and native libraries. */
    public T allocate(Arena arena, long... lengths) {
        return buffer(Allocations.segment(layout, arena, lengths));
    }

    /** The buffer over existing memory: {@code array}'s bytes are the layout, length fields included. */
    public T wrap(ByteArray array) {
        return buffer(Storage.of(array));
    }

    /** The buffer over existing FFM memory (host only): its bytes are the layout, length fields included. */
    public T wrap(MemorySegment segment) {
        return buffer(Allocations.wrap(layout, segment));
    }

    private T buffer(Storage storage) {
        return HostAccessors.get().buffer(layout, type, storage);
    }

    @Override
    public String toString() {
        return layout(new long[layout.lengthFieldCount()]).toString();
    }

    // ------------------------------------------------------------------ builder

    /** Declares members in memory order; the names are those of the interface's accessors. */
    public interface Builder {
        /** A value member ({@code T} a primitive, {@code HalfFloat} or a vector type such as {@code Float4}), {@code T name()} / {@code void name(T)}. */
        Builder field(String name);

        Builder fields(String... names);

        /**
         * An {@code int} counter that kernels update atomically. Laid out like {@link #field(String)}; HAT's
         * {@code nameInc()} convention for the increment is not compiled yet.
         */
        Builder atomic(String name);

        /** A nested struct or union, {@code S name()} with {@code S} a {@link MappedStruct} or {@link MappedUnion}; {@code struct} declares its members. */
        Builder field(String name, Consumer<Builder> struct);

        /** Two members of one struct or union type, declared once: {@code fields("left", "right", s -> ...)}. */
        Builder fields(String name1, String name2, Consumer<Builder> struct);

        /** Unused bytes, to align what follows. */
        Builder pad(long bytes);

        /** A fixed-length array of values, {@code T name(long)} / {@code void name(long, T)}. */
        Builder array(String name, long length);

        /** A fixed-length array of structs, {@code S name(long)}. */
        Builder array(String name, long length, Consumer<Builder> element);

        /**
         * A variable-length array of the buffer (not of a struct). Its element count is the product of these
         * fields (declared here if not yet) times the {@link ArrayBuilder#stride stride}; allocation sets
         * them, and they cannot be changed afterwards. Members after the array are placed after its last
         * element.
         */
        default ArrayBuilder arrayLen(String... lengthFields) {
            return arrayLen(List.of(lengthFields));
        }

        ArrayBuilder arrayLen(List<String> lengthFields);
    }

    public interface ArrayBuilder {
        /** Elements per unit of the length fields (default 1). */
        ArrayBuilder stride(int k);

        /** Unused bytes between the length fields and the array, to align it. */
        ArrayBuilder pad(long bytes);

        Builder array(String name);

        Builder array(String name, Consumer<Builder> element);
    }
}
