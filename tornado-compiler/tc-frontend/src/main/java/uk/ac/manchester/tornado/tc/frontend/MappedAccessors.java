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
package uk.ac.manchester.tornado.tc.frontend;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import uk.ac.manchester.tornado.tc.ir.Diagnostic;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Immediates;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IrBuilder;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Opcode.BinaryOp;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;

/**
 * Accessors of interface-mapped types ({@link MappedType}) in kernels, in two steps.
 *
 * <p>While translating, a kernel parameter of a buffer type becomes the byte array holding it, read through
 * a {@code tornado.mapped.view} of it; each accessor call becomes a {@code tornado.mapped.access} on its
 * receiver with the member's offset and stride as immediates (a struct getter yields another view).
 * Receivers are values like any other, so they can live in local variables and cross loops.
 *
 * <p>Once SSA is complete ({@link #lower}), every view is resolved to its byte array and byte offset,
 * and each access becomes an array load or store at {@code offset + index * stride}. No object is left:
 * a view that is still used (stored, returned, passed to a call, or merged with another view) is
 * TC-E1019.
 */
final class MappedAccessors {

    static final String VIEW = "tornado.mapped.view";
    static final String ACCESS = "tornado.mapped.access";

    private MappedAccessors() {
    }

    static Type viewType(String internalName) {
        return new Type.ObjectType(internalName.replace('/', '.'));
    }

    /** The view of a whole buffer held in {@code bytes} (a kernel parameter). */
    static Inst root(IrBuilder b, Value bytes, String internalName) {
        return b.intrinsic(VIEW, viewType(internalName), List.of(bytes));
    }

    /**
     * An accessor call: {@code args} are the receiver, then the index of an indexed accessor, then the
     * value of a setter. A getter's result has the member's memory type (sub-int types keep their width).
     */
    static Inst access(IrBuilder b, MappedType.Accessor a, List<Value> args) {
        var type = switch (a.kind()) {
            case GET, GET_AT, LENGTH -> Bindings.elementType(a.element());
            case SET, SET_AT -> Type.VOID;
            case VIEW, VIEW_AT -> viewType(a.element().substring(1, a.element().length() - 1));
        };
        var immediates = Immediates.of("kind", a.kind().name(), "segment", (long) a.segment(), "offset", a.offset(), "stride", a.stride());
        return b.intrinsic(ACCESS, immediates, type, args);
    }

    private static boolean is(Value v, String intrinsic) {
        return v instanceof Inst i && i.opcode() instanceof Opcode.Intrinsic(var name) && name.equals(intrinsic);
    }

    /**
     * Where a view points: the byte array and the byte offset, kept as its index-dependent part (null for
     * none) and its constant part, so every access adds one constant last ({@code j*28 + 8}, as a
     * hand-flattened kernel's {@code c + 2} becomes).
     */
    private record Place(Value bytes, Value dynamic, long constant) {
        /** The offset as one value, computed before {@code b}'s position. */
        Value offset(IrBuilder b) {
            if (dynamic == null) {
                return b.constInt(Type.I64, constant);
            }
            return constant == 0 ? dynamic : b.binary(BinaryOp.ADD, dynamic, b.constInt(Type.I64, constant));
        }
    }

