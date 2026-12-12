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
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.ValueLayout;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import uk.ac.manchester.tornado.api.types.HalfFloat;

/**
 * Where every accessor of a {@link MappedBuffer} and of the {@link MappedStruct}s inside it reads and writes:
 * the layout a {@link Schema} declares, placed. It is the one description both the host accessors and the
 * kernel compiler use, so both see the same bytes.
 *
 * <p>Members are placed in schema order with no padding added: a member at an offset its alignment does
 * not divide is an error naming the {@code pad(n)} to add, which keeps layouts byte-identical to HAT's.
 * The members of a {@link MappedUnion} all start at its first byte.
 *
 * <p>The buffer may hold variable-length arrays anywhere among its own members (not inside structs). They
 * cut the buffer into <em>segments</em>: segment 0 starts at the allocation's first byte, and segment
 * {@code j} right after the {@code j}-th variable-length array ({@link #variables()}). Every member's
 * offset is relative to the start of its segment, so it is fixed; where a segment starts depends on the
 * lengths stored in the allocation, which kernels read like any other member.
 */
public final class MappedLayout {

    /** The shape of an accessor method. */
    public enum Kind {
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
        VIEW_AT
    }

    /**
     * One accessor method and where its member is: {@code offset} bytes past the start of segment
     * {@code segment} of the buffer (for the buffer's own accessors), or past the start of the struct (for a
     * struct's, whose segment is always 0).
     *
     * @param type
     *     the member's Java type: a primitive, {@link HalfFloat}, a TornadoVM vector type ({@code Float4}),
     *     or the {@link MappedStruct} interface of a view
     * @param offset
     *     the member's byte offset in its segment (element 0 of an array member)
     * @param stride
     *     the bytes between elements of an array member; 0 otherwise
     * @param length
     *     the element count of an array member; {@link #VARIABLE} for a variable-length array; 0 otherwise
     * @param variable
     *     for a variable-length array, its position in {@link #variables()}; -1 otherwise
     */
    public record Accessor(Method method, Kind kind, Class<?> type, int segment, long offset, long stride, long length, int variable) {
        public boolean indexed() {
            return kind == Kind.GET_AT || kind == Kind.SET_AT || kind == Kind.VIEW_AT;
        }
    }

    /**
     * A variable-length array of the buffer. It starts {@code offset} bytes into segment {@code segment}
     * (which is its own position in {@link #variables()}), holds {@code unit} x the product of its length
     * fields' values elements of {@code elementBytes} each, and segment {@code segment + 1} starts right
     * after it.
     *
     * @param lengthFields
     *     the getters of the fields holding its length (declared before it, so readable before it is)
     */
    public record Variable(String name, int segment, long offset, long elementBytes, long unit, List<Accessor> lengthFields) {
    }

    /** {@link Accessor#length()} of a variable-length array. */
    public static final long VARIABLE = -1;

    /**
     * The alignment the first byte of the buffer is assumed to have: TornadoVM's array data (past a
     * 16-byte header) and HAT's segments both start at least this aligned.
     */
    static final long BASE_ALIGNMENT = 16;

    /** The declaration a {@link Schema} builder records. */
    sealed interface Node permits Field, Struct, Pad, Array {
    }

    record Field(String name, Class<?> type) implements Node {
    }

    record Struct(String name, Class<?> type, List<Node> members) implements Node {
    }

    record Pad(long bytes) implements Node {
    }

    /** {@code length} is {@link #VARIABLE} for a variable-length array, whose count is {@code stride} x the length fields. */
    record Array(String name, long length, List<String> lengthFields, long stride, Node element) implements Node {
    }

    private final Class<? extends MappedBuffer> root;
    private final List<Node> members;
    private final Map<Class<?>, Map<Method, Accessor>> accessors = new LinkedHashMap<>();
    private final List<Variable> variables = new ArrayList<>();
    /** The bytes of the last segment (all of them, without variable-length arrays). */
    private long tailSize;
    private long alignment = 1;

    private MappedLayout(Class<? extends MappedBuffer> root, List<Node> members) {
        this.root = root;
        this.members = List.copyOf(members);
    }

    static MappedLayout of(Class<? extends MappedBuffer> root, List<Node> members) {
        var layout = new MappedLayout(root, members);
        var shape = layout.place(root, layout.members, true);
        layout.tailSize = shape.size;
        layout.alignment = shape.alignment;
        for (var entry : layout.accessors.entrySet()) {
            checkComplete(entry.getKey(), entry.getValue());
        }
        return layout;
    }

    public Class<? extends MappedBuffer> root() {
        return root;
    }

