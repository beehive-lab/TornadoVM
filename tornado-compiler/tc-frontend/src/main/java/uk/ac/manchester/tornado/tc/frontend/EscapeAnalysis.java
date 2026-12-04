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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import uk.ac.manchester.tornado.tc.ir.Attribute;
import uk.ac.manchester.tornado.tc.ir.Block;
import uk.ac.manchester.tornado.tc.ir.BlockArg;
import uk.ac.manchester.tornado.tc.ir.Diagnostic;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Immediates;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IrBuilder;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;
import uk.ac.manchester.tornado.tc.ir.analysis.DominatorTree;

/**
 * Escape analysis for the objects a kernel allocates ({@code tornado.object.new}), once its calls are
 * inlined. An object that never leaves the kernel -- it is only read and written through its fields,
 * and its references only flow through locals, branches and loops -- is reduced to its fields
 * ({@link Type.ValueType}), which {@link ValueObjects} then splits into plain values. Any other use
 * (stored into memory or another object, passed to a call, returned, printed) is an escape: the kernel
 * is refused with TC-E1011, which says where.
 *
 * <p>Each allocation's references are followed through block arguments and selects. Two cases are
 * reduced:</p>
 * <ul>
 * <li><b>One object per reference</b>: every reference to the object sees only that allocation. Its
 * fields may then be changed anywhere, as in Java: the object's state becomes an SSA variable (each
 * field write makes a new state, each read reads the current one), built over the CFG as in Braun et
 * al., "Simple and Efficient Construction of Static Single Assignment Form" (CC 2013).</li>
 * <li><b>Merged objects</b>: a reference that may be one of several allocations ({@code c ? a : b}, or
 * {@code z = z.next()} in a loop). Which object it is cannot be told, so writing through it is refused;
 * but an object whose fields are all written before any other use of it (an object built by its
 * constructor and only read afterwards, such as a record) cannot be told apart from its field values,
 * so the reference is replaced by them.</li>
 * </ul>
 * <p>Graal's partial escape analysis also materialises objects that escape on some paths only; TC has
 * no heap objects on the device, so an object that escapes anywhere is refused.</p>
 */
public final class EscapeAnalysis {

    private EscapeAnalysis() {
    }

