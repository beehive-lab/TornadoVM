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

import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import uk.ac.manchester.tornado.tc.codegen.hlo.Affine.Axis;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloEmitter.Pointer;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloEmitter.Reduction;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloEmitter.UnsupportedException;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloModule.Op;
import uk.ac.manchester.tornado.tc.ir.Opcode.BinaryOp;
import uk.ac.manchester.tornado.tc.ir.Opcode.ConvertOp;
import uk.ac.manchester.tornado.tc.ir.Opcode.IntPredicate;

/**
 * Operations in which work-items see each other's values: warp operations, atomics and matrix fragments.
 * A warp is 32 consecutive work-items of a group, by their linear local index.
 */
final class GroupOperations {

    private static final int LANES = 32;

    /** Rows and columns of a matrix fragment, and the accumulator elements a lane holds. */
    private static final int TILE = 16;
    private static final int ELEMENTS = TILE * TILE / LANES;

    /** Pairs of work-items an atomic operation that returns a value may compare. */
    private static final long MAX_PAIRS = 1L << 26;

    /** A fragment's accumulator: each lane's elements, along {@link #element}. */
    record Accumulator(Tensor elements) {
    }

    /** A fragment's operand A (rows of the lane) or B (columns of the lane's elements), along both halves of k. */
    private record Operand(Tensor elements) {
    }

    private final HloEmitter emitter;
    private final HloModule hlo;
    /** The lane's accumulator elements, and k as eight pairs. */
    private Axis element;
    private Axis pair;
    private Axis half;

    GroupOperations(HloEmitter emitter) {
        this.emitter = emitter;
        this.hlo = emitter.hlo;
    }

    // ---------------------------------------------------------------- one value per work-item, as a flat array

    /** The position of a work-item in {@link #flat}: groups outermost. */
    private Affine position() {
        return emitter.linear(false).times(emitter.groupItems()).plus(emitter.linear(true));
    }

    private long items() {
        return emitter.groupCount() * emitter.groupItems();
    }

    /** {@code x} of every work-item, in the order of {@link #position}. */
    private Op flat(Tensor x) {
        var layout = position().layout().orElseThrow();
        var axes = List.copyOf(position().terms().keySet());
        return emitter.place(emitter.expand(x, axes), axes, layout, items());
    }

    /** The work-item's own element of an array in the order of {@link #position}. */
    private Tensor own(Op flat) {
        return emitter.read(flat, emitter.affine(HloType.S32, position()));
    }

    private Tensor integer(long value) {
        return emitter.constant(HloType.S32, value);
    }

    private Op all(HloType type, long value, long... shape) {
        return hlo.broadcast(hlo.constant(type, value), shape);
    }

    // ---------------------------------------------------------------- warps

    private long warpsPerGroup() {
        return Math.ceilDiv(emitter.groupItems(), LANES);
    }

    private long warps() {
        return emitter.groupCount() * warpsPerGroup();
    }

    /** {@code x} as one row per warp; lanes a short last warp does not have are 0. */
    private Op rows(Tensor x) {
        long groups = emitter.groupCount();
        long items = emitter.groupItems();
        var padded = hlo.pad(hlo.reshape(flat(x), groups, items), new long[2], new long[] { 0, warpsPerGroup() * LANES - items });
        return hlo.reshape(padded, warps(), LANES);
    }

    /** One value per warp, given to all its lanes. */
    private Tensor spread(Op perWarp) {
        long groups = emitter.groupCount();
        long items = emitter.groupItems();
        var lanes = hlo.reshape(hlo.broadcast(perWarp, new long[] { warps(), LANES }, 0), groups, warpsPerGroup() * LANES);
        return own(hlo.reshape(hlo.slice(lanes, new long[2], new long[] { groups, items }), items()));
    }

    private Tensor lane() {
        return emitter.integer(BinaryOp.REM, emitter.affine(HloType.S32, emitter.linear(true)), integer(LANES));
    }

