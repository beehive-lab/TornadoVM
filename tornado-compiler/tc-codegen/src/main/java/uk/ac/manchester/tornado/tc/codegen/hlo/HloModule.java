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
 * serialised as an {@code HloModuleProto}, which {@code neuronx-cc} and XLA read, or printed as text.
 */
final class HloModule {

    /** One operation; {@code attributes} is its text form and {@code write} adds the same to the instruction's message. */
    record Op(int id, String opcode, HloType type, long[] shape, List<Op> operands, String attributes, Consumer<Proto> write, Combiner combiner) {
        String shapeText() {
            return type.text() + "[" + Arrays.stream(shape).mapToObj(Long::toString).collect(Collectors.joining(",")) + "]";
        }
    }

    /** The scalar computation of a reduce or scatter. {@code second} returns its second argument (an assignment). */
    record Combiner(String opcode, HloType type) {
        static final String SECOND = "second";
    }

    private final Map<String, Op> shared = new HashMap<>();
    private int next = 1;

    int size() {
        return next;
    }

    Op op(String opcode, HloType type, long[] shape, List<Op> operands, String attributes, Consumer<Proto> write, Combiner combiner) {
        var key = opcode + " " + type + Arrays.toString(shape) + operands.stream().map(o -> "%" + o.id()).toList() + attributes + (combiner == null ? "" : combiner.toString());
        return shared.computeIfAbsent(key, k -> new Op(next++, opcode, type, shape, List.copyOf(operands), attributes, write, combiner));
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
        var text = type == HloType.F64 ? Double.toHexString(value) : Float.toHexString((float) value);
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
        return op("dot", a.type(), shape, List.of(a, b), text, p -> p.message(30, new Proto().packed(1, contractA).packed(2, contractB).packed(3, batchA).packed(4, batchB)), null);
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

    Op concatenate(Op a, Op b) {
        return op("concatenate", a.type(), new long[] { a.shape()[0] + b.shape()[0] }, List.of(a, b), "dimensions={0}", p -> p.packed(14, 0), null);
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

    /** A module with its parameters numbered in the order of {@code parameters}. */
    record Output(byte[] proto, String text) {
    }

    /** The operations {@code results} need, operands first. */
    static List<Op> needed(List<Op> results) {
        var order = new ArrayList<Op>();
        var state = new IdentityHashMap<Op, Boolean>();
        var work = new java.util.ArrayDeque<Op>();
        for (var root : results) {
            work.push(root);
            while (!work.isEmpty()) {
                var op = work.peek();
                if (!state.containsKey(op)) {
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
        var body = new ArrayList<>(needed(results));
        body.removeAll(parameters);
        body.addAll(0, parameters);
        var combiners = new java.util.LinkedHashMap<Combiner, Integer>();
        body.stream().filter(o -> o.combiner() != null).forEach(o -> combiners.computeIfAbsent(o.combiner(), c -> combiners.size() + 2));
        int entry = 1;
        int id = next + 1;
        var module = new Proto().string(1, name).string(2, "main");
        var text = new StringBuilder("HloModule ").append(name).append("\n\n");

        for (var c : combiners.entrySet()) {
            var kind = c.getKey();
            int first = id;
            id += 3;
            var scalar = new long[0];
            var computation = new Proto().string(1, "combine." + c.getValue());
            for (int i = 0; i < 2; i++) {
                computation.message(2, new Proto().string(1, "p" + i + "." + (first + i)).string(2, "parameter").message(3, shape(kind.type(), scalar)).varint(9, i).varint(35, first + i));
            }
            boolean second = kind.opcode().equals(Combiner.SECOND);
            if (!second) {
                computation.message(2, new Proto().string(1, "r." + (first + 2)).string(2, kind.opcode()).message(3, shape(kind.type(), scalar)).varint(35, first + 2).packed(36, first, first + 1));
            }
            computation.message(4, new Proto().message(1, shape(kind.type(), scalar)).message(1, shape(kind.type(), scalar)).message(2, shape(kind.type(), scalar)).string(3, "p0").string(3, "p1"));
            computation.varint(5, c.getValue()).varint(6, second ? first + 1 : first + 2);
            module.message(3, computation);
            text.append("%combine.").append(c.getValue()).append(" = ").append(kind.opcode()).append(' ').append(kind.type().text()).append('\n');
        }

        text.append("\nENTRY %main {\n");
        var main = new Proto().string(1, "main");
        for (var op : body) {
            int number = parameters.indexOf(op);
            var message = new Proto().string(1, op.opcode() + "." + op.id()).string(2, op.opcode()).message(3, shape(op.type(), op.shape())).varint(35, op.id())
                    .packed(36, op.operands().stream().mapToLong(Op::id).toArray());
            if (number >= 0) {
                message.varint(9, number);
            }
            op.write().accept(message);
            if (op.combiner() != null) {
                message.packed(38, combiners.get(op.combiner()));
            }
            main.message(2, message);
            var operands = op.operands().stream().map(o -> "%" + o.opcode() + "." + o.id()).collect(Collectors.joining(", "));
            boolean leaf = op.opcode().equals("constant");
            text.append("  %").append(op.opcode()).append('.').append(op.id()).append(" = ").append(op.shapeText()).append(' ').append(op.opcode()).append('(')
                    .append(number >= 0 ? Integer.toString(number) : leaf ? op.attributes() : operands).append(')');
            if (number < 0 && !leaf && !op.attributes().isEmpty()) {
                text.append(", ").append(op.attributes());
            }
            if (op.combiner() != null) {
                text.append(", to_apply=%combine.").append(combiners.get(op.combiner()));
            }
            text.append('\n');
        }
        var tuple = new Proto().varint(2, 13);
        results.forEach(r -> tuple.message(4, shape(r.type(), r.shape())));
        main.message(2, new Proto().string(1, "tuple." + id).string(2, "tuple").message(3, tuple).varint(35, id).packed(36, results.stream().mapToLong(Op::id).toArray()));
        text.append("  ROOT %tuple.").append(id).append(" = tuple(").append(results.stream().map(o -> "%" + o.opcode() + "." + o.id()).collect(Collectors.joining(", "))).append(")\n}\n");
        var signature = new Proto();
        parameters.forEach(p -> signature.message(1, shape(p.type(), p.shape())));
        signature.message(2, tuple);
        for (int i = 0; i < parameters.size(); i++) {
            signature.string(3, "p" + i);
        }
        main.message(4, signature).varint(5, entry).varint(6, id);
        module.message(3, main).message(4, signature).varint(5, 1).varint(6, entry);
        return new Output(module.bytes(), text.toString());
    }
}