    /** The interfaces with accessors: the buffer and every struct type in it. */
    public Set<Class<?>> interfaces() {
        return Collections.unmodifiableSet(accessors.keySet());
    }

    /** The accessors of {@code type} (the buffer or one of its struct types), by method; empty for another type. */
    public Map<Method, Accessor> accessors(Class<?> type) {
        return Collections.unmodifiableMap(accessors.getOrDefault(type, Map.of()));
    }

    /** The buffer's variable-length arrays, in memory order. */
    public List<Variable> variables() {
        return Collections.unmodifiableList(variables);
    }

    /** The length fields of all variable-length arrays, in order: what {@link Schema#allocate} takes values for. */
    public List<String> lengthFields() {
        return variables.stream().flatMap(v -> v.lengthFields().stream()).map(a -> a.method().getName()).toList();
    }

    /** Whether {@code a} is the getter or setter of a length field (fixed once the buffer is allocated). */
    public boolean isLengthField(Accessor a) {
        return a.method().getDeclaringClass().isAssignableFrom(root) && accessors(root).containsKey(a.method()) && lengthFields().contains(a.method().getName());
    }

    /** The bytes of an allocation with these length-field values, one per {@link #lengthFields()}: exactly the layout. */
    public long byteSize(long... lengths) {
        var counts = counts(lengths);
        var bases = bases(counts);
        return bases[bases.length - 1] + tailSize;
    }

    /** The element count of each variable-length array for these length-field values. */
    long[] counts(long... lengths) {
        int expected = (int) variables.stream().mapToLong(v -> v.lengthFields().size()).sum();
        if (lengths.length != expected) {
            throw new IllegalArgumentException(variables.isEmpty() ? root.getName() + " has no variable-length array: allocate() takes no lengths"
                    : root.getName() + " needs " + expected + " length(s), for " + lengthFields() + ", got " + lengths.length);
        }
        var counts = new long[variables.size()];
        int k = 0;
        for (int j = 0; j < counts.length; j++) {
            long count = variables.get(j).unit();
            for (int f = 0; f < variables.get(j).lengthFields().size(); f++) {
                long n = lengths[k++];
                if (n < 0) {
                    throw new IllegalArgumentException("negative array length " + n);
                }
                count = Math.multiplyExact(count, n);
            }
            counts[j] = count;
        }
        return counts;
    }

    /** Where each segment starts, for these element counts: {@code bases[0] == 0}, one more than there are arrays. */
    long[] bases(long[] counts) {
        var bases = new long[variables.size() + 1];
        for (int j = 0; j < variables.size(); j++) {
            var v = variables.get(j);
            bases[j + 1] = Math.addExact(bases[j] + v.offset(), Math.multiplyExact(counts[j], v.elementBytes()));
        }
        return bases;
    }

    /** The FFM layout of an allocation with these length-field values: members named after their accessors. */
    public GroupLayout groupLayout(long... lengths) {
        var counts = counts(lengths);
        return (GroupLayout) MemoryLayout.structLayout(layouts(members, counts, new int[1], false)).withName(root.getSimpleName());
    }

    private static MemoryLayout[] layouts(List<Node> nodes, long[] counts, int[] next, boolean union) {
        var out = new ArrayList<MemoryLayout>();
        for (var node : nodes) {
            out.add(switch (node) {
                case Pad p -> MemoryLayout.paddingLayout(p.bytes());
                case Field f -> memoryLayout(f.type()).withName(f.name());
                case Struct s -> structOrUnion(s, counts).withName(s.name());
                case Array a -> {
                    var element = switch (a.element()) {
                        case Field f -> memoryLayout(f.type());
                        case Struct s -> structOrUnion(s, counts);
                        default -> throw new IllegalStateException(a.element().toString());
                    };
                    yield MemoryLayout.sequenceLayout(a.length() == VARIABLE ? counts[next[0]++] : a.length(), element).withName(a.name());
                }
            });
        }
        return out.toArray(MemoryLayout[]::new);
    }

    private static MemoryLayout structOrUnion(Struct s, long[] counts) {
        boolean union = MappedUnion.class.isAssignableFrom(s.type());
        var inner = layouts(s.members(), counts, new int[1], union);
        return union ? MemoryLayout.unionLayout(inner) : MemoryLayout.structLayout(inner);
    }

    // ------------------------------------------------------------------ placement

    private record Shape(long size, long alignment) {
    }