    /** Lane 0 of the work-item's warp, in the rows of all warps one after the other. */
    private Tensor firstLane() {
        var slot = emitter.linear(false).times(warpsPerGroup() * LANES).plus(emitter.linear(true));
        return emitter.integer(BinaryOp.SUB, emitter.affine(HloType.S32, slot), lane());
    }

    Object warp(String name, HloType type, List<Tensor> operands, Mask mask) {
        emitter.sequential();
        var x = operands.get(0);
        var active = mask.isAll() ? null : emitter.tensor(mask);
        return switch (name) {
            case "sum" -> {
                var each = active == null ? x : emitter.select(active, x, emitter.constant(type, 0.0));
                yield spread(hlo.reduce("add", rows(each), hlo.zero(type), 1));
            }
            case "any" -> emitter.convert(ConvertOp.ZEXT, any(condition(x), active), type);
            case "all" -> emitter.convert(ConvertOp.ZEXT, emitter.not(any(emitter.not(condition(x)), active)), type);
            case "ballot" -> {
                var bit = emitter.integer(BinaryOp.SHL, integer(1), lane());
                var set = active == null ? condition(x) : emitter.select(active, condition(x), emitter.constant(HloType.PRED, 0));
                yield spread(hlo.reduce("add", rows(emitter.select(set, bit, integer(0))), hlo.zero(HloType.S32), 1));
            }
            case "broadcast_first" -> {
                var rows = rows(x);
                if (active == null) {
                    yield spread(hlo.reshape(hlo.slice(rows, new long[2], new long[] { warps(), 1 }), warps()));
                }
                // The first active lane has the largest distance to the end of the warp.
                var distance = emitter.select(active, emitter.integer(BinaryOp.SUB, integer(LANES), lane()), integer(0));
                var largest = hlo.op("maximum", HloType.S32, new long[] { warps() }, hlo.reduce("maximum", rows(distance), hlo.zero(HloType.S32), 1), all(HloType.S32, 1, warps()));
                var warp = hlo.op("multiply", HloType.S32, largest.shape(), hlo.iota(HloType.S32, largest.shape(), 0), all(HloType.S32, LANES, warps()));
                var index = hlo.op("add", HloType.S32, largest.shape(), warp, hlo.op("subtract", HloType.S32, largest.shape(), all(HloType.S32, LANES, warps()), largest));
                yield spread(hlo.gather(hlo.reshape(rows, warps() * LANES), index));
            }
            case "shuffle_down" -> {
                var from = emitter.integer(BinaryOp.ADD, lane(), operands.get(1));
                var inside = emitter.compare(IntPredicate.ULT, from, integer(LANES));
                yield inside.is(0) ? x : emitter.select(inside, fromLane(x, from), x);
            }
            case "shuffle" -> fromLane(x, emitter.integer(BinaryOp.AND, operands.get(1), integer(LANES - 1)));
            default -> throw new UnsupportedException("the warp operation " + name);
        };
    }

    private Tensor fromLane(Tensor x, Tensor lane) {
        return emitter.read(hlo.reshape(rows(x), warps() * LANES), emitter.integer(BinaryOp.ADD, firstLane(), lane));
    }

    private Tensor condition(Tensor x) {
        return x.type == HloType.PRED ? x : emitter.compare(IntPredicate.NE, x, emitter.constant(x.type, 0));
    }

    private Tensor any(Tensor condition, Tensor active) {
        var held = active == null ? condition : emitter.select(active, condition, emitter.constant(HloType.PRED, 0));
        var most = spread(hlo.reduce("maximum", rows(emitter.select(held, integer(1), integer(0))), hlo.zero(HloType.S32), 1));
        return emitter.compare(IntPredicate.NE, most, integer(0));
    }

    // ---------------------------------------------------------------- atomics

