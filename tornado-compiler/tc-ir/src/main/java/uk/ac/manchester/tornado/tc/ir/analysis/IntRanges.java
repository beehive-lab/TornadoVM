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
package uk.ac.manchester.tornado.tc.ir.analysis;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import uk.ac.manchester.tornado.tc.ir.Block;
import uk.ac.manchester.tornado.tc.ir.BlockArg;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Opcode.BinaryOp;
import uk.ac.manchester.tornado.tc.ir.Opcode.IntPredicate;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;
import uk.ac.manchester.tornado.tc.ir.interp.Bits;

/**
 * The interval that each integer value of a function lies in, as signed numbers. A value is refined where a
 * branch that dominates the use has compared it, so in the body of {@code for (i = 0; i < 512; i++)} the
 * index is in 0..511. TC compiles a kernel when the scalar arguments and the array lengths are known, and
 * most loop bounds are constants by then.
 *
 * <p>The analysis visits the blocks in reverse postorder until nothing changes. An argument of a block that
 * keeps growing jumps to the bounds of its type, so the iteration ends; a few rounds afterwards take back what
 * that lost. Arithmetic that may wrap around gives every value of the type: nothing here assumes that
 * overflow does not happen, and an {@code nsw} attribute is not used.</p>
 */
public final class IntRanges {

    /** The numbers from {@code lo} to {@code hi}, both included; none if {@code lo > hi}. */
    public record Range(long lo, long hi) {

        static final Range EMPTY = new Range(1, 0);

        public boolean isEmpty() {
            return lo > hi;
        }

        Range join(Range other) {
            if (isEmpty() || other.isEmpty()) {
                return isEmpty() ? other : this;
            }
            return new Range(Math.min(lo, other.lo), Math.max(hi, other.hi));
        }

        Range meet(Range other) {
            var common = new Range(Math.max(lo, other.lo), Math.min(hi, other.hi));
            return isEmpty() || other.isEmpty() || common.isEmpty() ? EMPTY : common;
        }

        boolean within(Range other) {
            return isEmpty() || lo >= other.lo && hi <= other.hi;
        }
    }

    /** In {@code block} and all it dominates, {@code value predicate other} holds. */
    private record Condition(Block block, IntPredicate predicate, Value other) {
    }

    private static final int GROWTH_BEFORE_WIDENING = 3;
    private static final int NARROWING_ROUNDS = 3;

    private final Function function;
    private final DominatorTree dominators;
    private final Map<Block, List<Block>> predecessors;
    private final Map<Value, Range> ranges = new IdentityHashMap<>();
    private final Map<Value, List<Condition>> conditions = new IdentityHashMap<>();

    public IntRanges(Function function) {
        this.function = function;
        this.dominators = Analyses.dominators(function);
        this.predecessors = function.predecessors();
        collectConditions();
        solve();
    }

    /** The range of {@code value} where {@code block} runs. Empty if the block never does. */
    public Range at(Value value, Block block) {
        var range = ranges.getOrDefault(value, Range.EMPTY);
        for (var c : conditions.getOrDefault(value, List.of())) {
            if (dominators.dominates(c.block(), block)) {
                range = refine(range, c.predicate(), c.other());
            }
        }
        return range;
    }

    /** Whether the exact result of an {@code add}, {@code sub} or {@code mul} fits its type on every run that reaches it. */
    public boolean cannotOverflow(Inst inst) {
        if (!(inst.opcode() instanceof Opcode.Binary(var op)) || !(inst.type() instanceof Type.IntType) || inst.block().isEmpty()) {
            return false;
        }
        var block = inst.block().get();
        var a = at(inst.operand(0), block);
        var b = at(inst.operand(1), block);
        return !a.isEmpty() && !b.isEmpty() && exact(op, a, b, inst.type()) != null;
    }

    // ---------------------------------------------------------------- conditions

    /** A block with one incoming edge, from a conditional branch, runs only if the branch went its way. */
    private void collectConditions() {
        for (var block : dominators.reversePostorder()) {
            var preds = predecessors.get(block);
            if (block == function.entry() || preds.size() != 1) {
                continue;
            }
            var branch = preds.get(0).terminator().orElseThrow();
            if (!(branch.opcode() instanceof Opcode.CondBranch) || branch.successors().get(0).target() == branch.successors().get(1).target()) {
                continue;
            }
            if (branch.operand(0) instanceof Inst cmp && cmp.opcode() instanceof Opcode.ICmp(var predicate)) {
                var holds = branch.successors().get(0).target() == block ? predicate : negate(predicate);
                conditions.computeIfAbsent(cmp.operand(0), v -> new ArrayList<>()).add(new Condition(block, holds, cmp.operand(1)));
                conditions.computeIfAbsent(cmp.operand(1), v -> new ArrayList<>()).add(new Condition(block, swap(holds), cmp.operand(0)));
            }
        }
    }

