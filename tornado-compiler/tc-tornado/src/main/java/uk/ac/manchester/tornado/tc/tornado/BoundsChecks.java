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
package uk.ac.manchester.tornado.tc.tornado;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;

import uk.ac.manchester.tornado.tc.ir.Attribute;
import uk.ac.manchester.tornado.tc.ir.Block;
import uk.ac.manchester.tornado.tc.ir.BlockArg;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IrBuilder;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Opcode.BinaryOp;
import uk.ac.manchester.tornado.tc.ir.Opcode.ConvertOp;
import uk.ac.manchester.tornado.tc.ir.Opcode.IntPredicate;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;
import uk.ac.manchester.tornado.tc.ir.analysis.Analyses;
import uk.ac.manchester.tornado.tc.ir.analysis.DominatorTree;

/**
 * Java's array bounds checks in kernels ({@code -Dtornado.tc.bounds.check=true}). Every {@code array.load}
 * and {@code array.store} whose index is not proven in range is guarded by {@code index <u length}: when the
 * guard fails, the thread skips the access (a load gives 0), and the first thread to fail records the site,
 * the index and the length in four slots of the atomics region. The runtime reads them after the launch and
 * throws {@link ArrayIndexOutOfBoundsException} with Java's message. A failing thread does not return, so a
 * barrier after the access is still reached by every thread of the work-group.
 *
 * <p>A guard is left out when the access is dominated by a branch that proves {@code index < length} of the
 * same array (the bound of a grid-stride loop over that array, or an explicit {@code if (i < a.getSize())})
 * and the index is never negative. Non-negativity comes from a small analysis: thread and group indices,
 * non-negative constants, array lengths, widening, {@code nsw} additions and multiplications of non-negative
 * values, a 64-bit sum of two widened non-negative ints, the clamp of the grid-stride step, and block
 * arguments whose incoming values all are.</p>
 *
 * <p>Only arrays passed to the kernel are checked: the runtime passes their lengths, and arrays the kernel
 * creates (private arrays, reduction partials, fragments) have none on the device. Arrays whose index the
 * runtime offsets (device views, batches) are not checked either: the length the kernel sees is not the
 * length of the indexed range. Kernels that launch kernels, or are launched from the device, are not
 * checked.</p>
 */
public final class BoundsChecks {

    /** The four atomics slots, from the first: failures, site (1-based), index, length. */
    public static final int SLOTS = 4;

    private static volatile BooleanSupplier enabled = () -> false;

    /** What a run did: accesses guarded and accesses proven in range. */
    public record Stats(int checked, int elided) {
    }

    private BoundsChecks() {
    }

    /** Installs where the flag comes from (the runtime reads {@code tornado.tc.bounds.check}). */
    public static void enabledFrom(BooleanSupplier supplier) {
        enabled = supplier;
    }

    public static boolean enabled() {
        return enabled.getAsBoolean();
    }

    /** Whether the function indexes an array. */
    public static boolean appliesTo(Function function) {
        return function.blocks().stream().flatMap(b -> b.insts().stream()).anyMatch(BoundsChecks::isAccess);
    }

    private static boolean isAccess(Inst inst) {
        return inst.opcode() instanceof Opcode.ArrayLoad || inst.opcode() instanceof Opcode.ArrayStore;
    }

    /**
     * Guards the accesses of {@code function}. {@code knownLengths} gives the length of array parameters the
     * runtime fixed (by parameter position); {@code unchecked} the parameters whose index the runtime offsets.
     */
    public static Stats run(Function function, Map<Integer, Long> knownLengths, java.util.Set<Integer> unchecked) {
        var accesses = new ArrayList<Inst>();
        for (var block : function.blocks()) {
            for (var inst : block.insts()) {
                if (isAccess(inst) && checkable(inst, function, unchecked)) {
                    accesses.add(inst);
                }
            }
        }
        if (accesses.isEmpty()) {
            return new Stats(0, 0);
        }
        var dominators = Analyses.dominators(function);
        var nonNegative = nonNegative(function);
        var proven = new ArrayList<Inst>();
        for (var access : accesses) {
            if (provenInRange(access, dominators, nonNegative, function, knownLengths)) {
                proven.add(access);
            }
        }
        accesses.removeAll(proven);
        if (accesses.isEmpty()) {
            return new Stats(0, proven.size());
        }
        int base = AtomicSlots.info(function).initial().size();
        for (int s = 0; s < SLOTS; s++) {
            function.addAttribute(Attribute.of("atomic_slot", "slot", base + s, "init", 0));
        }
        function.addAttribute(Attribute.of("bounds_check", "slot", base));
        int site = 0;
        for (var access : accesses) {
            site++;
            var loc = access.loc();
            function.addAttribute(Attribute.of("bounds_site", "id", site, "at", loc.file() == null || loc.file().isEmpty() || loc.line() < 0 ? "unknown location" : loc.file() + ":" + loc.line()));
            guard(function, access, base, site, knownLengths);
        }
        return new Stats(accesses.size(), proven.size());
    }

