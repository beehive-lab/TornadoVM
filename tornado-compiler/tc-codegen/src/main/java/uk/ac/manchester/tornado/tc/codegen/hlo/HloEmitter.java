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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import uk.ac.manchester.tornado.tc.codegen.hlo.Affine.Axis;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloModule.Op;
import uk.ac.manchester.tornado.tc.ir.AddressSpace;
import uk.ac.manchester.tornado.tc.ir.Block;
import uk.ac.manchester.tornado.tc.ir.BlockArg;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;
import uk.ac.manchester.tornado.tc.ir.analysis.CountedLoop;
import uk.ac.manchester.tornado.tc.ir.analysis.DominatorTree;
import uk.ac.manchester.tornado.tc.ir.analysis.LoopForest;

/**
 * Emits a kernel (TC-SSA before ABI lowering) as one XLA HLO module for a tensor accelerator that has
 * no threads. All work-items run in lockstep: the launch grid becomes tensor dimensions, a kernel
 * value becomes a tensor over the dimensions it depends on, branches become selects, and arrays are
 * values that each store replaces.
 *
 * <p>An inner loop whose iterations are independent, or only accumulate a sum, product, minimum or
 * maximum, becomes one more dimension; {@code sum += a[...] * b[...]} becomes a {@code dot}. A short loop
 * with constant bounds is unrolled. Any other loop becomes a {@code while}: one that all work-items
 * leave together as it is, and one whose trip count depends on the work-item by going on until the last
 * work-item has left, with the values of those that left held. An array index that is an affine
 * function of the dimensions becomes a slice, a reshape and a transpose; any other index becomes a
 * gather or a scatter.</p>
 *
 * <p>The lanes of a vector are one more dimension too. A value whose tensor does not have it is the
 * same in all lanes.</p>
 *
 * <p>Lockstep execution satisfies every barrier. Two work-items that write different values to one
 * element without atomics leave it undefined which one stays, as on a GPU.</p>
 */
public final class HloEmitter {

    /** A construct the tensor form cannot express. */
    public static final class UnsupportedException extends RuntimeException {
        UnsupportedException(String message) {
            super(message);
        }
    }

    /** The loop being turned into a dimension has iterations that depend on each other: unroll it. */
    private static final class DependentIterationsException extends RuntimeException {
        DependentIterationsException() {
            super(null, null, false, false);
        }
    }

    /** The loop has a trip count that is not constant, or too large to unroll. */
    private static final class NotUnrollableException extends RuntimeException {
        NotUnrollableException() {
            super(null, null, false, false);
        }
    }

    /** Iterations and operations after which a loop is not unrolled. */
    private static final int MAX_UNROLLED_ITERATIONS = 64;
    private static final int MAX_UNROLLED_OPERATIONS = 6_000;
    /** Instructions run after which a loop is not unrolled: most make no operation until their result is used. */
    private static final int MAX_UNROLLED_INSTRUCTIONS = 50_000;

    /** Operations after which the kernel is given up. */
    private static final int MAX_OPERATIONS = 500_000;

    /** A part of the grid: the work-groups or the work-items of a group, in one dimension. */
    private record Part(int dimension, boolean local) {
    }

    private record Digit(Part part, int index) {
    }

    /** An array: a kernel parameter or an allocation. {@code base} is added to every index (the work-group's or work-item's own copy). */
    private record Storage(HloType type, long length, Affine base) {
    }

    /** A pointer to element {@code offset} of the array {@code root}. */
    private record Pointer(Object root, Tensor offset) {
    }

    private record Arrival(Mask mask, List<Object> arguments) {
    }

    private interface Sink {
        void deliver(Block target, List<Object> arguments, Mask mask);
    }

    /** A loop being turned into {@code axis}, with the array accesses its body makes and the atomic operation it applies to other arrays. */
    private record Vectorised(Axis axis, Map<Object, List<Affine>> accesses, Set<Object> stored, Map<Object, String> updated) {
    }

    private enum Reduction {
        ADD("add"), MUL("multiply"), MIN("minimum"), MAX("maximum");

        final String opcode;

        Reduction(String opcode) {
            this.opcode = opcode;
        }
    }

    private final Function function;
    private final long[] global;
    private final long[] local;
    private final Map<Integer, Long> lengths;
    private final Map<Integer, Integer> sameAs;
    private final boolean reassociate;
    /** Instructions run so far, those of each unrolled iteration included. */
    private long instructions;
    private final Map<Part, List<Long>> digits;

    private final HloModule hlo = new HloModule();
    private final List<Block> order;
    private final LoopForest loops;
    private final boolean groups;
    private final Map<Part, Affine> positions = new HashMap<>();
    private final List<Axis> workItemAxes = new ArrayList<>();
    private int nextAxis;

    private Map<Value, Object> env = new IdentityHashMap<>();
    private Map<Object, Op> memory = new LinkedHashMap<>();
    private final Map<Object, Storage> storages = new HashMap<>();
    private final Map<Integer, Op> parameters = new TreeMap<>();
    private final List<Vectorised> vectorised = new ArrayList<>();
    private final Set<Tensor> identities = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    /** Conditions that hold at one position of some axes only. */
    private final Map<Tensor, Map<Axis, Long>> pins = new IdentityHashMap<>();
    private final Map<Mask, Tensor> maskTensors = new HashMap<>();
    /** The dimension of the lanes of vectors, by their number. */
    private final Map<Integer, Axis> laneAxes = new HashMap<>();
    /** The lanes a vector was made from. */
    private final Map<Tensor, List<Tensor>> lanesOf = new IdentityHashMap<>();

    /**
     * @param lengths     elements of each array parameter, by parameter index
     * @param sameAs      for an array that is passed more than once, the first parameter it is passed as, by the index of each other one
     * @param reassociate whether a floating-point sum may be computed in another order than the loop's
     */
    public static HloKernel emit(Function function, String name, long[] global, long[] local, Map<Integer, Long> lengths, Map<Integer, Integer> sameAs, boolean reassociate) {
        var digits = new HashMap<Part, List<Long>>();
        while (true) {
            try {
                return new HloEmitter(function, global, local, lengths, sameAs, reassociate, digits).run(name);
            } catch (Affine.SplitAxis split) {
                var digit = (Digit) split.axis.grid;
                var extents = digits.get(digit.part());
                extents.set(digit.index(), split.axis.extent / split.inner);
                extents.add(digit.index() + 1, split.inner);
            } catch (StackOverflowError e) {
                // An operation is made from its operands backwards.
                throw new UnsupportedException("a chain of operations too long to compile");
            }
        }
    }

    private HloEmitter(Function function, long[] global, long[] local, Map<Integer, Long> lengths, Map<Integer, Integer> sameAs, boolean reassociate, Map<Part, List<Long>> digits) {
        this.function = function;
        this.global = pad3(global);
        this.local = pad3(local);
        this.lengths = lengths;
        this.sameAs = sameAs;
        this.reassociate = reassociate;
        this.digits = digits;
        var dominators = new DominatorTree(function);
        this.order = dominators.reversePostorder();
        this.loops = new LoopForest(function, dominators);
        this.groups = function.blocks().stream().flatMap(b -> b.insts().stream()).anyMatch(i -> i.opcode() instanceof Opcode.Alloca
                || i.opcode() instanceof Opcode.Intrinsic(var n) && (n.equals("tornado.thread_id.local") || n.equals("tornado.group_id")));
    }

    private static long[] pad3(long[] sizes) {
        var all = new long[] { 1, 1, 1 };
        for (int i = 0; sizes != null && i < Math.min(3, sizes.length); i++) {
            all[i] = Math.max(1, sizes[i]);
        }
        return all;
    }

    private HloKernel run(String name) {
        for (int d = 2; d >= 0; d--) {
            if (global[d] % local[d] != 0) {
                throw new UnsupportedException("the global size " + global[d] + " is not a multiple of the local size " + local[d]);
            }
            if (groups) {
                position(new Part(d, false), global[d] / local[d]);
                position(new Part(d, true), local[d]);
            } else {
                position(new Part(d, false), global[d]);
            }
        }
        var params = function.params();
        for (int i = 0; i < params.size(); i++) {
            var type = params.get(i).type();
            if (sameAs.containsKey(i)) {
                env.put(params.get(i), env.get(params.get(sameAs.get(i))));
            } else if (type instanceof Type.ArrayType(var element)) {
                var length = lengths.get(i);
                if (length == null) {
                    throw new UnsupportedException("the length of array parameter " + i + " is not known");
                }
                var parameter = hlo.parameter(i, HloType.of(element), length);
                parameters.put(i, parameter);
                storages.put(i, new Storage(HloType.of(element), length, Affine.of(0)));
                memory.put(i, parameter);
                env.put(params.get(i), new Pointer(i, constant(HloType.S32, 0)));
            } else if (type instanceof Type.IntType || type instanceof Type.FloatType) {
                var parameter = hlo.parameter(i, HloType.of(type));
                parameters.put(i, parameter);
                env.put(params.get(i), tensor(HloType.of(type), List.of(), () -> parameter));
            } else {
                env.put(params.get(i), type);
            }
        }
        runBlocks(null, function.entry(), new Arrival(Mask.ALL, params.stream().map(env::get).toList()), (target, arguments, mask) -> {
            throw new IllegalStateException("an edge leaves the function");
        });

        var results = new ArrayList<Op>();
        var outputs = new ArrayList<HloKernel.Argument>();
        for (var e : parameters.entrySet()) {
            var end = memory.get(e.getKey());
            if (end != null && end != e.getValue()) {
                results.add(end);
                outputs.add(argument(e.getKey(), e.getValue()));
            }
        }
        if (results.isEmpty()) {
            throw new UnsupportedException("the kernel writes no array");
        }
        var needed = new java.util.HashSet<>(HloModule.needed(results).stream().map(Op::id).toList());
        var used = parameters.entrySet().stream().filter(e -> needed.contains(e.getValue().id())).toList();
        var output = hlo.write(name, used.stream().map(Map.Entry::getValue).toList(), results);
        return new HloKernel(name, output.proto(), output.text(), used.stream().map(e -> argument(e.getKey(), e.getValue())).toList(), List.copyOf(outputs));
    }

    private static HloKernel.Argument argument(int index, Op parameter) {
        return new HloKernel.Argument(index, parameter.type(), HloModule.count(parameter.shape()), parameter.shape().length == 0);
    }

    /** Creates the axes of one part of the grid: one, or several digits where the kernel divides the index. */
    private void position(Part part, long extent) {
        var extents = digits.computeIfAbsent(part, p -> new ArrayList<>(List.of(extent)));
        var sum = Affine.of(0);
        for (int i = 0; i < extents.size(); i++) {
            var axis = new Axis(nextAxis++, extents.get(i), new Digit(part, i));
            if (axis.extent > 1) {
                workItemAxes.add(axis);
            }
            sum = sum.times(axis.extent).plus(Affine.of(axis));
        }
        positions.put(part, sum);
    }

