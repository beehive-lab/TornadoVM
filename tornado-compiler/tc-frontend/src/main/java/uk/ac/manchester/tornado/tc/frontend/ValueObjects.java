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
 * Scalarization: replaces objects reduced to their fields ({@link uk.ac.manchester.tornado.tc.ir.Type.ValueType})
 * by those fields, once the kernel's calls are inlined. These are value objects of JEP 401 value
 * classes (see {@link ValueClasses}), which have no identity and whose strictly-initialized final fields cannot change,
 * and identity objects the kernel allocates that {@link EscapeAnalysis} keeps in the kernel. Neither can be observed other than through its fields, so
 * every such value -- made by {@code tornado.value.make}, changed field by field by
 * {@code tornado.value.with}, or merged at a block argument -- is just the list of its field values:
 * each {@code tornado.value.get} becomes the field's value, and each block argument becomes one
 * argument per scalar field. Code generation never sees an object.
 *
 * <p>Error code: {@code TC-E1015} such a value used where it cannot be split (returned from the
 * kernel, passed to a call that was not inlined, printed or stored).</p>
 *
 * <p>For value objects this is JEP 401's <em>reference scalarization</em>, done for every reference
 * rather than at the JVM's discretion: a kernel has no heap to keep a value object in, and nothing in
 * it can tell a scalarized reference from a pointer.</p>
 */
public final class ValueObjects {

    private ValueObjects() {
    }

    /** Whether {@code function} has any object reduced to its fields. */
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

    /**
     * A value object split into its fields: a field is a value ({@link Leaf}) or, for a value object
     * inside a value object, a nested {@link Fields}.
     */
    private sealed interface Node permits Leaf, Fields {
    }

    private record Leaf(Value value) implements Node {
    }

    private record Fields(List<Node> fields) implements Node {
    }

    public static List<Diagnostic> run(Function function) {
        var problems = new ArrayList<Diagnostic>();
        Map<Value, Fields> split = new IdentityHashMap<>();

        // Block arguments first: a loop header's argument is used before its back edge's value is made.
        // Each becomes one argument per scalar field, nested value objects included.
        Map<Block, List<BlockArg>> splitArgs = new IdentityHashMap<>();
        for (var block : function.blocks()) {
            for (var arg : List.copyOf(block.args())) {
                if (!(arg.type() instanceof Type.ValueType value)) {
                    continue;
                }
                if (block == function.entry()) {
                    problems.add(escape(function, "a value object (" + value.className() + ") is a parameter of a function that was not inlined", null));
                    continue;
                }
                splitArgs.computeIfAbsent(block, b -> new ArrayList<>()).add(arg);
                split.put(arg, (Fields) arguments(block, value, arg.name().isEmpty() ? "v" : arg.name()));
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
                        split.put(inst, new Fields(inst.operands().stream().map(o -> node(split, o)).toList()));
                        made.add(inst);
                    }
                    case Translator.VALUE_WITH -> {
                        var value = (Type.ValueType) inst.type();
                        var fields = new ArrayList<>(fieldsOf(split, inst.operand(0)).fields());
                        fields.set(value.index(inst.immediates().requireString("field")), node(split, inst.operand(1)));
                        split.put(inst, new Fields(fields));
                        made.add(inst);
                    }
                    case Translator.VALUE_GET -> {
                        var value = (Type.ValueType) inst.operand(0).type();
                        var field = fieldsOf(split, inst.operand(0)).fields().get(value.index(inst.immediates().requireString("field")));
                        if (field instanceof Leaf(var v)) {
                            inst.replaceAllUsesWith(v);
                            inst.erase();
                        } else {
                            split.put(inst, (Fields) field); // a value object inside one: removed with the others
                            made.add(inst);
                        }
                    }
                    default -> {
                        if (inst.opcode() instanceof Opcode.Select && inst.type() instanceof Type.ValueType) {
                            split.put(inst, (Fields) select(IrBuilder.insertingBefore(inst), inst.operand(0), node(split, inst.operand(1)), node(split, inst.operand(2))));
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

        // Edges into blocks whose arguments were split: the kept arguments, then each value's scalar fields.
        for (var block : function.blocks()) {
            var term = block.terminator();
            if (term.isEmpty()) {
                continue;
            }
            for (int s = 0; s < term.get().successors().size(); s++) {
                var successor = term.get().successors().get(s);
                var values = splitArgs.get(successor.target());
                if (values == null) {
                    continue;
                }
                var target = successor.target();
                var old = successor.args();
                var kept = new ArrayList<Value>();
                var parts = new ArrayList<Value>();
                for (int i = 0; i < old.size(); i++) {
                    if (values.contains(target.args().get(i))) {
                        leaves(fieldsOf(split, old.get(i)), parts);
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

        // Constructors, with-chains and nested gets are dead now: their users were gets, edges and each other.
        for (int k = made.size() - 1; k >= 0; k--) {
            var inst = made.get(k);
            if (inst.hasUses()) {
                problems.add(escape(function, "a value object is still used after it was split into its fields", inst.users().get(0)));
            } else {
                inst.erase();
            }
        }
        // Drop the split arguments; a @Parallel header's induction variable keeps naming the same argument.
        splitArgs.forEach((block, values) -> {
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
        if (problems.isEmpty() && uses(function)) {
            problems.add(escape(function, "a value object could not be split into its fields", null));
        }
        return problems;
    }

    /** New block arguments for the scalar fields of a value object of type {@code value}, named after the field path. */
    private static Node arguments(Block block, Type type, String name) {
        if (type instanceof Type.ValueType value) {
            return new Fields(value.fields().stream().map(f -> arguments(block, f.type(), name + "_" + f.name())).toList());
        }
        return new Leaf(block.addArg(type, name));
    }

    /** {@code c ? a : b} field by field. */
    private static Node select(IrBuilder b, Value condition, Node ifTrue, Node ifFalse) {
        if (ifTrue instanceof Leaf(var x) && ifFalse instanceof Leaf(var y)) {
            return new Leaf(b.select(condition, x, y));
        }
        var t = ((Fields) ifTrue).fields();
        var f = ((Fields) ifFalse).fields();
        var fields = new ArrayList<Node>();
        for (int k = 0; k < t.size(); k++) {
            fields.add(select(b, condition, t.get(k), f.get(k)));
        }
        return new Fields(fields);
    }

    private static void leaves(Node node, List<Value> out) {
        switch (node) {
            case Leaf(var v) -> out.add(v);
            case Fields(var fields) -> fields.forEach(f -> leaves(f, out));
        }
    }

    private static Node node(Map<Value, Fields> split, Value value) {
        return value.type() instanceof Type.ValueType ? fieldsOf(split, value) : new Leaf(value);
    }

    private static Fields fieldsOf(Map<Value, Fields> split, Value value) {
        var fields = split.get(value);
        if (fields == null) {
            throw new IllegalStateException("value object " + value + " used before it is made");
        }
        return fields;
    }

    private static Diagnostic escape(Function function, String message, Inst at) {
        return new Diagnostic("TC-E1015", message, "@" + function.name(), at == null ? uk.ac.manchester.tornado.tc.ir.Loc.UNKNOWN : at.loc());
    }
}