    private Shape place(Class<?> type, List<Node> nodes, boolean isRoot) {
        boolean union = MappedUnion.class.isAssignableFrom(type);
        var table = new LinkedHashMap<Method, Accessor>();
        int segment = 0;
        long segmentAlignment = BASE_ALIGNMENT; // what the start of the current segment is known to be aligned to
        long offset = 0;
        long size = 0;
        long align = 1;
        String after = null; // the variable-length array the current segment follows
        for (var node : nodes) {
            long at = union ? 0 : offset;
            long end;
            switch (node) {
                case Pad p -> {
                    if (union) {
                        throw new IllegalArgumentException(type.getName() + " is a union: its members all start at its first byte, so pad() has no meaning in it");
                    }
                    end = at + p.bytes();
                }
                case Field f -> {
                    long a = alignmentOf(f.type());
                    checkAligned(type, f.name(), at, a, segmentAlignment, after);
                    add(table, type, f.name(), false, f.type(), segment, at, 0, 0, -1);
                    end = at + sizeOf(f.type());
                    align = Math.max(align, a);
                }
                case Struct s -> {
                    var inner = place(s.type(), s.members(), false);
                    checkAligned(type, s.name(), at, inner.alignment, segmentAlignment, after);
                    add(table, type, s.name(), false, s.type(), segment, at, 0, 0, -1);
                    end = at + inner.size;
                    align = Math.max(align, inner.alignment);
                }
                case Array a -> {
                    long elementSize;
                    long elementAlign;
                    Class<?> elementType;
                    if (a.element() instanceof Struct s) {
                        var inner = place(s.type(), s.members(), false);
                        if (inner.size % inner.alignment != 0) {
                            long pad = inner.alignment - inner.size % inner.alignment;
                            throw new IllegalArgumentException(type.getName() + ": the elements of '" + a.name() + "' (" + s.type().getSimpleName() + ", " + inner.size
                                    + " bytes) are not a multiple of their " + inner.alignment + "-byte alignment: add pad(" + pad + ") at the end of the element");
                        }
                        elementSize = inner.size;
                        elementAlign = inner.alignment;
                        elementType = s.type();
                    } else {
                        elementType = ((Field) a.element()).type();
                        elementSize = sizeOf(elementType);
                        elementAlign = alignmentOf(elementType);
                    }
                    checkAligned(type, a.name(), at, elementAlign, segmentAlignment, after);
                    align = Math.max(align, elementAlign);
                    if (a.length() == VARIABLE) {
                        if (!isRoot || union) {
                            throw new IllegalArgumentException(type.getName() + ": the variable-length array '" + a.name() + "' must be a member of the buffer itself, not of a struct or union");
                        }
                        var lengthAccessors = new ArrayList<Accessor>();
                        for (var field : a.lengthFields()) {
                            lengthAccessors.add(table.values().stream().filter(x -> x.kind() == Kind.GET && x.method().getName().equals(field)).findFirst()
                                    .orElseThrow(() -> new IllegalArgumentException(type.getName() + ": length field '" + field + "' of '" + a.name() + "' must be declared before it")));
                        }
                        add(table, type, a.name(), true, elementType, segment, at, elementSize, VARIABLE, variables.size());
                        variables.add(new Variable(a.name(), segment, at, elementSize, a.stride(), List.copyOf(lengthAccessors)));
                        // The next segment starts after a whole number of elements: it keeps the alignment
                        // common to where the array starts and to the element size.
                        segmentAlignment = Math.min(Math.min(segmentAlignment, lowestBit(at)), lowestBit(elementSize));
                        segment++;
                        after = a.name();
                        end = 0;
                    } else {
                        add(table, type, a.name(), true, elementType, segment, at, elementSize, a.length(), -1);
                        end = at + Math.multiplyExact(a.length(), elementSize);
                    }
                }
            }
            if (union) {
                size = Math.max(size, end);
            } else {
                offset = end;
            }
        }
        var previous = accessors.putIfAbsent(type, table);
        if (previous != null && !sameAccessors(previous, table)) {
            throw new IllegalArgumentException(type.getName() + " is laid out twice, differently, in " + root.getName() + ": a struct type has one layout");
        }
        return new Shape(union ? size : offset, align);
    }

    /** The largest power of two dividing {@code n} (unbounded for 0). */
    private static long lowestBit(long n) {
        return n == 0 ? Long.MAX_VALUE : Long.lowestOneBit(n);
    }

    private static void checkAligned(Class<?> type, String member, long offset, long alignment, long segmentAlignment, String after) {
        if (offset % alignment != 0) {
            long pad = alignment - offset % alignment;
            throw new IllegalArgumentException(type.getName() + ": member '" + member + "' needs " + alignment + "-byte alignment but would be at offset " + offset + ": add pad(" + pad
                    + ") before it");
        }
        if (alignment > segmentAlignment) {
            throw new IllegalArgumentException(type.getName() + ": member '" + member + "' needs " + alignment + "-byte alignment, but it follows the variable-length array '" + after
                    + "', after which only " + segmentAlignment + "-byte alignment is certain: declare it before the array, or make the array's elements a multiple of " + alignment
                    + " bytes");
        }
    }