    private Affine globalIndex(int d) {
        var outer = positions.get(new Part(d, false));
        return groups ? outer.times(local[d]).plus(positions.get(new Part(d, true))) : outer;
    }

    /** A row-major number for the position in all dimensions of one kind of part. */
    private Affine linear(boolean ofLocal) {
        var sum = Affine.of(0);
        for (int d = 2; d >= 0; d--) {
            sum = sum.times(ofLocal ? local[d] : global[d] / local[d]).plus(positions.get(new Part(d, ofLocal)));
        }
        return sum;
    }

    // ---------------------------------------------------------------- control flow

    /**
     * Runs the blocks of {@code loop} (one iteration), or of the function when it is null, from
     * {@code start}. Blocks run in topological order, each under the mask of the points that reach it.
     */
    private void runBlocks(LoopForest.Loop loop, Block start, Arrival arrival, Sink leave) {
        var incoming = new IdentityHashMap<Block, Arrival>();
        incoming.put(start, arrival);
        Sink deliver = (target, arguments, mask) -> {
            if (mask.isNone()) {
                return;
            }
            if (loop != null && (target == loop.header() || !loop.contains(target))) {
                leave.deliver(target, arguments, mask);
            } else {
                incoming.merge(target, new Arrival(mask, arguments), this::join);
            }
        };
        for (var block : order) {
            var here = incoming.remove(block);
            if (here == null) {
                continue;
            }
            var inner = loops.loopWithHeader(block).filter(l -> l != loop);
            if (inner.isPresent()) {
                runLoop(inner.get(), here, deliver);
            } else {
                runBlock(block, here, deliver);
            }
        }
    }

    private Arrival join(Arrival a, Arrival b) {
        var arguments = new ArrayList<Object>();
        for (int i = 0; i < a.arguments().size(); i++) {
            arguments.add(choose(a.mask(), b.mask(), a.arguments().get(i), b.arguments().get(i)));
        }
        return new Arrival(a.mask().or(b.mask()), arguments);
    }

    /** {@code y} where {@code second} holds, else {@code x}; the two masks never hold together. */
    private Object choose(Mask first, Mask second, Object x, Object y) {
        if (x == y || x instanceof Tensor s && y instanceof Tensor t && s.isConstant() && t.isConstant() && s.affine.equals(t.affine)) {
            return x;
        }
        if (!(x instanceof Tensor a) || !(y instanceof Tensor b)) {
            throw new UnsupportedException("a variable that holds one of several arrays");
        }
        // One condition that separates the masks is enough.
        if (second.terms().size() == 1) {
            for (var literal : second.terms().iterator().next()) {
                if (first.terms().stream().allMatch(t -> t.contains(literal.negated()))) {
                    return literal.positive() ? select(literal.value(), b, a) : select(literal.value(), a, b);
                }
            }
        }
        return select(tensor(second), b, a);
    }

    private void runBlock(Block block, Arrival arrival, Sink deliver) {
        for (int i = 0; i < block.args().size(); i++) {
            env.put(block.args().get(i), arrival.arguments().get(i));
        }
        var mask = arrival.mask();
        for (var inst : block.insts()) {
            instructions++;
            if (hlo.size() > MAX_OPERATIONS) {
                throw new UnsupportedException("a kernel of more than " + MAX_OPERATIONS + " tensor operations");
            }
            switch (inst.opcode()) {
                case Opcode.Branch b -> edge(inst, 0, mask, deliver);
                case Opcode.CondBranch b -> {
                    var condition = tensorOf(inst.operand(0));
                    if (condition.isConstant()) {
                        edge(inst, condition.is(0) ? 1 : 0, mask, deliver);
                    } else {
                        edge(inst, 0, mask.and(literal(condition)), deliver);
                        edge(inst, 1, mask.and(literal(condition).negated()), deliver);
                    }
                }
                case Opcode.Switch(var keys) -> {
                    var selector = tensorOf(inst.operand(0));
                    var rest = mask;
                    for (int i = 0; i < keys.size(); i++) {
                        var hit = compare(Opcode.IntPredicate.EQ, selector, constant(selector.type, keys.get(i)));
                        if (hit.isConstant()) {
                            if (hit.is(1)) {
                                edge(inst, i, rest, deliver);
                                rest = Mask.NONE;
                            }
                        } else {
                            edge(inst, i, rest.and(literal(hit)), deliver);
                            rest = rest.and(literal(hit).negated());
                        }
                    }
                    edge(inst, keys.size(), rest, deliver);
                }
                case Opcode.Return r -> {
                }
                case Opcode.Unreachable u -> {
                }
                default -> {
                    var result = execute(inst, mask);
                    if (result != null) {
                        env.put(inst, result);
                    }
                }
            }
        }
    }

    private void edge(Inst terminator, int index, Mask mask, Sink deliver) {
        var successor = terminator.successors().get(index);
        deliver.deliver(successor.target(), successor.args().stream().map(this::valueOf).toList(), mask);
    }

    private static Mask.Literal literal(Tensor condition) {
        return condition.negationOf != null ? new Mask.Literal(condition.negationOf, false) : new Mask.Literal(condition, true);
    }

    private Tensor tensor(Mask mask) {
        return maskTensors.computeIfAbsent(mask, m -> {
            Tensor any = null;
            for (var term : m.terms()) {
                Tensor all = null;
                for (var literal : term) {
                    var value = literal.positive() ? literal.value() : not(literal.value());
                    all = all == null ? value : logical("and", all, value);
                }
                all = all == null ? constant(HloType.PRED, 1) : all;
                any = any == null ? all : logical("or", any, all);
            }
            return any == null ? constant(HloType.PRED, 0) : any;
        });
    }

    // ---------------------------------------------------------------- loops

    private void runLoop(LoopForest.Loop loop, Arrival arrival, Sink deliver) {
        if (!vectorise(loop, arrival, deliver)) {
            var savedEnv = new IdentityHashMap<>(env);
            var savedMemory = new LinkedHashMap<>(memory);
            var exits = new ArrayList<Runnable>();
            try {
                unroll(loop, arrival, (target, arguments, mask) -> exits.add(() -> deliver.deliver(target, arguments, mask)));
            } catch (NotUnrollableException e) {
                env = savedEnv;
                memory = savedMemory;
                exits.clear();
                iterate(loop, arrival, deliver);
            }
            exits.forEach(Runnable::run);
        }
    }

    /** Values computed in the loop and read after it. */
    private static List<Value> liveOut(LoopForest.Loop loop) {
        var result = new ArrayList<Value>();
        for (var block : loop.body()) {
            var values = new ArrayList<Value>(block.args());
            values.addAll(block.insts());
            values.stream().filter(v -> v.users().stream().anyMatch(u -> u.block().isPresent() && !loop.contains(u.block().get()))).forEach(result::add);
        }
        return result;
    }

    /**
     * Repeats the loop's body as long as the loop's own control is constant. Whether it stays or leaves
     * must not depend on a work-item: the work-items that entered the loop do each iteration together.
     */
    private void unroll(LoopForest.Loop loop, Arrival arrival, Sink deliver) {
        int operations = hlo.size();
        long before = instructions;
        var next = new Arrival[] { arrival };
        for (int i = 0; next[0] != null; i++) {
            if (i > MAX_UNROLLED_ITERATIONS || hlo.size() - operations > MAX_UNROLLED_OPERATIONS || instructions - before > MAX_UNROLLED_INSTRUCTIONS) {
                throw new NotUnrollableException();
            }
            var now = next[0];
            next[0] = null;
            runBlocks(loop, loop.header(), now, (target, arguments, mask) -> {
                if (!mask.equals(arrival.mask())) {
                    throw new NotUnrollableException();
                }
                if (target == loop.header()) {
                    // Computed now: a chain of values through all iterations would be as deep as it is long.
                    arguments.forEach(a -> {
                        if (a instanceof Tensor t && t.affine == null && !identities.contains(t)) {
                            t.op();
                        }
                    });
                    next[0] = new Arrival(mask, arguments);
                } else {
                    deliver.deliver(target, arguments, mask);
                }
            });
        }
    }

    // ------------------------------------------------- loops that stay loops

    /** An element of a loop's state: its axes grow until one iteration's result has no others. */
    private final class Slot {
        final HloType type;
        final Tensor initial;
        List<Axis> axes;
        Tensor variable;
        Tensor next;

        Slot(HloType type, Tensor initial, List<Axis> axes) {
            this.type = type;
            this.initial = initial;
            this.axes = axes;
        }

        void open() {
            var op = hlo.variable(type, Tensor.shape(axes));
            variable = tensor(type, axes, () -> op);
        }

        /** Whether the slot can hold {@code value}; if not, it can from the next attempt on. */
        boolean close(Tensor value) {
            next = value;
            var all = union(axes, value.axes);
            boolean fits = all.equals(axes);
            axes = all;
            return fits;
        }
    }

    /** Emits the loop as a {@code while}. */
    private void iterate(LoopForest.Loop loop, Arrival arrival, Sink deliver) {
        // The arrays of the loop's own allocations exist before it.
        for (var block : loop.body()) {
            for (var inst : block.insts()) {
                if (inst.opcode() instanceof Opcode.Alloca(var space, var element, var count) && !memory.containsKey(inst)) {
                    env.put(inst, allocate(inst, space, element, count));
                }
            }
        }
        if (!iterateTogether(loop, arrival, deliver)) {
            iterateMasked(loop, arrival, deliver);
        }
    }

    /** A slot for each argument of the loop's header; null for an array, which must stay the same one. */
    private List<Slot> argumentSlots(Arrival arrival) {
        var slots = new ArrayList<Slot>();
        for (var argument : arrival.arguments()) {
            slots.add(argument instanceof Tensor t ? new Slot(t.type, t, t.axes) : null);
        }
        return slots;
    }

    /** The header's arguments in the loop: its variables, and the arrays it was entered with. */
    private static List<Object> variables(List<Slot> slots, Arrival arrival) {
        var values = new ArrayList<Object>();
        for (int i = 0; i < slots.size(); i++) {
            values.add(slots.get(i) == null ? arrival.arguments().get(i) : slots.get(i).variable);
        }
        return values;
    }

    /** Gives the arrays the loop writes variables; the others are captured. */
    private Map<Object, Op> openMemory(Set<Object> written, Map<Object, Op> before) {
        var variables = new LinkedHashMap<Object, Op>();
        memory = new LinkedHashMap<>(before);
        for (var root : written) {
            var array = before.get(root);
            var variable = hlo.variable(array.type(), array.shape());
            variables.put(root, variable);
            memory.put(root, variable);
        }
        return variables;
    }

