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
package uk.ac.manchester.tornado.tc.opt;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import uk.ac.manchester.tornado.tc.ir.Block;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Opcode.IntPredicate;
import uk.ac.manchester.tornado.tc.ir.Value;
import uk.ac.manchester.tornado.tc.ir.analysis.Analyses;
import uk.ac.manchester.tornado.tc.ir.analysis.CountedLoop;
import uk.ac.manchester.tornado.tc.ir.analysis.LoopForest;

/**
 * Full unrolling of small constant-trip loops. A loop made of a header
 * and one body block, whose induction variable starts, steps and ends at constants, is replaced by
 * its iterations laid out in one straight-line block: indices become constants, so private arrays
 * indexed by them ({@code float[] r = new float[3]}) can live in registers. Tornado policy: only
 * loops without nested control flow, allocations or calls, at most {@link #MAX_TRIPS} iterations and
 * {@link #MAX_INSTS} instructions after unrolling. Parallel loops are never unrolled.
 *
 * <p>A loop that reads or writes a private array gets a larger instruction budget
 * ({@link #MAX_INSTS_PRIVATE}): with constant indices the array is a set of registers. Measured on
 * jitLLM's paged flash attention (head size 64): with its 64-trip dot product
 * ({@code score += q[d] * k[t][d]}) rolled, NVRTC 12.6 placed the warp-uniform accumulators of the
 * per-thread {@code float[64]} output in uniform registers and moved every FFMA result back with
 * R2UR (+25% instructions, 1.42x slower than Graal at a 512-token context); with the 64-trip loops
 * unrolled the accumulators are ordinary registers and the private array needs no stack.</p>
 */
public final class FullLoopUnroll implements Pass {

    private static volatile java.util.function.BooleanSupplier unrollTileLoops = () -> false;

    /**
     * Where {@code tornado.cuda.tile.unroll.k.loop} is read from: {@code true} unrolls the loops that load or
     * multiply tiles too. The runtime installs its flag; without it, those loops stay rolled.
     */
    public static void unrollTileLoopsFrom(java.util.function.BooleanSupplier flag) {
        unrollTileLoops = java.util.Objects.requireNonNull(flag);
    }

    static final int MAX_TRIPS = 64;
    static final int MAX_INSTS = 1024;
    static final int MAX_TRIPS_PRIVATE = 64;
    static final int MAX_INSTS_PRIVATE = 4096;

    @Override
    public String name() {
        return "unroll";
    }

    @Override
    public boolean run(Function function) {
        boolean changed = false;
        boolean progress = true;
        while (progress) {
            progress = false;
            for (var loop : Analyses.loops(function).loops()) {
                if (tryUnroll(function, loop)) {
                    changed = progress = true;
                    break; // the loop forest is stale now
                }
            }
        }
        return changed;
    }

    /**
     * A loop of the shape this pass unrolls: a header and one body block, no allocations or calls,
     * a constant start, step and bound, and at most {@link #MAX_TRIPS} ({@link #MAX_TRIPS_PRIVATE}
     * when it touches a private array) iterations. {@code stay} is the successor of the header's
     * branch that enters the body.
     */
    record Candidate(Block header, Block body, Inst headerExit, Inst latch, int stay, CountedLoop counted, int trips, boolean privateArray) {

        /** Instructions in the header and body together. */
        int size() {
            return header.insts().size() + body.insts().size();
        }
    }

