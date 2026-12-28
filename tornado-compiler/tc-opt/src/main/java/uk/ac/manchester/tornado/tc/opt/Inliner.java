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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import uk.ac.manchester.tornado.tc.ir.Block;
import uk.ac.manchester.tornado.tc.ir.Diagnostic;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Immediates;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IrBuilder;
import uk.ac.manchester.tornado.tc.ir.IrModule;
import uk.ac.manchester.tornado.tc.ir.Loc;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;

/**
 * Inlines every call in a kernel: GPU kernels are compiled as one
 * function, as on the Graal path. At a call, the block is split; the callee's blocks are cloned into
 * the caller with its parameters replaced by the call's operands; each {@code ret v} becomes a branch
 * to the continuation block, whose argument replaces the call's result. Repeats until no call is left.
 *
 * <p>A helper that takes a tensor-core accumulator fragment as {@code float[]} (jitLLM's
 * {@code addTile(X, acc, ...)}) reads it with array loads; once inlined, their array is the
 * caller's fragment, a register vector. Each becomes the lane read the frontend emits for
 * {@code frag[i]} in the kernel itself.</p>
 *
 * <p>Error codes: {@code TC-E3301} callee not in the module, {@code TC-E1009} recursion,
 * {@code TC-E1020} more calls than {@link #MAX_INLINES}, {@code TC-E1010} a fragment passed to a helper and read at a non-constant index or written.</p>
 */
public final class Inliner {

    /** Calls inlined into one kernel. Helpers that call helpers multiply: this bounds the kernel's size. */
    static final int MAX_INLINES = 4096;

    private Inliner() {
    }

    public static List<Diagnostic> run(IrModule module, Function kernel) {
        var recursive = recursion(module, kernel);
        if (recursive.isPresent()) {
            return List.of(recursive.get());
        }
        int inlined = 0;
        while (true) {
            Inst call = null;
            for (var block : kernel.blocks()) {
                for (var inst : block.insts()) {
                    if (inst.opcode() instanceof Opcode.Call) {
                        call = inst;
                        break;
                    }
                }
                if (call != null) {
                    break;
                }
            }
            if (call == null) {
                return List.of();
            }
            var name = ((Opcode.Call) call.opcode()).callee();
            var callee = module.find(name);
            if (callee.isEmpty()) {
                return List.of(new Diagnostic("TC-E3301", "callee @" + name + " is not available to inline", "", call.loc()));
            }
            if (++inlined > MAX_INLINES) {
                return List.of(new Diagnostic("TC-E1020", "the kernel makes more than " + MAX_INLINES + " calls once its helpers are inlined; the next one is @" + name, "", call.loc()));
            }
            var problems = inline(kernel, call, callee.get());
            if (!problems.isEmpty()) {
                return problems;
            }
        }
    }

    /** The first call, from the kernel on, to a function that is still being called. */
    private static Optional<Diagnostic> recursion(IrModule module, Function kernel) {
        record Frame(Function function, Iterator<Inst> calls) {
        }
        var active = new HashSet<String>();
        var done = new HashSet<String>();
        var stack = new ArrayDeque<Frame>();
        stack.push(new Frame(kernel, calls(kernel)));
        active.add(kernel.name());
        while (!stack.isEmpty()) {
            var frame = stack.peek();
            if (!frame.calls().hasNext()) {
                stack.pop();
                active.remove(frame.function().name());
                done.add(frame.function().name());
                continue;
            }
            var call = frame.calls().next();
            var name = ((Opcode.Call) call.opcode()).callee();
            if (active.contains(name)) {
                return Optional.of(new Diagnostic("TC-E1009", "recursion: @" + name + " calls itself, directly or through its helpers (kernels cannot recurse)", "", call.loc()));
            }
            var callee = module.find(name);
            if (callee.isPresent() && !done.contains(name)) {
                active.add(name);
                stack.push(new Frame(callee.get(), calls(callee.get())));
            }
        }
        return Optional.empty();
    }

    private static Iterator<Inst> calls(Function function) {
        return function.blocks().stream().flatMap(b -> b.insts().stream()).filter(i -> i.opcode() instanceof Opcode.Call).iterator();
    }

