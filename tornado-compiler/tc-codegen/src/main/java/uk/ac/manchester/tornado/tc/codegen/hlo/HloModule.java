/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.tc.codegen.hlo;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * An XLA HLO module under construction: a graph of immutable operations on statically shaped
 * tensors. Equal operations are shared, and only what the results need is written. The module is
 * serialised as an {@code HloModuleProto}, which XLA and {@code neuronx-cc} compile, or printed as HLO text.
 */
final class HloModule {

    /**
     * One operation; {@code attributes} is its text form and {@code write} adds the same to the
     * instruction's message. A {@code while} has a {@code region} and, as its value, the tuple of its
     * operands' shapes, which only {@link #element} reads.
     */
    record Op(int id, String opcode, HloType type, long[] shape, List<Op> operands, String attributes, Consumer<Proto> write, Combiner combiner, Region region) {
        // Operations are nodes of a graph: equal means the same node.
        @Override
        public boolean equals(Object other) {
            return this == other;
        }

        @Override
        public int hashCode() {
            return id;
        }

        String shapeText() {
            return type.text() + "[" + Arrays.stream(shape).mapToObj(Long::toString).collect(Collectors.joining(",")) + "]";
        }
    }

    /** The scalar computation of a reduce or scatter. {@code second} returns its second argument (an assignment). */
    record Combiner(String opcode, HloType type) {
        static final String SECOND = "second";
    }

    /**
     * The computations of a {@code while}: from the {@code variables} (the elements of its state),
     * {@code results} are the variables of the next iteration, and {@code condition} says whether there
     * is one. Operations of the enclosing computation the region uses are variables that never change,
     * found in {@code captured} by the operation they stand for.
     */
    record Region(List<Op> variables, List<Op> results, Op condition, Map<Op, Integer> captured) {
        /** The operations that replace others inside the region, by the state element that holds them. */
        Map<Op, Integer> elements() {
            var elements = new IdentityHashMap<>(captured);
            for (int i = 0; i < variables.size(); i++) {
                elements.put(variables.get(i), i);
            }
            return elements;
        }
    }

    private final Map<String, Op> shared = new HashMap<>();
    private final HloTarget target;
    private int next = 1;

    HloModule(HloTarget target) {
        this.target = target;
    }

    int size() {
        return next;
    }

    Op op(String opcode, HloType type, long[] shape, List<Op> operands, String attributes, Consumer<Proto> write, Combiner combiner) {
        var key = opcode + " " + type + Arrays.toString(shape) + operands.stream().map(o -> "%" + o.id()).toList() + attributes + (combiner == null ? "" : combiner.toString());
        return shared.computeIfAbsent(key, k -> new Op(next++, opcode, type, shape, List.copyOf(operands), attributes, write, combiner, null));
    }

    Op op(String opcode, HloType type, long[] shape, Op... operands) {
        return op(opcode, type, shape, List.of(operands), "", p -> {
        }, null);
    }

    static long count(long[] shape) {
        return Arrays.stream(shape).reduce(1, Math::multiplyExact);
    }

    private static String set(long... values) {
        return "{" + Arrays.stream(values).mapToObj(Long::toString).collect(Collectors.joining(",")) + "}";
    }

    // ---------------------------------------------------------------- leaves

    /** Kernel parameter {@code index}: a flat array, or a scalar when {@code shape} is empty. */
    Op parameter(int index, HloType type, long... shape) {
        return op("parameter", type, shape, List.of(), "index=" + index, p -> {
        }, null);
    }

    Op constant(HloType type, long value) {
        return op("constant", type, new long[0], List.of(), type == HloType.PRED ? value != 0 ? "true" : "false" : Long.toString(value), p -> {
            var literal = new Proto().message(1, shape(type, new long[0]));
            switch (type) {
                case PRED -> literal.packed(2, value);
                case S8 -> literal.bytes(15, new byte[] { (byte) value });
                case S16 -> literal.bytes(17, little(2).putShort((short) value).array());
                case S32 -> literal.packed(4, value);
                case S64 -> literal.packed(5, value);
                default -> throw new IllegalArgumentException("integer constant of type " + type);
            }
            p.message(8, literal);
        }, null);
    }

