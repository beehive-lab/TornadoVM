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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;
import uk.ac.manchester.tornado.api.types.mapped.MappedSchemaException;
import uk.ac.manchester.tornado.api.types.mapped.MappedUnion;
import uk.ac.manchester.tornado.api.types.mapped.layout.LayoutDescriptor;
import uk.ac.manchester.tornado.api.types.mapped.layout.MemberDescriptor;
import uk.ac.manchester.tornado.api.types.mapped.layout.MemberDescriptor.Role;
import uk.ac.manchester.tornado.api.types.mapped.layout.MemberType;
import uk.ac.manchester.tornado.api.types.mapped.layout.VariableArray;

/**
 * Places a schema's declarations: members in the order given, with no padding added, so that layouts are
 * byte-identical to HAT's. A member at an offset its alignment does not divide is an error naming the
 * {@code pad(n)} to add. The members of a {@link MappedUnion} all start at its first byte.
 *
 * <p>Variable-length arrays may be anywhere among the buffer's own members (not inside structs). Members
 * after one are placed relative to where it ends (the next segment), and must not need more alignment than
 * the array's elements keep.
 */
public final class LayoutPlanner {

    /**
     * The alignment the first byte of a buffer is assumed to have: TornadoVM's array data (past its 16-byte
     * header) starts this aligned.
     */
    public static final long BASE_ALIGNMENT = 16;

    private record Shape(long size, long alignment) {
    }

    private record PendingVariable(String name, int segment, long offset, long elementBytes, long unit, List<String> lengthFields) {
    }

    private final Class<? extends MappedBuffer> root;
    private final Map<Class<?>, Map<Method, Accessor>> tables = new LinkedHashMap<>();
    private final Map<Class<?>, Shape> shapes = new LinkedHashMap<>();
    private final List<PendingVariable> variables = new ArrayList<>();
    private final List<String> atomics = new ArrayList<>();

    private LayoutPlanner(Class<? extends MappedBuffer> root) {
        this.root = root;
    }

    public static PlannedLayout plan(Class<? extends MappedBuffer> root, List<Nodes.Node> members) {
        var planner = new LayoutPlanner(root);
        var shape = planner.place(root, members, true);
        planner.tables.forEach(LayoutPlanner::checkComplete);
        return planner.finish(members, shape);
    }

    // ------------------------------------------------------------------ placement

