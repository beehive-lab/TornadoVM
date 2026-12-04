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
package uk.ac.manchester.tornado.tc.frontend;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import uk.ac.manchester.tornado.tc.ir.Attribute;
import uk.ac.manchester.tornado.tc.ir.Block;
import uk.ac.manchester.tornado.tc.ir.BlockArg;
import uk.ac.manchester.tornado.tc.ir.Diagnostic;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IrBuilder;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;
import uk.ac.manchester.tornado.tc.ir.analysis.DominatorTree;

/**
 * Splits value objects (JEP 401 value classes, see {@link ValueClasses}) into their fields, once the
 * kernel's calls are inlined. A value object has no identity and cannot change, so every value of a
 * value class -- made by {@code tornado.value.make}, changed field by field in its constructor by
 * {@code tornado.value.with}, or merged at a block argument -- is just the list of its field values:
 * each {@code tornado.value.get} becomes the field's value, and each block argument of a value class
 * becomes one argument per field. No escape analysis is needed, and code generation never sees an
 * object.
 *
 * <p>Error code: {@code TC-E1015} a value object used where it cannot be split (returned from the
 * kernel, passed to a call that was not inlined, printed or stored).</p>
 */
public final class ValueObjects {

    private ValueObjects() {
    }

    /** Whether {@code function} has any value of a value class. */
    public static boolean uses(Function function) {
        for (var block : function.blocks()) {
            for (var arg : block.args()) {
                if (arg.type() instanceof Type.ValueType) {
                    return true;
                }
            }
            for (var inst : block.insts()) {
                if (inst.type() instanceof Type.ValueType) {
                    return true;
                }
            }
        }
        return false;
    }

