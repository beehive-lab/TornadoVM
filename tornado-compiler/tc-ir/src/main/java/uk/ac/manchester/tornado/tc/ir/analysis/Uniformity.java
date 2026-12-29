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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import uk.ac.manchester.tornado.tc.ir.Block;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Value;

/**
 * Which values and blocks can differ between the threads of a work-group (divergence analysis).
 *
 * <p>Each value gets a {@link Level}: the same for every thread of the work-group, the same for every
 * thread of a warp, or possibly different per thread. Sources are the launch-geometry intrinsics:
 * {@code tornado.thread_id.*} and the fragment lane are per thread; the group index, sizes and counts
 * are uniform; {@code thread_id.local} of dimension 0 divided (or shifted right) by a multiple of the
 * warp width is warp-uniform. Kernel parameters and constants are uniform. Results of atomics, calls
 * and lane-varying warp and tensor-core operations are per thread. Every other instruction is as
 * divergent as its most divergent operand.</p>
 *
 * <p>Control flow adds sync dependence. A conditional branch or switch on a divergent condition makes
 * the blocks between it and its immediate post-dominator (its <em>influence region</em>) reachable by
 * only some threads. Block arguments of the post-dominator merge values from different paths, so they
 * become as divergent as the condition; so does any value defined in the region and used outside it
 * (a loop with a divergent exit leaves threads with different iteration counts). The analysis iterates
 * to a fixed point.</p>
 *
 * <p>Memory is not modelled: a load is as divergent as its address. Threads that read the same address
 * of memory another thread wrote without a barrier in between may see different values; such loads are
 * reported uniform (a known false negative).</p>
 */
public final class Uniformity {

    /** How far a value may differ between threads, from least to most. */
    public enum Level {
        UNIFORM, WARP_UNIFORM, DIVERGENT;

        public Level join(Level other) {
            return compareTo(other) >= 0 ? this : other;
        }

        public String text() {
            return switch (this) {
                case UNIFORM -> "uniform";
                case WARP_UNIFORM -> "warp-uniform";
                case DIVERGENT -> "divergent";
            };
        }
    }

    /** Why a block is reached by only some threads: the branch and how divergent its condition is. */
    public record Control(Inst branch, Level level) {
    }

    private final Function function;
    private final int warpWidth;
    private final Map<Value, Level> values = new IdentityHashMap<>();
    private final Map<Block, Control> control = new IdentityHashMap<>();

    public Uniformity(Function function) {
        this(function, 32);
    }

    /** @param warpWidth lanes of a warp: KernelContext's warp operations are defined for 32 */
    public Uniformity(Function function, int warpWidth) {
        this.function = function;
        this.warpWidth = warpWidth;
        compute();
    }

    /** The level of a value; values of unreachable blocks are uniform. */
    public Level level(Value value) {
        return values.getOrDefault(value, Level.UNIFORM);
    }

    /**
     * The most divergent branch whose influence region contains {@code block}, if any: the block runs
     * only in the threads that took one side of it.
     */
    public Optional<Control> control(Block block) {
        return Optional.ofNullable(control.get(block));
    }