    private Shape place(Class<?> type, List<Nodes.Node> nodes, boolean isRoot) {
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
                case Nodes.Pad p -> {
                    if (union) {
                        throw new MappedSchemaException(type.getName() + " is a union: its members all start at its first byte, so pad() has no meaning in it");
                    }
                    end = at + p.bytes();
                }
                case Nodes.Field f -> {
                    var memberType = MemberTypes.require(f.type());
                    checkAligned(type, f.name(), at, memberType.alignment(), segmentAlignment, after);
                    bind(table, type, f.name(), false, f.type(), memberType, segment, at, 0, 0, -1);
                    if (f.atomic()) {
                        atomics.add(atomicKey(type, f.name()));
                    }
                    end = at + memberType.byteSize();
                    align = Math.max(align, memberType.alignment());
                }
                case Nodes.Struct s -> {
                    var inner = place(s.type(), s.members(), false);
                    checkAligned(type, s.name(), at, inner.alignment, segmentAlignment, after);
                    bind(table, type, s.name(), false, s.type(), structType(s.type(), inner), segment, at, 0, 0, -1);
                    end = at + inner.size;
                    align = Math.max(align, inner.alignment);
                }
                case Nodes.Array a -> {
                    Class<?> elementClass;
                    MemberType elementType;
                    if (a.element() instanceof Nodes.Struct s) {
                        var inner = place(s.type(), s.members(), false);
                        if (inner.size % inner.alignment != 0) {
                            long pad = inner.alignment - inner.size % inner.alignment;
                            throw new MappedSchemaException(type.getName() + ": the elements of '" + a.name() + "' (" + s.type().getSimpleName() + ", " + inner.size
                                    + " bytes) are not a multiple of their " + inner.alignment + "-byte alignment: add pad(" + pad + ") at the end of the element");
                        }
                        elementClass = s.type();
                        elementType = structType(s.type(), inner);
                    } else {
                        elementClass = ((Nodes.Field) a.element()).type();
                        elementType = MemberTypes.require(elementClass);
                    }
                    long elementSize = elementType.byteSize();
                    checkAligned(type, a.name(), at, elementType.alignment(), segmentAlignment, after);
                    align = Math.max(align, elementType.alignment());
                    if (a.length() == Nodes.VARIABLE) {
                        if (!isRoot || union) {
                            throw new MappedSchemaException(type.getName() + ": the variable-length array '" + a.name() + "' must be a member of the buffer itself, not of a struct or union");
                        }
                        for (var field : a.lengthFields()) {
                            if (table.values().stream().noneMatch(x -> x.member().access() == MemberDescriptor.Access.GET && x.method().getName().equals(field))) {
                                throw new MappedSchemaException(type.getName() + ": length field '" + field + "' of '" + a.name() + "' must be declared before it");
                            }
                        }
                        bind(table, type, a.name(), true, elementClass, elementType, segment, at, elementSize, MemberDescriptor.VARIABLE, variables.size());
                        variables.add(new PendingVariable(a.name(), segment, at, elementSize, a.unit(), a.lengthFields()));
                        // The next segment starts after a whole number of elements: it keeps the alignment
                        // common to where the array starts and to the element size.
                        segmentAlignment = Math.min(Math.min(segmentAlignment, lowestBit(at)), lowestBit(elementSize));
                        segment++;
                        after = a.name();
                        end = 0;
                    } else {
                        bind(table, type, a.name(), true, elementClass, elementType, segment, at, elementSize, a.length(), -1);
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
        var shape = new Shape(union ? size : offset, align);
        var previous = tables.putIfAbsent(type, table);
        if (previous != null && !sameAccessors(previous, table)) {
            throw new MappedSchemaException(type.getName() + " is laid out twice, differently, in " + root.getName() + ": a struct type has one layout");
        }
        shapes.putIfAbsent(type, shape);
        return shape;
    }

    private static MemberType structType(Class<?> type, Shape shape) {
        return new MemberType.Struct(MemberTypes.descriptor(type), MappedUnion.class.isAssignableFrom(type), shape.size, shape.alignment);
    }

    /** The largest power of two dividing {@code n} (unbounded for 0). */
    private static long lowestBit(long n) {
        return n == 0 ? Long.MAX_VALUE : Long.lowestOneBit(n);
    }

    private static void checkAligned(Class<?> type, String member, long offset, long alignment, long segmentAlignment, String after) {
        if (offset % alignment != 0) {
            long pad = alignment - offset % alignment;
            throw new MappedSchemaException(type.getName() + ": member '" + member + "' needs " + alignment + "-byte alignment but would be at offset " + offset + ": add pad(" + pad + ") before it");
        }
        if (alignment > segmentAlignment && after == null) {
            throw new MappedSchemaException(type.getName() + ": member '" + member + "' needs " + alignment + "-byte alignment, but a buffer is only certain to start " + segmentAlignment
                    + "-byte aligned (TornadoVM array data follows a 16-byte header)");
        }
        if (alignment > segmentAlignment) {
            throw new MappedSchemaException(type.getName() + ": member '" + member + "' needs " + alignment + "-byte alignment, but it follows the variable-length array '" + after
                    + "', after which only " + segmentAlignment + "-byte alignment is certain: declare it before the array, or make the array's elements a multiple of " + alignment + " bytes");
        }
    }

    private static boolean sameAccessors(Map<Method, Accessor> a, Map<Method, Accessor> b) {
        if (!a.keySet().equals(b.keySet())) {
            return false;
        }
        for (var e : a.entrySet()) {
            var self = e.getValue().member();
            var other = b.get(e.getKey()).member();
            if (self.offset() != other.offset() || self.stride() != other.stride() || self.length() != other.length()) {
                return false;
            }
        }
        return true;
    }

    /** Binds every accessor of member {@code name}: its getter, setter or view, indexed or not. */
    private static void bind(Map<Method, Accessor> table, Class<?> type, String name, boolean indexed, Class<?> memberClass, MemberType memberType, int segment, long offset, long stride,
            long length, int variable) {
        int found = 0;
        for (var m : AccessorMethods.abstractMethods(type)) {
            if (!m.getName().equals(name)) {
                continue;
            }
            var access = AccessorMethods.accessOf(m);
            if (access == null || access.indexed() != indexed) {
                var shape = indexed ? "an array member: use T " + name + "(long) and void " + name + "(long, T)" : "a member: use T " + name + "() and void " + name + "(T)";
                throw new MappedSchemaException(type.getName() + "." + name + ": " + m + " does not fit " + shape);
            }
            var accessed = AccessorMethods.memberTypeOf(m);
            if (!accessed.equals(memberClass)) {
                throw new MappedSchemaException(type.getName() + "." + name + ": " + m + " uses " + accessed.getName() + " but the member is " + memberClass.getName());
            }
            var member = new MemberDescriptor(name, AccessorMethods.methodDescriptor(m), access, memberType, segment, offset, stride, length, Role.PLAIN);
            table.put(m, new Accessor(m, member, memberClass, variable));
            found++;
        }
        if (found == 0) {
            throw new MappedSchemaException(type.getName() + " has no accessor for member '" + name + "'");
        }
    }

    private static void checkComplete(Class<?> type, Map<Method, Accessor> table) {
        var missing = new ArrayList<String>();
        for (var m : AccessorMethods.abstractMethods(type)) {
            if (!table.containsKey(m)) {
                missing.add(m.getName() + Arrays.toString(m.getParameterTypes()));
            }
        }
        if (!missing.isEmpty()) {
            throw new MappedSchemaException(type.getName() + ": the schema gives no member for " + missing);
        }
    }

    // ------------------------------------------------------------------ result

    /** Marks length fields and atomics on the buffer's accessors, then builds the layout and its descriptors. */
    private PlannedLayout finish(List<Nodes.Node> members, Shape rootShape) {
        var lengthNames = variables.stream().flatMap(v -> v.lengthFields().stream()).toList();
        for (var e : tables.entrySet()) {
            var type = e.getKey();
            var marked = new LinkedHashMap<Method, Accessor>();
            e.getValue().forEach((m, a) -> {
                var role = type == root && lengthNames.contains(m.getName()) ? Role.LENGTH : atomics.contains(atomicKey(type, m.getName())) ? Role.ATOMIC : Role.PLAIN;
                marked.put(m, role == Role.PLAIN ? a : withRole(a, role));
            });
            e.setValue(marked);
        }
        var rootTable = tables.get(root);

        var planned = new ArrayList<PlannedLayout.Variable>();
        for (var v : variables) {
            var fields = v.lengthFields().stream()
                    .map(name -> rootTable.values().stream().filter(a -> a.method().getName().equals(name) && a.member().access() == MemberDescriptor.Access.GET).findFirst().orElseThrow()).toList();
            planned.add(new PlannedLayout.Variable(v.name(), v.segment(), v.offset(), v.elementBytes(), v.unit(), fields));
        }

        var descriptors = new LinkedHashMap<Class<?>, LayoutDescriptor>();
        long fixedSize = 0;
        for (var v : variables) {
            fixedSize += v.offset();
        }
        fixedSize += rootShape.size;
        for (var e : tables.entrySet()) {
            var type = e.getKey();
            var shape = shapes.get(type);
            var sorted = e.getValue().values().stream().map(Accessor::member).sorted(Comparator.comparing(MemberDescriptor::key)).toList();
            if (type == root) {
                var arrays = variables.stream().map(v -> new VariableArray(v.name(), v.offset(), v.elementBytes(), v.unit(), v.lengthFields())).toList();
                descriptors.put(type, new LayoutDescriptor(internalName(type), LayoutDescriptor.Kind.BUFFER, fixedSize, shape.alignment, sorted, arrays, rootShape.size));
            } else {
                var kind = MappedUnion.class.isAssignableFrom(type) ? LayoutDescriptor.Kind.UNION : LayoutDescriptor.Kind.STRUCT;
                descriptors.put(type, new LayoutDescriptor(internalName(type), kind, shape.size, shape.alignment, sorted, List.of(), shape.size));
            }
        }
        return new PlannedLayout(root, members, tables, descriptors, planned, rootShape.size, rootShape.alignment);
    }

    private static String atomicKey(Class<?> type, String name) {
        return type.getName() + "#" + name;
    }

    private static Accessor withRole(Accessor a, Role role) {
        var d = a.member();
        return new Accessor(a.method(), new MemberDescriptor(d.name(), d.methodDescriptor(), d.access(), d.type(), d.segment(), d.offset(), d.stride(), d.length(), role), a.type(), a.variable());
    }

    private static String internalName(Class<?> type) {
        return type.getName().replace('.', '/');
    }
}