    private static boolean sameAccessors(Map<Method, Accessor> a, Map<Method, Accessor> b) {
        if (!a.keySet().equals(b.keySet())) {
            return false;
        }
        for (var e : a.entrySet()) {
            var other = b.get(e.getKey());
            var self = e.getValue();
            if (self.offset() != other.offset() || self.stride() != other.stride() || self.length() != other.length()) {
                return false;
            }
        }
        return true;
    }

    /** Records every accessor of member {@code name}: its getter, setter or view, indexed or not. */
    private static void add(Map<Method, Accessor> table, Class<?> type, String name, boolean indexed, Class<?> memberType, int segment, long offset, long stride, long length,
            int variable) {
        int found = 0;
        for (var m : abstractMethods(type)) {
            if (!m.getName().equals(name)) {
                continue;
            }
            var kind = kindOf(m);
            if (kind == null || (kind == Kind.GET_AT || kind == Kind.SET_AT || kind == Kind.VIEW_AT) != indexed) {
                var shape = indexed ? "an array member: use T " + name + "(long) and void " + name + "(long, T)" : "a member: use T " + name + "() and void " + name + "(T)";
                throw new IllegalArgumentException(type.getName() + "." + name + ": " + m + " does not fit " + shape);
            }
            var accessed = memberTypeOf(m);
            if (!accessed.equals(memberType)) {
                throw new IllegalArgumentException(type.getName() + "." + name + ": " + m + " uses " + accessed.getName() + " but the member is " + memberType.getName());
            }
            table.put(m, new Accessor(m, kind, memberType, segment, offset, stride, length, variable));
            found++;
        }
        if (found == 0) {
            throw new IllegalArgumentException(type.getName() + " has no accessor for member '" + name + "'");
        }
    }

