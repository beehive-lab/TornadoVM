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
import java.util.Arrays;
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
 * maximum, becomes one more dimension; {@code sum += a[...] * b[...]} becomes a {@code dot}. Any other loop
 * is unrolled if it is short and its trip count is known. What is left becomes a {@code while}: one that all
 * work-items leave together as it is, and one whose trip count depends on the work-item by going on until
 * the last work-item has left, with the values of those that left held. {@link HloTarget#NEURON} has no
 * {@code while}: there such a loop is refused.</p>
 *
 * <p>An array index that is an affine function of the dimensions becomes a slice, a reshape and a
 * transpose; any other index becomes a gather or a scatter. A vector is loaded and stored with its lanes as
 * one more dimension, and is a tensor for each lane in between.</p>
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

    /** Iterations, operations and instructions run after which a loop becomes a {@code while}; most instructions make no operation until their result is used. */
    private static final int MAX_UNROLLED_ITERATIONS = 64;
    private static final int MAX_UNROLLED_OPERATIONS = 6_000;
    private static final int MAX_UNROLLED_INSTRUCTIONS = 50_000;

    /** Operations after which the kernel is given up. */
    private static final int MAX_OPERATIONS = 500_000;

    /** The same for a target without {@code while}, where the cause is a loop, and the instructions run. */
    private static final int MAX_OPERATIONS_UNROLLED = 60_000;
    private static final int MAX_INSTRUCTIONS_UNROLLED = 200_000;

    private static final String TOO_LONG = "a loop too long to unroll, or whose trip count depends on data (the target has no loops)";

    /** Element comparisons {@link #combineIntegers} may make. */
    private static final long MAX_COMPARED = 1L << 26;

    /** A part of the grid: the work-groups or the work-items of a group, in one dimension. */
    private record Part(int dimension, boolean local) {
    }

    private record Digit(Part part, int index) {
    }

    /** An array field of an object parameter; {@code field} is its path, as {@code storage} or {@code matrix.storage}. */
    private record FieldRoot(int parameter, String field) {
    }

    /**
     * An array: a kernel parameter, a field of one, or an allocation. {@code base} is added to every index (the
     * work-group's or work-item's own copy) and {@code count} is the length of one copy, in elements of
     * {@code lanes} scalars.
     */
    private record Storage(HloType type, long length, Affine base, long count, int lanes) {
        Storage(HloType type, long length) {
            this(type, length, Affine.of(0), length, 1);
        }
    }

    /** A pointer to scalar {@code offset} of the array {@code root}. */
    record Pointer(Object root, Tensor offset) {
    }

    /** An {@code AtomicInteger} the kernel creates, by its slot. */
    private record Counter(int slot) {
    }

    /** One of two pointers. */
    private record Choice(Tensor condition, Object a, Object b) {
    }

    /** An object parameter, or an object one of its fields holds; {@code path} is empty or ends in a dot. */
    private record ObjectRef(int parameter, String path) {
    }

    /** A vector value. */
    record Vector(List<Tensor> lanes) {
    }

    private record Arrival(Mask mask, List<Object> arguments) {
    }

    private interface Sink {
        void deliver(Block target, List<Object> arguments, Mask mask);
    }

    /** A loop being turned into {@code axis}, with the array accesses its body makes and the atomic operation it applies to other arrays. */
    private record Vectorised(Axis axis, Map<Object, List<Affine>> accesses, Set<Object> stored, Map<Object, String> updated) {
    }

    enum Reduction {
        ADD("add"), MUL("multiply"), MIN("minimum"), MAX("maximum");

        final String opcode;

        Reduction(String opcode) {
            this.opcode = opcode;
        }
    }

    private final Function function;
    private final long[] global;
    private final long[] local;
    private final long[] offset;
    private final HloArguments arguments;
    private final boolean reassociate;
    private final Map<Part, List<Long>> digits;

    private final HloTarget target;
    final HloModule hlo;
    private final List<Block> order;
    private final DominatorTree dominators;
    private final LoopForest loops;
    /** Exit tests of vectorised loops, whose outcome is known while the last header runs. */
    private final Map<Value, Tensor> decided = new IdentityHashMap<>();
    private final boolean groups;
    private final Map<Part, Affine> positions = new HashMap<>();
    private final List<Axis> workItemAxes = new ArrayList<>();
    private int nextAxis;
    /** Instructions run so far, those of each unrolled iteration included. */
    private long instructions;

    private Map<Value, Object> env = new IdentityHashMap<>();
    Map<Object, Op> memory = new LinkedHashMap<>();
    private final Map<Object, Storage> storages = new HashMap<>();
    private final Map<Object, Op> parameters = new LinkedHashMap<>();
    /** The array that holds each {@code AtomicInteger}, by slot. */
    private final Map<Integer, Object> counters = new HashMap<>();
    private final List<Vectorised> vectorised = new ArrayList<>();
    private final Set<Tensor> identities = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    /** Conditions that hold at one position of some axes only. */
    private final Map<Tensor, Map<Axis, Long>> pins = new IdentityHashMap<>();
    /** Conditions that hold for a range of one axis. */
    private final Map<Tensor, Range> ranges = new IdentityHashMap<>();
    private final Map<Mask, Tensor> maskTensors = new HashMap<>();
    /** The dimension of the lanes of vectors in arrays, by their number. */
    private final Map<Integer, Axis> laneAxes = new HashMap<>();
    private final GroupOperations groupOperations;

    /**
     * @param offset      added to the global thread ids, or null
     * @param reassociate whether a floating-point sum may be computed in another order than the loop's
     */
    public static HloKernel emit(Function function, String name, long[] global, long[] local, long[] offset, HloArguments arguments, boolean reassociate, HloTarget target) {
        if (!target.isComplete()) {
            LoopBounds.hoist(function, arguments);
        }
        var digits = new HashMap<Part, List<Long>>();
        while (true) {
            try {
                return new HloEmitter(function, global, local, offset, arguments, reassociate, target, digits).run(name);
            } catch (Affine.SplitAxis split) {
                var digit = (Digit) split.axis.grid;
                var extents = digits.get(digit.part());
                extents.set(digit.index(), split.axis.extent / split.inner);
                extents.add(digit.index() + 1, split.inner);
            } catch (StackOverflowError e) {
                // Operations are made from their results backwards.
                throw new UnsupportedException(target.isComplete() ? "a chain of operations too long to compile" : TOO_LONG);
            }
        }
    }

    private HloEmitter(Function function, long[] global, long[] local, long[] offset, HloArguments arguments, boolean reassociate, HloTarget target, Map<Part, List<Long>> digits) {
        this.function = function;
        this.global = pad3(global);
        this.local = pad3(local);
        this.offset = offset == null ? new long[3] : Arrays.copyOf(offset, 3);
        this.arguments = arguments;
        this.reassociate = reassociate;
        this.digits = digits;
        this.target = target;
        this.hlo = new HloModule(target);
        var dominators = new DominatorTree(function);
        this.order = dominators.reversePostorder();
        this.dominators = dominators;
        this.loops = new LoopForest(function, dominators);
        this.groups = function.blocks().stream().flatMap(b -> b.insts().stream()).anyMatch(i -> i.opcode() instanceof Opcode.Alloca
                || i.opcode() instanceof Opcode.Intrinsic(var n) && (n.equals("tornado.thread_id.local") || n.equals("tornado.group_id") || n.startsWith("tornado.simd.")
                        || n.startsWith("tornado.fragment.") || n.startsWith("tornado.atomic")));
        this.groupOperations = new GroupOperations(this);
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
            if (type instanceof Type.ArrayType(var element)) {
                var length = arguments.lengths().get(i);
                if (length == null) {
                    throw new UnsupportedException("the length of array parameter " + i + " is not known");
                }
                // An array passed twice is one array: a store through one parameter is seen through the other.
                int first = arguments.aliases().getOrDefault(i, i);
                if (!storages.containsKey(first)) {
                    place(first, HloType.of(element), length);
                }
                env.put(params.get(i), new Pointer(first, constant(HloType.S32, 0)));
            } else if (type instanceof Type.VectorType(var element, var lanes)) {
                place(i, HloType.of(element), lanes);
                env.put(params.get(i), loadVector(new Pointer(i, constant(HloType.S32, 0)), constant(HloType.S32, 0), HloType.of(element), lanes));
            } else if (type instanceof Type.ObjectType && arguments.fields().containsKey(i)) {
                for (var field : arguments.fields().get(i)) {
                    place(new FieldRoot(i, field.path()), field.type(), field.length());
                }
                env.put(params.get(i), new ObjectRef(i, ""));
            } else if (type instanceof Type.IntType || type instanceof Type.FloatType) {
                var parameter = hlo.parameter(parameters.size(), HloType.of(type));
                parameters.put(i, parameter);
                env.put(params.get(i), tensor(HloType.of(type), List.of(), () -> parameter));
            } else {
                env.put(params.get(i), type);
            }
        }
        placeCounters();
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
            return new HloKernel(name, new byte[0], "", List.of(), List.of());
        }
        var needed = new java.util.HashSet<>(HloModule.needed(results).stream().map(Op::id).toList());
        var used = parameters.entrySet().stream().filter(e -> needed.contains(e.getValue().id())).toList();
        checkCopies(used.stream().map(e -> place(argument(e.getKey(), e.getValue()))).toList(), outputs.stream().map(HloEmitter::place).toList());
        var output = hlo.write(name, used.stream().map(Map.Entry::getValue).toList(), results);
        return new HloKernel(name, output.proto(), output.text(), used.stream().map(e -> argument(e.getKey(), e.getValue())).toList(), List.copyOf(outputs));
    }

    private static HloArguments.Place place(HloKernel.Argument argument) {
        return new HloArguments.Place(argument.parameter(), argument.field());
    }

    /**
     * Refuses a kernel that writes one of several copies of an array when it also uses another, or writes to the
     * object that holds another: that object is copied back with the old contents.
     */
    private void checkCopies(List<HloArguments.Place> read, List<HloArguments.Place> written) {
        for (var copies : arguments.shared()) {
            for (var output : written) {
                if (copies.contains(output) && copies.stream().anyMatch(other -> !other.equals(output)
                        && (read.contains(other) || written.contains(other) || !other.field().isEmpty() && written.stream().anyMatch(w -> w.parameter() == other.parameter())))) {
                    throw new UnsupportedException("the kernel writes " + (output.field().isEmpty() ? "" : "field " + output.field() + " of ") + "argument " + output.parameter()
                            + ", an array that its task is given twice, and uses the other one too");
                }
            }
        }
    }

    /** Each {@code AtomicInteger} is an array of one element: the kernel is given it, or creates it with its initial value. */
    private void placeCounters() {
        for (var a : function.attributes()) {
            if (a.name().equals("atomic_param")) {
                counters.put(a.integer("slot"), a.integer("param"));
                place(a.integer("param"), HloType.S32, 1);
            }
        }
        for (var a : function.attributes()) {
            if (a.name().equals("atomic_slot") && !counters.containsKey(a.integer("slot"))) {
                var root = new Counter(a.integer("slot"));
                counters.put(root.slot(), root);
                storages.put(root, new Storage(HloType.S32, 1));
                memory.put(root, hlo.broadcast(hlo.constant(HloType.S32, (long) a.integer("init")), new long[] { 1 }));
            }
        }
    }

    /** Adds an array the kernel is given. Where there are no empty tensors, an empty array has an element that nothing reads. */
    private void place(Object root, HloType type, long count) {
        long length = target.isComplete() ? count : Math.max(1, count);
        var parameter = hlo.parameter(parameters.size(), type, length);
        parameters.put(root, parameter);
        storages.put(root, new Storage(type, length, Affine.of(0), count, 1));
        memory.put(root, parameter);
    }

    private static HloKernel.Argument argument(Object root, Op parameter) {
        int index = root instanceof FieldRoot(var owner, var field) ? owner : (Integer) root;
        return new HloKernel.Argument(index, root instanceof FieldRoot(var owner, var field) ? field : "", parameter.type(), HloModule.count(parameter.shape()), parameter.shape().length == 0);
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
        return Affine.of(offset[d]).plus(groups ? outer.times(local[d]).plus(positions.get(new Part(d, true))) : outer);
    }

    /** A row-major number for the position in all dimensions of one kind of part. */
    Affine linear(boolean ofLocal) {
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
        if (same(x, y)) {
            return x;
        }
        // One condition that separates the masks is enough.
        if (second.terms().size() == 1) {
            for (var literal : second.terms().iterator().next()) {
                if (first.terms().stream().allMatch(t -> t.contains(literal.negated()))) {
                    return literal.positive() ? select(literal.value(), y, x) : select(literal.value(), x, y);
                }
            }
        }
        return select(tensor(second), y, x);
    }

    private static boolean same(Object x, Object y) {
        return x == y || x instanceof Tensor s && y instanceof Tensor t && s.type == t.type && s.isConstant() && t.isConstant() && s.affine.equals(t.affine)
                || x instanceof Pointer p && y instanceof Pointer q && p.root().equals(q.root()) && same(p.offset(), q.offset()) || x instanceof ObjectRef && x.equals(y);
    }

    /** {@code a} where {@code condition} holds, else {@code b}, for values of any kind. */
    private Object select(Tensor condition, Object a, Object b) {
        if (condition.isConstant()) {
            return condition.is(0) ? b : a;
        }
        if (same(a, b)) {
            return a;
        }
        if (a instanceof Tensor x && b instanceof Tensor y) {
            return select(condition, x, y);
        }
        if (a instanceof Vector(var x) && b instanceof Vector(var y)) {
            var lanes = new ArrayList<Tensor>();
            for (int i = 0; i < x.size(); i++) {
                lanes.add((Tensor) select(condition, (Object) x.get(i), y.get(i)));
            }
            return new Vector(lanes);
        }
        if (a instanceof GroupOperations.Accumulator x && b instanceof GroupOperations.Accumulator y) {
            return new GroupOperations.Accumulator(select(condition, x.elements(), y.elements()));
        }
        if (a instanceof Pointer p && b instanceof Pointer q && p.root().equals(q.root())) {
            return new Pointer(p.root(), select(condition, p.offset(), q.offset()));
        }
        if (isPointer(a) && isPointer(b)) {
            return new Choice(condition, a, b);
        }
        throw new UnsupportedException("a variable that holds one of several objects");
    }

    private static boolean isPointer(Object value) {
        return value instanceof Pointer || value instanceof Choice;
    }

    private void runBlock(Block block, Arrival arrival, Sink deliver) {
        for (int i = 0; i < block.args().size(); i++) {
            env.put(block.args().get(i), arrival.arguments().get(i));
        }
        var mask = arrival.mask();
        for (var inst : block.insts()) {
            instructions++;
            if (target.isComplete() && hlo.size() > MAX_OPERATIONS) {
                throw new UnsupportedException("a kernel of more than " + MAX_OPERATIONS + " tensor operations");
            }
            if (!target.isComplete() && (hlo.size() > MAX_OPERATIONS_UNROLLED || instructions > MAX_INSTRUCTIONS_UNROLLED)) {
                throw new UnsupportedException(TOO_LONG);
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

    static Mask.Literal literal(Tensor condition) {
        return condition.negationOf != null ? new Mask.Literal(condition.negationOf, false) : new Mask.Literal(condition, true);
    }

    Tensor tensor(Mask mask) {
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
        if (vectorise(loop, arrival, deliver)) {
            return;
        }
        if (!target.isComplete()) {
            unroll(loop, arrival, deliver);
            return;
        }
        var savedEnv = new IdentityHashMap<>(env);
        var savedMemory = new LinkedHashMap<>(memory);
        var exits = new ArrayList<Runnable>();
        try {
            unrollShort(loop, arrival, (target, arguments, mask) -> exits.add(() -> deliver.deliver(target, arguments, mask)));
        } catch (NotUnrollableException e) {
            env = savedEnv;
            memory = savedMemory;
            exits.clear();
            iterate(loop, arrival, deliver);
        }
        exits.forEach(Runnable::run);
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

    /** Repeats the loop's body until no work-item is left in it. */
    private void unroll(LoopForest.Loop loop, Arrival arrival, Sink deliver) {
        var liveOut = liveOut(loop);
        var last = new IdentityHashMap<Value, Object>();
        var exits = new LinkedHashMap<Block, Arrival>();
        var left = new Mask[] { Mask.NONE };
        var next = new Arrival[] { arrival };
        var limit = limit(loop, arrival);
        for (long iteration = 0; next[0] != null && (limit == null || iteration <= limit.trips()); iteration++) {
            var now = next[0];
            next[0] = null;
            if (now.mask().isLarge()) {
                now = new Arrival(Mask.ALL.and(literal(tensor(now.mask()))), now.arguments());
            }
            runBlocks(loop, loop.header(), now, (target, arguments, mask) -> {
                var edge = new Arrival(mask, arguments);
                if (target == loop.header()) {
                    next[0] = next[0] == null ? edge : join(next[0], edge);
                    return;
                }
                for (var value : liveOut) {
                    var current = env.get(value);
                    if (current != null) {
                        last.merge(value, current, (before, after) -> choose(left[0], mask, before, after));
                    }
                }
                left[0] = left[0].or(mask);
                if (left[0].isLarge()) {
                    left[0] = Mask.ALL.and(literal(tensor(left[0])));
                }
                exits.merge(target, edge, (x, y) -> {
                    var joined = join(x, y);
                    return joined.mask().isLarge() ? new Arrival(Mask.ALL.and(literal(tensor(joined.mask()))), joined.arguments()) : joined;
                });
            });
        }
        env.putAll(last);
        // Every point that entered the loop leaves it, through the only exit when there is one.
        exits.forEach((target, exit) -> deliver.deliver(target, exit.arguments(), exits.size() == 1 ? arrival.mask() : exit.mask()));
    }

    /**
     * Repeats the loop's body as long as the loop's own control is constant. Whether it stays or leaves
     * must not depend on a work-item: the work-items that entered the loop do each iteration together.
     */
    private void unrollShort(LoopForest.Loop loop, Arrival arrival, Sink deliver) {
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

    /** The tensors a value that can change in a loop is made of; none for an array or an object. */
    private static List<Tensor> parts(Object value) {
        return switch (value) {
            case Tensor t -> List.of(t);
            case Vector(var lanes) -> lanes;
            case GroupOperations.Accumulator(var elements) -> List.of(elements);
            default -> List.of();
        };
    }

    /** {@code value} with other tensors for its {@link #parts}. */
    private static Object withParts(Object value, List<Tensor> parts) {
        return switch (value) {
            case Tensor t -> parts.get(0);
            case Vector v -> new Vector(parts);
            case GroupOperations.Accumulator a -> new GroupOperations.Accumulator(parts.get(0));
            default -> value;
        };
    }

    private static Object withParts(Object value, java.util.function.UnaryOperator<Tensor> part) {
        return switch (value) {
            case Pointer(var root, var offset) -> new Pointer(root, part.apply(offset));
            case Choice(var condition, var a, var b) -> new Choice(part.apply(condition), withParts(a, part), withParts(b, part));
            default -> withParts(value, parts(value).stream().map(part).toList());
        };
    }

    /** The slots of each argument of the loop's header; none for an array, which must stay the same one. */
    private List<List<Slot>> argumentSlots(Arrival arrival) {
        var slots = new ArrayList<List<Slot>>();
        for (var argument : arrival.arguments()) {
            slots.add(parts(argument).stream().map(t -> new Slot(t.type, t, t.axes)).toList());
        }
        return slots;
    }

    /** The header's arguments in the loop: its variables, and the arrays it was entered with. */
    private static List<Object> values(List<List<Slot>> slots, Arrival arrival, java.util.function.Function<Slot, Tensor> value) {
        var values = new ArrayList<Object>();
        for (int i = 0; i < slots.size(); i++) {
            values.add(withParts(arrival.arguments().get(i), slots.get(i).stream().map(value).toList()));
        }
        return values;
    }

    private static List<Object> variables(List<List<Slot>> slots, Arrival arrival) {
        return values(slots, arrival, slot -> slot.variable);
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

    private static List<Slot> all(List<List<Slot>> slots) {
        return slots.stream().flatMap(List::stream).toList();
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
            all(slots).forEach(Slot::open);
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
                closed &= closeArgument(slots.get(i), arrival.arguments().get(i), back[0].arguments().get(i), (slot, value) -> value);
            }
            if (closed) {
                var goOn = stay == 0 ? condition : not(condition);
                if (!arrival.mask().isAll()) {
                    // No work-item may be here, and the condition then means nothing.
                    goOn = logical("and", goOn, any(tensor(arrival.mask())));
                }
                close(all(slots), arrays, before, goOn.op());
                break;
            }
            env = new IdentityHashMap<>(savedEnv);
        }
        // The header once more, with the last values, takes the exit.
        runHeader(header, values(slots, arrival, slot -> slot.next), arrival.mask());
        edge(terminator, 1 - stay, arrival.mask(), deliver);
        return true;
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

    private static boolean closeArgument(List<Slot> slots, Object first, Object next, java.util.function.BiFunction<Slot, Tensor, Tensor> value) {
        if (slots.isEmpty()) {
            if (same(first, next)) {
                return true;
            }
            throw new UnsupportedException("a loop variable that holds one of several arrays");
        }
        boolean closed = true;
        var parts = parts(next);
        for (int i = 0; i < slots.size(); i++) {
            closed &= slots.get(i).close(value.apply(slots.get(i), parts.get(i)));
        }
        return closed;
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
        if (value.isConstant() || arguments.stream().anyMatch(s -> s.variable == value)) {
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
        return slots.stream().filter(s -> s.variable == value).findFirst().map(s -> s.next).orElse(value);
    }

    /** An argument of an exit, or a value read after the loop, by its number; {@code part} counts the tensors it is made of. */
    private record ExitKey(Object target, int argument, int part) {
    }

    private Object leaving(Map<Object, Slot> slots, Object target, int argument, Object value, Mask mask, List<Slot> arguments, boolean[] closed) {
        var part = new int[1];
        return withParts(value, t -> leaving(slots, new ExitKey(target, argument, part[0]++), t, mask, arguments, closed));
    }

    private static Object after(Object value, java.util.Collection<Slot> slots) {
        return withParts(value, t -> after(t, slots));
    }

    /** Any loop: it goes on while one work-item is in it, and work-items that left it keep their values. */
    private void iterateMasked(LoopForest.Loop loop, Arrival arrival, Sink deliver) {
        var header = loop.header();
        var liveOut = liveOut(loop);
        var savedEnv = env;
        var before = memory;
        var arguments = argumentSlots(arrival);
        var changing = all(arguments);
        var entered = tensor(arrival.mask());
        var active = new Slot(HloType.PRED, entered, entered.axes);
        var left = new LinkedHashMap<Object, Slot>();
        var written = new java.util.LinkedHashSet<Object>();
        while (true) {
            env = new IdentityHashMap<>(savedEnv);
            all(arguments).forEach(Slot::open);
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
                closed[0] &= closeArgument(arguments.get(i), arrival.arguments().get(i), back[0].arguments().get(i), (slot, next) -> select(stay, next, slot.variable));
            }
            for (var slot : back[0] == null ? all(arguments) : List.<Slot>of()) {
                slot.next = slot.variable;
            }
            var leaveArguments = new LinkedHashMap<Block, List<Object>>();
            var leaveMasks = new LinkedHashMap<Block, Tensor>();
            exits.forEach((target, exit) -> {
                var values = new ArrayList<Object>();
                for (int i = 0; i < exit.arguments().size(); i++) {
                    values.add(leaving(left, target, i, exit.arguments().get(i), exit.mask(), changing, closed));
                }
                leaveArguments.put(target, values);
                if (exits.size() > 1) {
                    leaveMasks.put(target, leaving(left, new ExitKey(target, -1, 0), flag(exit.mask()), exit.mask(), changing, closed));
                }
            });
            var leaveValues = new LinkedHashMap<Value, Object>();
            last.forEach((value, object) -> leaveValues.put(value, leaving(left, value, 0, object, out[0], changing, closed)));
            if (!closed[0]) {
                continue;
            }
            var slots = new ArrayList<>(all(arguments));
            slots.add(active);
            slots.addAll(left.values());
            close(slots, arrays, before, any(active.variable).op());
            env = new IdentityHashMap<>(savedEnv);
            leaveValues.forEach((value, object) -> env.put(value, after(object, slots)));
            // Every work-item that entered the loop leaves it, through the only exit when there is one.
            exits.keySet().forEach(target -> deliver.deliver(target, leaveArguments.get(target).stream().map(o -> after(o, slots)).toList(),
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
        Limit limit = null;
        if (trips < 0 && !target.isComplete()) {
            limit = limit(loop, arrival);
            trips = limit == null ? -1 : limit.trips();
            long points = workItemAxes.stream().mapToLong(a -> a.extent).reduce(1, (a, b) -> a * b);
            for (var outer : vectorised) {
                points *= outer.axis().extent;
            }
            if (trips > MAX_COMPARED / points) {
                return false;
            }
        }
        if (trips < 2) {
            return false;
        }
        long step = invariant(counted.step()).affine.constant();
        var header = loop.header();
        var reductions = new Reduction[header.args().size()];
        for (int i = 0; i < reductions.length; i++) {
            if (i != counted.ivIndex()) {
                reductions[i] = reduction(loop, header.args().get(i), counted.backEdge().argument(i));
                if (reductions[i] == null || header.args().get(i).type().isFloat() && !reassociate) {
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
                    var passed = affine(init.type, Affine.of(axis).times(step));
                    if (passed == null) {
                        throw new DependentIterationsException();
                    }
                    start.add(integer(Opcode.BinaryOp.ADD, init, passed));
                } else {
                    start.add(identity(reductions[i], HloType.of(header.args().get(i).type())));
                }
            }
            var back = new Arrival[1];
            boolean bounded = limit != null;
            runBlocks(loop, header, new Arrival(arrival.mask(), start), (target, arguments, mask) -> {
                if (target != header && bounded) {
                    return;
                }
                var active = bounded ? arrival.mask().and(iterates(counted)) : arrival.mask();
                if (target != header || back[0] != null || !mask.equals(active)) {
                    throw new DependentIterationsException();
                }
                back[0] = new Arrival(mask, arguments);
            });
            if (back[0] == null) {
                throw new DependentIterationsException();
            }
            checkIndependent(context);
            var each = new ArrayList<Object>(back[0].arguments());
            for (int i = 0; bounded && i < reductions.length; i++) {
                if (reductions[i] != null && !identities.contains(each.get(i))) {
                    // Iterations the loop does not make add nothing.
                    var kind = reductions[i];
                    var value = (Tensor) each.get(i);
                    var made = iterates(counted);
                    var nothing = tensor(value.type, List.of(), () -> neutral(kind, value.type));
                    each.set(i, made.positive() ? select(made.value(), value, nothing) : select(made.value(), nothing, value));
                }
            }
            vectorised.remove(depth);
            // The header once more, with the values after the last iteration, takes the exit.
            var end = new ArrayList<Object>();
            for (int i = 0; i < reductions.length; i++) {
                if (reductions[i] == null) {
                    end.add(bounded ? select(compare(Opcode.IntPredicate.SLT, init, limit.end()), limit.end(), init)
                            : integer(Opcode.BinaryOp.ADD, init, constant(init.type, trips * step)));
                } else {
                    end.add(accumulate(reductions[i], (Tensor) arrival.arguments().get(i), (Tensor) each.get(i), axis));
                }
            }
            if (bounded) {
                decided.put(counted.exit().get().compare(), constant(HloType.PRED, counted.exit().get().stay() == 0 ? 0 : 1));
            }
            var exits = new ArrayList<Runnable>();
            runBlocks(loop, header, new Arrival(arrival.mask(), end), (target, arguments, mask) -> {
                if (target == header) {
                    throw new DependentIterationsException();
                }
                exits.add(() -> deliver.deliver(target, arguments, arrival.mask()));
            });
            decided.remove(counted.exit().get().compare());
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

    /** Holds for the iterations a loop makes: the header's test of the points that are running. */
    private Mask.Literal iterates(CountedLoop loop) {
        var literal = literal(tensorOf(loop.exit().orElseThrow().compare()));
        return loop.exit().get().stay() == 0 ? literal : literal.negated();
    }

    /** A loop makes at most {@code trips} iterations; its variable, which counts by one, stops at {@code end} if it starts below. */
    private record Limit(long trips, Tensor end) {
    }

    /**
     * Bounds a loop whose trip count depends on data by an array that every iteration accesses at the loop's
     * variable plus something that stays the same: as each index is in the array, there are no more
     * iterations than elements. Null when there is no such access.
     */
    private Limit limit(LoopForest.Loop loop, Arrival arrival) {
        var counted = CountedLoop.of(loop).orElse(null);
        if (counted == null || counted.exit().isEmpty() || loop.body().stream().anyMatch(b -> b != loop.header() && leaves(loop, b))) {
            return null;
        }
        var bound = invariant(counted.exit().get().bound());
        var step = invariant(counted.step());
        var init = (Tensor) arrival.arguments().get(counted.ivIndex());
        var stay = stays(counted.exit().get());
        if (bound == null || step == null || !step.is(1) || stay != Opcode.IntPredicate.SLT && stay != Opcode.IntPredicate.SLE || trips(counted, init) >= 0) {
            return null;
        }
        var latch = counted.backEdge().terminator().block().orElseThrow();
        long trips = Long.MAX_VALUE;
        for (var block : loop.body()) {
            if (block == loop.header()) {
                if (block.insts().stream().anyMatch(i -> i.opcode() instanceof Opcode.ArrayStore || i.opcode() instanceof Opcode.Store)) {
                    return null;
                }
                continue;
            }
            // Only blocks that run once in each iteration.
            if (!dominators.dominates(block, latch) || loops.loops().stream().anyMatch(l -> l != loop && loop.contains(l.header()) && l.contains(block))) {
                continue;
            }
            for (var inst : block.insts()) {
                if ((inst.opcode() instanceof Opcode.ArrayLoad || inst.opcode() instanceof Opcode.ArrayStore) && follows(loop, counted.iv(), inst.operand(1))
                        && env.get(inst.operand(0)) instanceof Pointer(var root, var offset) && offset.is(0)) {
                    trips = Math.min(trips, storages.get(root).count());
                }
            }
        }
        return trips == Long.MAX_VALUE ? null : new Limit(trips, stay == Opcode.IntPredicate.SLT ? bound : integer(Opcode.BinaryOp.ADD, bound, constant(bound.type, 1)));
    }

    /** Whether {@code index} is the loop's variable plus values the loop does not change. */
    private static boolean follows(LoopForest.Loop loop, BlockArg iv, Value index) {
        if (index == iv) {
            return true;
        }
        if (!(index instanceof Inst inst)) {
            return false;
        }
        if (inst.opcode() instanceof Opcode.Convert(var op) && op == Opcode.ConvertOp.SEXT) {
            return follows(loop, iv, inst.operand(0));
        }
        return inst.opcode() instanceof Opcode.Binary(var op) && op == Opcode.BinaryOp.ADD
                && (follows(loop, iv, inst.operand(0)) && constantIn(loop, inst.operand(1)) || follows(loop, iv, inst.operand(1)) && constantIn(loop, inst.operand(0)));
    }

    private static boolean constantIn(LoopForest.Loop loop, Value value) {
        return switch (value) {
            case BlockArg arg -> !loop.contains(arg.block());
            case Inst inst -> !loop.contains(inst.block().orElseThrow()) || inst.opcode() instanceof Opcode.ConstInt
                    || (inst.opcode() instanceof Opcode.Binary || inst.opcode() instanceof Opcode.Convert) && inst.operands().stream().allMatch(o -> constantIn(loop, o));
            default -> false;
        };
    }

    /** The condition, on the variable and the bound, under which a loop goes on. */
    private static Opcode.IntPredicate stays(CountedLoop.Exit exit) {
        return exit.stay() == 0 ? exit.predicate() : switch (exit.predicate()) {
            case SLT -> Opcode.IntPredicate.SGE;
            case SLE -> Opcode.IntPredicate.SGT;
            case SGT -> Opcode.IntPredicate.SLE;
            case SGE -> Opcode.IntPredicate.SLT;
            case EQ -> Opcode.IntPredicate.NE;
            default -> Opcode.IntPredicate.EQ;
        };
    }

    /** The loop's trip count, or -1 when it is not a constant. */
    private long trips(CountedLoop loop, Tensor init) {
        var exit = loop.exit().orElseThrow();
        var step = invariant(loop.step());
        var bound = invariant(exit.bound());
        if (step == null || bound == null || !step.isConstant()) {
            return -1;
        }
        var distance = difference(bound, init);
        if (distance == null || !distance.isConstant()) {
            return -1;
        }
        long n = distance.constant();
        long s = step.affine.constant();
        return switch (stays(exit)) {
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
        if (!(variable.type() instanceof Type.IntType || variable.type() instanceof Type.FloatType)) {
            return null;
        }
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

    Op neutral(Reduction kind, HloType type) {
        if (type.isFloat()) {
            return hlo.constant(type, switch (kind) {
                case ADD -> -0.0; // -0.0 + 0.0 is 0.0, so 0.0 would change a sum of negative zeros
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

    Tensor accumulate(Reduction kind, Tensor init, Tensor each, Axis axis) {
        if (identities.contains(each)) {
            return init;
        }
        var total = kind == Reduction.ADD && each.left != null && each.left.axes.contains(axis) && each.right.axes.contains(axis) //
                ? dot(each.left, each.right, List.of(axis))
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

    Tensor dot(Tensor a, Tensor b, List<Axis> over) {
        var batch = a.axes.stream().filter(x -> !over.contains(x) && b.axes.contains(x)).toList();
        var result = new ArrayList<>(batch);
        a.axes.stream().filter(x -> !over.contains(x) && !batch.contains(x)).forEach(result::add);
        b.axes.stream().filter(x -> !over.contains(x) && !batch.contains(x)).forEach(result::add);
        var sorted = result.stream().sorted().toList();
        return tensor(a.type, sorted, () -> {
            var product = hlo.dot(a.op(), b.op(), Tensor.shape(result), at(a.axes, batch), at(b.axes, batch), at(a.axes, over), at(b.axes, over));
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

    private Object pointerOf(Value value) {
        if (isPointer(valueOf(value))) {
            return valueOf(value);
        }
        throw new UnsupportedException("access to memory that is not an array parameter or a local array");
    }

    private Object execute(Inst inst, Mask mask) {
        return switch (inst.opcode()) {
            case Opcode.ConstInt(var v) -> inst.type().isFloat() ? constant(HloType.of(inst.type()), (double) v) : constant(HloType.of(inst.type()), v);
            case Opcode.ConstFloat(var v) -> constant(HloType.of(inst.type()), v);
            case Opcode.Binary(var op) -> {
                if (valueOf(inst.operand(0)) instanceof Vector(var a) && valueOf(inst.operand(1)) instanceof Vector(var b)) {
                    yield new Vector(java.util.stream.IntStream.range(0, a.size()).mapToObj(i -> op.isFloat ? floating(op, a.get(i), b.get(i)) : integer(op, a.get(i), b.get(i))).toList());
                }
                yield op.isFloat ? floating(op, tensorOf(inst.operand(0)), tensorOf(inst.operand(1))) : integer(op, tensorOf(inst.operand(0)), tensorOf(inst.operand(1)));
            }
            case Opcode.Unary(var op) -> {
                var x = tensorOf(inst.operand(0));
                yield switch (op) {
                    case FNEG -> elementwise("negate", x.type, x);
                    case NEG -> integer(Opcode.BinaryOp.SUB, constant(x.type, 0), x);
                    case NOT -> x.type == HloType.PRED ? not(x) : integer(Opcode.BinaryOp.SUB, constant(x.type, -1), x);
                };
            }
            case Opcode.ICmp(var p) -> decided.containsKey(inst) ? decided.get(inst) : compare(p, tensorOf(inst.operand(0)), tensorOf(inst.operand(1)));
            case Opcode.FCmp(var p) -> compare(p, tensorOf(inst.operand(0)), tensorOf(inst.operand(1)));
            case Opcode.Select s -> {
                var condition = tensorOf(inst.operand(0));
                yield select(condition, valueOf(inst.operand(1)), valueOf(inst.operand(2)));
            }
            case Opcode.Convert(var op) -> convert(op, tensorOf(inst.operand(0)), HloType.of(inst.type()));
            case Opcode.ArrayLoad a -> load(pointerOf(inst.operand(0)), tensorOf(inst.operand(1)), inst.type());
            case Opcode.ArrayStore a -> {
                store(pointerOf(inst.operand(0)), tensorOf(inst.operand(1)), valueOf(inst.operand(2)), mask);
                yield null;
            }
            case Opcode.ArrayLength a -> {
                yield length(pointerOf(inst.operand(0)), HloType.of(inst.type()));
            }
            case Opcode.FieldLoad(var field) -> {
                var object = objectOf(inst.operand(0));
                if (inst.type() instanceof Type.ObjectType) {
                    yield new ObjectRef(object.parameter(), object.path() + field + ".");
                }
                var pointer = fieldOf(object, field);
                yield inst.type() instanceof Type.ArrayType ? pointer : load(pointer, constant(HloType.S32, 0), inst.type());
            }
            case Opcode.FieldStore(var field) -> {
                store(fieldOf(objectOf(inst.operand(0)), field), constant(HloType.S32, 0), valueOf(inst.operand(1)), mask);
                yield null;
            }
            case Opcode.PointerIndex(var element) -> element(pointerOf(inst.operand(0)), tensorOf(inst.operand(1)), element);
            case Opcode.Load l -> load(pointerOf(inst.operand(0)), constant(HloType.S32, 0), inst.type());
            case Opcode.Store s -> {
                store(pointerOf(inst.operand(0)), constant(HloType.S32, 0), valueOf(inst.operand(1)), mask);
                yield null;
            }
            case Opcode.Alloca(var space, var element, var count) -> allocate(inst, space, element, count);
            case Opcode.Intrinsic(var name) -> intrinsic(inst, name, mask);
            default -> throw new UnsupportedException("the operation " + inst.opcode().mnemonic());
        };
    }

    private ObjectRef objectOf(Value value) {
        if (valueOf(value) instanceof ObjectRef object) {
            return object;
        }
        throw new UnsupportedException("the fields of an object that is not a kernel argument");
    }

    private Pointer fieldOf(ObjectRef object, String field) {
        var root = new FieldRoot(object.parameter(), object.path() + field);
        if (!storages.containsKey(root)) {
            throw new UnsupportedException("the field " + root.field() + " of parameter " + root.parameter());
        }
        return new Pointer(root, constant(HloType.S32, 0));
    }

    private Tensor length(Object pointer, HloType type) {
        return pointer instanceof Choice(var condition, var a, var b) ? select(condition, length(a, type), length(b, type)) : constant(type, storages.get(((Pointer) pointer).root()).count());
    }

    /** The pointer to element {@code index} of an array of {@code element} at {@code pointer}. */
    private Object element(Object pointer, Tensor index, Type element) {
        if (pointer instanceof Choice(var condition, var a, var b)) {
            return new Choice(condition, element(a, index, element), element(b, index, element));
        }
        var p = (Pointer) pointer;
        int lanes = element instanceof Type.VectorType(var lane, var n) ? n : 1;
        if (HloType.of(scalar(element)) != storages.get(p.root()).type()) {
            throw new UnsupportedException("a local array read as another element type");
        }
        var wide = indexType(p.root());
        return new Pointer(p.root(), integer(Opcode.BinaryOp.ADD, index(p.offset(), wide), integer(Opcode.BinaryOp.MUL, index(index, wide), constant(wide, lanes))));
    }

    private static Type scalar(Type type) {
        return type instanceof Type.VectorType(var element, var lanes) ? element : type;
    }

    private Object intrinsic(Inst inst, String name, Mask mask) {
        int d = (int) (long) inst.immediates().integer("dim").orElse(0L);
        if (name.startsWith("tornado.vector.")) {
            return vector(inst, name.substring("tornado.vector.".length()), mask);
        }
        if (name.equals("tornado.local.load_float4")) {
            return load(pointerOf(inst.operand(0)), tensorOf(inst.operand(1)), inst.type());
        }
        if (name.startsWith("tornado.fragment.")) {
            return groupOperations.fragment(name.substring("tornado.fragment.".length()), inst.operands().stream().map(this::valueOf).toList(), mask);
        }
        var type = inst.producesValue() && !(inst.type() instanceof Type.TokenType) ? HloType.of(inst.type()) : null;
        if (name.startsWith("tornado.simd.")) {
            return groupOperations.warp(name.substring("tornado.simd.".length()), type, inst.operands().stream().map(this::tensorOf).toList(), mask);
        }
        return switch (name) {
            case "tornado.thread_id.global" -> affine(type, globalIndex(d));
            case "tornado.thread_id.local" -> affine(type, positions.get(new Part(d, true)));
            case "tornado.group_id" -> affine(type, positions.get(new Part(d, false)));
            case "tornado.global_size" -> constant(type, global[d]);
            case "tornado.group_size.local" -> constant(type, local[d]);
            case "tornado.group_count" -> constant(type, global[d] / local[d]);
            case "tornado.barrier.local", "tornado.barrier.global", "tornado.sched_barrier" -> {
                if (!vectorised.isEmpty()) {
                    throw new DependentIterationsException();
                }
                yield null;
            }
            case "tornado.atomic.add", "tornado.atomic.min", "tornado.atomic.max", "tornado.atomic.exchange", "tornado.atomic.cas" -> {
                // The pointer to an element of a local array and the values; or an array, an index and the values.
                var operation = name.substring("tornado.atomic.".length());
                int values = operation.equals("cas") ? 2 : 1;
                int count = inst.operands().size();
                var at = count == values + 1 ? constant(HloType.S32, 0) : tensorOf(inst.operand(1));
                yield groupOperations.atomic(operation, pointerOf(inst.operand(0)), at, inst.operands().subList(count - values, count).stream().map(this::tensorOf).toList(), mask, inst.hasUses());
            }
            case "tornado.atomic_int.get", "tornado.atomic_int.set", "tornado.atomic_int.add_get", "tornado.atomic_int.get_add", "tornado.atomic_int.sub_get", "tornado.atomic_int.get_sub" ->
                    counter(inst, name.substring("tornado.atomic_int.".length()), mask);
            case "tornado.dp4a" -> {
                Tensor sum = tensorOf(inst.operand(4));
                for (int i = 0; i < 4; i++) {
                    sum = addProduct(sum, byteOf(inst.operand(0), inst.operand(1), i), byteOf(inst.operand(2), inst.operand(3), i));
                }
                yield sum;
            }
            case "tornado.dp4a.packed" -> {
                Tensor sum = tensorOf(inst.operand(2));
                for (int i = 0; i < 4; i++) {
                    sum = addProduct(sum, byteOf(tensorOf(inst.operand(0)), i), byteOf(tensorOf(inst.operand(1)), i));
                }
                yield sum;
            }
            case "tornado.async_copy" -> {
                copyWords(inst, mask);
                yield null;
            }
            // Copies are complete when they are made.
            case "tornado.async_copy.commit", "tornado.async_copy.wait" -> null;
            default -> {
                if (!name.startsWith("math.")) {
                    throw new UnsupportedException("the operation " + name);
                }
                yield math(name.substring(5), type, inst.operands().stream().map(this::tensorOf).toArray(Tensor[]::new));
            }
        };
    }

    /** A method of an {@code AtomicInteger}, named by its slot. */
    private Object counter(Inst inst, String operation, Mask mask) {
        var pointer = new Pointer(counters.get((int) tensorOf(inst.operand(0)).affine.constant()), constant(HloType.S32, 0));
        var first = constant(HloType.S32, 0);
        if (operation.equals("get")) {
            return load(pointer, first, HloType.S32);
        }
        var value = tensorOf(inst.operand(1));
        if (operation.equals("set")) {
            return groupOperations.atomic("exchange", pointer, first, List.of(value), mask, false);
        }
        var change = operation.contains("sub") ? integer(Opcode.BinaryOp.SUB, first, value) : value;
        var before = (Tensor) groupOperations.atomic("add", pointer, first, List.of(change), mask, inst.hasUses());
        return before != null && operation.endsWith("_get") ? integer(Opcode.BinaryOp.ADD, before, change) : before;
    }

    private Tensor addProduct(Tensor sum, Tensor a, Tensor b) {
        return integer(Opcode.BinaryOp.ADD, sum, integer(Opcode.BinaryOp.MUL, a, b));
    }

    /** Byte {@code i} after {@code offset}, as an int. */
    private Tensor byteOf(Value array, Value offset, int i) {
        var at = tensorOf(offset);
        return convert(Opcode.ConvertOp.SEXT, elementAs(pointerOf(array), integer(Opcode.BinaryOp.ADD, at, constant(at.type, i)), HloType.S8), HloType.S32);
    }

    /** Byte {@code i} of an int, the lowest first, as an int. */
    private Tensor byteOf(Tensor word, int i) {
        return integer(Opcode.BinaryOp.SHR, integer(Opcode.BinaryOp.SHL, word, constant(HloType.S32, 24 - 8L * i)), constant(HloType.S32, 24));
    }

    /** {@code KernelContext.asyncCopyToLocal}: four or sixteen bytes from {@code source[index]} on, to a local array of 4-byte words. */
    private void copyWords(Inst inst, Mask mask) {
        var target = pointerOf(inst.operand(0));
        var to = tensorOf(inst.operand(1));
        var source = pointerOf(inst.operand(2));
        var from = tensorOf(inst.operand(3));
        int elementBytes = (int) (long) inst.immediates().integer("elem_bytes").orElse(4L);
        var words = new ArrayList<Tensor>();
        for (int w = 0; w < inst.immediates().integer("bytes").orElse(4L) / 4; w++) {
            Tensor word = null;
            for (int i = 0; i < 4 / elementBytes; i++) {
                var at = integer(Opcode.BinaryOp.ADD, from, constant(from.type, (long) w * 4 / elementBytes + i));
                Tensor part = switch (elementBytes) {
                    case 4 -> elementAs(source, at, HloType.S32);
                    case 2 -> convert(Opcode.ConvertOp.ZEXT, elementAs(source, at, HloType.S16), HloType.S32);
                    default -> convert(Opcode.ConvertOp.ZEXT, elementAs(source, at, HloType.S8), HloType.S32);
                };
                part = integer(Opcode.BinaryOp.SHL, part, constant(HloType.S32, 8L * elementBytes * i));
                word = word == null ? part : integer(Opcode.BinaryOp.OR, word, part);
            }
            words.add(word);
        }
        for (int w = 0; w < words.size(); w++) {
            store(target, integer(Opcode.BinaryOp.ADD, to, constant(to.type, w)), (Object) words.get(w), mask);
        }
    }

    Tensor elementAs(Object pointer, Tensor at, HloType type) {
        return pointer instanceof Choice(var condition, var a, var b) ? select(condition, elementAs(a, at, type), elementAs(b, at, type)) : load((Pointer) pointer, at, type);
    }

    private Object vector(Inst inst, String name, Mask mask) {
        if (name.equals("make")) {
            return new Vector(inst.operands().stream().map(this::tensorOf).toList());
        }
        if (name.equals("store_param")) {
            int parameter = function.params().indexOf(inst.operand(0));
            if (inst.operand(0) != inst.operand(1)) {
                store(new Pointer(parameter, constant(HloType.S32, 0)), constant(HloType.S32, 0), valueOf(inst.operand(1)), mask);
            }
            return null;
        }
        if (!(valueOf(inst.operand(0)) instanceof Vector(var lanes))) {
            throw new UnsupportedException("the lanes of a value that is not a vector");
        }
        boolean insert = name.startsWith("insert");
        int lane;
        if (name.endsWith("_at")) {
            var at = tensorOf(inst.operand(1));
            if (!at.isConstant()) {
                sequential();
                return lanesAt(lanes, at, insert ? tensorOf(inst.operand(2)) : null);
            }
            lane = (int) at.affine.constant();
        } else {
            lane = (int) (long) inst.immediates().integer("lane").orElseThrow();
        }
        if (!insert) {
            return lanes.get(lane);
        }
        var changed = new ArrayList<>(lanes);
        changed.set(lane, tensorOf(inst.operand(inst.operandCount() - 1)));
        return new Vector(changed);
    }

    /** Lane {@code at} of a vector, or the vector with that lane set to {@code value}. */
    private Object lanesAt(List<Tensor> lanes, Tensor at, Tensor value) {
        var result = lanes.get(0);
        var changed = new ArrayList<Tensor>();
        for (int i = 0; i < lanes.size(); i++) {
            var here = compare(Opcode.IntPredicate.EQ, at, constant(at.type, i));
            if (value == null) {
                result = select(here, lanes.get(i), result);
            } else {
                changed.add(select(here, value, lanes.get(i)));
            }
        }
        return value == null ? result : new Vector(changed);
    }

    Tensor math(String name, HloType type, Tensor[] x) {
        if (identities.contains(x[0]) && (name.equals("min") || name.equals("max"))) {
            return x[1];
        }
        if (x.length > 1 && identities.contains(x[1]) && (name.equals("min") || name.equals("max"))) {
            return x[0];
        }
        var whole = target.isComplete() ? switch (name) {
            case "tan", "cbrt" -> name;
            case "expm1" -> "exponential-minus-one";
            case "log1p" -> "log-plus-one";
            case "signum" -> "sign";
            default -> null;
        } : null;
        if (whole != null) {
            return elementwise(whole, type, x);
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
            // Composed from the operations every target has.
            case "tan" -> elementwise("divide", type, elementwise("sine", type, x), elementwise("cosine", type, x));
            case "log10" -> elementwise("multiply", type, elementwise("log", type, x), constant(type, 1 / Math.log(10)));
            case "log2" -> elementwise("multiply", type, elementwise("log", type, x), constant(type, 1 / Math.log(2)));
            case "atan" -> elementwise("atan2", type, x[0], constant(type, 1.0));
            case "sinpi" -> elementwise("sine", type, elementwise("multiply", type, x[0], constant(type, Math.PI)));
            case "cospi" -> elementwise("cosine", type, elementwise("multiply", type, x[0], constant(type, Math.PI)));
            case "toRadians" -> elementwise("multiply", type, x[0], constant(type, Math.PI / 180));
            case "rint" -> elementwise("round-nearest-even", type, x);
            // sqrt((1 - x) (1 + x)) is exact near 1, where sqrt(1 - x x) is not.
            case "asin" -> elementwise("atan2", type, x[0], cathetus(type, x[0]));
            case "acos" -> elementwise("atan2", type, cathetus(type, x[0]), x[0]);
            case "asinh" -> {
                var size = elementwise("abs", type, x);
                var square = elementwise("multiply", type, size, size);
                var root = elementwise("sqrt", type, elementwise("add", type, square, constant(type, 1.0)));
                var value = areaFunction(type, size, elementwise("add", type, size, elementwise("divide", type, square, elementwise("add", type, root, constant(type, 1.0)))));
                yield select(elementwise2("LT", x[0], constant(type, 0.0)), elementwise("negate", type, value), value);
            }
            case "acosh" -> {
                var above = elementwise("subtract", type, x[0], constant(type, 1.0));
                var root = elementwise("sqrt", type, elementwise("multiply", type, above, elementwise("add", type, x[0], constant(type, 1.0))));
                yield areaFunction(type, x[0], elementwise("add", type, above, root));
            }
            case "sinh", "cosh" -> {
                // exp(|x|) / 2 as a product, as exp(|x|) overflows before the result does.
                var size = elementwise("abs", type, x);
                var half = elementwise("exponential", type, elementwise("multiply", type, size, constant(type, 0.5)));
                var halfOfHalf = elementwise("multiply", type, half, constant(type, 0.5));
                var up = elementwise("multiply", type, halfOfHalf, half);
                var down = elementwise("divide", type, elementwise("divide", type, constant(type, 0.5), half), half);
                if (name.equals("cosh")) {
                    yield elementwise("add", type, up, down);
                }
                var large = elementwise("subtract", type, up, down);
                var signed = select(elementwise2("LT", x[0], constant(type, 0.0)), elementwise("negate", type, large), large);
                yield select(elementwise2("LT", size, constant(type, 1.0)), oddSeries(type, x[0], type == HloType.F64 ? 10 : 6, k -> 1 / factorial(2 * k + 1)), signed);
            }
            case "cbrt" -> {
                var root = elementwise("power", type, elementwise("abs", type, x), constant(type, 1.0 / 3));
                yield select(elementwise2("LT", x[0], constant(type, 0.0)), elementwise("negate", type, root), root);
            }
            case "hypot" -> {
                // The squares of the arguments may overflow or vanish; that of their ratio does no harm.
                var first = elementwise("abs", type, x[0]);
                var second = elementwise("abs", type, x[1]);
                var large = elementwise("maximum", type, first, second);
                var small = elementwise("minimum", type, first, second);
                var one = constant(type, 1.0);
                var ratio = select(elementwise2("EQ", small, large), one, elementwise("divide", type, small, large));
                yield elementwise("multiply", type, large, elementwise("sqrt", type, elementwise("add", type, one, elementwise("multiply", type, ratio, ratio))));
            }
            default -> throw new UnsupportedException("Math." + name);
        };
    }

    /**
     * {@code log(1 + y)} for {@code y >= 0}, exact near 0; for a large {@code x}, whose square may overflow,
     * {@code log(2 x)}, which asinh and acosh then equal.
     */
    private Tensor areaFunction(HloType type, Tensor x, Tensor y) {
        // log(1 + y) = 2 atanh(y / (2 + y)); the series ends where 0.25^(2 k) is less than the type's precision.
        var ratio = elementwise("divide", type, y, elementwise("add", type, y, constant(type, 2.0)));
        var near = oddSeries(type, ratio, type == HloType.F64 ? 14 : 7, k -> 2.0 / (2 * k + 1));
        var far = elementwise("log", type, elementwise("add", type, y, constant(type, 1.0)));
        var value = select(elementwise2("LT", y, constant(type, 0.625)), near, far);
        double limit = type == HloType.F16 ? 100 : type == HloType.F64 ? 1e8 : 1e4;
        var beyond = elementwise("add", type, elementwise("log", type, x), constant(type, Math.log(2)));
        return select(elementwise2("GT", x, constant(type, limit)), beyond, value);
    }

    /** {@code x} times the polynomial in {@code x x} with these coefficients. */
    private Tensor oddSeries(HloType type, Tensor x, int terms, java.util.function.IntToDoubleFunction coefficient) {
        var square = elementwise("multiply", type, x, x);
        var sum = constant(type, coefficient.applyAsDouble(terms - 1));
        for (int k = terms - 2; k >= 0; k--) {
            sum = elementwise("add", type, elementwise("multiply", type, sum, square), constant(type, coefficient.applyAsDouble(k)));
        }
        return elementwise("multiply", type, x, sum);
    }

    private static double factorial(int n) {
        return n < 2 ? 1 : n * factorial(n - 1);
    }

    /** The other side of a right triangle with hypotenuse 1 and side {@code x}. */
    private Tensor cathetus(HloType type, Tensor x) {
        var one = constant(type, 1.0);
        return elementwise("sqrt", type, elementwise("multiply", type, elementwise("subtract", type, one, x), elementwise("add", type, one, x)));
    }

    // ---------------------------------------------------------------- tensors

    static Tensor tensor(HloType type, List<Axis> axes, java.util.function.Supplier<Op> make) {
        return new Tensor(type, axes, null, null, null, null, make);
    }

    Tensor constant(HloType type, long value) {
        long wrapped = type.wrap(value);
        return new Tensor(type, List.of(), Affine.of(wrapped), null, null, null, () -> hlo.constant(type, wrapped));
    }

    Tensor constant(HloType type, double value) {
        return tensor(type, List.of(), () -> hlo.constant(type, value));
    }

    /** The tensor of {@code value}, or null when some element does not fit {@code type}. */
    Tensor affine(HloType type, Affine value) {
        if (value.isConstant()) {
            return type.fits(value.constant()) ? constant(type, value.constant()) : null;
        }
        try {
            if (type == HloType.PRED || !type.fits(value.min()) || !type.fits(value.max())) {
                return null;
            }
        } catch (ArithmeticException e) {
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

    static List<Axis> union(List<Axis> a, List<Axis> b) {
        if (a.equals(b)) {
            return a;
        }
        var all = new TreeSet<>(a);
        all.addAll(b);
        return List.copyOf(all);
    }

    Op expand(Tensor x, List<Axis> axes) {
        return hlo.broadcast(x.op(), Tensor.shape(axes), at(axes, x.axes));
    }

    Tensor elementwise(String opcode, HloType type, Tensor... operands) {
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

    Tensor floating(Opcode.BinaryOp op, Tensor a, Tensor b) {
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

    Tensor integer(Opcode.BinaryOp op, Tensor a, Tensor b) {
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
                case XOR -> a.isConstant() ? a.is(0) ? b : not(b) : b.isConstant() ? b.is(0) ? a : not(a) : elementwise2("NE", a, b);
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
            // neuronx-cc 2.29 fails with an internal error when the result of "remainder" is an array index.
            case REM -> target.isComplete() ? elementwise("remainder", type, a, b) : elementwise("subtract", type, a, elementwise("multiply", type, elementwise("divide", type, a, b), b));
            case AND -> elementwise("and", type, a, b);
            case OR -> elementwise("or", type, a, b);
            case XOR -> target.isComplete() ? elementwise("xor", type, a, b) : elementwise("subtract", type, elementwise("or", type, a, b), elementwise("and", type, a, b));
            case SHL -> elementwise("shift-left", type, a, b);
            case USHR -> elementwise("shift-right-logical", type, a, b);
            case SHR -> {
                if (target.isComplete()) {
                    yield elementwise("shift-right-arithmetic", type, a, b);
                }
                var minusOne = constant(type, -1);
                var ofNegative = elementwise("subtract", type, minusOne, elementwise("shift-right-logical", type, elementwise("subtract", type, minusOne, a), b));
                yield select(elementwise2("LT", a, constant(type, 0)), ofNegative, elementwise("shift-right-logical", type, a, b));
            }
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
        Affine result;
        try {
            result = switch (op) {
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
        } catch (ArithmeticException e) {
            return null; // it wraps around
        }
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

    Tensor not(Tensor x) {
        if (x.isConstant()) {
            return constant(HloType.PRED, x.is(0) ? 1 : 0);
        }
        if (x.negationOf != null) {
            return x.negationOf;
        }
        return new Tensor(HloType.PRED, x.axes, null, null, null, x, () -> hlo.op("not", HloType.PRED, x.shape(), x.op()));
    }

    Tensor select(Tensor condition, Tensor a, Tensor b) {
        if (condition.isConstant()) {
            return condition.is(0) ? b : a;
        }
        return a == b ? a : condition.negationOf != null ? select(condition.negationOf, b, a) : elementwise("select", a.type, condition, a, b);
    }

    Tensor elementwise2(String direction, Tensor a, Tensor b) {
        var axes = union(a.axes, b.axes);
        return tensor(HloType.PRED, axes, () -> hlo.compare(direction, expand(a, axes), expand(b, axes)));
    }

    /** {@code a - b}, or null when it is not affine or so large that its negation could wrap around. */
    private static Affine difference(Tensor a, Tensor b) {
        if (a.affine == null || b.affine == null) {
            return null;
        }
        try {
            var difference = a.affine.plus(b.affine.times(-1));
            return difference.min() > Long.MIN_VALUE / 2 && difference.max() < Long.MAX_VALUE / 2 ? difference : null;
        } catch (ArithmeticException e) {
            return null;
        }
    }

    Tensor compare(Opcode.IntPredicate predicate, Tensor a, Tensor b) {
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
        var difference = difference(a, b);
        if (difference != null) {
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
        var result = switch (signed) {
            case SLT -> elementwise2("LT", a, b);
            case SLE -> elementwise2("LE", a, b);
            case SGT -> elementwise2("GT", a, b);
            case SGE -> elementwise2("GE", a, b);
            case EQ -> elementwise2("EQ", a, b);
            default -> not(compare(Opcode.IntPredicate.EQ, a, b));
        };
        if (difference != null) {
            var negative = switch (signed) {
                case SLT -> difference;
                case SLE -> difference.plus(Affine.of(-1));
                case SGT -> difference.times(-1);
                case SGE -> difference.times(-1).plus(Affine.of(-1));
                default -> null;
            };
            if (negative != null && negative.terms().size() == 1) {
                ranges.put(result, Range.whereNegative(negative));
            }
        }
        return result;
    }

    /** The positions {@code from} (inclusive) to {@code to} (exclusive) of an axis. */
    private record Range(Axis axis, long from, long to) {

        /** Where {@code value}, which depends on one axis, is below 0. */
        static Range whereNegative(Affine value) {
            var axis = value.terms().firstKey();
            long k = value.terms().get(axis);
            return k > 0 ? new Range(axis, 0, Math.clamp(Math.ceilDiv(-value.constant(), k), 0, axis.extent)) //
                    : new Range(axis, Math.clamp(Math.floorDiv(value.constant(), -k) + 1, 0, axis.extent), axis.extent);
        }

        /** The other positions; a range starts at the first position or ends at the last one. */
        Range negated() {
            return from == 0 ? new Range(axis, to, axis.extent) : new Range(axis, 0, from);
        }

        Range and(Range other) {
            return new Range(axis, Math.max(from, other.from), Math.min(to, other.to));
        }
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

    Tensor convert(Opcode.ConvertOp op, Tensor x, HloType to) {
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

    // ---------------------------------------------------------------- memory

    /** The type that holds the indices of an array, and its length itself. */
    private HloType indexType(Object root) {
        return storages.get(root).length() > Integer.MAX_VALUE ? HloType.S64 : HloType.S32;
    }

    private Tensor index(Tensor index, HloType type) {
        return index.type == type ? index : convert(index.type.bytes() > type.bytes() ? Opcode.ConvertOp.TRUNC : Opcode.ConvertOp.SEXT, index, type);
    }

    /** The index into the flat array of all copies of {@code pointer}'s array. */
    Tensor flatIndex(Pointer pointer, Tensor index) {
        var type = indexType(pointer.root());
        var element = integer(Opcode.BinaryOp.ADD, index(pointer.offset(), type), index(index, type));
        var base = affine(type, storages.get(pointer.root()).base());
        return integer(Opcode.BinaryOp.ADD, element, base);
    }

    private Pointer allocate(Inst inst, AddressSpace space, Type element, int elements) {
        var type = HloType.of(scalar(element));
        int lanes = element instanceof Type.VectorType(var lane, var n) ? n : 1;
        long count = Math.multiplyExact((long) elements, lanes);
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
        storages.put(inst, new Storage(type, length, base.times(count), elements, lanes));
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

    /** A value of any type at element {@code at} of {@code pointer}. */
    private Object load(Object pointer, Tensor at, Type type) {
        if (pointer instanceof Choice(var condition, var a, var b)) {
            return select(condition, load(a, at, type), load(b, at, type));
        }
        var p = (Pointer) pointer;
        // An array of vectors is indexed in vectors, and an array of scalars read as vectors in scalars.
        var wide = indexType(p.root());
        var first = integer(Opcode.BinaryOp.MUL, index(at, wide), constant(wide, storages.get(p.root()).lanes()));
        return type instanceof Type.VectorType(var element, var n) ? loadVector(p, first, HloType.of(element), n) : load(p, first, HloType.of(type));
    }

    private Vector loadVector(Pointer pointer, Tensor first, HloType type, int lanes) {
        var all = load(pointer, laneIndices(pointer, first, type, lanes), type);
        return new Vector(java.util.stream.LongStream.range(0, lanes).mapToObj(i -> pin(all, Map.of(laneAxis(lanes), i))).toList());
    }

    private Axis laneAxis(int lanes) {
        return laneAxes.computeIfAbsent(lanes, n -> new Axis(nextAxis++, n, null));
    }

    /** The indices of all lanes of a vector whose first lane is at {@code first}. An array of bytes is indexed in bytes. */
    private Tensor laneIndices(Pointer pointer, Tensor first, HloType type, int lanes) {
        long stride = storages.get(pointer.root()).type() == HloType.S8 ? type.bytes() : 1;
        return integer(Opcode.BinaryOp.ADD, first, affine(first.type, Affine.of(laneAxis(lanes)).times(stride)));
    }

    /** The lanes of a vector as one tensor. */
    private Tensor stack(List<Tensor> lanes) {
        var first = lanes.get(0);
        if (lanes.stream().allMatch(lane -> same(lane, first))) {
            return first;
        }
        List<Axis> each = List.of();
        for (var lane : lanes) {
            each = union(each, lane.axes);
        }
        var points = each;
        var axis = laneAxis(lanes.size());
        var axes = union(points, List.of(axis));
        int at = axes.indexOf(axis);
        var shape = Tensor.shape(axes);
        shape[at] = 1;
        return tensor(first.type, axes, () -> hlo.concatenate(at, lanes.stream().map(lane -> hlo.reshape(expand(lane, points), shape)).toList()));
    }

    void store(Object pointer, Tensor at, Object value, Mask mask) {
        if (pointer instanceof Choice(var condition, var a, var b)) {
            store(a, at, value, mask.and(literal(condition)));
            store(b, at, value, mask.and(literal(condition).negated()));
            return;
        }
        if (mask.isNone()) {
            return;
        }
        var p = (Pointer) pointer;
        var wide = indexType(p.root());
        var first = integer(Opcode.BinaryOp.MUL, index(at, wide), constant(wide, storages.get(p.root()).lanes()));
        if (value instanceof Vector(var lanes)) {
            store(p, laneIndices(p, first, lanes.get(0).type, lanes.size()), stack(lanes), mask);
        } else if (value instanceof Tensor t) {
            store(p, first, t, mask);
        } else {
            throw new UnsupportedException("an array or object stored in an array");
        }
    }

    Tensor load(Pointer pointer, Tensor at, HloType type) {
        var root = pointer.root();
        var storage = storages.get(root);
        if (storage.type() != type) {
            return loadAs(pointer, at, storage.type(), type);
        }
        var index = flatIndex(pointer, at);
        record(root, index.affine, false);
        var array = memory.get(root);
        return read(array, index);
    }

    /** {@code array[index]} for a flat array. */
    Tensor read(Op array, Tensor index) {
        var type = array.type();
        long length = array.shape()[0];
        var layout = addressable(index.affine, length);
        if (layout == null) {
            return tensor(type, index.axes, () -> {
                long count = HloModule.count(index.shape());
                return hlo.reshape(hlo.gather(array, hlo.reshape(index.op(), count)), index.shape());
            });
        }
        return tensor(type, index.axes, () -> {
            var dimensions = layout.dimensions();
            int rank = dimensions.size();
            var window = hlo.pad(array, new long[] { -layout.start() }, new long[] { layout.start() + layout.span() - length });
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

    /** Elements of an array of {@code element} read as {@code type}: another view of the same bits, or a word of a byte array at a byte index. */
    private Tensor loadAs(Pointer pointer, Tensor at, HloType element, HloType type) {
        if (type == HloType.PRED || element == HloType.PRED) {
            return convert(type == HloType.PRED ? Opcode.ConvertOp.TRUNC : Opcode.ConvertOp.ZEXT, load(pointer, at, element), type);
        }
        if (element.bytes() == type.bytes()) {
            return elementwise("bitcast-convert", type, load(pointer, at, element));
        }
        if (element != HloType.S8) {
            throw new UnsupportedException("an array of " + element.text() + " read as " + type.text());
        }
        var word = word(type);
        Tensor bits = null;
        for (int i = 0; i < type.bytes(); i++) {
            var part = convert(Opcode.ConvertOp.ZEXT, load(pointer, integer(Opcode.BinaryOp.ADD, at, constant(at.type, i)), element), word);
            part = integer(Opcode.BinaryOp.SHL, part, constant(word, 8L * i));
            bits = bits == null ? part : integer(Opcode.BinaryOp.OR, bits, part);
        }
        return word == type ? bits : elementwise("bitcast-convert", type, bits);
    }

    /** The store {@link #loadAs} reads back. */
    private void storeAs(Pointer pointer, Tensor at, Tensor value, HloType element, Mask mask) {
        if (value.type == HloType.PRED || element == HloType.PRED) {
            store(pointer, at, convert(element == HloType.PRED ? Opcode.ConvertOp.TRUNC : Opcode.ConvertOp.ZEXT, value, element), mask);
            return;
        }
        if (element.bytes() == value.type.bytes()) {
            store(pointer, at, elementwise("bitcast-convert", element, value), mask);
            return;
        }
        if (element != HloType.S8) {
            throw new UnsupportedException("an array of " + element.text() + " written as " + value.type.text());
        }
        var word = word(value.type);
        var bits = word == value.type ? value : elementwise("bitcast-convert", word, value);
        for (int i = 0; i < word.bytes(); i++) {
            var part = convert(Opcode.ConvertOp.TRUNC, integer(Opcode.BinaryOp.USHR, bits, constant(word, 8L * i)), element);
            store(pointer, integer(Opcode.BinaryOp.ADD, at, constant(at.type, i)), part, mask);
        }
    }

    private static HloType word(HloType type) {
        return switch (type.bytes()) {
            case 2 -> HloType.S16;
            case 4 -> HloType.S32;
            default -> HloType.S64;
        };
    }

    private static long[] reversed(Affine.Layout layout) {
        return java.util.stream.LongStream.range(0, layout.dimensions().size()).filter(i -> layout.dimensions().get((int) i).reversed()).toArray();
    }

    void store(Pointer pointer, Tensor at, Tensor stored, Mask mask) {
        var root = pointer.root();
        var storage = storages.get(root);
        if (stored.type != storage.type()) {
            storeAs(pointer, at, stored, storage.type(), mask);
            return;
        }
        var value = stored;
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

        // if (id < n) out[...] = x: only that part of the axis is needed.
        if (index.affine != null && where.terms().size() == 1) {
            var needed = new TreeMap<Axis, Range>();
            var rest = new java.util.HashSet<Mask.Literal>();
            for (var literal : where.terms().iterator().next()) {
                var range = ranges.get(literal.value());
                if (range == null) {
                    rest.add(literal);
                } else {
                    needed.merge(range.axis(), literal.positive() ? range : range.negated(), Range::and);
                }
            }
            if (!needed.isEmpty()) {
                if (needed.values().stream().anyMatch(range -> range.from() >= range.to())) {
                    return;
                }
                condition = rest.isEmpty() ? null : crop(tensor(new Mask(Set.of(Set.copyOf(rest)))), needed);
                index = crop(index, needed);
                value = crop(value, needed);
            }
        }
        var axes = union(index.axes, value.axes);
        axes = condition == null ? axes : union(axes, condition.axes);
        var layout = addressable(index.affine, storage.length());
        if (layout == null || layout.dimensions().size() != axes.size()) {
            sequential();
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

    /** {@code x} at a range of some axes, which become axes of that extent, or disappear when it is one position. */
    private Tensor crop(Tensor x, Map<Axis, Range> needed) {
        var single = new HashMap<Axis, Long>();
        var kept = new HashMap<Axis, Axis>();
        needed.forEach((axis, range) -> {
            if (range.to() - range.from() == 1) {
                single.put(axis, range.from());
            } else {
                kept.put(axis, new Axis(axis.id, range.to() - range.from(), axis.grid));
            }
        });
        var y = pin(x, single);
        if (y.affine != null) {
            var terms = new TreeMap<Axis, Long>();
            long constant = y.affine.constant();
            for (var e : y.affine.terms().entrySet()) {
                var axis = kept.get(e.getKey());
                terms.put(axis == null ? e.getKey() : axis, e.getValue());
                constant += axis == null ? 0 : e.getValue() * needed.get(e.getKey()).from();
            }
            return affine(y.type, new Affine(constant, terms));
        }
        if (y.axes.stream().noneMatch(kept::containsKey)) {
            return y;
        }
        return tensor(y.type, y.axes.stream().map(axis -> kept.getOrDefault(axis, axis)).toList(), () -> {
            var start = y.axes.stream().mapToLong(axis -> kept.containsKey(axis) ? needed.get(axis).from() : 0).toArray();
            var limit = y.axes.stream().mapToLong(axis -> kept.containsKey(axis) ? needed.get(axis).to() : axis.extent).toArray();
            return hlo.slice(y.op(), start, limit);
        });
    }

    /** {@code x} at one position of some axes. */
    Tensor pin(Tensor x, Map<Axis, Long> position) {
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
    Op place(Op x, List<Axis> axes, Affine.Layout layout, long length) {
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

    /** Elements masked out go to one more element at the end of the array, which is then dropped. */
    void scatter(Object root, Tensor index, Tensor value, Tensor condition, List<Axis> axes, String combiner) {
        long length = storages.get(root).length();
        long count = HloModule.count(Tensor.shape(axes));
        var target = condition == null ? index : select(condition, index, constant(index.type, length));
        update(root, hlo.reshape(expand(target, axes), count), hlo.reshape(expand(value, axes), count), combiner);
    }

    /** Refuses to turn the loops around this operation into dimensions. */
    void sequential() {
        if (!vectorised.isEmpty()) {
            throw new DependentIterationsException();
        }
    }

    /**
     * Allows the loops around an atomic operation whose result is not used to become dimensions, provided
     * each applies only this operation to the array. Returns those dimensions.
     */
    List<Axis> reordered(Object root, String combiner) {
        if (!vectorised.isEmpty() && (!target.isComplete() || combiner.equals(HloModule.Combiner.SECOND) || typeOf(root).isFloat() && !reassociate)) {
            throw new DependentIterationsException();
        }
        for (var loop : vectorised) {
            var other = loop.updated().putIfAbsent(root, combiner);
            if (other != null && !other.equals(combiner)) {
                throw new DependentIterationsException();
            }
        }
        return vectorised.stream().map(Vectorised::axis).toList();
    }

    HloType typeOf(Object root) {
        return storages.get(root).type();
    }

    long lengthOf(Object root) {
        return storages.get(root).length();
    }

    /** Whether each work-group or work-item has its own copy of the array. */
    boolean isLocal(Object root) {
        return root instanceof Inst;
    }

    List<Axis> workItemAxes() {
        return workItemAxes;
    }

    long groupItems() {
        return local[0] * local[1] * local[2];
    }

    long groupCount() {
        return global[0] * global[1] * global[2] / groupItems();
    }

    Axis newAxis(long extent) {
        return new Axis(nextAxis++, extent, null);
    }

    static Affine.Layout layout(Affine index, long length) {
        return addressable(index, length);
    }

    /**
     * Combines flat {@code values} into the elements {@code indices} of an array; an index equal to the array's
     * length updates nothing. Of several assignments to one element the last one stays, except among floats.
     */
    void update(Object root, Op indices, Op values, String combiner) {
        var array = memory.get(root);
        long length = array.shape()[0];
        if (target.isComplete() || array.type().isFloat()) {
            memory.put(root, scatter(array, indices, values, combiner));
        } else if (length <= MAX_COMPARED / indices.shape()[0]) {
            memory.put(root, combineIntegers(array, indices, values, combiner));
        } else {
            memory.put(root, scatterIntegers(array, indices, values, combiner));
        }
    }

    private Op scatter(Op array, Op indices, Op values, String combiner) {
        var longer = hlo.concatenate(array, hlo.broadcast(hlo.zero(array.type()), new long[] { 1 }));
        return hlo.slice(hlo.scatter(longer, indices, values, combiner), new long[] { 0 }, array.shape());
    }

    /**
     * A scatter of integers into a large array, made of {@code f32} scatters small enough to be exact: an
     * addition adds a few bits of the values at a time, and an assignment finds the last update of each element.
     */
    private Op scatterIntegers(Op array, Op indices, Op values, String combiner) {
        long count = indices.shape()[0];
        if (count >= 1L << 23) {
            throw new UnsupportedException(count + " integer updates at computed indices (at most 2^23)");
        }
        var none = hlo.broadcast(hlo.zero(HloType.F32), array.shape());
        if (combiner.equals("add")) {
            var word = array.type() == HloType.S64 ? HloType.S64 : HloType.S32;
            // Bits per piece such that the sum of all updates stays below 2^24.
            int bits = Math.min(8, 24 - (64 - Long.numberOfLeadingZeros(count)));
            var wide = array.type() == word ? values : hlo.op("convert", word, values.shape(), values);
            Op sum = null;
            for (int from = 0; from < 8 * array.type().bytes(); from += bits) {
                var piece = hlo.op("and", word, values.shape(), hlo.op("shift-right-logical", word, values.shape(), wide, all(hlo.constant(word, (long) from), values)),
                        all(hlo.constant(word, (1L << bits) - 1), values));
                var added = hlo.op("convert", word, array.shape(), scatter(none, indices, hlo.op("convert", HloType.F32, values.shape(), piece), "add"));
                added = hlo.op("shift-left", word, array.shape(), added, all(hlo.constant(word, (long) from), array));
                sum = sum == null ? added : hlo.op("add", word, array.shape(), sum, added);
            }
            return hlo.op("add", array.type(), array.shape(), array, array.type() == word ? sum : hlo.op("convert", array.type(), array.shape(), sum));
        }
        if (!combiner.equals(HloModule.Combiner.SECOND)) {
            throw new UnsupportedException("an atomic minimum or maximum on an array of " + array.shape()[0] + " elements");
        }
        var number = hlo.op("convert", HloType.F32, values.shape(), hlo.op("add", HloType.S32, values.shape(), hlo.iota(HloType.S32, values.shape(), 0), all(hlo.constant(HloType.S32, 1L), values)));
        var last = hlo.op("convert", HloType.S32, array.shape(), scatter(none, indices, number, "maximum"));
        return assign(array, values, last);
    }

    private Op all(Op scalar, Op like) {
        return hlo.broadcast(scalar, like.shape());
    }

    /** Each element of {@code array}, or where {@code last} is not 0 the value of update {@code last - 1}. */
    private Op assign(Op array, Op values, Op last) {
        var zero = hlo.broadcast(hlo.zero(HloType.S32), array.shape());
        var chosen = hlo.op("maximum", HloType.S32, array.shape(), hlo.op("subtract", HloType.S32, array.shape(), last, all(hlo.constant(HloType.S32, 1L), array)), zero);
        return hlo.op("select", array.type(), array.shape(), hlo.compare("GT", last, zero), hlo.gather(values, chosen), array);
    }

    /**
     * A scatter of integers without the operation: the target computes integer scatters in f32, which is
     * exact only up to 2^24. Every update is compared with every element, so this is for small arrays.
     */
    private Op combineIntegers(Op array, Op indices, Op values, String combiner) {
        var type = array.type();
        var shape = new long[] { array.shape()[0], indices.shape()[0] };
        var hit = hlo.compare("EQ", hlo.broadcast(indices, shape, 1), hlo.iota(HloType.S32, shape, 0));
        if (combiner.equals(HloModule.Combiner.SECOND)) {
            var zero = hlo.broadcast(hlo.zero(HloType.S32), shape);
            var number = hlo.op("add", HloType.S32, shape, hlo.iota(HloType.S32, shape, 1), hlo.broadcast(hlo.constant(HloType.S32, 1L), shape));
            return assign(array, values, hlo.reduce("maximum", hlo.op("select", HloType.S32, shape, hit, number, zero), hlo.zero(HloType.S32), 1));
        }
        var neutral = neutral(Arrays.stream(Reduction.values()).filter(r -> r.opcode.equals(combiner)).findFirst().orElseThrow(), type);
        var updates = hlo.op("select", type, shape, hit, hlo.broadcast(values, shape, 1), hlo.broadcast(neutral, shape));
        return hlo.op(combiner, type, array.shape(), array, hlo.reduce(combiner, updates, neutral, 1));
    }
}