    /** Whether the iteration wrote no other arrays than {@code written}, to which it adds those it did. */
    private boolean closeMemory(Set<Object> written, Map<Object, Op> before) {
        boolean closed = true;
        for (var e : before.entrySet()) {
            if (!written.contains(e.getKey()) && memory.get(e.getKey()) != e.getValue()) {
                written.add(e.getKey());
                closed = false;
            }
        }
        return closed;
    }

    /** Emits the {@code while}; afterwards memory and the slots' {@code next} hold the final values. */
    private void close(List<Slot> slots, Map<Object, Op> arrays, Map<Object, Op> before, Op condition) {
        var variables = new ArrayList<Op>();
        var initial = new ArrayList<Op>();
        var results = new ArrayList<Op>();
        for (var slot : slots) {
            variables.add(slot.variable.op());
            initial.add(expand(slot.initial, slot.axes));
            results.add(expand(slot.next, slot.axes));
        }
        arrays.forEach((root, variable) -> {
            variables.add(variable);
            initial.add(before.get(root));
            results.add(memory.get(root));
        });
        var last = hlo.loop(variables, initial, results, condition);
        int i = 0;
        for (var slot : slots) {
            var value = last.get(i++);
            slot.next = tensor(slot.type, slot.axes, () -> value);
        }
        memory = new LinkedHashMap<>(before);
        for (var root : arrays.keySet()) {
            memory.put(root, last.get(i++));
        }
    }

    private static List<Slot> present(List<Slot> slots) {
        return slots.stream().filter(java.util.Objects::nonNull).toList();
    }

    /** Whether running the block again changes nothing. */
    private static boolean isRepeatable(Block block) {
        return block.insts().stream().allMatch(i -> i.opcode().isTerminator() || i.opcode().isPure() || i.opcode() instanceof Opcode.ArrayLoad || i.opcode() instanceof Opcode.Load
                || i.opcode() instanceof Opcode.Binary);
    }

    /** A loop left only from its header, at the same iteration by all work-items; false, with nothing changed, for any other. */
    private boolean iterateTogether(LoopForest.Loop loop, Arrival arrival, Sink deliver) {
        var header = loop.header();
        var terminator = header.terminator().orElseThrow();
        if (!(terminator.opcode() instanceof Opcode.CondBranch) || !isRepeatable(header) || loop.body().stream().anyMatch(b -> b != header && leaves(loop, b))) {
            return false;
        }
        int stay = loop.contains(terminator.successors().get(0).target()) ? 0 : 1;
        if (loop.contains(terminator.successors().get(1 - stay).target())) {
            return false;
        }
        var savedEnv = new IdentityHashMap<>(env);
        var before = memory;
        var slots = argumentSlots(arrival);
        var written = new java.util.LinkedHashSet<Object>();
        while (true) {
            present(slots).forEach(Slot::open);
            var arrays = openMemory(written, before);
            runHeader(header, variables(slots, arrival), arrival.mask());
            var condition = tensorOf(terminator.operand(0));
            if (!condition.axes.isEmpty() || condition.isConstant()) {
                env = savedEnv;
                memory = before;
                return false;
            }
            var back = new Arrival[1];
            Sink next = (target, arguments, mask) -> {
                if (target != header) {
                    throw new IllegalStateException("the loop is left from its body");
                }
                back[0] = back[0] == null ? new Arrival(mask, arguments) : join(back[0], new Arrival(mask, arguments));
            };
            var edge = terminator.successors().get(stay);
            var arguments = edge.args().stream().map(this::valueOf).toList();
            if (edge.target() == header) {
                next.deliver(header, arguments, arrival.mask());
            } else {
                runBlocks(loop, edge.target(), new Arrival(arrival.mask(), arguments), next);
            }
            if (back[0] == null) {
                env = savedEnv;
                memory = before;
                return false;
            }
            boolean closed = closeMemory(written, before);
            for (int i = 0; i < slots.size(); i++) {
                closed &= closeArgument(slots.get(i), arrival.arguments().get(i), back[0].arguments().get(i));
            }
            if (closed) {
                var goOn = stay == 0 ? condition : not(condition);
                if (!arrival.mask().isAll()) {
                    // No work-item may be here, and the condition then means nothing.
                    goOn = logical("and", goOn, any(tensor(arrival.mask())));
                }
                close(present(slots), arrays, before, goOn.op());
                break;
            }
            env = new IdentityHashMap<>(savedEnv);
        }
        // The header once more, with the last values, takes the exit.
        runHeader(header, slots.stream().map(s -> s == null ? null : (Object) s.next).toList(), arrival);
        edge(terminator, 1 - stay, arrival.mask(), deliver);
        return true;
    }

    private void runHeader(Block header, List<Object> last, Arrival arrival) {
        var arguments = new ArrayList<Object>();
        for (int i = 0; i < last.size(); i++) {
            arguments.add(last.get(i) == null ? arrival.arguments().get(i) : last.get(i));
        }
        runHeader(header, arguments, arrival.mask());
    }

    /** The header's instructions but its branch. */
    private void runHeader(Block header, List<Object> arguments, Mask mask) {
        for (int i = 0; i < header.args().size(); i++) {
            env.put(header.args().get(i), arguments.get(i));
        }
        for (var inst : header.insts()) {
            if (!inst.opcode().isTerminator()) {
                var result = execute(inst, mask);
                if (result != null) {
                    env.put(inst, result);
                }
            }
        }
    }

    private static boolean closeArgument(Slot slot, Object first, Object next) {
        if (slot != null) {
            return slot.close((Tensor) next);
        }
        if (first instanceof Pointer p && next instanceof Pointer q && p.root().equals(q.root()) && p.offset() == q.offset() || first == next) {
            return true;
        }
        throw new UnsupportedException("a loop variable that holds one of several arrays");
    }

    /** Whether {@code condition} holds at any point. */
    private Tensor any(Tensor condition) {
        if (condition.axes.isEmpty()) {
            return condition;
        }
        return tensor(HloType.PRED, List.of(), () -> hlo.reduce("or", condition.op(), hlo.constant(HloType.PRED, 0L), java.util.stream.LongStream.range(0, condition.axes.size()).toArray()));
    }

    /** A value that work-items take out of the loop where {@code mask} holds: a slot remembers it. */
    private Tensor leaving(Map<Object, Slot> slots, Object key, Tensor value, Mask mask, List<Slot> arguments, boolean[] closed) {
        if (value.isConstant() || arguments.stream().anyMatch(s -> s != null && s.variable == value)) {
            // The variables of work-items that left do not change any more.
            return value;
        }
        var slot = slots.get(key);
        if (slot == null) {
            slot = new Slot(value.type, constantZero(value.type), List.of());
            slots.put(key, slot);
            slot.open();
            closed[0] = false;
        }
        closed[0] &= slot.close(select(tensor(mask), value, slot.variable));
        return slot.variable;
    }

    private Tensor constantZero(HloType type) {
        return type.isFloat() ? constant(type, 0.0) : constant(type, 0L);
    }

    /** What stands for {@code value}, a variable of the loop or a constant, after the loop. */
    private static Tensor after(Tensor value, java.util.Collection<Slot> slots) {
        return slots.stream().filter(s -> s != null && s.variable == value).findFirst().map(s -> s.next).orElse(value);
    }

    private record ExitKey(Object target, int argument) {
    }

    /** Any loop: it goes on while one work-item is in it, and work-items that left it keep their values. */
    private void iterateMasked(LoopForest.Loop loop, Arrival arrival, Sink deliver) {
        var header = loop.header();
        var liveOut = liveOut(loop);
        var savedEnv = env;
        var before = memory;
        var arguments = argumentSlots(arrival);
        var entered = tensor(arrival.mask());
        var active = new Slot(HloType.PRED, entered, entered.axes);
        var left = new LinkedHashMap<Object, Slot>();
        var written = new java.util.LinkedHashSet<Object>();
        while (true) {
            env = new IdentityHashMap<>(savedEnv);
            present(arguments).forEach(Slot::open);
            active.open();
            left.values().forEach(Slot::open);
            var arrays = openMemory(written, before);
            var back = new Arrival[1];
            var exits = new LinkedHashMap<Block, Arrival>();
            var last = new LinkedHashMap<Value, Object>();
            var out = new Mask[] { Mask.NONE };
            var inside = Mask.ALL.and(literal(active.variable));
            runBlocks(loop, header, new Arrival(inside, variables(arguments, arrival)), (target, values, mask) -> {
                var edge = new Arrival(mask, values);
                if (target == header) {
                    back[0] = back[0] == null ? edge : join(back[0], edge);
                    return;
                }
                for (var value : liveOut) {
                    var current = env.get(value);
                    if (current != null) {
                        last.merge(value, current, (x, y) -> choose(out[0], mask, x, y));
                    }
                }
                out[0] = out[0].or(mask);
                exits.merge(target, edge, this::join);
            });
            if (exits.isEmpty()) {
                throw new UnsupportedException("a loop that never ends");
            }
            var closed = new boolean[] { closeMemory(written, before) };
            var stay = back[0] == null ? constant(HloType.PRED, 0L) : tensor(back[0].mask());
            closed[0] &= active.close(stay);
            for (int i = 0; back[0] != null && i < arguments.size(); i++) {
                var slot = arguments.get(i);
                var next = back[0].arguments().get(i);
                closed[0] &= closeArgument(slot, arrival.arguments().get(i), slot == null ? next : select(stay, (Tensor) next, slot.variable));
            }
            for (var slot : back[0] == null ? present(arguments) : List.<Slot>of()) {
                slot.next = slot.variable;
            }
            var leaveArguments = new LinkedHashMap<Block, List<Object>>();
            var leaveMasks = new LinkedHashMap<Block, Tensor>();
            exits.forEach((target, exit) -> {
                var values = new ArrayList<Object>();
                for (int i = 0; i < exit.arguments().size(); i++) {
                    var value = exit.arguments().get(i);
                    values.add(value instanceof Tensor t ? leaving(left, new ExitKey(target, i), t, exit.mask(), arguments, closed) : value);
                }
                leaveArguments.put(target, values);
                if (exits.size() > 1) {
                    leaveMasks.put(target, leaving(left, new ExitKey(target, -1), flag(exit.mask()), exit.mask(), arguments, closed));
                }
            });
            var leaveValues = new LinkedHashMap<Value, Object>();
            last.forEach((value, object) -> {
                if (object instanceof Tensor t) {
                    leaveValues.put(value, leaving(left, value, t, out[0], arguments, closed));
                } else if (object == savedEnv.get(value)) {
                    leaveValues.put(value, object);
                } else {
                    throw new UnsupportedException("the address of an array element, computed in a loop and used after it");
                }
            });
            if (!closed[0]) {
                continue;
            }
            var slots = new ArrayList<>(present(arguments));
            slots.add(active);
            slots.addAll(left.values());
            close(slots, arrays, before, any(active.variable).op());
            env = new IdentityHashMap<>(savedEnv);
            leaveValues.forEach((value, object) -> env.put(value, object instanceof Tensor t ? after(t, slots) : object));
            // Every work-item that entered the loop leaves it, through the only exit when there is one.
            exits.keySet().forEach(target -> deliver.deliver(target, leaveArguments.get(target).stream().map(o -> o instanceof Tensor t ? (Object) after(t, slots) : o).toList(),
                    exits.size() == 1 ? arrival.mask() : Mask.ALL.and(literal(after(leaveMasks.get(target), slots)))));
            return;
        }
    }