    /** An index of 32 or 64 bits, and a scalar element (a guarded load gives 0 of its type). */
    private static boolean checkable(Inst access, Function function, java.util.Set<Integer> unchecked) {
        var index = access.operand(1).type();
        if (!(index.equals(Type.I32) || index.equals(Type.I64))) {
            return false;
        }
        if (access.opcode() instanceof Opcode.ArrayLoad && !(access.type() instanceof Type.IntType || access.type() instanceof Type.FloatType)) {
            return false;
        }
        // Only arrays passed to the kernel: the runtime passes their lengths. Arrays the kernel creates (private
        // arrays, reduction partials, fragments) have no length on the device.
        return access.operand(0) instanceof BlockArg arg && arg.block() == function.entry() && arg.type() instanceof Type.ArrayType && !unchecked.contains(arg.index());
    }

    /**
     * Splits the access's block: {@code index <u length} goes on to the access, else the first failing thread
     * records the failure; both rejoin, a load passing its value or 0.
     */
    private static void guard(Function function, Inst access, int base, int site, Map<Integer, Long> knownLengths) {
        var block = access.block().orElseThrow();
        var loc = access.loc();
        var array = access.operand(0);
        var index = access.operand(1);
        var rest = function.newBlock(block.label() + ".inbounds_" + site);
        var ok = function.newBlock(block.label() + ".access_" + site);
        var fail = function.newBlock(block.label() + ".oob_" + site);
        var record = function.newBlock(block.label() + ".oob_first_" + site);
        var insts = block.insts();
        for (var tail : List.copyOf(insts.subList(insts.indexOf(access) + 1, insts.size()))) {
            tail.moveToEnd(rest);
        }
        boolean load = access.opcode() instanceof Opcode.ArrayLoad;
        BlockArg result = load ? rest.addArg(access.type(), access.name() == null ? null : access.name()) : null;
        if (load) {
            access.replaceAllUsesWith(result);
        }
        access.moveToEnd(ok);

        var b = new IrBuilder(block).atEnd(block).at(loc);
        Value length = knownLength(array, function, knownLengths).filter(n -> index.type().equals(Type.I64) || n <= Integer.MAX_VALUE).<Value>map(n -> b.constInt(index.type(), n))
                .orElseGet(() -> b.arrayLength(array, index.type()));
        var outside = b.icmp(IntPredicate.UGE, index, length);
        b.condBr(outside, fail, List.of(), ok, List.of());

        var o = new IrBuilder(ok).atEnd(ok).at(loc);
        o.br(rest, load ? List.of(access) : List.of());

        var f = new IrBuilder(fail).atEnd(fail).at(loc);
        var before = f.intrinsic("tornado.atomic_int.get_add", Type.I32, List.of(f.constInt(Type.I32, base), f.constInt(Type.I32, 1)));
        var first = f.icmp(IntPredicate.EQ, before, f.constInt(Type.I32, 0));
        var zero = load ? zero(f, access.type()) : null;
        f.condBr(first, record, List.of(), rest, load ? List.of(zero) : List.of());

        var r = new IrBuilder(record).atEnd(record).at(loc);
        r.intrinsic("tornado.atomic_int.set", Type.I32, List.of(r.constInt(Type.I32, base + 1), r.constInt(Type.I32, site)));
        r.intrinsic("tornado.atomic_int.set", Type.I32, List.of(r.constInt(Type.I32, base + 2), narrow(r, index)));
        r.intrinsic("tornado.atomic_int.set", Type.I32, List.of(r.constInt(Type.I32, base + 3), narrow(r, length)));
        r.br(rest, load ? List.of(zero(r, access.type())) : List.of());
    }