    public static List<Diagnostic> run(Function function) {
        var problems = new ArrayList<Diagnostic>();
        Map<Value, List<Value>> fields = new IdentityHashMap<>();

        // Block arguments first: a loop header's argument is used before its back edge's value is made.
        Map<Block, List<BlockArg>> split = new IdentityHashMap<>();
        for (var block : function.blocks()) {
            for (var arg : List.copyOf(block.args())) {
                if (!(arg.type() instanceof Type.ValueType value)) {
                    continue;
                }
                if (block == function.entry()) {
                    problems.add(escape(function, "a value object (" + value.className() + ") is a parameter of a function that was not inlined", null));
                    continue;
                }
                split.computeIfAbsent(block, b -> new ArrayList<>()).add(arg);
                var parts = new ArrayList<Value>();
                for (var field : value.fields()) {
                    parts.add(block.addArg(field.type(), (arg.name().isEmpty() ? "v" : arg.name()) + "_" + field.name()));
                }
                fields.put(arg, parts);
            }
        }
        if (!problems.isEmpty()) {
            return problems;
        }

        // Instructions in dominator order, so every value object is split before its uses (block arguments
        // aside, split above).
        var made = new ArrayList<Inst>();
        for (var block : new DominatorTree(function).reversePostorder()) {
            for (var inst : List.copyOf(block.insts())) {
                var name = inst.opcode() instanceof Opcode.Intrinsic(var n) ? n : "";
                switch (name) {
                    case Translator.VALUE_MAKE -> {
                        fields.put(inst, List.copyOf(inst.operands()));
                        made.add(inst);
                    }
                    case Translator.VALUE_WITH -> {
                        var value = (Type.ValueType) inst.type();
                        var parts = new ArrayList<>(fieldsOf(fields, inst.operand(0)));
                        parts.set(value.index(inst.immediates().requireString("field")), inst.operand(1));
                        fields.put(inst, parts);
                        made.add(inst);
                    }
                    case Translator.VALUE_GET -> {
                        var value = (Type.ValueType) inst.operand(0).type();
                        inst.replaceAllUsesWith(fieldsOf(fields, inst.operand(0)).get(value.index(inst.immediates().requireString("field"))));
                        inst.erase();
                    }
                    default -> {
                        if (inst.opcode() instanceof Opcode.Select && inst.type() instanceof Type.ValueType value) {
                            var b = IrBuilder.insertingBefore(inst);
                            var ifTrue = fieldsOf(fields, inst.operand(1));
                            var ifFalse = fieldsOf(fields, inst.operand(2));
                            var parts = new ArrayList<Value>();
                            for (int k = 0; k < value.fields().size(); k++) {
                                parts.add(b.select(inst.operand(0), ifTrue.get(k), ifFalse.get(k)));
                            }
                            fields.put(inst, parts);
                            made.add(inst);
                        } else if (inst.successors().isEmpty() && inst.operands().stream().anyMatch(o -> o.type() instanceof Type.ValueType)) {
                            problems.add(escape(function, "a value object is used by '" + inst.opcode().mnemonic() + "', which cannot take one apart into its fields", inst));
                        }
                    }
                }
            }
        }
        if (!problems.isEmpty()) {
            return problems;
        }

        // Edges into blocks whose arguments were split: the kept arguments, then each value's fields.
        for (var block : function.blocks()) {
            var term = block.terminator();
            if (term.isEmpty()) {
                continue;
            }
            for (int s = 0; s < term.get().successors().size(); s++) {
                var successor = term.get().successors().get(s);
                var values = split.get(successor.target());
                if (values == null) {
                    continue;
                }
                var target = successor.target();
                var old = successor.args();
                var kept = new ArrayList<Value>();
                var parts = new ArrayList<Value>();
                for (int i = 0; i < old.size(); i++) {
                    if (values.contains(target.args().get(i))) {
                        parts.addAll(fieldsOf(fields, old.get(i)));
                    } else {
                        kept.add(old.get(i));
                    }
                }
                kept.addAll(parts);
                term.get().setSuccessorArgs(s, kept);
            }
        }
        for (var block : function.blocks()) {
            if (block.terminator().isPresent() && block.terminator().get().operands().stream().anyMatch(o -> o.type() instanceof Type.ValueType)) {
                problems.add(escape(function, "a value object is returned from or branched on in the kernel", block.terminator().get()));
            }
        }
        if (!problems.isEmpty()) {
            return problems;
        }

        // Drop the split arguments; a @Parallel header's induction variable keeps naming the same argument.
        split.forEach((block, values) -> {
            var indices = values.stream().map(v -> block.args().indexOf(v)).toList();
            for (var attribute : List.copyOf(block.attributes())) {
                if (attribute.name().equals("parallel") && attribute.values().has("iv")) {
                    int iv = attribute.integer("iv");
                    int shifted = iv - (int) indices.stream().filter(i -> i < iv).count();
                    block.removeAttribute("parallel");
                    block.addAttribute(Attribute.of("parallel", "iv", shifted));
                }
            }
            values.forEach(block::removeArg);
        });
        // Constructors and with-chains are dead now: each made value's users were gets, edges and other made values.
        for (int k = made.size() - 1; k >= 0; k--) {
            var inst = made.get(k);
            if (inst.hasUses()) {
                problems.add(escape(function, "a value object is still used after it was split into its fields", inst.users().get(0)));
            } else {
                inst.erase();
            }
        }
        if (problems.isEmpty() && uses(function)) {
            problems.add(escape(function, "a value object could not be split into its fields", null));
        }
        return problems;
    }

    private static List<Value> fieldsOf(Map<Value, List<Value>> fields, Value value) {
        var parts = fields.get(value);
        if (parts == null) {
            throw new IllegalStateException("value object " + value + " used before it is made");
        }
        return parts;
    }

    private static Diagnostic escape(Function function, String message, Inst at) {
        return new Diagnostic("TC-E1015", message, "@" + function.name(), at == null ? uk.ac.manchester.tornado.tc.ir.Loc.UNKNOWN : at.loc());
    }
}