    /** {@code mask} as a value that is not a constant or a variable of the loop. */
    private Tensor flag(Mask mask) {
        var where = tensor(mask);
        return tensor(HloType.PRED, where.axes, where::op);
    }

    /** Runs all iterations at once along a new axis; false, with nothing changed, when they depend on each other. */
    private boolean vectorise(LoopForest.Loop loop, Arrival arrival, Sink deliver) {
        var counted = CountedLoop.of(loop).orElse(null);
        if (counted == null || counted.exit().isEmpty() || loop.body().stream().anyMatch(b -> b != loop.header() && leaves(loop, b))) {
            return false;
        }
        var init = (Tensor) arrival.arguments().get(counted.ivIndex());
        long trips = trips(counted, init);
        if (trips < 2) {
            return false;
        }
        long step = invariant(counted.step()).affine.constant();
        var header = loop.header();
        var reductions = new Reduction[header.args().size()];
        for (int i = 0; i < reductions.length; i++) {
            if (i != counted.ivIndex()) {
                reductions[i] = reduction(loop, header.args().get(i), counted.backEdge().argument(i));
                if (reductions[i] == null || HloType.of(header.args().get(i).type()).isFloat() && !reassociate) {
                    return false;
                }
            }
        }
        var savedEnv = new IdentityHashMap<>(env);
        var savedMemory = new LinkedHashMap<>(memory);
        var axis = new Axis(nextAxis++, trips, null);
        var context = new Vectorised(axis, new HashMap<>(), new java.util.HashSet<>(), new HashMap<>());
        int depth = vectorised.size();
        vectorised.add(context);
        try {
            var start = new ArrayList<Object>();
            for (int i = 0; i < reductions.length; i++) {
                if (reductions[i] == null) {
                    var iv = affine(init.type, init.affine.plus(Affine.of(axis).times(step)));
                    if (iv == null) {
                        throw new DependentIterationsException();
                    }
                    start.add(iv);
                } else {
                    start.add(identity(reductions[i], HloType.of(header.args().get(i).type())));
                }
            }
            var back = new Arrival[1];
            runBlocks(loop, header, new Arrival(arrival.mask(), start), (target, arguments, mask) -> {
                if (target != header || back[0] != null || !mask.equals(arrival.mask())) {
                    throw new DependentIterationsException();
                }
                back[0] = new Arrival(mask, arguments);
            });
            if (back[0] == null) {
                throw new DependentIterationsException();
            }
            checkIndependent(context);
            vectorised.remove(depth);
            // The header once more, with the values after the last iteration, takes the exit.
            var end = new ArrayList<Object>();
            for (int i = 0; i < reductions.length; i++) {
                if (reductions[i] == null) {
                    end.add(integer(Opcode.BinaryOp.ADD, init, constant(init.type, trips * step)));
                } else {
                    end.add(accumulate(reductions[i], (Tensor) arrival.arguments().get(i), (Tensor) back[0].arguments().get(i), axis));
                }
            }
            var exits = new ArrayList<Runnable>();
            runBlocks(loop, header, new Arrival(arrival.mask(), end), (target, arguments, mask) -> {
                if (target == header) {
                    throw new DependentIterationsException();
                }
                exits.add(() -> deliver.deliver(target, arguments, arrival.mask()));
            });
            exits.forEach(Runnable::run);
            return true;
        } catch (DependentIterationsException e) {
            while (vectorised.size() > depth) {
                vectorised.remove(vectorised.size() - 1);
            }
            env = savedEnv;
            memory = savedMemory;
            return false;
        }
    }

    private static boolean leaves(LoopForest.Loop loop, Block block) {
        var terminator = block.terminator().orElseThrow();
        return terminator.successors().isEmpty() || terminator.successors().stream().anyMatch(s -> !loop.contains(s.target()));
    }

    /** The loop's trip count, or -1 when it is not a constant. */
    private long trips(CountedLoop loop, Tensor init) {
        var exit = loop.exit().orElseThrow();
        var step = invariant(loop.step());
        var bound = invariant(exit.bound());
        if (step == null || bound == null || init.affine == null || bound.affine == null || !step.isConstant()) {
            return -1;
        }
        var distance = bound.affine.plus(init.affine.times(-1));
        if (!distance.isConstant()) {
            return -1;
        }
        long n = distance.constant();
        long s = step.affine.constant();
        var stay = exit.predicate();
        if (exit.stay() == 1) {
            stay = switch (stay) {
                case SLT -> Opcode.IntPredicate.SGE;
                case SLE -> Opcode.IntPredicate.SGT;
                case SGT -> Opcode.IntPredicate.SLE;
                case SGE -> Opcode.IntPredicate.SLT;
                case EQ -> Opcode.IntPredicate.NE;
                default -> Opcode.IntPredicate.EQ;
            };
        }
        return switch (stay) {
            case SLT -> s > 0 ? Math.max(0, Math.ceilDiv(n, s)) : -1;
            case SLE -> s > 0 ? Math.max(0, Math.floorDiv(n, s) + 1) : -1;
            case SGT -> s < 0 ? Math.max(0, Math.ceilDiv(-n, -s)) : -1;
            case SGE -> s < 0 ? Math.max(0, Math.floorDiv(-n, -s) + 1) : -1;
            case NE -> s != 0 && n % s == 0 && n / s >= 0 ? n / s : -1;
            default -> -1;
        };
    }

    private Tensor invariant(Value value) {
        if (env.get(value) instanceof Tensor t) {
            return t;
        }
        return value instanceof Inst i && i.opcode() instanceof Opcode.ConstInt(var c) ? constant(HloType.of(i.type()), c) : null;
    }

    /** How {@code next}, the value of {@code variable} for the next iteration, accumulates into it; null when it does not. */
    private Reduction reduction(LoopForest.Loop loop, BlockArg variable, Value next) {
        if (variable.users().stream().filter(u -> loop.contains(u.block().orElseThrow())).count() != 1) {
            return null;
        }
        for (var kind : Reduction.values()) {
            if (next != variable && follows(loop, variable, next, kind)) {
                return kind;
            }
        }
        return null;
    }

    private boolean follows(LoopForest.Loop loop, BlockArg variable, Value value, Reduction kind) {
        if (value == variable) {
            return true;
        }
        if (value instanceof BlockArg arg) {
            // An inner loop that goes on accumulating the same variable.
            var inner = loops.loops().stream().filter(l -> l != loop && loop.contains(l.header()) && l.header().args().contains(arg)).findFirst().flatMap(l -> CountedLoop.of(l, l.header().args().indexOf(arg))
                    .or(() -> CountedLoop.of(l))).orElse(null);
            if (inner == null) {
                return false;
            }
            int index = inner.header().args().indexOf(arg);
            return index != inner.ivIndex() && reduction(inner.loop(), arg, inner.backEdge().argument(index)) == kind && follows(loop, variable, inner.entry().argument(index), kind);
        }
        if (!(value instanceof Inst inst) || inst.users().size() != 1 || !loop.contains(inst.block().orElseThrow())) {
            return false;
        }
        int operands = switch (inst.opcode()) {
            case Opcode.Binary(var op) -> switch (op) {
                case ADD, FADD -> kind == Reduction.ADD ? 2 : 0;
                case SUB, FSUB -> kind == Reduction.ADD ? 1 : 0;
                case MUL, FMUL -> kind == Reduction.MUL ? 2 : 0;
                default -> 0;
            };
            case Opcode.Intrinsic(var name) -> name.equals("math.min") && kind == Reduction.MIN || name.equals("math.max") && kind == Reduction.MAX ? 2 : 0;
            default -> 0;
        };
        if (inst.opcode() instanceof Opcode.Intrinsic(var name) && name.equals("math.fma") && kind == Reduction.ADD) {
            return follows(loop, variable, inst.operand(2), kind);
        }
        for (int i = 0; i < operands; i++) {
            if (follows(loop, variable, inst.operand(i), kind)) {
                return true;
            }
        }
        return false;
    }

    /** The value a reduction starts from. It stands for "nothing yet": adding to it gives the other operand itself. */
    private Tensor identity(Reduction kind, HloType type) {
        var value = tensor(type, List.of(), () -> neutral(kind, type));
        identities.add(value);
        return value;
    }

    private Op neutral(Reduction kind, HloType type) {
        if (type.isFloat()) {
            return hlo.constant(type, switch (kind) {
                case ADD -> -0.0; // 0.0 would turn a sum of negative zeros into a positive one
                case MUL -> 1.0;
                case MIN -> Double.POSITIVE_INFINITY;
                case MAX -> Double.NEGATIVE_INFINITY;
            });
        }
        long max = type == HloType.S64 ? Long.MAX_VALUE : (1L << (8 * type.bytes() - 1)) - 1;
        return hlo.constant(type, switch (kind) {
            case ADD -> 0L;
            case MUL -> 1L;
            case MIN -> max;
            case MAX -> -max - 1;
        });
    }

    private Tensor accumulate(Reduction kind, Tensor init, Tensor each, Axis axis) {
        if (identities.contains(each)) {
            return init;
        }
        var total = kind == Reduction.ADD && each.left != null && each.left.axes.contains(axis) && each.right.axes.contains(axis) //
                ? dot(each.left, each.right, axis)
                : reduce(kind, each, axis);
        if (identities.contains(init)) {
            return total;
        }
        return init.type.isFloat() || kind == Reduction.MIN || kind == Reduction.MAX ? elementwise(kind.opcode, total.type, init, total)
                : integer(kind == Reduction.ADD ? Opcode.BinaryOp.ADD : Opcode.BinaryOp.MUL, init, total);
    }

    private Tensor reduce(Reduction kind, Tensor each, Axis axis) {
        var from = union(each.axes, List.of(axis));
        var to = from.stream().filter(a -> a != axis).toList();
        return tensor(each.type, to, () -> hlo.reduce(kind.opcode, expand(each, from), neutral(kind, each.type), from.indexOf(axis)));
    }