    private static Value narrow(IrBuilder b, Value v) {
        return v.type().equals(Type.I32) ? v : b.convert(ConvertOp.TRUNC, v, Type.I32);
    }

    private static Value zero(IrBuilder b, Type type) {
        return type instanceof Type.FloatType ? b.constFloat(type, 0.0) : b.constInt(type, 0);
    }

    private static Optional<Long> knownLength(Value array, Function function, Map<Integer, Long> knownLengths) {
        if (array instanceof BlockArg arg && arg.block() == function.entry()) {
            return Optional.ofNullable(knownLengths.get(arg.index()));
        }
        return Optional.empty();
    }

    // ---- proving an index in range

    /**
     * Whether a branch that dominates the access tests {@code index < length(array)} (signed, with a
     * non-negative index, or unsigned) on the edge the access is on.
     */
    private static boolean provenInRange(Inst access, DominatorTree dominators, Map<Value, Boolean> nonNegative, Function fn, Map<Integer, Long> knownLengths) {
        var array = access.operand(0);
        var index = access.operand(1);
        var block = access.block().orElseThrow();
        var function = block.function();
        var predecessors = function.predecessors();
        for (var candidate : function.blocks()) {
            var terminator = candidate.terminator();
            if (terminator.isEmpty() || !(terminator.get().opcode() instanceof Opcode.CondBranch)) {
                continue;
            }
            var branch = terminator.get();
            if (!(branch.operand(0) instanceof Inst cmp && cmp.opcode() instanceof Opcode.ICmp(var p))) {
                continue;
            }
            // The successor on which index < length holds.
            Block proving = provingSuccessor(branch, cmp, p, index, array, knownLength(array, fn, knownLengths));
            if (proving == null || predecessors.getOrDefault(proving, List.of()).size() != 1 || !dominators.dominates(proving, block)) {
                continue;
            }
            boolean signed = p == IntPredicate.SLT || p == IntPredicate.SGE || p == IntPredicate.SGT || p == IntPredicate.SLE;
            if (!signed || nonNegative.getOrDefault(index, false)) {
                return true;
            }
        }
        return false;
    }

    private static Block provingSuccessor(Inst branch, Inst cmp, IntPredicate p, Value index, Value array, Optional<Long> known) {
        var lhs = cmp.operand(0);
        var rhs = cmp.operand(1);
        var ifTrue = branch.successors().get(0).target();
        var ifFalse = branch.successors().get(1).target();
        // index < length, or length > index, on the true edge; index >= length, or length <= index, on the false edge.
        if (lhs == index && isLengthOf(rhs, array, known)) {
            return switch (p) {
                case SLT, ULT -> ifTrue;
                case SGE, UGE -> ifFalse;
                default -> null;
            };
        }
        if (rhs == index && isLengthOf(lhs, array, known)) {
            return switch (p) {
                case SGT, UGT -> ifTrue;
                case SLE, ULE -> ifFalse;
                default -> null;
            };
        }
        return null;
    }

    /** {@code length(array)}, or a constant no larger than the length the runtime fixed for it. */
    private static boolean isLengthOf(Value value, Value array, Optional<Long> known) {
        if (value instanceof Inst inst && inst.opcode() instanceof Opcode.Convert(var op) && (op == ConvertOp.TRUNC || op == ConvertOp.SEXT)) {
            return isLengthOf(inst.operand(0), array, known);
        }
        if (value instanceof Inst inst && inst.opcode() instanceof Opcode.ConstInt(var c)) {
            return known.isPresent() && c >= 0 && c <= known.get();
        }
        return value instanceof Inst inst && inst.opcode() instanceof Opcode.ArrayLength && inst.operand(0) == array;
    }