    /**
     * An atomic operation of every active work-item, as if they made it one after the other in the order of
     * {@link #position}. The value it returns is computed only when {@code used}.
     */
    Object atomic(String operation, Object target, Tensor at, List<Tensor> values, Mask mask, boolean used) {
        if (!(target instanceof Pointer pointer)) {
            throw new UnsupportedException("an atomic operation on one of several arrays");
        }
        if (mask.isNone()) {
            return null;
        }
        var root = pointer.root();
        var index = emitter.flatIndex(pointer, at);
        var active = mask.isAll() ? null : emitter.tensor(mask);
        long length = emitter.lengthOf(root);
        boolean compareAndSet = operation.equals("cas");
        if (!used && !compareAndSet) {
            // Every work-item takes part, also when all of them update the same element with the same value.
            var axes = new TreeSet<>(HloEmitter.union(index.axes, values.get(0).axes));
            axes.addAll(emitter.workItemAxes());
            axes.addAll(emitter.reordered(root, combiner(operation)));
            if (active != null) {
                axes.addAll(active.axes);
            }
            emitter.scatter(root, index, values.get(0), active, List.copyOf(axes), combiner(operation));
            return null;
        }
        emitter.sequential();
        if (index.type != HloType.S32) {
            throw new UnsupportedException("the previous value of an atomic operation on an array of " + length + " elements");
        }
        if (operation.equals("add") && active == null && index.isConstant() && values.get(0).isConstant()) {
            // A counter: every work-item adds the same to one element.
            var type = emitter.typeOf(root);
            var added = emitter.integer(BinaryOp.MUL, emitter.affine(HloType.S32, position()), emitter.constant(HloType.S32, values.get(0).affine.constant()));
            var before = emitter.read(emitter.memory.get(root), index);
            emitter.scatter(root, index, values.get(0), null, List.copyOf(new TreeSet<>(emitter.workItemAxes())), "add");
            return emitter.integer(BinaryOp.ADD, before, type == HloType.S32 ? added : emitter.convert(ConvertOp.SEXT, added, type));
        }
        // Only work-items of one group can meet in a local array.
        long groups = emitter.isLocal(root) ? emitter.groupCount() : 1;
        long n = items() / groups;
        if (n > MAX_PAIRS / n / groups) {
            throw new UnsupportedException("an atomic operation that returns a value, made by " + n + " work-items");
        }
        var type = emitter.typeOf(root);
        var array = emitter.memory.get(root);
        var before = emitter.read(array, index);
        var indices = flat(active == null ? index : emitter.select(active, index, integer(length)));
        var value = flat(values.get(values.size() - 1));
        // pairs[g][i][j]: work-items i and j of group g.
        var shape = new long[] { groups, n, n };
        var i = hlo.iota(HloType.S32, shape, 1);
        var j = hlo.iota(HloType.S32, shape, 2);
        var together = hlo.compare("EQ", hlo.broadcast(hlo.reshape(indices, groups, n), shape, 0, 1), hlo.broadcast(hlo.reshape(indices, groups, n), shape, 0, 2));
        var earlier = hlo.op("and", HloType.PRED, shape, together, hlo.compare("LT", j, i));
        var others = hlo.broadcast(hlo.reshape(value, groups, n), shape, 0, 2);
        var previous = flat(before);
        Op result;
        if (compareAndSet) {
            var expected = flat(values.get(0));
            // Those that do not change the element go first, then the first that does; the rest then fail.
            var changes = hlo.op("and", HloType.PRED, expected.shape(), hlo.compare("EQ", expected, previous), hlo.compare("NE", value, expected));
            var changing = hlo.op("and", HloType.PRED, shape, together, hlo.broadcast(hlo.reshape(changes, groups, n), shape, 0, 2));
            var first = hlo.reshape(hlo.reduce("minimum", hlo.op("select", HloType.S32, shape, changing, j, all(HloType.S32, n, shape)), hlo.constant(HloType.S32, n), 2), items());
            var self = inGroup(n);
            var beaten = hlo.op("and", HloType.PRED, changes.shape(), changes, hlo.compare("LT", first, self));
            result = hlo.op("select", type, previous.shape(), beaten, hlo.gather(value, absolute(first, n)), previous);
            var wins = hlo.op("and", HloType.PRED, changes.shape(), changes, hlo.compare("EQ", first, self));
            emitter.update(root, hlo.op("select", HloType.S32, indices.shape(), wins, indices, all(HloType.S32, length, items())), value, HloModule.Combiner.SECOND);
        } else if (operation.equals("exchange")) {
            var one = all(HloType.S32, 1, shape);
            var last = hlo.reduce("maximum", hlo.op("select", HloType.S32, shape, earlier, hlo.op("add", HloType.S32, shape, j, one), all(HloType.S32, 0, shape)), hlo.zero(HloType.S32), 2);
            last = hlo.reshape(last, items());
            var none = all(HloType.S32, 0, items());
            var from = hlo.op("maximum", HloType.S32, last.shape(), hlo.op("subtract", HloType.S32, last.shape(), last, all(HloType.S32, 1, items())), none);
            result = hlo.op("select", type, previous.shape(), hlo.compare("GT", last, none), hlo.gather(value, absolute(from, n)), previous);
            // The order in which a scatter writes one element is undefined: only the last work-item takes part.
            var latest = hlo.reshape(hlo.reduce("maximum", hlo.op("select", HloType.S32, shape, together, j, all(HloType.S32, 0, shape)), hlo.zero(HloType.S32), 2), items());
            var stays = hlo.compare("EQ", latest, inGroup(n));
            emitter.update(root, hlo.op("select", HloType.S32, indices.shape(), stays, indices, all(HloType.S32, length, items())), value, HloModule.Combiner.SECOND);
        } else {
            var combiner = combiner(operation);
            var neutral = emitter.neutral(switch (operation) {
                case "add" -> Reduction.ADD;
                case "min" -> Reduction.MIN;
                default -> Reduction.MAX;
            }, type);
            var combined = hlo.reduce(combiner, hlo.op("select", type, shape, earlier, others, hlo.broadcast(neutral, shape)), neutral, 2);
            result = hlo.op(combiner, type, previous.shape(), previous, hlo.reshape(combined, items()));
            emitter.update(root, indices, value, combiner);
        }
        return own(result);
    }

