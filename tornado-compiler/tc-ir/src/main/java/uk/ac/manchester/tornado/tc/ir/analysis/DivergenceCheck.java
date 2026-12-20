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
import java.util.List;

import uk.ac.manchester.tornado.tc.ir.Diagnostic;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IntrinsicRegistry;
import uk.ac.manchester.tornado.tc.ir.Loc;
import uk.ac.manchester.tornado.tc.ir.Opcode;

/**
 * Reports convergent operations that only some threads reach: a work-group barrier under a branch
 * whose condition can differ between the threads of the work-group, or a warp, tensor-core or fragment
 * operation under a branch whose condition can differ between the lanes of a warp. The threads that
 * reach such an operation wait for threads that never arrive (a hang), or the operation reads lanes
 * that did not take part (an undefined result).
 *
 * <p>The finding is {@code TC-W4020}, a warning: the analysis ({@link Uniformity}) is conservative and
 * a kernel whose branch is uniform for reasons it cannot see (for example a value every thread loads
 * from the same address) still runs. The runtime turns it into the error {@code TC-E4020} with
 * {@code -Dtornado.tc.divergence=error}.</p>
 */
public final class DivergenceCheck {

    public static final String WARNING = "TC-W4020";
    public static final String ERROR = "TC-E4020";

    private DivergenceCheck() {
    }

    private static java.util.function.BooleanSupplier enabled = () -> true;

    /** Whether compilations run the check; the runtime sets it from {@code -Dtornado.tc.divergence} ({@code off} skips it). */
    public static void enabledFrom(java.util.function.BooleanSupplier flag) {
        enabled = java.util.Objects.requireNonNull(flag);
    }

    public static boolean enabled() {
        return enabled.getAsBoolean();
    }

    public static List<Diagnostic> run(Function function) {
        return run(function, 32);
    }

    public static List<Diagnostic> run(Function function, int warpWidth) {
        if (!appliesTo(function)) {
            return List.of();
        }
        var uniformity = new Uniformity(function, warpWidth);
        var dominators = Analyses.dominators(function);
        var found = new ArrayList<Diagnostic>();
        for (var block : function.blocks()) {
            if (!dominators.isReachable(block)) {
                continue;
            }
            var control = uniformity.control(block);
            if (control.isEmpty()) {
                continue;
            }
            for (var inst : block.insts()) {
                if (!(inst.opcode() instanceof Opcode.Intrinsic(var name)) || !isConvergent(name)) {
                    continue;
                }
                boolean barrier = name.startsWith("tornado.barrier.");
                var allowed = barrier ? Uniformity.Level.UNIFORM : Uniformity.Level.WARP_UNIFORM;
                var level = control.get().level();
                if (level.compareTo(allowed) <= 0) {
                    continue;
                }
                found.add(diagnostic(function, inst, name, barrier, control.get()));
            }
        }
        return found;
    }

    /** True for an intrinsic every thread of a work-group or warp must reach together. */
    public static boolean isConvergent(String intrinsic) {
        return CONVERGENT.computeIfAbsent(intrinsic, n -> IntrinsicRegistry.lookup(n).map(d -> d.effects().contains(IntrinsicRegistry.Effect.CONVERGENT)).orElse(false));
    }

    /** Registry lookups scan every family for the longest prefix: remember the answer per name. */
    private static final java.util.concurrent.ConcurrentHashMap<String, Boolean> CONVERGENT = new java.util.concurrent.ConcurrentHashMap<>();

    /** True when the function has a convergent operation to check. */
    public static boolean appliesTo(Function function) {
        for (var block : function.blocks()) {
            for (var inst : block.insts()) {
                if (inst.opcode() instanceof Opcode.Intrinsic(var name) && isConvergent(name)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Diagnostic diagnostic(Function function, Inst inst, String name, boolean barrier, Uniformity.Control control) {
        var what = barrier ? "work-group barrier " + name : "warp-collective operation " + name;
        var who = barrier ? "threads of a work-group" : "lanes of a warp";
        var where = branchLocation(control.branch());
        var message = what + " is reached only by the threads that take one side of a branch whose condition can differ between the " + who
                + (where.isEmpty() ? "" : " (branch at " + where + ")");
        return new Diagnostic(WARNING, message, "@" + function.name(), inst.loc());
    }

    /** Where the branch's condition was computed, else the branch itself. */
    private static String branchLocation(Inst branch) {
        Loc loc = branch.loc();
        if (!loc.isKnown() && branch.operandCount() > 0 && branch.operand(0) instanceof Inst condition) {
            loc = condition.loc();
        }
        if (!loc.isKnown()) {
            return "";
        }
        return loc.file() + ":" + loc.line();
    }
}