    private Tensor dot(Tensor a, Tensor b, Axis over) {
        var batch = a.axes.stream().filter(x -> x != over && b.axes.contains(x)).toList();
        var result = new ArrayList<>(batch);
        a.axes.stream().filter(x -> x != over && !batch.contains(x)).forEach(result::add);
        b.axes.stream().filter(x -> x != over && !batch.contains(x)).forEach(result::add);
        var sorted = result.stream().sorted().toList();
        return tensor(a.type, sorted, () -> {
            var product = hlo.dot(a.op(), b.op(), Tensor.shape(result), at(a.axes, batch), at(b.axes, batch), at(a.axes, List.of(over)), at(b.axes, List.of(over)));
            return hlo.transpose(product, at(result, sorted));
        });
    }

    private static long[] at(List<Axis> axes, List<Axis> wanted) {
        return wanted.stream().mapToLong(axes::indexOf).toArray();
    }

    /**
     * Refuses a loop that stores to an array unless every access of that array in one iteration stays
     * among elements no other iteration touches.
     */
    private static void checkIndependent(Vectorised loop) {
        if (loop.updated().keySet().stream().anyMatch(loop.accesses()::containsKey)) {
            // Atomic updates can be reordered among themselves, not with other accesses.
            throw new DependentIterationsException();
        }
        for (var root : loop.stored()) {
            long low = Long.MAX_VALUE;
            long high = Long.MIN_VALUE;
            Affine first = null;
            for (var index : loop.accesses().get(root)) {
                if (index == null || first != null && !index.terms().equals(first.terms())) {
                    throw new DependentIterationsException();
                }
                first = index;
                low = Math.min(low, index.constant());
                high = Math.max(high, index.constant());
            }
            var layout = first.terms().containsKey(loop.axis()) ? first.layout().orElse(null) : null;
            if (layout == null || high - low >= layout.innerStride()) {
                throw new DependentIterationsException();
            }
        }
    }

    // ---------------------------------------------------------------- instructions

    private Object valueOf(Value value) {
        var result = env.get(value);
        if (result == null) {
            throw new IllegalStateException("no value for " + value);
        }
        return result;
    }

    private Tensor tensorOf(Value value) {
        if (valueOf(value) instanceof Tensor t) {
            return t;
        }
        throw new UnsupportedException("an array used as a value");
    }

    private Pointer pointerOf(Value value) {
        if (valueOf(value) instanceof Pointer p) {
            return p;
        }
        throw new UnsupportedException("access to memory that is not an array parameter or a local array");
    }

    private Object execute(Inst inst, Mask mask) {
        return switch (inst.opcode()) {
            case Opcode.ConstInt(var v) -> inst.type().isFloat() ? constant(HloType.of(inst.type()), (double) v) : constant(HloType.of(inst.type()), v);
            case Opcode.ConstFloat(var v) -> constant(HloType.of(inst.type()), v);
            case Opcode.Binary(var op) -> op.isFloat ? floating(op, tensorOf(inst.operand(0)), tensorOf(inst.operand(1)))
                    : integer(op, tensorOf(inst.operand(0)), tensorOf(inst.operand(1)));
            case Opcode.Unary(var op) -> {
                var x = tensorOf(inst.operand(0));
                yield switch (op) {
                    case FNEG -> elementwise("negate", x.type, x);
                    case NEG -> integer(Opcode.BinaryOp.SUB, constant(x.type, 0), x);
                    case NOT -> x.type == HloType.PRED ? not(x) : integer(Opcode.BinaryOp.SUB, constant(x.type, -1), x);
                };
            }
            case Opcode.ICmp(var p) -> compare(p, tensorOf(inst.operand(0)), tensorOf(inst.operand(1)));
            case Opcode.FCmp(var p) -> compare(p, tensorOf(inst.operand(0)), tensorOf(inst.operand(1)));
            case Opcode.Select s -> {
                var condition = tensorOf(inst.operand(0));
                if (condition.isConstant()) {
                    yield valueOf(inst.operand(condition.is(0) ? 2 : 1));
                }
                yield select(condition, tensorOf(inst.operand(1)), tensorOf(inst.operand(2)));
            }
            case Opcode.Convert(var op) -> convert(op, tensorOf(inst.operand(0)), HloType.of(inst.type()));
            case Opcode.ArrayLoad a -> load(pointerOf(inst.operand(0)), tensorOf(inst.operand(1)), inst.type());
            case Opcode.ArrayStore a -> {
                store(pointerOf(inst.operand(0)), tensorOf(inst.operand(1)), inst.operand(2), mask);
                yield null;
            }
            case Opcode.ArrayLength a -> {
                var root = pointerOf(inst.operand(0)).root();
                yield constant(HloType.of(inst.type()), storages.get(root).length());
            }
            case Opcode.PointerIndex(var element) -> {
                var pointer = pointerOf(inst.operand(0));
                if (HloType.of(element) != storages.get(pointer.root()).type()) {
                    throw new UnsupportedException("a local array read as another element type");
                }
                var type = indexType(storages.get(pointer.root()).length());
                var elements = integer(Opcode.BinaryOp.MUL, index(tensorOf(inst.operand(1)), type), constant(type, lanes(element)));
                yield new Pointer(pointer.root(), integer(Opcode.BinaryOp.ADD, index(pointer.offset(), type), elements));
            }
            case Opcode.Load l -> load(pointerOf(inst.operand(0)), constant(HloType.S32, 0), inst.type());
            case Opcode.Store s -> {
                store(pointerOf(inst.operand(0)), constant(HloType.S32, 0), inst.operand(1), mask);
                yield null;
            }
            case Opcode.Alloca(var space, var element, var count) -> allocate(inst, space, element, count);
            case Opcode.Intrinsic(var name) -> intrinsic(inst, name, mask);
            default -> throw new UnsupportedException("the operation " + inst.opcode().mnemonic());
        };
    }

    /** The square root of 1 - x * x. */
    private Tensor otherLeg(Tensor x) {
        var one = constant(x.type, 1.0);
        return elementwise("sqrt", x.type, elementwise("multiply", x.type, elementwise("subtract", x.type, one, x), elementwise("add", x.type, one, x)));
    }

    private Object intrinsic(Inst inst, String name, Mask mask) {
        int d = (int) (long) inst.immediates().integer("dim").orElse(0L);
        var type = inst.producesValue() && !(inst.type() instanceof Type.TokenType) ? HloType.of(inst.type()) : null;
        return switch (name) {
            case "tornado.thread_id.global" -> affine(type, globalIndex(d));
            case "tornado.thread_id.local" -> affine(type, positions.get(new Part(d, true)));
            case "tornado.group_id" -> affine(type, positions.get(new Part(d, false)));
            case "tornado.global_size" -> constant(type, global[d]);
            case "tornado.group_size.local" -> constant(type, local[d]);
            case "tornado.group_count" -> constant(type, global[d] / local[d]);
            case "tornado.vector.make" -> vector(inst.operands().stream().map(this::tensorOf).toList());
            case "tornado.vector.lane" -> lane(tensorOf(inst.operand(0)), inst.immediates().requireInt("lane"), lanes(inst.operand(0).type()));
            case "tornado.vector.insert" -> insert(tensorOf(inst.operand(0)), constant(HloType.S32, inst.immediates().requireInt("lane")), tensorOf(inst.operand(1)), lanes(inst.type()));
            case "tornado.vector.lane_at" -> laneAt(tensorOf(inst.operand(0)), tensorOf(inst.operand(1)), lanes(inst.operand(0).type()));
            case "tornado.vector.insert_at" -> insert(tensorOf(inst.operand(0)), tensorOf(inst.operand(1)), tensorOf(inst.operand(2)), lanes(inst.type()));
            case "tornado.local.load_float4" -> load(pointerOf(inst.operand(0)), tensorOf(inst.operand(1)), inst.type());
            case "tornado.barrier.local", "tornado.barrier.global", "tornado.sched_barrier" -> {
                if (!vectorised.isEmpty()) {
                    throw new DependentIterationsException();
                }
                yield null;
            }
            case "tornado.atomic.add", "tornado.atomic.min", "tornado.atomic.max" -> {
                if (!inst.users().isEmpty()) {
                    throw new UnsupportedException("the previous value of an atomic operation");
                }
                // An array, an index and a value; or a pointer to the element and a value.
                boolean indexed = inst.operands().size() == 3;
                scatter(pointerOf(inst.operand(0)), indexed ? tensorOf(inst.operand(1)) : constant(HloType.S32, 0), tensorOf(inst.operand(indexed ? 2 : 1)), mask, switch (name) {
                    case "tornado.atomic.add" -> "add";
                    case "tornado.atomic.min" -> "minimum";
                    default -> "maximum";
                });
                yield null;
            }
            default -> {
                if (!name.startsWith("math.")) {
                    throw new UnsupportedException("the operation " + name);
                }
                yield math(name.substring(5), type, inst.operands().stream().map(this::tensorOf).toArray(Tensor[]::new));
            }
        };
    }

    private Tensor math(String name, HloType type, Tensor[] x) {
        if (identities.contains(x[0]) && (name.equals("min") || name.equals("max"))) {
            return x[1];
        }
        if (x.length > 1 && identities.contains(x[1]) && (name.equals("min") || name.equals("max"))) {
            return x[0];
        }
        return switch (name) {
            case "abs" -> elementwise("abs", type, x);
            case "min" -> elementwise("minimum", type, x);
            case "max" -> elementwise("maximum", type, x);
            case "sqrt" -> elementwise("sqrt", type, x);
            case "rsqrt" -> elementwise("rsqrt", type, x);
            case "exp" -> elementwise("exponential", type, x);
            case "log" -> elementwise("log", type, x);
            case "sin" -> elementwise("sine", type, x);
            case "cos" -> elementwise("cosine", type, x);
            case "tanh" -> elementwise("tanh", type, x);
            case "floor" -> elementwise("floor", type, x);
            case "ceil" -> elementwise("ceil", type, x);
            case "pow" -> elementwise("power", type, x);
            case "atan2" -> elementwise("atan2", type, x);
            case "fma" -> floating(Opcode.BinaryOp.FADD, floating(Opcode.BinaryOp.FMUL, x[0], x[1]), x[2]);
            case "tan" -> elementwise("tan", type, x);
            case "cbrt" -> elementwise("cbrt", type, x);
            case "expm1" -> elementwise("exponential-minus-one", type, x);
            case "log1p" -> elementwise("log-plus-one", type, x);
            case "rint" -> elementwise("round-nearest-even", type, x);
            case "signum" -> elementwise("sign", type, x);
            case "log10" -> elementwise("multiply", type, elementwise("log", type, x), constant(type, 1 / Math.log(10)));
            case "log2" -> elementwise("multiply", type, elementwise("log", type, x), constant(type, 1 / Math.log(2)));
            case "asin" -> elementwise("atan2", type, x[0], otherLeg(x[0]));
            case "acos" -> elementwise("atan2", type, otherLeg(x[0]), x[0]);
            case "atan" -> elementwise("atan2", type, x[0], constant(type, 1.0));
            case "sinpi" -> elementwise("sine", type, elementwise("multiply", type, x[0], constant(type, Math.PI)));
            case "cospi" -> elementwise("cosine", type, elementwise("multiply", type, x[0], constant(type, Math.PI)));
            case "hypot" -> elementwise("sqrt", type, elementwise("add", type, elementwise("multiply", type, x[0], x[0]), elementwise("multiply", type, x[1], x[1])));
            default -> throw new UnsupportedException("Math." + name);
        };
    }