    /**
     * Lowers every mapped access of {@code function}; the problems found, if any. {@code types} gives the
     * mapped types by internal name (for where the segments of a buffer start).
     */
    static List<Diagnostic> lower(Function function, java.util.function.Function<String, Optional<MappedType>> types) {
        var all = function.blocks().stream().flatMap(blk -> blk.insts().stream()).toList();
        if (all.stream().noneMatch(i -> is(i, VIEW) || is(i, ACCESS))) {
            return List.of();
        }
        var places = new IdentityHashMap<Value, Place>();
        var segments = new Segments(types);
        var problems = new ArrayList<Diagnostic>();
        for (var inst : all) {
            if (!is(inst, ACCESS) || places.containsKey(inst)) {
                continue;
            }
            var kind = MappedType.Kind.valueOf(inst.immediates().requireString("kind"));
            if (kind == MappedType.Kind.LENGTH) {
                lowerLength(inst);
                continue;
            }
            var at = address(inst, places, segments);
            if (at.isEmpty()) {
                problems.add(new Diagnostic("TC-E1019", "the receiver of a mapped accessor must be a kernel parameter or a struct reached from one; a view that merges two views (a conditional or a loop-carried variable) is not supported",
                        "", inst.loc()));
                continue;
            }
            if (kind == MappedType.Kind.VIEW || kind == MappedType.Kind.VIEW_AT) {
                continue; // recorded in places by address()
            }
            var b = new IrBuilder(inst.block().orElseThrow()).before(inst).at(inst.loc());
            var address = at.get().offset(b);
            if (kind == MappedType.Kind.GET || kind == MappedType.Kind.GET_AT) {
                var loaded = b.arrayLoad(at.get().bytes(), address, inst.type());
                inst.replaceAllUsesWith(loaded);
            } else {
                b.arrayStore(at.get().bytes(), address, inst.operand(inst.operandCount() - 1));
            }
            inst.erase();
        }
        // Views: every accessor has been lowered, so a view still used once the unused ones are gone
        // (a view's users can be other views, hence the fixpoint) has escaped.
        var views = new ArrayList<Inst>(all.stream().filter(i -> (is(i, VIEW) || is(i, ACCESS)) && i.block().isPresent()).toList());
        boolean changed = true;
        while (changed) {
            changed = views.removeIf(i -> {
                if (i.hasUses()) {
                    return false;
                }
                i.erase();
                return true;
            });
        }
        for (var inst : views) {
            problems.add(new Diagnostic("TC-E1019", "a view of mapped type " + ((Type.ObjectType) inst.type()).className()
                    + " can only be the receiver of its accessors: it is stored, returned, passed to a call or merged with another view", "", inst.loc()));
        }
        return problems;
    }

    /** {@code (bytes - offset) / stride} of the buffer's byte array, at the length field's type. */
    private static void lowerLength(Inst inst) {
        var b = new IrBuilder(inst.block().orElseThrow()).before(inst).at(inst.loc());
        var root = inst.operand(0);
        if (!is(root, VIEW)) {
            throw new IllegalStateException("a length getter on " + root); // only buffers have length fields
        }
        var bytes = ((Inst) root).operand(0);
        var size = b.arrayLength(bytes, Type.I64);
        var array = b.binary(BinaryOp.SUB, size, b.constInt(Type.I64, inst.immediates().integer("offset").orElseThrow()));
        Value count = b.binary(BinaryOp.DIV, array, b.constInt(Type.I64, inst.immediates().integer("stride").orElseThrow()));
        if (!inst.type().equals(Type.I64)) {
            count = b.convert(uk.ac.manchester.tornado.tc.ir.Opcode.ConvertOp.TRUNC, count, inst.type());
        }
        inst.replaceAllUsesWith(count);
        inst.erase();
    }

    /** The place of view {@code v}: a buffer's root view, or a struct view (lowered on first use). */
    private static Optional<Place> place(Value v, Map<Value, Place> places, Segments segments) {
        if (is(v, VIEW)) {
            return Optional.of(new Place(((Inst) v).operand(0), null, 0));
        }
        if (places.containsKey(v)) {
            return Optional.of(places.get(v));
        }
        if (is(v, ACCESS)) {
            return address((Inst) v, places, segments);
        }
        return Optional.empty();
    }