    /** The part of {@code range} for which {@code value predicate other} can hold. */
    private Range refine(Range range, IntPredicate predicate, Value other) {
        var o = ranges.getOrDefault(other, Range.EMPTY);
        if (range.isEmpty() || o.isEmpty()) {
            return Range.EMPTY;
        }
        return switch (predicate) {
            case EQ -> range.meet(o);
            case NE -> {
                if (o.lo() != o.hi()) {
                    yield range;
                }
                if (range.lo() == range.hi()) {
                    yield range.lo() == o.lo() ? Range.EMPTY : range;
                }
                yield range.lo() == o.lo() ? new Range(range.lo() + 1, range.hi()) : range.hi() == o.lo() ? new Range(range.lo(), range.hi() - 1) : range;
            }
            case SLT -> o.hi() == Long.MIN_VALUE ? Range.EMPTY : range.meet(new Range(Long.MIN_VALUE, o.hi() - 1));
            case SLE -> range.meet(new Range(Long.MIN_VALUE, o.hi()));
            case SGT -> o.lo() == Long.MAX_VALUE ? Range.EMPTY : range.meet(new Range(o.lo() + 1, Long.MAX_VALUE));
            case SGE -> range.meet(new Range(o.lo(), Long.MAX_VALUE));
            // Below a number that is not negative as unsigned: not negative, and below it as signed.
            case ULT -> o.lo() < 0 ? range : o.hi() == 0 ? Range.EMPTY : range.meet(new Range(0, o.hi() - 1));
            case ULE -> o.lo() < 0 ? range : range.meet(new Range(0, o.hi()));
            case UGT, UGE -> range;
        };
    }

    // ---------------------------------------------------------------- iteration