    // ---------------------------------------------------------------- tensors

    private static Tensor tensor(HloType type, List<Axis> axes, java.util.function.Supplier<Op> make) {
        return new Tensor(type, axes, null, null, null, null, make);
    }

    private Tensor constant(HloType type, long value) {
        long wrapped = type.wrap(value);
        return new Tensor(type, List.of(), Affine.of(wrapped), null, null, null, () -> hlo.constant(type, wrapped));
    }

    private Tensor constant(HloType type, double value) {
        return tensor(type, List.of(), () -> hlo.constant(type, value));
    }

    /** The tensor of {@code value}, or null when some element does not fit {@code type}. */
    private Tensor affine(HloType type, Affine value) {
        if (value.isConstant()) {
            return type.fits(value.constant()) ? constant(type, value.constant()) : null;
        }
        if (type == HloType.PRED || !type.fits(value.min()) || !type.fits(value.max())) {
            return null;
        }
        var axes = List.copyOf(value.terms().keySet());
        return new Tensor(type, axes, value, null, null, null, () -> {
            var shape = Tensor.shape(axes);
            Op sum = null;
            for (int i = 0; i < axes.size(); i++) {
                long k = value.terms().get(axes.get(i));
                Op term = hlo.iota(type, shape, i);
                if (k != 1) {
                    term = hlo.op("multiply", type, shape, term, hlo.broadcast(hlo.constant(type, k), shape));
                }
                sum = sum == null ? term : hlo.op("add", type, shape, sum, term);
            }
            return value.constant() == 0 ? sum : hlo.op("add", type, shape, sum, hlo.broadcast(hlo.constant(type, value.constant()), shape));
        });
    }

    private static List<Axis> union(List<Axis> a, List<Axis> b) {
        if (a.equals(b)) {
            return a;
        }
        var all = new TreeSet<>(a);
        all.addAll(b);
        return List.copyOf(all);
    }

    private Op expand(Tensor x, List<Axis> axes) {
        return hlo.broadcast(x.op(), Tensor.shape(axes), at(axes, x.axes));
    }

    private Tensor elementwise(String opcode, HloType type, Tensor... operands) {
        var axes = operands[0].axes;
        for (var operand : operands) {
            axes = union(axes, operand.axes);
        }
        var all = axes;
        return tensor(type, all, () -> {
            var expanded = new Op[operands.length];
            for (int i = 0; i < operands.length; i++) {
                expanded[i] = expand(operands[i], all);
            }
            return hlo.op(opcode, type, Tensor.shape(all), expanded);
        });
    }

    private Tensor floating(Opcode.BinaryOp op, Tensor a, Tensor b) {
        if (identities.contains(a)) {
            return op == Opcode.BinaryOp.FSUB ? elementwise("negate", b.type, b) : b;
        }
        if (identities.contains(b)) {
            return a;
        }
        return switch (op) {
            case FADD -> elementwise("add", a.type, a, b);
            case FSUB -> elementwise("subtract", a.type, a, b);
            case FMUL -> {
                var product = elementwise("multiply", a.type, a, b);
                yield new Tensor(a.type, product.axes, null, a, b, null, product::op);
            }
            case FDIV -> elementwise("divide", a.type, a, b);
            case FREM -> elementwise("remainder", a.type, a, b);
            default -> throw new IllegalArgumentException(op.text);
        };
    }

    private Tensor integer(Opcode.BinaryOp op, Tensor a, Tensor b) {
        var type = a.type;
        if (identities.contains(a)) {
            return op == Opcode.BinaryOp.SUB ? integer(op, constant(type, 0), b) : b;
        }
        if (identities.contains(b)) {
            return a;
        }
        if (type == HloType.PRED) {
            return switch (op) {
                case AND -> logical("and", a, b);
                case OR -> logical("or", a, b);
                case XOR -> a.isConstant() ? a.is(0) ? b : not(b) : b.isConstant() ? b.is(0) ? a : not(a) : elementwise("xor", HloType.PRED, a, b);
                default -> throw new UnsupportedException("boolean " + op.text);
            };
        }
        var known = known(op, a, b);
        if (known != null) {
            return known;
        }
        long bits = 8L * type.bytes();
        switch (op) {
            case SHL, SHR, USHR -> b = b.isConstant() ? constant(type, b.affine.constant() & bits - 1) : elementwise("and", type, b, constant(type, bits - 1));
            default -> {
            }
        }
        return switch (op) {
            case ADD -> elementwise("add", type, a, b);
            case SUB -> elementwise("subtract", type, a, b);
            case MUL -> elementwise("multiply", type, a, b);
            case DIV -> elementwise("divide", type, a, b);
            case REM -> elementwise("remainder", type, a, b);
            case AND -> elementwise("and", type, a, b);
            case OR -> elementwise("or", type, a, b);
            case XOR -> elementwise("xor", type, a, b);
            case SHL -> elementwise("shift-left", type, a, b);
            case USHR -> elementwise("shift-right-logical", type, a, b);
            case SHR -> elementwise("shift-right-arithmetic", type, a, b);
            default -> throw new IllegalArgumentException(op.text);
        };
    }

    /** The result when it is a constant or an affine value; else null. */
    private Tensor known(Opcode.BinaryOp op, Tensor a, Tensor b) {
        var type = a.type;
        long bits = 8L * type.bytes();
        if (a.isConstant() && b.isConstant()) {
            long x = a.affine.constant();
            long y = b.affine.constant();
            if (y == 0 && op.canTrap()) {
                return null;
            }
            return constant(type, switch (op) {
                case ADD -> x + y;
                case SUB -> x - y;
                case MUL -> x * y;
                case DIV -> x / y;
                case REM -> x % y;
                case AND -> x & y;
                case OR -> x | y;
                case XOR -> x ^ y;
                case SHL -> x << (y & bits - 1);
                case SHR -> x >> (y & bits - 1);
                case USHR -> bits == 64 ? x >>> (y & 63) : (x & (1L << bits) - 1) >>> (y & bits - 1);
                default -> throw new IllegalArgumentException(op.text);
            });
        }
        if (b.is(0) && (op == Opcode.BinaryOp.ADD || op == Opcode.BinaryOp.SUB || op == Opcode.BinaryOp.OR || op == Opcode.BinaryOp.XOR) || b.is(1) && (op == Opcode.BinaryOp.MUL || op == Opcode.BinaryOp.DIV)) {
            return a;
        }
        if (a.is(0) && op == Opcode.BinaryOp.ADD || a.is(1) && op == Opcode.BinaryOp.MUL) {
            return b;
        }
        if ((a.is(0) || b.is(0)) && op == Opcode.BinaryOp.MUL) {
            return constant(type, 0);
        }
        if (a.affine == null || b.affine == null) {
            return null;
        }
        long y = b.isConstant() ? b.affine.constant() : 0;
        long shift = y & bits - 1;
        var result = switch (op) {
            case ADD -> a.affine.plus(b.affine);
            case SUB -> a.affine.plus(b.affine.times(-1));
            case MUL -> b.isConstant() ? a.affine.times(y) : a.isConstant() ? b.affine.times(a.affine.constant()) : null;
            case SHL -> b.isConstant() && shift < 31 ? a.affine.times(1L << shift) : null;
            case DIV -> b.isConstant() ? a.affine.divide(y).map(q -> q[0]).orElse(null) : null;
            case REM -> b.isConstant() ? a.affine.divide(y).map(q -> q[1]).orElse(null) : null;
            case SHR, USHR -> b.isConstant() && shift < 31 ? a.affine.divide(1L << shift).map(q -> q[0]).orElse(null) : null;
            case AND -> b.isConstant() && y > 0 && (y & y + 1) == 0 ? a.affine.divide(y + 1).map(q -> q[1]).orElse(null) : null;
            default -> null;
        };
        return result == null ? null : affine(type, result);
    }

    private Tensor logical(String op, Tensor a, Tensor b) {
        boolean and = op.equals("and");
        if (a.isConstant()) {
            return a.is(0) == and ? a : b;
        }
        if (b.isConstant()) {
            return b.is(0) == and ? b : a;
        }
        return a == b ? a : elementwise(op, HloType.PRED, a, b);
    }

    private Tensor not(Tensor x) {
        if (x.isConstant()) {
            return constant(HloType.PRED, x.is(0) ? 1 : 0);
        }
        if (x.negationOf != null) {
            return x.negationOf;
        }
        return new Tensor(HloType.PRED, x.axes, null, null, null, x, () -> hlo.op("not", HloType.PRED, x.shape(), x.op()));
    }

    private Tensor select(Tensor condition, Tensor a, Tensor b) {
        if (condition.isConstant()) {
            return condition.is(0) ? b : a;
        }
        return a == b ? a : condition.negationOf != null ? select(condition.negationOf, b, a) : elementwise("select", a.type, condition, a, b);
    }

    private Tensor elementwise2(String direction, Tensor a, Tensor b) {
        var axes = union(a.axes, b.axes);
        return tensor(HloType.PRED, axes, () -> hlo.compare(direction, expand(a, axes), expand(b, axes)));
    }