    Op constant(HloType type, double value) {
        var text = Double.isNaN(value) ? "nan" : Double.isInfinite(value) ? value > 0 ? "inf" : "-inf" : type == HloType.F64 ? Double.toString(value) : Float.toString((float) value);
        return op("constant", type, new long[0], List.of(), text, p -> {
            var literal = new Proto().message(1, shape(type, new long[0]));
            switch (type) {
                case F16 -> literal.bytes(11, little(2).putShort(Float.floatToFloat16((float) value)).array());
                case BF16 -> literal.bytes(13, little(2).putShort((short) (Float.floatToRawIntBits((float) value) >>> 16)).array());
                case F32 -> literal.bytes(8, little(4).putFloat((float) value).array());
                case F64 -> literal.bytes(9, little(8).putDouble(value).array());
                default -> throw new IllegalArgumentException("floating-point constant of type " + type);
            }
            p.message(8, literal);
        }, null);
    }

    private static ByteBuffer little(int bytes) {
        return ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    Op iota(HloType type, long[] shape, int dimension) {
        return op("iota", type, shape, List.of(), "iota_dimension=" + dimension, p -> p.packed(14, dimension), null);
    }

    // ---------------------------------------------------------------- shape operations

    /** {@code dimensions[i]} is the result dimension operand dimension {@code i} maps to. */
    Op broadcast(Op x, long[] shape, long... dimensions) {
        return Arrays.equals(x.shape(), shape) ? x : op("broadcast", x.type(), shape, List.of(x), "dimensions=" + set(dimensions), p -> p.packed(14, dimensions), null);
    }

    Op reshape(Op x, long... shape) {
        if (Arrays.equals(x.shape(), shape)) {
            return x;
        }
        return x.opcode().equals("reshape") ? reshape(x.operands().get(0), shape) : op("reshape", x.type(), shape, x);
    }

    /** Result dimension {@code i} is operand dimension {@code permutation[i]}. */
    Op transpose(Op x, long... permutation) {
        boolean identity = true;
        var shape = new long[permutation.length];
        for (int i = 0; i < permutation.length; i++) {
            identity &= permutation[i] == i;
            shape[i] = x.shape()[(int) permutation[i]];
        }
        return identity ? x : op("transpose", x.type(), shape, List.of(x), "dimensions=" + set(permutation), p -> p.packed(14, permutation), null);
    }

    Op reverse(Op x, long... dimensions) {
        return dimensions.length == 0 ? x : op("reverse", x.type(), x.shape(), List.of(x), "dimensions=" + set(dimensions), p -> p.packed(14, dimensions), null);
    }

    Op slice(Op x, long[] start, long[] limit) {
        var shape = new long[start.length];
        var text = new ArrayList<String>();
        for (int i = 0; i < start.length; i++) {
            shape[i] = limit[i] - start[i];
            text.add("[" + start[i] + ":" + limit[i] + "]");
        }
        return Arrays.equals(shape, x.shape()) ? x : op("slice", x.type(), shape, List.of(x), "slice={" + String.join(", ", text) + "}", p -> {
            for (int i = 0; i < start.length; i++) {
                p.message(17, new Proto().varint(1, start[i]).varint(2, limit[i]).varint(3, 1));
            }
        }, null);
    }

    /** Adds {@code low} and {@code high} zeros around each dimension; negative amounts remove elements. */
    Op pad(Op x, long[] low, long[] high) {
        int rank = low.length;
        var start = new long[rank];
        var limit = new long[rank];
        var addLow = new long[rank];
        var addHigh = new long[rank];
        var shape = new long[rank];
        for (int i = 0; i < rank; i++) {
            long n = x.shape()[i];
            // A window wholly outside the operand keeps one element here and pads past it below.
            start[i] = Math.min(Math.max(0, -low[i]), n);
            limit[i] = Math.max(Math.min(n, n + high[i]), start[i]);
            shape[i] = n + low[i] + high[i];
            addLow[i] = Math.min(Math.max(low[i], 0), shape[i]);
            addHigh[i] = shape[i] - addLow[i] - (limit[i] - start[i]);
            if (limit[i] == start[i]) {
                return broadcast(zero(x.type()), shapeOf(x, low, high));
            }
        }
        var cut = slice(x, start, limit);
        if (Arrays.equals(cut.shape(), shape)) {
            return cut;
        }
        var text = new ArrayList<String>();
        for (int i = 0; i < rank; i++) {
            text.add(addLow[i] + "_" + addHigh[i]);
        }
        return op("pad", x.type(), shape, List.of(cut, zero(x.type())), "padding=" + String.join("x", text), p -> {
            var config = new Proto();
            for (int i = 0; i < rank; i++) {
                config.message(1, new Proto().varint(1, addLow[i]).varint(2, addHigh[i]).varint(3, 0));
            }
            p.message(21, config);
        }, null);
    }

    private static long[] shapeOf(Op x, long[] low, long[] high) {
        var shape = x.shape().clone();
        for (int i = 0; i < shape.length; i++) {
            shape[i] += low[i] + high[i];
        }
        return shape;
    }

    Op zero(HloType type) {
        return type.isFloat() ? constant(type, 0.0) : constant(type, 0L);
    }

    // ---------------------------------------------------------------- comparison, contraction, indexing

    Op compare(String direction, Op a, Op b) {
        return op("compare", HloType.PRED, a.shape(), List.of(a, b), "direction=" + direction, p -> p.string(63, direction), null);
    }

    Op reduce(String opcode, Op x, Op init, long... dimensions) {
        var shape = new ArrayList<Long>();
        for (int i = 0; i < x.shape().length; i++) {
            int d = i;
            if (Arrays.stream(dimensions).noneMatch(r -> r == d)) {
                shape.add(x.shape()[i]);
            }
        }
        return op("reduce", x.type(), shape.stream().mapToLong(Long::longValue).toArray(), List.of(x, init), "dimensions=" + set(dimensions), p -> p.packed(14, dimensions),
                new Combiner(opcode, x.type()));
    }

    /** The result's dimensions: the batch dimensions, what is left of {@code a}, what is left of {@code b}. */
    Op dot(Op a, Op b, long[] shape, long[] batchA, long[] batchB, long[] contractA, long[] contractB) {
        var text = "lhs_batch_dims=" + set(batchA) + ", rhs_batch_dims=" + set(batchB) + ", lhs_contracting_dims=" + set(contractA) + ", rhs_contracting_dims=" + set(contractB);
        var numbers = new Proto().packed(1, contractA).packed(2, contractB).packed(3, batchA).packed(4, batchB);
        if (!target.isComplete()) {
            return op("dot", a.type(), shape, List.of(a, b), text, p -> p.message(30, numbers), null);
        }
        // By default a TPU multiplies f32 matrices in one pass of its bf16 multipliers.
        return op("dot", a.type(), shape, List.of(a, b), text + ", operand_precision={highest,highest}", p -> p.message(30, numbers).message(51, new Proto().packed(1, 2, 2)), null);
    }

    /** {@code array[indices[i...]]} for a flat array; the result has the shape of {@code indices}. */
    Op gather(Op array, Op indices) {
        int rank = indices.shape().length;
        return op("gather", array.type(), indices.shape(), List.of(array, indices),
                "offset_dims={}, collapsed_slice_dims={0}, start_index_map={0}, index_vector_dim=" + rank + ", slice_sizes={1}", //
                p -> p.message(33, new Proto().packed(2, 0).packed(3, 0).varint(4, rank)).packed(34, 1), null);
    }

    /** A flat array with {@code updates[i...]} combined into element {@code indices[i...]}. */
    Op scatter(Op array, Op indices, Op updates, String combiner) {
        int rank = indices.shape().length;
        return op("scatter", array.type(), array.shape(), List.of(array, indices, updates),
                "update_window_dims={}, inserted_window_dims={0}, scatter_dims_to_operand_dims={0}, index_vector_dim=" + rank, //
                p -> p.message(48, new Proto().packed(2, 0).packed(3, 0).varint(4, rank)), new Combiner(combiner, array.type()));
    }

    Op concatenate(int dimension, List<Op> parts) {
        var shape = parts.get(0).shape().clone();
        shape[dimension] = parts.stream().mapToLong(p -> p.shape()[dimension]).sum();
        return op("concatenate", parts.get(0).type(), shape, parts, "dimensions={" + dimension + "}", p -> p.packed(14, dimension), null);
    }

    Op concatenate(Op a, Op b) {
        return op("concatenate", a.type(), new long[] { a.shape()[0] + b.shape()[0] }, List.of(a, b), "dimensions={0}", p -> p.packed(14, 0), null);
    }

    // ---------------------------------------------------------------- loops

    /** An element of a loop's state inside its region, to be given to {@link #loop}. */
    Op variable(HloType type, long[] shape) {
        return new Op(next++, "variable", type, shape, List.of(), "", p -> {
        }, null, null);
    }

    /** The final values of {@code variables}, which start as {@code initial}. */
    List<Op> loop(List<Op> variables, List<Op> initial, List<Op> results, Op condition) {
        var inside = new IdentityHashMap<Op, Boolean>();
        variables.forEach(v -> inside.put(v, true));
        var roots = new ArrayList<>(results);
        roots.add(condition);
        for (var op : needed(roots)) {
            // Operands come first, so theirs are known.
            inside.putIfAbsent(op, op.operands().stream().anyMatch(inside::get));
        }
        var captured = new IdentityHashMap<Op, Integer>();
        var operands = new ArrayList<>(initial);
        var visited = new IdentityHashMap<Op, Boolean>();
        var work = new java.util.ArrayDeque<>(roots);
        while (!work.isEmpty()) {
            var op = work.pop();
            if (visited.put(op, true) != null) {
                continue;
            }
            if (inside.get(op)) {
                work.addAll(op.operands());
            } else if (!isCheap(op)) {
                captured.put(op, operands.size());
                operands.add(op);
            }
        }
        var loop = new Op(next++, "while", HloType.PRED, new long[0], List.copyOf(operands), "", p -> {
        }, null, new Region(List.copyOf(variables), List.copyOf(results), condition, captured));
        var values = new ArrayList<Op>();
        for (int i = 0; i < variables.size(); i++) {
            values.add(element(loop, i));
        }
        return values;
    }

    /** Computed again inside a loop rather than carried through it. */
    private static boolean isCheap(Op op) {
        return op.opcode().equals("constant") || op.opcode().equals("iota") || op.opcode().equals("broadcast") && isCheap(op.operands().get(0));
    }

    private Op element(Op tuple, int index) {
        var element = tuple.operands().get(index);
        return op("get-tuple-element", element.type(), element.shape(), List.of(tuple), "index=" + index, p -> p.varint(13, index), null);
    }

    // ---------------------------------------------------------------- output

    private static Proto shape(HloType type, long[] shape) {
        var layout = new long[shape.length];
        for (int i = 0; i < shape.length; i++) {
            layout[i] = shape.length - 1 - i;
        }
        // The dynamic flags must be present, one per dimension.
        return new Proto().varint(2, type.number).packed(3, shape).message(5, new Proto().packed(1, layout)).packed(6, new long[shape.length]);
    }

    private static Proto shape(List<Op> elements) {
        var tuple = new Proto().varint(2, 13);
        elements.forEach(e -> tuple.message(4, shape(e.type(), e.shape())));
        return tuple;
    }

    private static String shapeText(List<Op> elements) {
        return "(" + elements.stream().map(Op::shapeText).collect(Collectors.joining(", ")) + ")";
    }

    /** A module with its parameters numbered in the order of {@code parameters}. */
    record Output(byte[] proto, String text) {
    }

    /** The operations {@code results} need, operands first; those inside a loop are not followed. */
    static List<Op> needed(List<Op> results) {
        return needed(results, Map.of());
    }

    /** As above, stopping at the operations {@code given} holds. */
    private static List<Op> needed(List<Op> results, Map<Op, Integer> given) {
        var order = new ArrayList<Op>();
        var state = new IdentityHashMap<Op, Boolean>();
        var work = new java.util.ArrayDeque<Op>();
        for (var root : results) {
            work.push(root);
            while (!work.isEmpty()) {
                var op = work.peek();
                if (given.containsKey(op)) {
                    work.pop();
                } else if (!state.containsKey(op)) {
                    state.put(op, false);
                    op.operands().forEach(o -> {
                        if (!state.containsKey(o)) {
                            work.push(o);
                        }
                    });
                } else {
                    work.pop();
                    if (!state.put(op, true)) {
                        order.add(op);
                    }
                }
            }
        }
        return order;
    }

    /** The module computing the tuple of {@code results} from {@code parameters}. */
    Output write(String name, List<Op> parameters, List<Op> results) {
        return new Writer().module(name, parameters, results);
    }

    /** Writes computations, those another one calls before it, with every instruction numbered. */
    private static final class Writer {
        private final Proto module = new Proto();
        private final StringBuilder text = new StringBuilder();
        private final Map<Combiner, Integer> combiners = new HashMap<>();
        private int computations;
        private int instructions;

        /** A computation being written: its instructions, and the number each operation has in it. */
        private final class Computation {
            final Proto proto = new Proto();
            final StringBuilder lines = new StringBuilder();
            final Map<Op, String> names = new IdentityHashMap<>();
            final Map<Op, Integer> ids = new IdentityHashMap<>();
            int root;

            /** Adds an instruction; {@code operands} and {@code attributes} are its text, {@code rest} its message after opcode and shape. */
            String add(String opcode, String shapeText, Proto shape, String operands, String attributes, boolean isRoot, Consumer<Proto> rest) {
                int id = ++instructions;
                var name = opcode + "." + id;
                var message = new Proto().string(1, name).string(2, opcode).message(3, shape).varint(35, id);
                rest.accept(message);
                proto.message(2, message);
                lines.append(isRoot ? "  ROOT %" : "  %").append(name).append(" = ").append(shapeText).append(' ').append(opcode).append('(').append(operands).append(')')
                        .append(attributes.isEmpty() ? "" : ", " + attributes).append('\n');
                root = id;
                return name;
            }

            void name(Op op, String name) {
                names.put(op, "%" + name);
                ids.put(op, instructions);
            }

            void add(Op op, boolean isRoot) {
                var attributes = new ArrayList<String>();
                boolean constant = op.opcode().equals("constant");
                if (!constant && !op.attributes().isEmpty()) {
                    attributes.add(op.attributes());
                }
                long[] called = {};
                if (op.combiner() != null) {
                    called = new long[] { combiner(op.combiner()) };
                    attributes.add("to_apply=%computation." + called[0]);
                } else if (op.region() != null) {
                    var region = op.region();
                    // The body, then the condition.
                    called = new long[] { region(op, true), region(op, false) };
                    attributes.add("condition=%computation." + called[1] + ", body=%computation." + called[0]);
                }
                var calls = called;
                name(op, add(op.opcode(), op.region() == null ? op.shapeText() : shapeText(op.operands()), op.region() == null ? shape(op.type(), op.shape()) : shape(op.operands()),
                        constant ? op.attributes() : operands(op.region() == null ? op.operands() : List.of(op)), String.join(", ", attributes), isRoot, p -> {
                            p.packed(36, op.region() == null ? numbers(op.operands()) : numbers(List.of(op)));
                            op.write().accept(p);
                            p.packed(38, calls);
                        }));
            }

            void addTuple(List<Op> elements) {
                add("tuple", shapeText(elements), shape(elements), operands(elements), "", true, p -> p.packed(36, numbers(elements)));
            }

            String operands(List<Op> operands) {
                return operands.stream().map(names::get).collect(Collectors.joining(", "));
            }

            long[] numbers(List<Op> operands) {
                return operands.stream().mapToLong(ids::get).toArray();
            }

            /** Every operation {@code results} need that is not {@code given} already. */
            void addAll(List<Op> results, Map<Op, Integer> given, Op scalarRoot) {
                for (var op : needed(results, given)) {
                    if (names.containsKey(op)) {
                        continue;
                    }
                    if (op.region() != null) {
                        // The operand of a while is one tuple.
                        name(op, add("tuple", shapeText(op.operands()), shape(op.operands()), operands(op.operands()), "", false, p -> p.packed(36, numbers(op.operands()))));
                    }
                    add(op, op == scalarRoot);
                }
            }

            int finish(boolean entry, Proto signature) {
                int id = ++computations;
                proto.string(1, "computation." + id).message(4, signature).varint(5, id).varint(6, root);
                module.message(3, proto);
                text.append(entry ? "ENTRY " : "").append("%computation.").append(id).append(" {\n").append(lines).append("}\n\n");
                return id;
            }
        }

        private long combiner(Combiner kind) {
            var known = combiners.get(kind);
            if (known != null) {
                return known;
            }
            var c = new Computation();
            var scalar = shape(kind.type(), new long[0]);
            var scalarText = kind.type().text() + "[]";
            var names = new String[2];
            var ids = new long[2];
            boolean second = kind.opcode().equals(Combiner.SECOND);
            for (int i = 0; i < 2; i++) {
                int number = i;
                names[i] = "%" + c.add("parameter", scalarText, scalar, Integer.toString(i), "", second && i == 1, p -> p.varint(9, number));
                ids[i] = instructions;
            }
            if (!second) {
                c.add(kind.opcode(), scalarText, scalar, names[0] + ", " + names[1], "", true, p -> p.packed(36, ids));
            }
            int id = c.finish(false, new Proto().message(1, scalar).message(1, scalar).message(2, scalar).string(3, "p0").string(3, "p1"));
            combiners.put(kind, id);
            return id;
        }

        /** The body of a loop, from its state to the next one, or its condition. */
        private long region(Op loop, boolean body) {
            var region = loop.region();
            var state = loop.operands();
            var c = new Computation();
            c.add("parameter", shapeText(state), shape(state), "0", "", false, p -> p.varint(9, 0));
            int parameter = instructions;
            var given = region.elements();
            var roots = body ? new ArrayList<>(region.results()) : List.of(region.condition());
            // The elements in their order, for output that does not depend on hashing.
            var elements = new Op[state.size()];
            given.forEach((op, i) -> elements[i] = op);
            for (int i = 0; i < elements.length; i++) {
                int index = i;
                var op = elements[i];
                c.name(op, c.add("get-tuple-element", op.shapeText(), shape(op.type(), op.shape()), "%parameter." + parameter, "index=" + i, !body && op == region.condition(),
                        p -> p.varint(13, index).packed(36, parameter)));
                if (!body && op == region.condition()) {
                    // The root of a computation need not be its last instruction, but nothing follows it here.
                    break;
                }
            }
            if (body || !given.containsKey(region.condition())) {
                c.addAll(roots, given, body ? null : region.condition());
            }
            if (body) {
                var next = new ArrayList<>(region.results());
                for (int i = next.size(); i < elements.length; i++) {
                    next.add(elements[i]);
                }
                c.addTuple(next);
            }
            return c.finish(false, new Proto().message(1, shape(state)).message(2, body ? shape(state) : shape(HloType.PRED, new long[0])).string(3, "state"));
        }

        Output module(String name, List<Op> parameters, List<Op> results) {
            var main = new Computation();
            var given = new IdentityHashMap<Op, Integer>();
            var signature = new Proto();
            for (int i = 0; i < parameters.size(); i++) {
                int number = i;
                var op = parameters.get(i);
                main.name(op, main.add("parameter", op.shapeText(), shape(op.type(), op.shape()), Integer.toString(i), "", false, p -> p.varint(9, number)));
                given.put(op, i);
                signature.message(1, shape(op.type(), op.shape())).string(3, "p" + i);
            }
            main.addAll(results, given, null);
            main.addTuple(results);
            signature.message(2, shape(results));
            int entry = main.finish(true, signature);
            module.string(1, name).string(2, "computation." + entry).message(4, signature).varint(5, 1).varint(6, entry);
            return new Output(module.bytes(), "HloModule " + name + "\n\n" + text);
        }
    }
}