    private static List<Diagnostic> inline(Function caller, Inst call, Function callee) {
        var block = call.block().orElseThrow();
        var prefix = "inl" + caller.blocks().size() + "." + shortName(callee.name()) + ".";
        var continuation = caller.newBlock(prefix + "ret");
        if (call.producesValue()) {
            var result = continuation.addArg(call.type(), call.name());
            call.replaceAllUsesWith(result);
        }
        var insts = block.insts();
        var after = new ArrayList<>(insts.subList(insts.indexOf(call) + 1, insts.size()));
        for (var inst : after) {
            inst.moveToEnd(continuation);
        }

        Map<Value, Value> values = new IdentityHashMap<>();
        Map<Block, Block> blocks = new IdentityHashMap<>();
        for (int i = 0; i < callee.params().size(); i++) {
            values.put(callee.params().get(i), call.operand(i));
        }
        // Pass 1: blocks, block arguments and instruction shells (operands may refer forward).
        // Insertion order, not identity-hash order: pass 2 fills the users lists that later passes walk,
        // so the order here decides the generated code, which must be the same in every run.
        Map<Inst, Inst> clones = new LinkedHashMap<>();
        for (var original : callee.blocks()) {
            var copy = caller.newBlock(prefix + original.label());
            blocks.put(original, copy);
            original.attributes().forEach(copy::addAttribute);
            if (original != callee.entry()) {
                for (var arg : original.args()) {
                    values.put(arg, copy.addArg(arg.type(), arg.name()));
                }
            }
            for (var inst : original.insts()) {
                // A return becomes the branch to the continuation; everything else is copied as it is.
                var clone = inst.opcode() instanceof Opcode.Return ? new Inst(new Opcode.Branch(), Type.VOID) : inst.copyShell();
                clone.setLoc(inst.loc().isKnown() ? inst.loc() : call.loc());
                copy.append(clone);
                clones.put(inst, clone);
                values.put(inst, clone);
            }
        }
        // Pass 2: operands and successors.
        for (var entry : clones.entrySet()) {
            var inst = entry.getKey();
            var clone = entry.getValue();
            if (inst.opcode() instanceof Opcode.Return) {
                clone.addSuccessor(continuation, inst.operands().stream().map(values::get).toList());
                continue;
            }
            for (var operand : inst.operands()) {
                clone.addOperand(values.get(operand));
            }
            for (var s : inst.successors()) {
                clone.addSuccessor(blocks.get(s.target()), s.args().stream().map(values::get).toList());
            }
        }
        call.erase();
        new IrBuilder(block).at(Loc.UNKNOWN).br(blocks.get(callee.entry()), List.of());
        return fragmentAccesses(List.copyOf(clones.values()));
    }

    /** The inlined array accesses whose array is now a fragment (a vector): loads become lane reads. */
    private static List<Diagnostic> fragmentAccesses(List<Inst> clones) {
        var problems = new ArrayList<Diagnostic>();
        for (var inst : clones) {
            boolean load = inst.opcode() instanceof Opcode.ArrayLoad;
            boolean store = inst.opcode() instanceof Opcode.ArrayStore;
            if (!(load || store) || !(inst.operand(0).type() instanceof Type.VectorType(var element, var length))) {
                continue;
            }
            if (store) {
                problems.add(new Diagnostic("TC-E1010", "an MMA fragment passed to a helper cannot be written there; return the new fragment from the helper instead", "",
                        inst.loc()));
            } else if (!(inst.operand(1) instanceof Inst c && c.opcode() instanceof Opcode.ConstInt(var lane)) || lane < 0 || lane >= length) {
                problems.add(new Diagnostic("TC-E1010", "fragment elements can only be read at a constant index within the fragment (also in a helper it is passed to)", "",
                        inst.loc()));
            } else {
                var read = IrBuilder.insertingBefore(inst).at(inst.loc()).intrinsic("tornado.vector.lane", Immediates.of("lane", lane), element, List.of(inst.operand(0)));
                inst.replaceAllUsesWith(read);
                inst.erase();
            }
        }
        return problems;
    }

    private static String shortName(String name) {
        var dot = name.lastIndexOf('.');
        var base = dot >= 0 ? name.substring(dot + 1) : name;
        var underscore = base.lastIndexOf('_');
        return underscore > 0 ? base.substring(0, underscore) : base;
    }
}