    private Tensor compare(Opcode.IntPredicate predicate, Tensor a, Tensor b) {
        var signed = switch (predicate) {
            case ULT -> Opcode.IntPredicate.SLT;
            case ULE -> Opcode.IntPredicate.SLE;
            case UGT -> Opcode.IntPredicate.SGT;
            case UGE -> Opcode.IntPredicate.SGE;
            default -> predicate;
        };
        if (signed != predicate && (a.affine == null || b.affine == null || a.affine.min() < 0 || b.affine.min() < 0)) {
            // Unsigned order is signed order with the sign bit flipped.
            var flip = constant(a.type, 1L << (8 * a.type.bytes() - 1));
            return compare(signed, integer(Opcode.BinaryOp.ADD, a, flip), integer(Opcode.BinaryOp.ADD, b, flip));
        }
        if (a.type == HloType.PRED && (a.isConstant() || b.isConstant())) {
            var x = a.isConstant() ? b : a;
            var c = a.isConstant() ? a : b;
            return c.is(1) == (signed == Opcode.IntPredicate.EQ) ? x : not(x);
        }
        if (a.affine != null && b.affine != null) {
            var difference = a.affine.plus(b.affine.times(-1));
            long min = difference.min();
            long max = difference.max();
            Boolean always = switch (signed) {
                case SLT -> max < 0 ? Boolean.TRUE : min >= 0 ? Boolean.FALSE : null;
                case SLE -> max <= 0 ? Boolean.TRUE : min > 0 ? Boolean.FALSE : null;
                case SGT -> min > 0 ? Boolean.TRUE : max <= 0 ? Boolean.FALSE : null;
                case SGE -> min >= 0 ? Boolean.TRUE : max < 0 ? Boolean.FALSE : null;
                case EQ -> min == 0 && max == 0 ? Boolean.TRUE : min > 0 || max < 0 ? Boolean.FALSE : null;
                default -> min == 0 && max == 0 ? Boolean.FALSE : min > 0 || max < 0 ? Boolean.TRUE : null;
            };
            if (always != null) {
                return constant(HloType.PRED, always ? 1 : 0);
            }
            if (signed == Opcode.IntPredicate.EQ) {
                var equal = elementwise2("EQ", a, b);
                solve(difference).ifPresent(position -> pins.put(equal, position));
                return equal;
            }
        }
        return switch (signed) {
            case SLT -> elementwise2("LT", a, b);
            case SLE -> elementwise2("LE", a, b);
            case SGT -> elementwise2("GT", a, b);
            case SGE -> elementwise2("GE", a, b);
            case EQ -> elementwise2("EQ", a, b);
            default -> not(compare(Opcode.IntPredicate.EQ, a, b));
        };
    }

    /** The only position at which {@code value} is 0, when its axes are the digits of a number. */
    private static java.util.Optional<Map<Axis, Long>> solve(Affine value) {
        var layout = value.layout().orElse(null);
        if (layout == null || layout.dimensions().stream().anyMatch(Affine.Dimension::reversed)) {
            return java.util.Optional.empty();
        }
        long rest = -layout.start();
        var position = new HashMap<Axis, Long>();
        for (var dimension : layout.dimensions()) {
            long at = rest / dimension.stride();
            if (rest < 0 || at >= dimension.axis().extent) {
                return java.util.Optional.empty();
            }
            position.put(dimension.axis(), at);
            rest -= at * dimension.stride();
        }
        return rest == 0 ? java.util.Optional.of(position) : java.util.Optional.empty();
    }

    private Tensor compare(Opcode.FloatPredicate predicate, Tensor a, Tensor b) {
        return switch (predicate) {
            case OEQ -> elementwise2("EQ", a, b);
            case OLT -> elementwise2("LT", a, b);
            case OLE -> elementwise2("LE", a, b);
            case OGT -> elementwise2("GT", a, b);
            case OGE -> elementwise2("GE", a, b);
            case UNE -> elementwise2("NE", a, b);
            case ONE -> logical("or", elementwise2("LT", a, b), elementwise2("GT", a, b));
            case UEQ -> not(compare(Opcode.FloatPredicate.ONE, a, b));
            case ULT -> not(elementwise2("GE", a, b));
            case ULE -> not(elementwise2("GT", a, b));
            case UGT -> not(elementwise2("LE", a, b));
            case UGE -> not(elementwise2("LT", a, b));
            case ORD -> logical("and", elementwise2("EQ", a, a), elementwise2("EQ", b, b));
            case UNO -> not(compare(Opcode.FloatPredicate.ORD, a, b));
        };
    }

    private Tensor convert(Opcode.ConvertOp op, Tensor x, HloType to) {
        if (x.type == to) {
            return x;
        }
        return switch (op) {
            case SEXT -> {
                var same = x.affine == null || x.type == HloType.PRED ? null : affine(to, x.affine);
                yield same != null ? same : elementwise("convert", to, x);
            }
            case ZEXT -> {
                var same = x.affine == null || x.affine.min() < 0 ? null : affine(to, x.affine);
                yield same != null ? same : switch (x.type) {
                    case S8 -> elementwise("convert", to, elementwise("bitcast-convert", HloType.U8, x));
                    case S16 -> elementwise("convert", to, elementwise("bitcast-convert", HloType.U16, x));
                    case S32 -> integer(Opcode.BinaryOp.AND, elementwise("convert", to, x), constant(to, 0xffffffffL));
                    default -> elementwise("convert", to, x);
                };
            }
            case TRUNC -> {
                if (to == HloType.PRED) {
                    yield compare(Opcode.IntPredicate.NE, integer(Opcode.BinaryOp.AND, x, constant(x.type, 1)), constant(x.type, 0));
                }
                var same = x.affine == null ? null : x.isConstant() ? constant(to, x.affine.constant()) : affine(to, x.affine);
                yield same != null ? same : elementwise("convert", to, x);
            }
            case I2F -> x.isConstant() ? constant(to, to == HloType.F32 ? (double) (float) x.affine.constant() : (double) x.affine.constant()) : elementwise("convert", to, x);
            case FEXT, FTRUNC -> elementwise("convert", to, x);
            case BITCAST -> elementwise("bitcast-convert", to, x);
            case F2I_SAT -> {
                double limit = to == HloType.S64 ? 0x1p63 : 0x1p31;
                var wide = to == HloType.S64 ? to : HloType.S32;
                var result = elementwise("convert", wide, x);
                result = select(elementwise2("GE", x, constant(x.type, limit)), constant(wide, wide == HloType.S64 ? Long.MAX_VALUE : Integer.MAX_VALUE), result);
                result = select(elementwise2("LT", x, constant(x.type, -limit)), constant(wide, wide == HloType.S64 ? Long.MIN_VALUE : Integer.MIN_VALUE), result);
                result = select(elementwise2("EQ", x, x), result, constant(wide, 0));
                yield wide == to ? result : elementwise("convert", to, result);
            }
        };
    }

    // ---------------------------------------------------------------- vectors

    /** The number of lanes of a value of {@code type}: 1 for a scalar. */
    private static int lanes(Type type) {
        return type instanceof Type.VectorType(var element, var length) ? length : 1;
    }

    private Axis laneAxis(int lanes) {
        return laneAxes.computeIfAbsent(lanes, n -> new Axis(nextAxis++, n, null));
    }

    private Tensor vector(List<Tensor> lanes) {
        var first = lanes.get(0);
        if (lanes.stream().allMatch(l -> l == first || l.isConstant() && first.isConstant() && l.affine.equals(first.affine))) {
            return first;
        }
        List<Axis> each = List.of();
        for (var lane : lanes) {
            each = union(each, lane.axes);
        }
        var points = each;
        var axis = laneAxis(lanes.size());
        var axes = union(points, List.of(axis));
        var shape = Tensor.shape(axes);
        shape[axes.indexOf(axis)] = 1;
        var vector = tensor(first.type, axes, () -> hlo.concatenate(axes.indexOf(axis), lanes.stream().map(l -> hlo.reshape(expand(l, points), shape)).toList()));
        lanesOf.put(vector, List.copyOf(lanes));
        return vector;
    }

    private Tensor lane(Tensor vector, int lane, int lanes) {
        var made = lanesOf.get(vector);
        return made != null ? made.get(lane) : pin(vector, Map.of(laneAxis(lanes), (long) lane));
    }

    /** The lane {@code index} says. An index outside the vector gives the last one: Java throws there. */
    private Tensor laneAt(Tensor vector, Tensor index, int lanes) {
        if (index.isConstant() && index.affine.constant() >= 0 && index.affine.constant() < lanes) {
            return lane(vector, (int) index.affine.constant(), lanes);
        }
        var value = lane(vector, lanes - 1, lanes);
        for (int l = lanes - 2; l >= 0; l--) {
            value = select(compare(Opcode.IntPredicate.EQ, index, constant(index.type, l)), lane(vector, l, lanes), value);
        }
        return value;
    }

    private Tensor insert(Tensor vector, Tensor index, Tensor value, int lanes) {
        var all = new ArrayList<Tensor>();
        for (int l = 0; l < lanes; l++) {
            all.add(select(compare(Opcode.IntPredicate.EQ, index, constant(index.type, l)), value, lane(vector, l, lanes)));
        }
        return vector(all);
    }

    /** The indices of all lanes of a {@code type} at index {@code at}, or {@code at} for a scalar. */
    private Tensor laneIndices(Pointer pointer, Tensor at, Type type) {
        int lanes = lanes(type);
        if (lanes == 1) {
            return at;
        }
        var storage = storages.get(pointer.root());
        var wide = indexType(storage.length());
        // An array of bytes is indexed in bytes.
        long stride = storage.type() == HloType.S8 ? HloType.of(type).bytes() : 1;
        return integer(Opcode.BinaryOp.ADD, index(at, wide), affine(wide, Affine.of(laneAxis(lanes)).times(stride)));
    }

    private Tensor load(Pointer pointer, Tensor at, Type type) {
        return load(pointer, laneIndices(pointer, at, type), HloType.of(type));
    }

    private void store(Pointer pointer, Tensor at, Value value, Mask mask) {
        store(pointer, laneIndices(pointer, at, value.type()), tensorOf(value), mask);
    }

    // ---------------------------------------------------------------- memory

    /** The type that holds the indices of an array of {@code length} elements, and {@code length} itself. */
    private static HloType indexType(long length) {
        return length > Integer.MAX_VALUE ? HloType.S64 : HloType.S32;
    }

    private Tensor index(Tensor index, HloType type) {
        return index.type == type ? index : convert(index.type.bytes() > type.bytes() ? Opcode.ConvertOp.TRUNC : Opcode.ConvertOp.SEXT, index, type);
    }

    /** The index into the flat array of all copies of {@code pointer}'s array. */
    private Tensor flatIndex(Pointer pointer, Tensor index) {
        var storage = storages.get(pointer.root());
        var type = indexType(storage.length());
        var element = integer(Opcode.BinaryOp.ADD, index(pointer.offset(), type), index(index, type));
        var base = affine(type, storage.base());
        return integer(Opcode.BinaryOp.ADD, element, base);
    }

    private Pointer allocate(Inst inst, AddressSpace space, Type element, int elements) {
        var type = HloType.of(element);
        long count = (long) elements * lanes(element);
        boolean shared = space == AddressSpace.SHARED;
        long items = local[0] * local[1] * local[2];
        long copies = global[0] * global[1] * global[2] / items;
        var base = linear(false);
        if (!shared) {
            base = base.times(items).plus(linear(true));
            copies *= items;
        }
        long length = Math.multiplyExact(copies, count);
        if (length > Integer.MAX_VALUE) {
            throw new UnsupportedException("local arrays of " + length + " elements in total");
        }
        if (!shared && !vectorised.isEmpty()) {
            throw new DependentIterationsException();
        }
        storages.put(inst, new Storage(type, length, base.times(count)));
        if (!shared || !memory.containsKey(inst)) {
            memory.put(inst, hlo.broadcast(hlo.zero(type), new long[] { length }));
        }
        return new Pointer(inst, constant(HloType.S32, 0));
    }