    private static String combiner(String operation) {
        return switch (operation) {
            case "add" -> "add";
            case "min" -> "minimum";
            case "max" -> "maximum";
            default -> HloModule.Combiner.SECOND;
        };
    }

    /** Each work-item's number among the {@code n} it is compared with. */
    private Op inGroup(long n) {
        return hlo.reshape(hlo.iota(HloType.S32, new long[] { items() / n, n }, 1), items());
    }

    /** The position of number {@code local} of each work-item's group; a number that no work-item has becomes one that some has. */
    private Op absolute(Op local, long n) {
        var group = hlo.reshape(hlo.iota(HloType.S32, new long[] { items() / n, n }, 0), items());
        var capped = hlo.op("minimum", HloType.S32, local.shape(), local, all(HloType.S32, n - 1, items()));
        return hlo.op("add", HloType.S32, local.shape(), hlo.op("multiply", HloType.S32, local.shape(), group, all(HloType.S32, n, items())), capped);
    }

    // ---------------------------------------------------------------- matrix fragments

    Object fragment(String name, List<Object> operands, Mask mask) {
        if (name.equals("group_size")) {
            return integer(LANES);
        }
        if (name.equals("elements")) {
            return integer(ELEMENTS);
        }
        if (emitter.groupItems() % LANES != 0) {
            throw new UnsupportedException("matrix fragments in work-groups of " + emitter.groupItems() + " work-items (they need a multiple of " + LANES + ")");
        }
        if (element == null) {
            element = emitter.newAxis(ELEMENTS);
            pair = emitter.newAxis(TILE / 2);
            half = emitter.newAxis(2);
        }
        return switch (name) {
            case "group_id" -> emitter.integer(BinaryOp.DIV, emitter.affine(HloType.S32, emitter.linear(true)), integer(LANES));
            case "group_lane" -> lane();
            case "row_of" -> row();
            case "col_of" -> column((Tensor) operands.get(0));
            case "zero" -> new Accumulator(emitter.constant(HloType.F32, 0.0));
            case "fill" -> new Accumulator((Tensor) operands.get(0));
            case "load_a", "load_a.local" -> operand(operands, row(), k());
            case "load_b_k", "load_b_k.local" -> operand(operands, column(along(element)), k());
            case "load_b_n", "load_b_n.local" -> operand(operands, k(), column(along(element)));
            case "mma" -> {
                var product = emitter.dot(((Operand) operands.get(0)).elements(), ((Operand) operands.get(1)).elements(), List.of(pair, half));
                yield new Accumulator(emitter.elementwise("add", HloType.F32, ((Accumulator) operands.get(2)).elements(), product));
            }
            case "get" -> {
                emitter.sequential();
                yield get(((Accumulator) operands.get(0)).elements(), (Tensor) operands.get(1));
            }
            case "set" -> {
                emitter.sequential();
                var here = emitter.compare(IntPredicate.EQ, along(element), (Tensor) operands.get(1));
                yield new Accumulator(emitter.select(here, (Tensor) operands.get(2), ((Accumulator) operands.get(0)).elements()));
            }
            case "store", "store.local" -> {
                var index = address(row(), column(along(element)), operands.subList(2, 5));
                emitter.store(operands.get(1), index, (Object) ((Accumulator) operands.get(0)).elements(), mask);
                yield null;
            }
            default -> throw new UnsupportedException("the matrix-fragment operation " + name);
        };
    }