    static Optional<Candidate> candidate(LoopForest.Loop loop) {
        var header = loop.header();
        if (loop.body().size() != 2 || header.hasAttribute("parallel")) {
            return Optional.empty();
        }
        var body = loop.body().stream().filter(b -> b != header).findFirst().orElseThrow();
        var headerExit = header.terminator().orElse(null);
        var latch = body.terminator().orElse(null);
        if (headerExit == null || latch == null || !(headerExit.opcode() instanceof Opcode.CondBranch) || !(latch.opcode() instanceof Opcode.Branch)
                || latch.successors().get(0).target() != header) {
            return Optional.empty();
        }
        int stay = headerExit.successors().get(0).target() == body ? 0 : headerExit.successors().get(1).target() == body ? 1 : -1;
        if (stay < 0 || headerExit.successors().get(1 - stay).target() == body) {
            return Optional.empty();
        }
        for (var b : List.of(header, body)) {
            for (var inst : b.insts()) {
                if (inst.opcode() instanceof Opcode.Alloca || inst.opcode() instanceof Opcode.Call || loadsOrMultipliesFragments(inst) || loadsOrMultipliesTiles(inst)) {
                    return Optional.empty();
                }
            }
        }
        // Induction variable: i = c0; i < bound (or another signed test); i = i + step, all constants.
        var counted = CountedLoop.of(loop).orElse(null);
        if (counted == null || counted.exit().isEmpty()) {
            return Optional.empty();
        }
        var predicate = counted.exit().get().predicate();
        var initValue = counted.constantInit();
        var boundValue = counted.constantBound();
        var stepValue = counted.constantStep();
        if (initValue.isEmpty() || boundValue.isEmpty() || stepValue.isEmpty() || stepValue.getAsLong() == 0 || !(predicate == IntPredicate.EQ || predicate == IntPredicate.NE
                || predicate == IntPredicate.SLT || predicate == IntPredicate.SLE || predicate == IntPredicate.SGT || predicate == IntPredicate.SGE)) {
            return Optional.empty();
        }
        long init = initValue.getAsLong();
        long bound = boundValue.getAsLong();
        long step = stepValue.getAsLong();
        boolean privateArray = touchesPrivateArray(header) || touchesPrivateArray(body);
        int maxTrips = privateArray ? MAX_TRIPS_PRIVATE : MAX_TRIPS;
        // (64 either way today; kept separate so the two budgets can be tuned independently.)
        // The induction variable wraps at its own width, as in Java (an int i += 1500000000 turns negative;
        // so do i8 and i16 ones, which narrowing can produce).
        int width = counted.iv().type() instanceof uk.ac.manchester.tornado.tc.ir.Type.IntType(var bits) && bits >= 8 ? bits : 64;
        int trips = 0;
        for (long i = init; holds(predicate, i, bound) == (stay == 0); i = wrap(i + step, width)) {
            if (++trips > maxTrips) {
                return Optional.empty();
            }
        }
        return Optional.of(new Candidate(header, body, headerExit, latch, stay, counted, trips, privateArray));
    }

    /** {@code v} truncated to {@code bits} and sign-extended. */
    static long wrap(long v, int bits) {
        return bits >= 64 ? v : (v << (64 - bits)) >> (64 - bits);
    }

    private static boolean tryUnroll(Function function, LoopForest.Loop loop) {
        var candidate = candidate(loop).orElse(null);
        if (candidate == null) {
            return false;
        }
        int trips = candidate.trips();
        if (candidate.size() * (trips + 1) > (candidate.privateArray() ? MAX_INSTS_PRIVATE : MAX_INSTS)) {
            return false;
        }
        var header = candidate.header();
        var body = candidate.body();
        var headerExit = candidate.headerExit();
        var latch = candidate.latch();
        int stay = candidate.stay();
        var entryTerm = candidate.counted().entry().terminator();
        int entryIndex = candidate.counted().entry().successor();

        // Lay the iterations out in one block.
        var unrolled = function.newBlock(header.label() + ".unrolled");
        Map<Value, Value> env = new IdentityHashMap<>();
        var initArgs = entryTerm.successors().get(entryIndex).args();
        for (int a = 0; a < header.args().size(); a++) {
            env.put(header.args().get(a), initArgs.get(a));
        }
        for (int t = 0; t < trips; t++) {
            cloneInto(header, unrolled, env);
            cloneInto(body, unrolled, env);
            var carried = latch.successors().get(0).args().stream().map(v -> env.getOrDefault(v, v)).toList();
            for (int a = 0; a < header.args().size(); a++) {
                env.put(header.args().get(a), carried.get(a));
            }
        }
        cloneInto(header, unrolled, env); // the final test, and header values used after the loop
        var exit = headerExit.successors().get(1 - stay);
        var exitArgs = exit.args().stream().map(v -> env.getOrDefault(v, v)).toList();
        var br = new Inst(new Opcode.Branch(), uk.ac.manchester.tornado.tc.ir.Type.VOID);
        br.setLoc(headerExit.loc());
        unrolled.append(br);
        br.addSuccessor(exit.target(), exitArgs);
        entryTerm.setSuccessorTarget(entryIndex, unrolled);
        entryTerm.setSuccessorArgs(entryIndex, List.of());

        // Values of the header used after the loop take their final values; the loop goes away.
        for (var arg : List.copyOf(header.args())) {
            arg.replaceAllUsesWith(env.get(arg));
        }
        for (var inst : List.copyOf(header.insts())) {
            if (inst.producesValue()) {
                inst.replaceAllUsesWith(env.get(inst));
            }
        }
        for (var b : List.of(header, body)) {
            for (var inst : List.copyOf(b.insts())) {
                inst.dropReferences();
            }
            function.removeBlock(b);
        }
        return true;
    }