    /** The integer values proven never negative (optimistic over block arguments, then refined to a fixpoint). */
    static Map<Value, Boolean> nonNegative(Function function) {
        Map<Value, Boolean> known = new IdentityHashMap<>();
        var incoming = new HashMap<BlockArg, List<Value>>();
        for (var block : function.blocks()) {
            for (var inst : block.insts()) {
                for (var successor : inst.successors()) {
                    var args = successor.target().args();
                    for (int i = 0; i < args.size() && i < successor.args().size(); i++) {
                        incoming.computeIfAbsent(args.get(i), k -> new ArrayList<>()).add(successor.args().get(i));
                    }
                }
            }
        }
        for (var block : function.blocks()) {
            if (block != function.entry()) {
                block.args().forEach(a -> known.put(a, true));
            }
        }
        boolean changed = true;
        for (int round = 0; changed && round < 32; round++) {
            changed = false;
            for (var block : function.blocks()) {
                for (var inst : block.insts()) {
                    if (inst.type() instanceof Type.IntType) {
                        boolean now = rule(inst, known);
                        Boolean before = known.put(inst, now);
                        changed |= before == null || before != now;
                    }
                }
            }
            for (var entry : incoming.entrySet()) {
                if (known.getOrDefault(entry.getKey(), false) && !entry.getValue().stream().allMatch(v -> known.getOrDefault(v, false))) {
                    known.put(entry.getKey(), false);
                    changed = true;
                }
            }
        }
        if (changed) {
            // No fixpoint: trust nothing.
            return Map.of();
        }
        return known;
    }

    private static final long INT_MAX = Integer.MAX_VALUE;

    private static boolean rule(Inst inst, Map<Value, Boolean> known) {
        java.util.function.Predicate<Value> nn = v -> known.getOrDefault(v, false);
        return switch (inst.opcode()) {
            case Opcode.ConstInt(var v) -> v >= 0;
            case Opcode.ArrayLength() -> true;
            case Opcode.Intrinsic(var name) -> name.startsWith("tornado.thread_id.") || name.startsWith("tornado.group_id") || name.startsWith("tornado.group_size")
                    || name.startsWith("tornado.global_size") || name.startsWith("tornado.group_count");
            case Opcode.Convert(var op) -> switch (op) {
                case ZEXT -> true;
                case SEXT -> nn.test(inst.operand(0));
                // The grid-stride clamp: trunc(select(n > MAX, MAX, n)) with n >= 0.
                case TRUNC -> clampedToInt(inst.operand(0), nn) || inst.operand(0) instanceof Inst w && w.opcode() instanceof Opcode.Convert(var o)
                        && (o == ConvertOp.SEXT || o == ConvertOp.ZEXT) && w.operand(0).type().equals(inst.type()) && nn.test(w.operand(0));
                default -> false;
            };
            case Opcode.Binary(var op) -> switch (op) {
                case ADD, MUL -> nn.test(inst.operand(0)) && nn.test(inst.operand(1)) && (inst.hasAttribute("nsw") || widenedInts(inst));
                case AND -> nn.test(inst.operand(0)) || nn.test(inst.operand(1));
                case USHR -> inst.operand(1) instanceof Inst c && c.opcode() instanceof Opcode.ConstInt(var s) && (s & (inst.type().equals(Type.I64) ? 63 : 31)) != 0
                        || nn.test(inst.operand(0));
                case SHR, DIV, REM -> nn.test(inst.operand(0)) && nn.test(inst.operand(1));
                default -> false;
            };
            case Opcode.Select() -> nn.test(inst.operand(1)) && nn.test(inst.operand(2));
            default -> false;
        };
    }

    /** A 64-bit sum or product of two ints widened from non-negative values cannot overflow. */
    private static boolean widenedInts(Inst inst) {
        return inst.type().equals(Type.I64) && inst.opcode() instanceof Opcode.Binary(var op) && op == BinaryOp.ADD && widenedInt(inst.operand(0)) && widenedInt(inst.operand(1));
    }

    private static boolean widenedInt(Value v) {
        return v instanceof Inst w && w.opcode() instanceof Opcode.Convert(var o) && (o == ConvertOp.SEXT || o == ConvertOp.ZEXT) && w.operand(0).type().equals(Type.I32);
    }

    private static boolean clampedToInt(Value v, java.util.function.Predicate<Value> nn) {
        if (!(v instanceof Inst select && select.opcode() instanceof Opcode.Select())) {
            return false;
        }
        var cond = select.operand(0);
        var max = select.operand(1);
        var n = select.operand(2);
        return cond instanceof Inst c && c.opcode() instanceof Opcode.ICmp(var p) && p == IntPredicate.SGT && c.operand(0) == n && c.operand(1) == max
                && max instanceof Inst m && m.opcode() instanceof Opcode.ConstInt(var limit) && limit == INT_MAX && nn.test(n);
    }
}