    private void record(Object root, Affine index, boolean store) {
        for (var loop : vectorised) {
            loop.accesses().computeIfAbsent(root, r -> new ArrayList<>()).add(index);
            if (store) {
                loop.stored().add(root);
            }
        }
    }

    /** A layout worth materialising: not much larger than the array itself. */
    private static Affine.Layout addressable(Affine index, long length) {
        var layout = index == null ? null : index.layout().orElse(null);
        return layout == null || layout.span() > 4 * length + 1024 ? null : layout;
    }

    /** A boolean as the byte that holds it, or such a byte as a boolean. */
    private Tensor asBoolean(Tensor value, HloType type) {
        return convert(type == HloType.PRED ? Opcode.ConvertOp.TRUNC : Opcode.ConvertOp.ZEXT, value, type);
    }

    /** The integer type with the size of {@code type}, to take a value of a byte array apart or put it together with. */
    private HloType word(Pointer pointer, HloType type) {
        if (storages.get(pointer.root()).type() != HloType.S8) {
            throw new UnsupportedException("an access of an array as another element type");
        }
        return switch (type.bytes()) {
            case 1 -> HloType.S8;
            case 2 -> HloType.S16;
            case 4 -> HloType.S32;
            default -> HloType.S64;
        };
    }

    /** Reads a value of {@code type} from a byte array, lowest byte first. */
    private Tensor loadWord(Pointer pointer, Tensor at, HloType type) {
        var word = word(pointer, type);
        Tensor all = null;
        for (int i = 0; i < word.bytes(); i++) {
            var part = convert(Opcode.ConvertOp.ZEXT, load(pointer, integer(Opcode.BinaryOp.ADD, at, constant(at.type, i)), HloType.S8), word);
            var shifted = integer(Opcode.BinaryOp.SHL, part, constant(word, 8L * i));
            all = all == null ? shifted : integer(Opcode.BinaryOp.OR, all, shifted);
        }
        return convert(Opcode.ConvertOp.BITCAST, all, type);
    }

    private void storeWord(Pointer pointer, Tensor at, Tensor stored, Mask mask) {
        var word = word(pointer, stored.type);
        var all = convert(Opcode.ConvertOp.BITCAST, stored, word);
        for (int i = 0; i < word.bytes(); i++) {
            var part = convert(Opcode.ConvertOp.TRUNC, integer(Opcode.BinaryOp.USHR, all, constant(word, 8L * i)), HloType.S8);
            store(pointer, integer(Opcode.BinaryOp.ADD, at, constant(at.type, i)), part, mask);
        }
    }

    private Tensor load(Pointer pointer, Tensor at, HloType type) {
        var root = pointer.root();
        var storage = storages.get(root);
        if (storage.type() != type) {
            return type == HloType.PRED || storage.type() == HloType.PRED ? asBoolean(load(pointer, at, storage.type()), type) : loadWord(pointer, at, type);
        }
        var index = flatIndex(pointer, at);
        record(root, index.affine, false);
        var array = memory.get(root);
        var layout = addressable(index.affine, storage.length());
        if (layout == null) {
            return tensor(type, index.axes, () -> {
                long count = HloModule.count(index.shape());
                return hlo.reshape(hlo.gather(array, hlo.reshape(index.op(), count)), index.shape());
            });
        }
        return tensor(type, index.axes, () -> {
            var dimensions = layout.dimensions();
            int rank = dimensions.size();
            var window = hlo.pad(array, new long[] { -layout.start() }, new long[] { layout.start() + layout.span() - storage.length() });
            var radices = new long[rank + 1];
            var extents = new long[rank + 1];
            for (int i = 0; i < rank; i++) {
                radices[i] = layout.radix(i);
                extents[i] = dimensions.get(i).axis().extent;
            }
            radices[rank] = layout.innerStride();
            extents[rank] = 1;
            var cut = hlo.slice(hlo.reshape(window, radices), new long[rank + 1], extents);
            var order = dimensions.stream().map(Affine.Dimension::axis).toList();
            var elements = hlo.reshape(cut, Tensor.shape(order));
            return hlo.transpose(hlo.reverse(elements, reversed(layout)), at(order, index.axes));
        });
    }

    private static long[] reversed(Affine.Layout layout) {
        return java.util.stream.LongStream.range(0, layout.dimensions().size()).filter(i -> layout.dimensions().get((int) i).reversed()).toArray();
    }

    private void store(Pointer pointer, Tensor at, Tensor stored, Mask mask) {
        var root = pointer.root();
        var storage = storages.get(root);
        if (stored.type != storage.type() && stored.type != HloType.PRED && storage.type() != HloType.PRED) {
            storeWord(pointer, at, stored, mask);
            return;
        }
        var value = stored.type == storage.type() ? stored : asBoolean(stored, storage.type());
        var index = flatIndex(pointer, at);
        record(root, index.affine, true);

        // if (id == 0) out[...] = x: only that position of the axis is needed.
        var where = mask;
        if (index.affine != null && mask.terms().size() == 1) {
            for (var literal : mask.terms().iterator().next()) {
                var position = literal.positive() ? pins.get(literal.value()) : null;
                if (position != null) {
                    var rest = new java.util.HashSet<>(where.terms().iterator().next());
                    rest.remove(literal);
                    var condition = tensor(new Mask(Set.of(Set.copyOf(rest))));
                    index = pin(index, position);
                    value = pin(value, position);
                    var pinned = pin(condition, position);
                    where = pinned.is(1) ? Mask.ALL : Mask.ALL.and(literal(pinned));
                    break;
                }
            }
        }
        var condition = where.isAll() ? null : tensor(where);
        var axes = union(index.axes, value.axes);
        axes = condition == null ? axes : union(axes, condition.axes);
        var layout = addressable(index.affine, storage.length());
        if (layout == null || layout.dimensions().size() != axes.size()) {
            scatter(root, index, value, condition, axes, HloModule.Combiner.SECOND);
            return;
        }
        boolean whole = layout.dense() && layout.start() == 0 && layout.span() == storage.length();
        var written = place(expand(value, axes), axes, layout, storage.length());
        if (!whole || condition != null) {
            var covered = place(expand(condition == null ? constant(HloType.PRED, 1) : condition, axes), axes, layout, storage.length());
            written = hlo.op("select", storage.type(), new long[] { storage.length() }, covered, written, memory.get(root));
        }
        memory.put(root, written);
    }

    /** {@code x} at one position of some axes. */
    private Tensor pin(Tensor x, Map<Axis, Long> position) {
        if (x.affine != null) {
            var rest = new TreeMap<Axis, Long>();
            long constant = x.affine.constant();
            for (var e : x.affine.terms().entrySet()) {
                var at = position.get(e.getKey());
                if (at == null) {
                    rest.put(e.getKey(), e.getValue());
                } else {
                    constant += at * e.getValue();
                }
            }
            return affine(x.type, new Affine(constant, rest));
        }
        if (x.axes.stream().noneMatch(position::containsKey)) {
            return x;
        }
        var rest = x.axes.stream().filter(a -> !position.containsKey(a)).toList();
        return tensor(x.type, rest, () -> {
            var start = new long[x.axes.size()];
            var limit = new long[x.axes.size()];
            for (int i = 0; i < start.length; i++) {
                var at = position.get(x.axes.get(i));
                start[i] = at == null ? 0 : at;
                limit[i] = at == null ? x.axes.get(i).extent : at + 1;
            }
            return hlo.reshape(hlo.slice(x.op(), start, limit), Tensor.shape(rest));
        });
    }

    /** The flat array with {@code x} at the elements {@code layout} addresses and zeros elsewhere. */
    private Op place(Op x, List<Axis> axes, Affine.Layout layout, long length) {
        var dimensions = layout.dimensions();
        int rank = dimensions.size();
        var order = dimensions.stream().map(Affine.Dimension::axis).toList();
        var elements = hlo.reverse(hlo.transpose(x, at(axes, order)), reversed(layout));
        var extents = new long[rank + 1];
        var gaps = new long[rank + 1];
        for (int i = 0; i < rank; i++) {
            extents[i] = order.get(i).extent;
            gaps[i] = layout.radix(i) - extents[i];
        }
        extents[rank] = 1;
        gaps[rank] = layout.innerStride() - 1;
        var spaced = hlo.pad(hlo.reshape(elements, extents), new long[rank + 1], gaps);
        return hlo.pad(hlo.reshape(spaced, layout.span()), new long[] { layout.start() }, new long[] { length - layout.start() - layout.span() });
    }

    private void scatter(Pointer pointer, Tensor at, Tensor value, Mask mask, String combiner) {
        var index = flatIndex(pointer, at);
        if (storages.get(pointer.root()).type().isFloat() && !reassociate && !vectorised.isEmpty()) {
            throw new DependentIterationsException();
        }
        for (var loop : vectorised) {
            var other = loop.updated().putIfAbsent(pointer.root(), combiner);
            if (other != null && !other.equals(combiner)) {
                throw new DependentIterationsException();
            }
        }
        var condition = mask.isAll() ? null : tensor(mask);
        // Every work-item takes part, also when all of them update the same element with the same value.
        var points = new TreeSet<>(workItemAxes);
        vectorised.forEach(loop -> points.add(loop.axis()));
        var axes = union(union(index.axes, value.axes), List.copyOf(points));
        scatter(pointer.root(), index, value, condition, condition == null ? axes : union(axes, condition.axes), combiner);
    }

    /** Elements masked out go to one more element at the end of the array, which is then dropped. */
    private void scatter(Object root, Tensor index, Tensor value, Tensor condition, List<Axis> axes, String combiner) {
        if (!vectorised.isEmpty() && combiner.equals(HloModule.Combiner.SECOND)) {
            throw new DependentIterationsException();
        }
        var storage = storages.get(root);
        long length = storage.length();
        long count = HloModule.count(Tensor.shape(axes));
        var target = condition == null ? index : select(condition, index, constant(index.type, length));
        var array = hlo.concatenate(memory.get(root), hlo.broadcast(hlo.zero(storage.type()), new long[] { 1 }));
        var updated = hlo.scatter(array, hlo.reshape(expand(target, axes), count), hlo.reshape(expand(value, axes), count), combiner);
        memory.put(root, hlo.slice(updated, new long[] { 0 }, new long[] { length }));
    }
}