    /**
     * The byte array and byte offset access {@code inst} reaches: its receiver's place plus the member's
     * offset and, for an indexed accessor, index x stride (computed just before {@code inst}). A view
     * access's result is that place, recorded in {@code places}.
     */
    private static Optional<Place> address(Inst inst, Map<Value, Place> places, Segments segments) {
        var receiver = place(inst.operand(0), places, segments);
        if (receiver.isEmpty()) {
            return Optional.empty();
        }
        var b = new IrBuilder(inst.block().orElseThrow()).before(inst).at(inst.loc());
        var kind = MappedType.Kind.valueOf(inst.immediates().requireString("kind"));
        int segment = inst.immediates().integer("segment").orElse(0L).intValue();
        long offset = inst.immediates().integer("offset").orElseThrow();
        long stride = inst.immediates().integer("stride").orElseThrow();
        var dynamic = receiver.get().dynamic();
        if (segment > 0) {
            // A member after a variable-length array: only the buffer's own accessors have one, on its root view.
            var start = segments.start((Inst) inst.operand(0), segment);
            dynamic = dynamic == null ? start : b.binary(BinaryOp.ADD, dynamic, start);
        }
        if (kind == MappedType.Kind.GET_AT || kind == MappedType.Kind.SET_AT || kind == MappedType.Kind.VIEW_AT) {
            var index = inst.operand(1);
            var scaled = stride == 1 ? index : b.binary(BinaryOp.MUL, index, b.constInt(Type.I64, stride));
            dynamic = dynamic == null ? scaled : b.binary(BinaryOp.ADD, dynamic, scaled);
        }
        var place = new Place(receiver.get().bytes(), dynamic, receiver.get().constant() + offset);
        if (kind == MappedType.Kind.VIEW || kind == MappedType.Kind.VIEW_AT) {
            places.put(inst, place);
        }
        return Optional.of(place);
    }

    /**
     * Where each segment of a buffer starts, computed once per buffer, where its root view is (the kernel's
     * entry): segment {@code j + 1} starts at segment {@code j}'s start + the {@code j}-th variable-length
     * array's offset + its element count x element size, the count read from its length fields. Starts
     * no access uses are not computed.
     */
    private static final class Segments {
        private final java.util.function.Function<String, Optional<MappedType>> types;
        private final Map<Inst, Value[]> starts = new IdentityHashMap<>();

        Segments(java.util.function.Function<String, Optional<MappedType>> types) {
            this.types = types;
        }

        /** The start of segment {@code segment} (> 0) of the buffer viewed by {@code root}. */
        Value start(Inst root, int segment) {
            if (!is(root, VIEW)) {
                throw new IllegalStateException("a member after a variable-length array is reached through " + root);
            }
            var type = types.apply(((Type.ObjectType) root.type()).className().replace('.', '/')).orElseThrow();
            var known = starts.computeIfAbsent(root, r -> new Value[type.variables().size() + 1]);
            if (known[segment] != null) {
                return known[segment];
            }
            var bytes = root.operand(0);
            var array = type.variables().get(segment - 1);
            // Before the root view, which stays until every access is lowered: the byte array (a parameter)
            // is defined there, and everything inserted there runs in the order it is created.
            var b = new IrBuilder(root.block().orElseThrow()).before(root).at(root.loc());
            Value count = null;
            for (var field : array.lengthFields()) {
                var at = field.segment() == 0 ? b.constInt(Type.I64, field.offset()) : b.binary(BinaryOp.ADD, start(root, field.segment()), b.constInt(Type.I64, field.offset()));
                Value n = b.arrayLoad(bytes, at, Bindings.elementType(field.element()));
                if (!n.type().equals(Type.I64)) {
                    n = b.convert(uk.ac.manchester.tornado.tc.ir.Opcode.ConvertOp.SEXT, n, Type.I64);
                }
                count = count == null ? n : b.binary(BinaryOp.MUL, count, n);
            }
            long perUnit = array.unit() * array.elementBytes();
            Value size = perUnit == 1 ? count : b.binary(BinaryOp.MUL, count, b.constInt(Type.I64, perUnit));
            Value previous = segment == 1 ? null : start(root, segment - 1);
            Value begin = previous == null ? b.constInt(Type.I64, array.offset()) : b.binary(BinaryOp.ADD, previous, b.constInt(Type.I64, array.offset()));
            var start = b.binary(BinaryOp.ADD, begin, size);
            known[segment] = start;
            return start;
        }
    }
}