    public static boolean uses(Function function) {
        for (var block : function.blocks()) {
            for (var inst : block.insts()) {
                if (isAllocation(inst)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isAllocation(Value value) {
        return value instanceof Inst inst && inst.opcode() instanceof Opcode.Intrinsic(var name) && name.equals(Translator.OBJECT_NEW);
    }

    public static List<Diagnostic> run(Function function) {
        return new EscapeAnalysis.Run(function).run();
    }

    private static final class Run {
        private final Function function;
        private final List<Diagnostic> problems = new ArrayList<>();
        /** Every reference to an allocated object: the allocations it may be. */
        private final Map<Value, Set<Inst>> pointsTo = new java.util.LinkedHashMap<>(); // IR values have identity equality; insertion order keeps diagnostics stable
        /** The edges into each block, built once (the passes change edge arguments, not targets). */
        private final Map<Block, List<Edge>> edgesInto = new IdentityHashMap<>();
        private DominatorTree dominators;

        Run(Function function) {
            this.function = function;
        }

        List<Diagnostic> run() {
            // The inliner leaves a callee's continuation unreachable when the callee never returns: remove
            // such blocks first, so every pass below sees the same edges.
            removeUnreachable(function);
            for (var block : function.blocks()) {
                block.terminator().ifPresent(term -> {
                    for (int s = 0; s < term.successors().size(); s++) {
                        edgesInto.computeIfAbsent(term.successors().get(s).target(), k -> new ArrayList<>()).add(new Edge(term, s));
                    }
                });
            }
            var sites = new ArrayList<Inst>();
            for (var block : function.blocks()) {
                for (var inst : block.insts()) {
                    if (isAllocation(inst)) {
                        sites.add(inst);
                    }
                }
            }
            followReferences(sites);
            if (!problems.isEmpty()) {
                return problems;
            }
            dominators = new DominatorTree(function);
            for (var group : groups(sites)) {
                var shape = shape(group.get(0));
                if (group.stream().anyMatch(s -> !s.type().equals(group.get(0).type()))) {
                    problems.add(escape(group.get(0), "objects of different classes are merged into one reference"));
                    continue;
                }
                if (group.size() == 1 && references(group).stream().allMatch(r -> pointsTo.get(r).size() == 1)) {
                    reduceOneObject(group.get(0), shape);
                } else {
                    reduceMergedObjects(group, shape);
                }
            }
            return problems;
        }

        // ------------------------------------------------------------ references and escapes

        private void followReferences(List<Inst> sites) {
            var work = new ArrayDeque<Value>();
            for (var site : sites) {
                pointsTo.put(site, identitySet(List.of(site)));
                work.add(site);
            }
            while (!work.isEmpty()) {
                var reference = work.poll();
                for (var user : distinct(reference.users())) {
                    if (user.opcode() instanceof Opcode.FieldLoad && user.operand(0) == reference) {
                        continue;
                    }
                    if (user.opcode() instanceof Opcode.FieldStore && user.operand(0) == reference && user.operand(1) != reference) {
                        continue;
                    }
                    if (user.opcode() instanceof Opcode.Select && user.operand(0) != reference) {
                        flow(reference, user, work);
                        continue;
                    }
                    if (!user.successors().isEmpty() && !user.operands().contains(reference)) {
                        for (var successor : user.successors()) {
                            for (int i = 0; i < successor.args().size(); i++) {
                                if (successor.args().get(i) == reference) {
                                    flow(reference, successor.target().args().get(i), work);
                                }
                            }
                        }
                        continue;
                    }
                    problems.add(escape(anySite(reference), "it escapes through '" + user.opcode().mnemonic() + "'" + where(user)));
                }
            }
            // A merge with a reference that is not one of the kernel's objects (an object argument, say).
            for (var reference : List.copyOf(pointsTo.keySet())) {
                for (var incoming : incoming(reference)) {
                    if (!pointsTo.containsKey(incoming)) {
                        problems.add(escape(anySite(reference), "it is merged with an object that the kernel did not allocate"));
                    }
                }
            }
        }

        private void flow(Value from, Value to, ArrayDeque<Value> work) {
            var set = pointsTo.computeIfAbsent(to, k -> identitySet(List.of()));
            if (set.addAll(pointsTo.get(from))) {
                work.add(to);
            }
        }

        /** The values a block argument or select may take. */
        private List<Value> incoming(Value reference) {
            var values = new ArrayList<Value>();
            if (reference instanceof BlockArg arg) {
                int index = arg.block().args().indexOf(arg);
                for (var edge : edgesInto(arg.block())) {
                    values.add(edge.term().successors().get(edge.successor()).args().get(index));
                }
            } else if (reference instanceof Inst inst && inst.opcode() instanceof Opcode.Select) {
                values.add(inst.operand(1));
                values.add(inst.operand(2));
            }
            return values;
        }

        /** Allocations that share a reference, as groups (an allocation no reference merges is alone). */
        private List<List<Inst>> groups(List<Inst> sites) {
            var parent = new IdentityHashMap<Inst, Inst>();
            sites.forEach(s -> parent.put(s, s));
            for (var set : pointsTo.values()) {
                Inst first = null;
                for (var site : set) {
                    if (first == null) {
                        first = site;
                    } else {
                        parent.put(root(parent, site), root(parent, first));
                    }
                }
            }
            var groups = new LinkedHashMap<Inst, List<Inst>>();
            for (var site : sites) {
                groups.computeIfAbsent(root(parent, site), k -> new ArrayList<>()).add(site);
            }
            return List.copyOf(groups.values());
        }

        private static Inst root(Map<Inst, Inst> parent, Inst site) {
            while (parent.get(site) != site) {
                site = parent.get(site);
            }
            return site;
        }

        /** The references that may be one of {@code group}'s allocations. */
        private List<Value> references(List<Inst> group) {
            return pointsTo.entrySet().stream().filter(e -> e.getValue().stream().anyMatch(group::contains)).map(Map.Entry::getKey).toList();
        }

        private static Type.ValueType shape(Inst site) {
            var names = site.immediates().requireString("fields");
            var fields = new ArrayList<Type.ValueType.Field>();
            if (!names.isEmpty()) {
                var split = names.split(",");
                for (int k = 0; k < split.length; k++) {
                    fields.add(new Type.ValueType.Field(split[k], site.operand(k).type()));
                }
            }
            return new Type.ValueType(((Type.ObjectType) site.type()).className(), fields);
        }

        // ------------------------------------------------------------ one object per reference

        /**
         * Every reference sees only {@code site}: the aliases become the allocation itself, and its state
         * an SSA variable, with a new value at each field write.
         */
        private void reduceOneObject(Inst site, Type.ValueType shape) {
            for (var alias : references(List.of(site))) {
                if (alias == site) {
                    continue;
                }
                alias.replaceAllUsesWith(site);
                if (alias instanceof BlockArg arg) {
                    removeArgument(arg);
                } else {
                    ((Inst) alias).erase();
                }
            }
            for (var user : distinct(site.users())) {
                var field = user.opcode() instanceof Opcode.FieldLoad(var f) ? f : user.opcode() instanceof Opcode.FieldStore(var f) ? f : null;
                if (field != null && shape.index(field) < 0) {
                    problems.add(escape(site, "it has no field " + field));
                    return;
                }
            }
            new StateVariable(site, shape).build();
            site.erase();
        }

        /** The state of one object, as an SSA variable over the CFG (Braun et al.). */
        private final class StateVariable {
            private final Inst site;
            private final Type.ValueType shape;
            private final Map<Block, Value> atEntry = new IdentityHashMap<>();
            private final Map<Block, Value> atExit = new IdentityHashMap<>();
            private final Map<Block, BlockArg> incomplete = new IdentityHashMap<>();
            private final Set<Block> filled = Collections.newSetFromMap(new IdentityHashMap<>());
            private final Set<Block> sealed = Collections.newSetFromMap(new IdentityHashMap<>());
            private final List<BlockArg> made = new ArrayList<>();
            private final Map<Block, List<Edge>> edges = new IdentityHashMap<>();
            private Value undefined;

            StateVariable(Inst site, Type.ValueType shape) {
                this.site = site;
                this.shape = shape;
            }

            void build() {
                var order = dominators.reversePostorder();
                for (var block : order) {
                    edges.put(block, edgesInto(block));
                }
                seal(function.entry());
                for (var block : order) {
                    Value current = null;
                    for (var inst : List.copyOf(block.insts())) {
                        if (inst == site) {
                            current = IrBuilder.insertingBefore(site).intrinsic(Translator.VALUE_MAKE, shape, site.operands());
                        } else if (inst.opcode() instanceof Opcode.FieldLoad(var field) && inst.operand(0) == site) {
                            current = current != null ? current : readEntry(block);
                            var get = IrBuilder.insertingBefore(inst).intrinsic(Translator.VALUE_GET, Immediates.of("field", field), inst.type(), List.of(current));
                            inst.replaceAllUsesWith(get);
                            inst.erase();
                        } else if (inst.opcode() instanceof Opcode.FieldStore(var field) && inst.operand(0) == site) {
                            current = current != null ? current : readEntry(block);
                            current = IrBuilder.insertingBefore(inst).intrinsic(Translator.VALUE_WITH, Immediates.of("field", field), shape, List.of(current, inst.operand(1)));
                            inst.erase();
                        }
                    }
                    if (current != null) {
                        atExit.put(block, current);
                    }
                    filled.add(block);
                    for (var successor : block.successors()) {
                        if (!sealed.contains(successor) && edges.getOrDefault(successor, List.of()).stream().allMatch(e -> filled.contains(e.term().block().orElseThrow()))) {
                            seal(successor);
                        }
                    }
                }
                removeTrivial();
            }

            private Value readExit(Block block) {
                var value = atExit.get(block);
                return value != null ? value : readEntry(block);
            }

            private Value readEntry(Block block) {
                var known = atEntry.get(block);
                if (known != null) {
                    return known;
                }
                var into = edges.getOrDefault(block, List.of());
                Value value;
                if (!sealed.contains(block)) {
                    var arg = newArgument(block);
                    incomplete.put(block, arg);
                    value = arg;
                } else if (into.isEmpty()) {
                    value = undefined(); // a path that never reaches the allocation: never read
                } else if (into.size() == 1) {
                    value = readExit(into.get(0).term().block().orElseThrow());
                } else {
                    var arg = newArgument(block);
                    atEntry.put(block, arg);
                    addOperands(block, arg);
                    value = arg;
                }
                atEntry.put(block, value);
                return value;
            }

            private BlockArg newArgument(Block block) {
                var arg = block.addArg(shape, site.name().isEmpty() || site.name().chars().allMatch(Character::isDigit) ? "obj" : site.name());
                made.add(arg);
                return arg;
            }

            private void addOperands(Block block, BlockArg arg) {
                for (var edge : edges.get(block)) {
                    edge.term().addSuccessorArg(edge.successor(), readExit(edge.term().block().orElseThrow()));
                }
            }

            private void seal(Block block) {
                if (!sealed.add(block)) {
                    return;
                }
                var arg = incomplete.remove(block);
                if (arg != null) {
                    addOperands(block, arg);
                }
            }

            private Value undefined() {
                if (undefined == null) {
                    var entry = function.entry();
                    var b = entry.insts().isEmpty() ? new IrBuilder(entry) : IrBuilder.insertingBefore(entry.insts().get(0));
                    var zeros = new ArrayList<Value>();
                    for (var field : shape.fields()) {
                        zeros.add(zero(b, field.type()));
                    }
                    undefined = b.intrinsic(Translator.VALUE_MAKE, shape, zeros);
                }
                return undefined;
            }

            /** Removes the state arguments whose incoming values are all one value (or the argument itself). */
            private void removeTrivial() {
                boolean changed = true;
                while (changed) {
                    changed = false;
                    for (var arg : List.copyOf(made)) {
                        if (arg.block().args().indexOf(arg) < 0) {
                            continue;
                        }
                        Value same = null;
                        boolean trivial = true;
                        for (var value : incoming(arg)) {
                            if (value == arg || value == same) {
                                continue;
                            }
                            if (same != null) {
                                trivial = false;
                                break;
                            }
                            same = value;
                        }
                        if (trivial && same != null) {
                            arg.replaceAllUsesWith(same);
                            removeArgument(arg);
                            made.remove(arg);
                            changed = true;
                        }
                    }
                }
            }
        }

        // ------------------------------------------------------------ merged objects

        /**
         * References that may be one of several allocations: allowed when each object is written only
         * before anything else uses it (its constructor), so that it is indistinguishable from its
         * field values; every reference is then replaced by those values.
         */
        private void reduceMergedObjects(List<Inst> group, Type.ValueType shape) {
            var references = references(group);
            var loads = new ArrayList<Inst>();
            for (var reference : references) {
                for (var user : distinct(reference.users())) {
                    if (user.opcode() instanceof Opcode.FieldStore && user.operand(0) != reference) {
                        continue;
                    }
                    if (user.opcode() instanceof Opcode.FieldStore && !group.contains(reference)) {
                        problems.add(escape(group.get(0), "a field is written through a reference that may be one of several objects" + where(user)
                                + "; only objects that are not changed once they are shared can be merged (as records are)"));
                        return;
                    }
                    if (user.opcode() instanceof Opcode.FieldLoad(var field)) {
                        if (shape.index(field) < 0) {
                            problems.add(escape(group.get(0), "it has no field " + field));
                            return;
                        }
                        loads.add(user);
                    }
                }
            }
            for (var site : group) {
                var stores = distinct(site.users()).stream().filter(u -> u.opcode() instanceof Opcode.FieldStore && u.operand(0) == site).toList();
                // Another reference can only get the object through a use of the allocation itself (an edge
                // or a select): if every write comes before each such use, nothing can see the object change.
                var reads = distinct(site.users()).stream().filter(u -> !(u.opcode() instanceof Opcode.FieldStore && u.operand(0) == site)).toList();
                for (var store : stores) {
                    for (var read : reads) {
                        if (!dominates(store, read)) {
                            problems.add(escape(site, mergedTooEarly(site, store, read)));
                            return;
                        }
                    }
                }
            }
            // Each allocation becomes its constructed value; the references carry values.
            var blockIndex = new IdentityHashMap<Block, Integer>();
            dominators.reversePostorder().forEach(b -> blockIndex.put(b, blockIndex.size()));
            for (var site : group) {
                Value state = IrBuilder.insertingBefore(site).intrinsic(Translator.VALUE_MAKE, shape, site.operands());
                var stores = new ArrayList<>(distinct(site.users()).stream().filter(u -> u.opcode() instanceof Opcode.FieldStore && u.operand(0) == site).toList());
                var position = new IdentityHashMap<Inst, Long>();
                for (var store : stores) {
                    var block = store.block().orElseThrow();
                    position.put(store, (long) blockIndex.get(block) << 32 | block.insts().indexOf(store));
                }
                stores.sort(Comparator.comparingLong(position::get));
                for (var store : stores) {
                    var field = ((Opcode.FieldStore) store.opcode()).field();
                    state = IrBuilder.insertingBefore(store).intrinsic(Translator.VALUE_WITH, Immediates.of("field", field), shape, List.of(state, store.operand(1)));
                    store.erase();
                }
                site.replaceAllUsesWith(state);
                site.erase();
            }
            for (var reference : references) {
                if (!group.contains(reference)) {
                    reference.setType(shape);
                }
            }
            for (var load : loads) {
                var field = ((Opcode.FieldLoad) load.opcode()).field();
                var get = IrBuilder.insertingBefore(load).intrinsic(Translator.VALUE_GET, Immediates.of("field", field), load.type(), List.of(load.operand(0)));
                load.replaceAllUsesWith(get);
                load.erase();
            }
        }

        /**
         * Why a merged allocation is refused: its {@code store} does not come before {@code read}, a use of
         * the allocation itself. A merged object is replaced by its final field values, so it must be
         * complete before anything reads it or it reaches the merge.
         */
        private String mergedTooEarly(Inst site, Inst store, Inst read) {
            var field = ((Opcode.FieldStore) store.opcode()).field();
            var rule = "; an object merged with others (by ?: or a branch) must be built by plain field writes, all before any other use, as record constructors are";
            if (read.opcode() instanceof Opcode.FieldLoad(var loaded) && read.operand(0) == site) {
                return "field " + loaded + " is read" + where(read) + " before field " + field + " is written" + where(store) + rule;
            }
            if (read.block().orElseThrow() != store.block().orElseThrow() && !dominators.dominates(store.block().orElseThrow(), read.block().orElseThrow())) {
                return "field " + field + " is written on only some paths" + where(store) + " before the object is used or merged" + where(read) + rule;
            }
            return "it is changed" + where(store) + " after it may have been shared" + where(read) + rule;
        }

        private static Value zero(IrBuilder b, Type type) {
            return switch (type) {
                case Type.VectorType vec -> b.intrinsic("tornado.vector.make", vec, Collections.nCopies(vec.length(), zero(b, vec.element())));
                case Type.FloatType f -> b.constFloat(f, 0.0);
                default -> b.constInt(type, 0);
            };
        }

        private boolean dominates(Inst a, Inst b) {
            var blockA = a.block().orElseThrow();
            var blockB = b.block().orElseThrow();
            if (blockA == blockB) {
                return blockA.insts().indexOf(a) < blockA.insts().indexOf(b);
            }
            return dominators.dominates(blockA, blockB);
        }

        // ------------------------------------------------------------ helpers

        private record Edge(Inst term, int successor) {
        }

        private List<Edge> edgesInto(Block block) {
            return edgesInto.getOrDefault(block, List.of());
        }

        private static void removeUnreachable(Function function) {
            var reachable = identitySet(List.of(function.entry()));
            var work = new ArrayDeque<Block>(List.of(function.entry()));
            while (!work.isEmpty()) {
                for (var s : work.pop().successors()) {
                    if (reachable.add(s)) {
                        work.push(s);
                    }
                }
            }
            for (var block : List.copyOf(function.blocks())) {
                if (!reachable.contains(block)) {
                    for (var inst : List.copyOf(block.insts())) {
                        inst.dropReferences();
                    }
                    function.removeBlock(block);
                }
            }
        }

        /** Removes a block argument that has no users, from the block and every edge into it. */
        private void removeArgument(BlockArg arg) {
            var block = arg.block();
            int index = block.args().indexOf(arg);
            for (var edge : edgesInto(block)) {
                var args = new ArrayList<>(edge.term().successors().get(edge.successor()).args());
                args.remove(index);
                edge.term().setSuccessorArgs(edge.successor(), args);
            }
            for (var attribute : List.copyOf(block.attributes())) {
                if (attribute.name().equals("parallel") && attribute.values().has("iv") && attribute.integer("iv") > index) {
                    block.removeAttribute("parallel");
                    block.addAttribute(Attribute.of("parallel", "iv", attribute.integer("iv") - 1));
                }
            }
            block.removeArg(arg);
        }

        private Inst anySite(Value reference) {
            return pointsTo.get(reference).iterator().next();
        }

        private Diagnostic escape(Inst site, String why) {
            var className = site.type() instanceof Type.ObjectType o ? o.className() : site.type().text();
            return new Diagnostic("TC-E1011", "an object allocated in the kernel (" + className + ") cannot stay in the kernel: " + why, "@" + function.name(), site.loc());
        }

        private static String where(Inst inst) {
            var loc = inst.loc();
            return loc == null || loc.line() < 0 ? "" : " (line " + loc.line() + ")";
        }

        private static List<Inst> distinct(List<Inst> users) {
            var seen = identitySet(List.<Inst>of());
            var result = new ArrayList<Inst>();
            for (var user : users) {
                if (seen.add(user)) {
                    result.add(user);
                }
            }
            return result;
        }

        /** A set of IR objects (identity equality), iterated in insertion order so diagnostics are stable. */
        private static <T> Set<T> identitySet(List<T> initial) {
            Set<T> set = new java.util.LinkedHashSet<>();
            set.addAll(initial);
            return set;
        }
    }
}