    private Tensor along(Axis axis) {
        return emitter.affine(HloType.S32, Affine.of(axis));
    }

    private Tensor k() {
        return emitter.affine(HloType.S32, Affine.of(pair).times(2).plus(Affine.of(half)));
    }

    /** Lanes hold half a row each: columns 0 to 7 or 8 to 15. */
    private Tensor row() {
        return emitter.integer(BinaryOp.DIV, lane(), integer(TILE / ELEMENTS));
    }

    private Tensor column(Tensor element) {
        var start = emitter.integer(BinaryOp.MUL, emitter.integer(BinaryOp.REM, lane(), integer(TILE / ELEMENTS)), integer(ELEMENTS));
        return emitter.integer(BinaryOp.ADD, start, element);
    }

    /** {@code (row0 + row) * ld + column0 + column}, with {@code origin} = row0, column0, ld. */
    private Tensor address(Tensor row, Tensor column, List<Object> origin) {
        var rows = emitter.integer(BinaryOp.MUL, emitter.integer(BinaryOp.ADD, (Tensor) origin.get(0), row), (Tensor) origin.get(2));
        return emitter.integer(BinaryOp.ADD, rows, emitter.integer(BinaryOp.ADD, (Tensor) origin.get(1), column));
    }

    private Operand operand(List<Object> operands, Tensor row, Tensor column) {
        var index = address(row, column, operands.subList(1, 4));
        var array = operands.get(0);
        boolean packed = !(array instanceof Pointer pointer) || emitter.typeOf(pointer.root()) == HloType.S32;
        if (!packed) {
            return new Operand(emitter.convert(ConvertOp.FEXT, emitter.elementAs(array, index, HloType.F16), HloType.F32));
        }
        // Pairs of halves in 32-bit words, the low half first.
        var word = emitter.elementAs(array, emitter.integer(BinaryOp.DIV, index, integer(2)), HloType.S32);
        var high = emitter.integer(BinaryOp.REM, index, integer(2));
        var bits = emitter.integer(BinaryOp.USHR, word, emitter.integer(BinaryOp.MUL, high, integer(16)));
        var number = emitter.elementwise("bitcast-convert", HloType.F16, emitter.convert(ConvertOp.TRUNC, bits, HloType.S16));
        return new Operand(emitter.convert(ConvertOp.FEXT, number, HloType.F32));
    }

    private Tensor get(Tensor elements, Tensor at) {
        if (!at.isConstant()) {
            throw new UnsupportedException("a fragment element at an index that is not a constant");
        }
        return elements.axes.contains(element) ? emitter.pin(elements, Map.of(element, at.affine.constant())) : elements;
    }
}