    private static void checkComplete(Class<?> type, Map<Method, Accessor> table) {
        var missing = new ArrayList<String>();
        for (var m : abstractMethods(type)) {
            if (!table.containsKey(m)) {
                missing.add(m.getName() + Arrays.toString(m.getParameterTypes()));
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException(type.getName() + ": the schema gives no member for " + missing);
        }
    }

    static List<Method> abstractMethods(Class<?> type) {
        var out = new ArrayList<Method>();
        for (var m : type.getMethods()) {
            if (Modifier.isAbstract(m.getModifiers()) && !m.isDefault() && !Modifier.isStatic(m.getModifiers())) {
                out.add(m);
            }
        }
        out.sort(java.util.Comparator.comparing(Method::toGenericString));
        return out;
    }

    /** The shape of an accessor method, or null if it is not one. */
    static Kind kindOf(Method m) {
        var p = m.getParameterTypes();
        boolean returns = m.getReturnType() != void.class;
        boolean struct = MappedStruct.class.isAssignableFrom(m.getReturnType()) && m.getReturnType().isInterface();
        if (p.length == 0 && returns) {
            return struct ? Kind.VIEW : isValue(m.getReturnType()) ? Kind.GET : null;
        }
        if (p.length == 1 && !returns) {
            return isValue(p[0]) ? Kind.SET : null;
        }
        if (p.length == 1 && p[0] == long.class && returns) {
            return struct ? Kind.VIEW_AT : isValue(m.getReturnType()) ? Kind.GET_AT : null;
        }
        if (p.length == 2 && p[0] == long.class && !returns) {
            return isValue(p[1]) ? Kind.SET_AT : null;
        }
        return null;
    }

    /** The member type an accessor reads or writes. */
    static Class<?> memberTypeOf(Method m) {
        return switch (kindOf(m)) {
            case GET, GET_AT, VIEW, VIEW_AT -> m.getReturnType();
            case SET -> m.getParameterTypes()[0];
            case SET_AT -> m.getParameterTypes()[1];
        };
    }

    /** The type of member {@code name} of {@code type}, from its accessors. */
    static Class<?> memberType(Class<?> type, String name) {
        for (var m : abstractMethods(type)) {
            if (m.getName().equals(name) && kindOf(m) != null) {
                return memberTypeOf(m);
            }
        }
        throw new IllegalArgumentException(type.getName() + " has no accessor for member '" + name + "'");
    }

    // ------------------------------------------------------------------ value members

    /**
     * Whether {@code c} can be a member held by value: a primitive, {@link HalfFloat}, or a TornadoVM vector
     * type of 2, 4, 8 or 16 lanes ({@code Float4}, {@code Int2}, {@code Half4}, ...). Three-lane vectors are
     * left out: their size differs between Java (12 bytes) and OpenCL/CUDA (16).
     */
    static boolean isValue(Class<?> c) {
        return (c.isPrimitive() && c != void.class) || c == HalfFloat.class || VectorMember.of(c) != null;
    }

    /** A TornadoVM vector type as a member: its lanes, each of {@code lane} type, read with {@code get(int)}. */
    record VectorMember(Class<?> type, Class<?> lane, int lanes) {
        private static final Map<String, Class<?>> LANES = Map.of("Float", float.class, "Int", int.class, "Double", double.class, "Half", HalfFloat.class);

        static VectorMember of(Class<?> c) {
            if (!c.getPackageName().equals("uk.ac.manchester.tornado.api.types.vectors")) {
                return null;
            }
            var name = c.getSimpleName();
            for (var e : LANES.entrySet()) {
                if (name.startsWith(e.getKey())) {
                    try {
                        int lanes = Integer.parseInt(name.substring(e.getKey().length()));
                        return Integer.bitCount(lanes) == 1 && lanes >= 2 && lanes <= 16 ? new VectorMember(c, e.getValue(), lanes) : null;
                    } catch (NumberFormatException notAVector) {
                        return null;
                    }
                }
            }
            return null;
        }

        long byteSize() {
            return lanes * sizeOf(lane);
        }
    }

    static long sizeOf(Class<?> c) {
        if (c == HalfFloat.class) {
            return 2;
        }
        var vector = VectorMember.of(c);
        if (vector != null) {
            return vector.byteSize();
        }
        return valueLayout(c).byteSize();
    }

    /** Members are naturally aligned: a vector to its whole size, as OpenCL and CUDA align them. */
    static long alignmentOf(Class<?> c) {
        return sizeOf(c);
    }

    /** The FFM layout of a value member. */
    static MemoryLayout memoryLayout(Class<?> c) {
        if (c == HalfFloat.class) {
            return ValueLayout.JAVA_SHORT;
        }
        var vector = VectorMember.of(c);
        if (vector != null) {
            return MemoryLayout.sequenceLayout(vector.lanes(), memoryLayout(vector.lane())).withByteAlignment(vector.byteSize());
        }
        return valueLayout(c);
    }

    /** The FFM layout of a primitive member: naturally aligned. */
    static ValueLayout valueLayout(Class<?> c) {
        if (c == boolean.class) {
            return ValueLayout.JAVA_BOOLEAN;
        } else if (c == byte.class) {
            return ValueLayout.JAVA_BYTE;
        } else if (c == short.class) {
            return ValueLayout.JAVA_SHORT;
        } else if (c == char.class) {
            return ValueLayout.JAVA_CHAR;
        } else if (c == int.class) {
            return ValueLayout.JAVA_INT;
        } else if (c == long.class) {
            return ValueLayout.JAVA_LONG;
        } else if (c == float.class) {
            return ValueLayout.JAVA_FLOAT;
        } else if (c == double.class) {
            return ValueLayout.JAVA_DOUBLE;
        }
        throw new IllegalArgumentException("not a primitive member type: " + c.getName());
    }

    /**
     * Whether the buffer's one variable-length array ends it and has one length field: then that field's
     * value is (allocation size - {@link #variableOffset()}) / ({@link #variableStride()} x {@link #variableUnit()}),
     * which kernels compute from the allocation's size instead of reading it.
     */
    public boolean lengthFromSize() {
        return variables.size() == 1 && tailSize == 0 && variables.get(0).lengthFields().size() == 1;
    }

    /** Where the first variable-length array starts (in segment 0). */
    public long variableOffset() {
        return variables.isEmpty() ? 0 : variables.get(0).offset();
    }

    /** Elements of the first variable-length array per unit of its length fields ({@code arrayLen(..).stride(k)}). */
    public long variableUnit() {
        return variables.isEmpty() ? 0 : variables.get(0).unit();
    }

    /** The bytes of one element of the first variable-length array. */
    public long variableStride() {
        return variables.isEmpty() ? 0 : variables.get(0).elementBytes();
    }

    /** The bytes of the buffer with every variable-length array empty. */
    public long fixedSize() {
        return byteSize(new long[(int) variables.stream().mapToLong(v -> v.lengthFields().size()).sum()]);
    }

    public long alignment() {
        return alignment;
    }

    @Override
    public String toString() {
        return groupLayout(new long[lengthFields().size()]).toString();
    }
}