    private void compute() {
        var dominators = Analyses.dominators(function);
        var postDominators = Analyses.postDominators(function);
        var order = dominators.reversePostorder();
        var branches = branches(order, postDominators);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (var block : order) {
                for (var arg : block.args()) {
                    changed |= raise(arg, Level.UNIFORM);
                }
                for (var inst : block.insts()) {
                    if (inst.producesValue()) {
                        changed |= raise(inst, transfer(inst));
                    }
                    for (var successor : inst.successors()) {
                        var params = successor.target().args();
                        var args = successor.args();
                        for (int i = 0; i < Math.min(params.size(), args.size()); i++) {
                            changed |= raise(params.get(i), level(args.get(i)));
                        }
                    }
                }
            }
            for (var b : branches) {
                var level = level(b.branch().operand(0));
                if (level.compareTo(b.applied) <= 0) {
                    continue;
                }
                b.applied = level;
                changed = true;
                for (var member : b.region()) {
                    var current = control.get(member);
                    if (current == null || current.level().compareTo(level) < 0) {
                        control.put(member, new Control(b.branch(), level));
                    }
                }
                for (var arg : b.merged()) {
                    raise(arg, level);
                }
                // Values that change inside the region and are used after it: threads leave it at
                // different times (a loop with a divergent exit). Loop-invariant ones, such as a constant
                // left in the loop header, are the same whenever a thread leaves.
                for (var value : b.escaping()) {
                    raise(value, level);
                }
            }
        }
    }

    /**
     * A conditional branch or switch, with what depends only on the CFG and the IR, computed once: the
     * blocks it controls, the join arguments that merge different values from them, and the values
     * that vary in the region and are used after it. {@code applied} is the level last propagated.
     */
    private static final class BranchInfo {
        private final Inst branch;
        private final Set<Block> region;
        private final List<Value> merged;
        private final List<Value> escaping;
        private Level applied = Level.UNIFORM;

        BranchInfo(Inst branch, Set<Block> region, List<Value> merged, List<Value> escaping) {
            this.branch = branch;
            this.region = region;
            this.merged = merged;
            this.escaping = escaping;
        }

        Inst branch() {
            return branch;
        }

        Set<Block> region() {
            return region;
        }

        List<Value> merged() {
            return merged;
        }

        List<Value> escaping() {
            return escaping;
        }
    }

    private static List<BranchInfo> branches(List<Block> order, PostDominatorTree postDominators) {
        var out = new ArrayList<BranchInfo>();
        for (var block : order) {
            var terminator = block.terminator();
            if (terminator.isEmpty()) {
                continue;
            }
            var branch = terminator.get();
            if (!(branch.opcode() instanceof Opcode.CondBranch || branch.opcode() instanceof Opcode.Switch) || branch.operandCount() == 0) {
                continue;
            }
            var join = postDominators.immediatePostDominator(block).orElse(null);
            var region = region(block, join);
            var merged = join == null ? List.<Value> of() : merged(join, block, region);
            var escaping = new ArrayList<Value>();
            for (var value : variant(region)) {
                if (escapes(value, region)) {
                    escaping.add(value);
                }
            }
            out.add(new BranchInfo(branch, region, merged, escaping));
        }
        return out;
    }

    /** Blocks reachable from {@code branch}'s successors without passing through {@code join}. */
    private static Set<Block> region(Block branch, Block join) {
        Set<Block> region = Collections.newSetFromMap(new IdentityHashMap<>());
        var work = new ArrayDeque<Block>();
        for (var successor : branch.successors()) {
            if (successor != join && region.add(successor)) {
                work.push(successor);
            }
        }
        while (!work.isEmpty()) {
            for (var successor : work.pop().successors()) {
                if (successor != join && region.add(successor)) {
                    work.push(successor);
                }
            }
        }
        return region;
    }

    /**
     * Block arguments of {@code join} that receive different values along the edges from the divergent
     * {@code branch} and its region: which one a thread sees depends on the side it took.
     */
    private static List<Value> merged(Block join, Block branch, Set<Block> region) {
        var out = new ArrayList<Value>();
        var sources = withBranch(region, branch);
        var params = join.args();
        for (int i = 0; i < params.size(); i++) {
            Value seen = null;
            boolean differs = false;
            for (var source : sources) {
                var terminator = source.terminator().orElse(null);
                if (terminator == null) {
                    continue;
                }
                for (var successor : terminator.successors()) {
                    if (successor.target() != join || i >= successor.args().size()) {
                        continue;
                    }
                    var value = successor.args().get(i);
                    if (seen == null) {
                        seen = value;
                    } else if (seen != value) {
                        differs = true;
                    }
                }
            }
            if (differs) {
                out.add(params.get(i));
            }
        }
        return out;
    }

    private static Set<Block> withBranch(Set<Block> region, Block branch) {
        Set<Block> all = Collections.newSetFromMap(new IdentityHashMap<>());
        all.addAll(region);
        all.add(branch);
        return all;
    }

    /**
     * The values of {@code region} that can differ between two visits of it: its block arguments, what
     * reads memory or has effects, and everything computed from those inside the region.
     */
    private static Set<Value> variant(Set<Block> region) {
        Set<Value> variant = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean grew = true;
        while (grew) {
            grew = false;
            for (var block : region) {
                for (var arg : block.args()) {
                    grew |= variant.add(arg);
                }
                for (var inst : block.insts()) {
                    if (!inst.producesValue() || variant.contains(inst)) {
                        continue;
                    }
                    // div and rem are not pure only because Java throws on zero: their value still
                    // depends on their operands alone.
                    boolean effects = !inst.opcode().isPure() && !(inst.opcode() instanceof Opcode.Binary b && b.op().canTrap());
                    boolean varies = effects || inst.operands().stream().anyMatch(variant::contains);
                    if (varies) {
                        grew |= variant.add(inst);
                    }
                }
            }
        }
        return variant;
    }

    private static boolean escapes(Value value, Set<Block> region) {
        for (var user : value.users()) {
            var block = user.block().orElse(null);
            if (block != null && !region.contains(block)) {
                return true;
            }
        }
        return false;
    }

    private boolean raise(Value value, Level level) {
        var current = values.get(value);
        if (current == null) {
            values.put(value, level);
            return true;
        }
        var joined = current.join(level);
        if (joined != current) {
            values.put(value, joined);
            return true;
        }
        return false;
    }

    private Level operands(Inst inst) {
        var level = Level.UNIFORM;
        for (var operand : inst.operands()) {
            level = level.join(level(operand));
        }
        return level;
    }

    private Level transfer(Inst inst) {
        return switch (inst.opcode()) {
            case Opcode.ConstInt c -> Level.UNIFORM;
            case Opcode.ConstFloat c -> Level.UNIFORM;
            case Opcode.Call c -> Level.DIVERGENT;
            case Opcode.Intrinsic(var name) -> intrinsic(inst, name);
            case Opcode.Binary(var op) when warpIndex(inst, op) -> Level.WARP_UNIFORM.join(otherThanLocalId(inst));
            case Opcode.ICmp(var predicate) when warpBoundary(inst, predicate) -> Level.WARP_UNIFORM;
            default -> operands(inst);
        };
    }

    private Level intrinsic(Inst inst, String name) {
        return switch (name) {
            case "tornado.thread_id.global", "tornado.thread_id.local", "tornado.fragment.group_lane" -> Level.DIVERGENT;
            case "tornado.group_id", "tornado.group_size.local", "tornado.global_size", "tornado.group_count", "tornado.fragment.group_size", "tornado.fragment.elements" -> Level.UNIFORM;
            case "tornado.fragment.group_id" -> Level.WARP_UNIFORM;
            case "tornado.simd.sum", "tornado.simd.broadcast_first", "tornado.simd.any", "tornado.simd.all", "tornado.simd.ballot" -> Level.WARP_UNIFORM;
            default -> {
                if (name.startsWith("tornado.atomic") || name.startsWith("tornado.simd.") || name.startsWith("tornado.mma.") || name.startsWith("tornado.fragment.")
                        || name.startsWith("tornado.simdgroup_matrix.")) {
                    yield Level.DIVERGENT;
                }
                yield operands(inst);
            }
        };
    }

    /**
     * {@code localIdx / k} or {@code localIdx >> s} in dimension 0, with {@code k} (or {@code 1 << s}) a
     * multiple of the warp width: the warp's index in its work-group, the same for the lanes of a warp.
     */
    private boolean warpIndex(Inst inst, Opcode.BinaryOp op) {
        if (op != Opcode.BinaryOp.DIV && op != Opcode.BinaryOp.SHR && op != Opcode.BinaryOp.USHR) {
            return false;
        }
        if (!(inst.operand(1) instanceof Inst divisor && divisor.opcode() instanceof Opcode.ConstInt(var k))) {
            return false;
        }
        long scale = op == Opcode.BinaryOp.DIV ? k : (k >= 0 && k < 63 ? 1L << k : 0);
        return scale > 0 && scale % warpWidth == 0 && isLocalIdX(inst.operand(0));
    }

    /**
     * {@code localIdx < C}, {@code localIdx >= C} (or {@code <=}, {@code >} with {@code C + 1}) in dimension 0,
     * either way round, with the boundary a multiple of the warp width: whole warps take each side.
     */
    private boolean warpBoundary(Inst inst, Opcode.IntPredicate predicate) {
        boolean left = isLocalIdX(inst.operand(0));
        boolean right = isLocalIdX(inst.operand(1));
        var other = left ? inst.operand(1) : inst.operand(0);
        if (left == right || !(other instanceof Inst c && c.opcode() instanceof Opcode.ConstInt(var k))) {
            return false;
        }
        // The first value of localIdx on the "greater" side.
        long boundary = switch (predicate) {
            case SLT, SGE, ULT, UGE -> left ? k : k + 1;
            case SLE, SGT, ULE, UGT -> left ? k + 1 : k;
            default -> -1;
        };
        return boundary >= 0 && boundary % warpWidth == 0;
    }

    private static boolean isLocalIdX(Value value) {
        var current = value;
        while (current instanceof Inst inst && inst.opcode() instanceof Opcode.Convert(var op)
                && (op == Opcode.ConvertOp.SEXT || op == Opcode.ConvertOp.ZEXT || op == Opcode.ConvertOp.TRUNC)) {
            current = inst.operand(0);
        }
        return current instanceof Inst inst && inst.opcode() instanceof Opcode.Intrinsic(var name) && name.equals("tornado.thread_id.local")
                && inst.immediates().integer("dim").orElse(-1L) == 0;
    }

    /** The level from operands other than the divided thread index (the divisor is a constant). */
    private Level otherThanLocalId(Inst inst) {
        return level(inst.operand(1));
    }
}