    private void solve() {
        for (var p : function.params()) {
            ranges.put(p, all(p.type()));
        }
        var growth = new IdentityHashMap<BlockArg, Integer>();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (var block : dominators.reversePostorder()) {
                for (var arg : block == function.entry() ? List.<BlockArg> of() : block.args()) {
                    var old = ranges.getOrDefault(arg, Range.EMPTY);
                    var now = old.join(incoming(arg, block));
                    if (!now.equals(old)) {
                        if (!old.isEmpty() && growth.merge(arg, 1, Integer::sum) > GROWTH_BEFORE_WIDENING) {
                            var all = all(arg.type());
                            now = new Range(now.lo() < old.lo() ? all.lo() : now.lo(), now.hi() > old.hi() ? all.hi() : now.hi());
                        }
                        ranges.put(arg, now);
                        changed = true;
                    }
                }
                for (var inst : block.insts()) {
                    if (inst.producesValue()) {
                        var old = ranges.getOrDefault(inst, Range.EMPTY);
                        var now = old.join(result(inst, block));
                        if (!now.equals(old)) {
                            ranges.put(inst, now);
                            changed = true;
                        }
                    }
                }
            }
        }
        for (int round = 0; round < NARROWING_ROUNDS; round++) {
            for (var block : dominators.reversePostorder()) {
                for (var arg : block == function.entry() ? List.<BlockArg> of() : block.args()) {
                    ranges.put(arg, ranges.getOrDefault(arg, Range.EMPTY).meet(incoming(arg, block)));
                }
                for (var inst : block.insts()) {
                    if (inst.producesValue()) {
                        ranges.put(inst, ranges.getOrDefault(inst, Range.EMPTY).meet(result(inst, block)));
                    }
                }
            }
        }
    }

    /** What the edges into {@code block} pass for {@code arg}, each refined by the branch it leaves from. */
    private Range incoming(BlockArg arg, Block block) {
        var range = Range.EMPTY;
        int index = block.args().indexOf(arg);
        for (var pred : predecessors.get(block)) {
            if (!dominators.isReachable(pred)) {
                continue;
            }
            var t = pred.terminator().orElseThrow();
            for (int s = 0; s < t.successors().size(); s++) {
                if (t.successors().get(s).target() != block) {
                    continue;
                }
                var value = t.successors().get(s).args().get(index);
                var passed = at(value, pred);
                if (t.opcode() instanceof Opcode.CondBranch) {
                    passed = refineBy(passed, value, t.operand(0), s == 0);
                }
                range = range.join(passed);
            }
        }
        return range;
    }

    /** {@code range} of {@code value} where the comparison {@code condition} came out as {@code outcome}. */
    private Range refineBy(Range range, Value value, Value condition, boolean outcome) {
        if (!(condition instanceof Inst cmp) || !(cmp.opcode() instanceof Opcode.ICmp(var predicate))) {
            return range;
        }
        var holds = outcome ? predicate : negate(predicate);
        if (cmp.operand(0) == value) {
            range = refine(range, holds, cmp.operand(1));
        }
        return cmp.operand(1) == value ? refine(range, swap(holds), cmp.operand(0)) : range;
    }

    // ---------------------------------------------------------------- operations

    private Range result(Inst inst, Block block) {
        var type = inst.type();
        if (!(type instanceof Type.IntType)) {
            return all(type);
        }
        var range = switch (inst.opcode()) {
            case Opcode.ConstInt(var c) -> new Range(Bits.wrap(c, type), Bits.wrap(c, type));
            case Opcode.Binary(var op) -> binary(op, at(inst.operand(0), block), at(inst.operand(1), block), type);
            case Opcode.Unary(var op) -> unary(op, at(inst.operand(0), block), type);
            case Opcode.Convert(var op) -> convert(op, at(inst.operand(0), block), inst.operand(0).type(), type);
            case Opcode.Select s -> {
                var yes = refineBy(at(inst.operand(1), block), inst.operand(1), inst.operand(0), true);
                yield yes.join(refineBy(at(inst.operand(2), block), inst.operand(2), inst.operand(0), false));
            }
            case Opcode.ArrayLength l -> new Range(0, Integer.MAX_VALUE);
            case Opcode.Intrinsic(var name) -> intrinsic(name, inst, block, type);
            default -> all(type);
        };
        return range.isEmpty() ? range : range.meet(all(type));
    }

    private Range intrinsic(String name, Inst inst, Block block, Type type) {
        return switch (name) {
            // The launch sizes are Java ints, and a thread's position is below them.
            case "tornado.thread_id.global", "tornado.thread_id.local", "tornado.group_id", "tornado.global_size", "tornado.group_size.local", "tornado.group_count" -> new Range(0, Integer.MAX_VALUE);
            case "math.min", "math.max" -> {
                var a = at(inst.operand(0), block);
                var b = at(inst.operand(1), block);
                if (a.isEmpty() || b.isEmpty()) {
                    yield Range.EMPTY;
                }
                yield name.equals("math.min") ? new Range(Math.min(a.lo(), b.lo()), Math.min(a.hi(), b.hi())) : new Range(Math.max(a.lo(), b.lo()), Math.max(a.hi(), b.hi()));
            }
            default -> all(type);
        };
    }

    private static Range binary(BinaryOp op, Range a, Range b, Type type) {
        if (a.isEmpty() || b.isEmpty()) {
            return Range.EMPTY;
        }
        var all = all(type);
        int bits = ((Type.IntType) type).bits();
        if (bits < 32) {
            return all; // Java computes in int
        }
        long mask = bits - 1;
        boolean constant = b.lo() == b.hi();
        return switch (op) {
            case ADD, SUB, MUL -> {
                var exact = exact(op, a, b, type);
                yield exact == null ? all : exact;
            }
            case DIV -> b.lo() <= 0 ? all : new Range(Math.min(a.lo() / b.lo(), a.lo() / b.hi()), Math.max(a.hi() / b.lo(), a.hi() / b.hi()));
            case REM -> {
                if (b.lo() == Long.MIN_VALUE) {
                    yield all;
                }
                long largest = Math.max(Math.max(Math.abs(b.lo()), Math.abs(b.hi())) - 1, 0);
                yield new Range(a.lo() >= 0 ? 0 : Math.max(a.lo(), -largest), a.hi() <= 0 ? 0 : Math.min(a.hi(), largest));
            }
            case AND -> a.lo() >= 0 && b.lo() >= 0 ? new Range(0, Math.min(a.hi(), b.hi())) : a.lo() >= 0 ? new Range(0, a.hi()) : b.lo() >= 0 ? new Range(0, b.hi()) : all;
            case OR, XOR -> a.lo() >= 0 && b.lo() >= 0 ? new Range(0, -1L >>> Long.numberOfLeadingZeros(a.hi() | b.hi() | 1)) : all;
            case SHL -> {
                long count = b.lo() & mask;
                yield constant && a.lo() >= all.lo() >> count && a.hi() <= all.hi() >> count ? new Range(a.lo() << count, a.hi() << count) : all;
            }
            case SHR -> constant ? new Range(a.lo() >> (b.lo() & mask), a.hi() >> (b.lo() & mask)) : new Range(Math.min(a.lo(), 0), Math.max(a.hi(), -1));
            case USHR -> {
                long count = b.lo() & mask;
                if (a.lo() >= 0) {
                    yield constant ? new Range(a.lo() >> count, a.hi() >> count) : new Range(0, a.hi());
                }
                yield constant && count > 0 ? new Range(0, (mask == 63 ? -1L : 0xFFFF_FFFFL) >>> count) : all;
            }
            default -> all;
        };
    }

    /** The exact results of {@code a op b}, or null if one of them does not fit the type. */
    private static Range exact(BinaryOp op, Range a, Range b, Type type) {
        try {
            var r = switch (op) {
                case ADD -> new Range(Math.addExact(a.lo(), b.lo()), Math.addExact(a.hi(), b.hi()));
                case SUB -> new Range(Math.subtractExact(a.lo(), b.hi()), Math.subtractExact(a.hi(), b.lo()));
                case MUL -> {
                    long p = Math.multiplyExact(a.lo(), b.lo());
                    long q = Math.multiplyExact(a.lo(), b.hi());
                    long r1 = Math.multiplyExact(a.hi(), b.lo());
                    long s = Math.multiplyExact(a.hi(), b.hi());
                    yield new Range(Math.min(Math.min(p, q), Math.min(r1, s)), Math.max(Math.max(p, q), Math.max(r1, s)));
                }
                default -> null;
            };
            return r != null && r.within(all(type)) ? r : null;
        } catch (ArithmeticException e) {
            return null;
        }
    }

    private static Range unary(Opcode.UnaryOp op, Range a, Type type) {
        if (a.isEmpty()) {
            return a;
        }
        return switch (op) {
            case NEG -> a.lo() == all(type).lo() ? all(type) : new Range(-a.hi(), -a.lo());
            case NOT -> ((Type.IntType) type).bits() == 1 ? all(type) : new Range(~a.hi(), ~a.lo());
            case FNEG -> all(type);
        };
    }

    private static Range convert(Opcode.ConvertOp op, Range a, Type from, Type to) {
        if (a.isEmpty()) {
            return a;
        }
        return switch (op) {
            case SEXT -> a;
            case ZEXT -> a.lo() >= 0 ? a : ((Type.IntType) from).bits() == 64 ? all(to) : new Range(0, (1L << ((Type.IntType) from).bits()) - 1);
            case TRUNC -> a.within(all(to)) ? a : all(to);
            default -> all(to);
        };
    }

    /** Every value of the type. A {@code boolean} is 0 or 1. */
    private static Range all(Type type) {
        if (!(type instanceof Type.IntType(var bits)) || bits == 64) {
            return new Range(Long.MIN_VALUE, Long.MAX_VALUE);
        }
        return bits == 1 ? new Range(0, 1) : new Range(-(1L << (bits - 1)), (1L << (bits - 1)) - 1);
    }

    // ---------------------------------------------------------------- predicates

    /** The predicate that holds when {@code p} does not. */
    private static IntPredicate negate(IntPredicate p) {
        return switch (p) {
            case EQ -> IntPredicate.NE;
            case NE -> IntPredicate.EQ;
            case SLT -> IntPredicate.SGE;
            case SGE -> IntPredicate.SLT;
            case SLE -> IntPredicate.SGT;
            case SGT -> IntPredicate.SLE;
            case ULT -> IntPredicate.UGE;
            case UGE -> IntPredicate.ULT;
            case ULE -> IntPredicate.UGT;
            case UGT -> IntPredicate.ULE;
        };
    }

    /** The predicate with the operands exchanged. */
    private static IntPredicate swap(IntPredicate p) {
        return switch (p) {
            case EQ, NE -> p;
            case SLT -> IntPredicate.SGT;
            case SGT -> IntPredicate.SLT;
            case SLE -> IntPredicate.SGE;
            case SGE -> IntPredicate.SLE;
            case ULT -> IntPredicate.UGT;
            case UGT -> IntPredicate.ULT;
            case ULE -> IntPredicate.UGE;
            case UGE -> IntPredicate.ULE;
        };
    }
}