    /**
     * A matrix-fragment load or multiply-accumulate (KernelContext fragment*). Such loops (the k-loop of a tile
     * GEMM) are left to the device compiler: unrolled, every iteration's operand fragments are separate
     * variables, and on a device without matrix units (the portable lowering, hundreds of bytes per fragment)
     * they overflow the thread's private memory. Element loops (get/set over a constant count) still unroll.
     */
    private static boolean loadsOrMultipliesFragments(uk.ac.manchester.tornado.tc.ir.Inst inst) {
        return inst.opcode() instanceof Opcode.Intrinsic(var name) && (name.startsWith("tornado.fragment.load") || name.equals("tornado.fragment.mma"));
    }

    /**
     * A CUDA Tile load or multiply ({@code tile.load*}, {@code tile.mma}, {@code tile.binary.matmul}). Every loop
     * that loads or multiplies tiles (a GEMM k-loop, but also e.g. a loop over row blocks) is left rolled for the
     * tile compiler, which pipelines it; unrolled, a 64-step loop became 64 straight-line mma (a 1024 GEMM with
     * 64 x 64 x 16 tiles ran 1.8x slower and took nvcc 7 s on sm_89). The documented
     * {@code -Dtornado.cuda.tile.unroll.k.loop=true} unrolls them, which tile-api.rst measures faster for large
     * tiles (128 x 128 x 64) on sm_86/89. The flag is read at each compilation.
     */
    private static boolean loadsOrMultipliesTiles(uk.ac.manchester.tornado.tc.ir.Inst inst) {
        return !unrollTileLoops.getAsBoolean() && inst.opcode() instanceof Opcode.Intrinsic(var name)
                && (name.startsWith("tile.load") || name.equals("tile.mma") || name.equals("tile.binary.matmul"));
    }

    /** Whether {@code block} loads from or stores to a private array (an address derived from a private alloca). */
    private static boolean touchesPrivateArray(Block block) {
        for (var inst : block.insts()) {
            Value address = switch (inst.opcode()) {
                case Opcode.Load l -> inst.operand(0);
                case Opcode.Store st -> inst.operand(0);
                case Opcode.ArrayLoad a -> inst.operand(0);
                case Opcode.ArrayStore a -> inst.operand(0);
                default -> null;
            };
            for (int depth = 0; address instanceof Inst a && depth < 8; depth++) {
                if (a.opcode() instanceof Opcode.Alloca(var space, var element, var count) && space == uk.ac.manchester.tornado.tc.ir.AddressSpace.PRIVATE) {
                    return true;
                }
                if (!(a.opcode() instanceof Opcode.PointerOffset || a.opcode() instanceof Opcode.PointerIndex)) {
                    break;
                }
                address = a.operand(0);
            }
        }
        return false;
    }

    /** Copies the non-terminator instructions of {@code from} to the end of {@code to}, renaming through {@code env}. */
    private static void cloneInto(Block from, Block to, Map<Value, Value> env) {
        for (var inst : from.insts()) {
            if (inst.isTerminator()) {
                continue;
            }
            var copy = inst.copyShell();
            to.append(copy);
            for (var operand : inst.operands()) {
                copy.addOperand(env.getOrDefault(operand, operand));
            }
            env.put(inst, copy);
        }
    }

    private static boolean holds(IntPredicate p, long a, long b) {
        return switch (p) {
            case EQ -> a == b;
            case NE -> a != b;
            case SLT -> a < b;
            case SLE -> a <= b;
            case SGT -> a > b;
            case SGE -> a >= b;
            default -> throw new IllegalStateException("unsigned predicates are not unrolled");
        };
    }
}
