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
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import uk.ac.manchester.tornado.tc.ir.Block;
import uk.ac.manchester.tornado.tc.ir.BlockArg;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IrBuilder;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;
import uk.ac.manchester.tornado.tc.ir.analysis.DominatorTree;

/**
 * Object identity of the vectors of one method. TC's vectors are values, Java's are objects: a setter
 * makes a new value, which every variable that refers to the object must then hold.
 *
 * <p>Which variables those are is not always known while the method is translated: after
 * {@code w = c ? a : b} or in a loop, two variables may or may not refer to one object. The Translator
 * then stores a marker, which {@link #resolve} replaces once the whole control flow is known: by the new
 * value (one object), or by the old one (two objects). When it depends on the path taken, the marker may
 * not be read (TC-E1018).</p>
 */
final class VectorObjects {

    /** A read the frontend cannot compile: the vector may be the object changed through another variable. */
    record Alias(String message, int bci) {
    }

    /**
     * The vector parameters a method returns, by index: {@code always} the parameter itself on every path,
     * {@code sometimes} on some; {@code other} if it may also return another vector.
     */
    record Returned(List<Integer> always, List<Integer> sometimes, boolean other) {
        static final Returned NEW = new Returned(List.of(), List.of(), true);
    }

    /** {@code marker(held, old, replacement)}: a variable's vector after a setter that may have changed it. */
    private static final String MARKER = "tc.vector_maybe_changed";
    /** {@code v.set(u)}: the contents of {@code u} in another object. */
    private static final String COPY = "tc.vector_copy";

    private final Function function;
    /** The value a setter made, to the value the same object had before. */
    private final Map<Value, Value> previous = new IdentityHashMap<>();
    /** Calls that may return one of their arguments. */
    private final Map<Value, Returned> calls = new IdentityHashMap<>();
    private final List<Inst> markers = new ArrayList<>();
    private final List<Inst> copies = new ArrayList<>();
    private DominatorTree dominators;

    VectorObjects(Function function) {
        this.function = function;
    }

    Value copy(IrBuilder builder, Value source) {
        var copy = builder.intrinsic(COPY, source.type(), List.of(source));
        copies.add(copy);
        return copy;
    }

    /** A setter turned {@code old} into {@code replacement}, the same object. */
    void changed(Value old, Value replacement) {
        previous.put(replacement, old);
    }

    /** {@code call} returns one of the arguments {@code returned} names, or another vector. */
    void mayReturn(Value call, Returned returned) {
        calls.put(call, returned);
    }

    /** The operands of {@code inst} it may be the same object as: what a marker's variable held, the arguments a call may return. */
    List<Value> sameObjectAs(Inst inst) {
        if (isIntrinsic(inst, MARKER)) {
            return List.of(inst.operand(0));
        }
        var returned = calls.get(inst);
        return returned == null ? List.of() : java.util.stream.Stream.concat(returned.always().stream(), returned.sometimes().stream()).map(inst::operand).toList();
    }

    /** What the method returns of its own parameters; asked before {@link #resolve}. */
    Returned returned() {
        var results = new ArrayList<Value>();
        for (var block : function.blocks()) {
            block.terminator().filter(t -> t.opcode() instanceof Opcode.Return && t.operandCount() == 1).ifPresent(t -> results.add(t.operand(0)));
        }
        var always = new ArrayList<Integer>();
        var sometimes = new ArrayList<Integer>();
        var parameters = function.entry().args();
        for (int i = 0; i < parameters.size(); i++) {
            var parameter = parameters.get(i);
            if (!(parameter.type() instanceof Type.VectorType) || results.isEmpty() || results.stream().anyMatch(r -> !r.type().equals(parameter.type()))) {
                continue;
            }
            if (results.stream().allMatch(r -> sameObject(r, parameter, true, new ArrayList<>()))) {
                always.add(i);
            } else if (results.stream().anyMatch(r -> sameObject(r, parameter, false, new ArrayList<>()))) {
                sometimes.add(i);
            }
        }
        if (always.isEmpty() && sometimes.isEmpty()) {
            return Returned.NEW;
        }
        return new Returned(always, sometimes, returnsOther(results));
    }

    private boolean returnsOther(List<Value> results) {
        Set<Value> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        var work = new ArrayDeque<Value>(results);
        while (!work.isEmpty()) {
            var object = object(work.pop());
            if (!seen.add(object)) {
                continue;
            }
            if (isMerge(object)) {
                if (calls.containsKey(object) && calls.get(object).other()) {
                    return true;
                }
                work.addAll(incoming(object));
            } else if (!(object instanceof BlockArg)) {
                return true;
            }
        }
        return false;
    }

    /** False when {@code held} and {@code old} are certainly different objects: neither comes from a merge or such a call. */
    boolean mayNeedMarker(Value held, Value old) {
        return held.type().equals(old.type()) && (isMerge(object(held)) || isMerge(object(old)));
    }

    Value marker(IrBuilder builder, Value held, Value old, Value replacement) {
        var marker = builder.intrinsic(MARKER, held.type(), List.of(held, old, replacement));
        marker.setDerivedName(held.name());
        markers.add(marker);
        return marker;
    }

    /** Replaces the markers and copies; returns the first read of a vector whose value depends on the path. */
    Optional<Alias> resolve() {
        markers.removeIf(m -> m.block().isEmpty()); // in an unreachable block
        copies.removeIf(c -> c.block().isEmpty());
        var undecided = new ArrayList<Inst>();
        if (!markers.isEmpty()) {
            // All verdicts first: they follow the markers' operands. The verdict is the operand to use.
            var verdicts = new IdentityHashMap<Inst, Integer>();
            for (var marker : markers) {
                if (sameObject(marker.operand(0), marker.operand(1), true, new ArrayList<>())) {
                    verdicts.put(marker, 2);
                } else if (!sameObject(marker.operand(0), marker.operand(1), false, new ArrayList<>())) {
                    verdicts.put(marker, 0);
                } else {
                    undecided.add(marker);
                }
            }
            verdicts.forEach((marker, operand) -> remove(marker, marker.operand(operand)));
        }
        for (var marker : undecided) {
            var read = read(marker);
            if (read.isPresent()) {
                var name = marker.operand(0).name().isEmpty() ? "a vector" : "vector " + marker.operand(0).name();
                return Optional.of(new Alias(name + " is read after line " + marker.loc().line() + " changed a vector that is the same object on some paths only", read.get().loc().bci()));
            }
        }
        undecided.forEach(marker -> remove(marker, marker.operand(0)));
        copies.forEach(copy -> remove(copy, copy.operand(0)));
        return Optional.empty();
    }

    private static void remove(Inst inst, Value replacement) {
        inst.replaceAllUsesWith(replacement);
        inst.erase();
    }

    /** The value that stands for the object {@code v} is: its first value, before any setter. */
    private Value object(Value v) {
        while (true) {
            if (previous.containsKey(v)) {
                v = previous.get(v);
            } else if (v instanceof Inst i && isIntrinsic(i, MARKER)) {
                v = i.operand(0);
            } else {
                return v;
            }
        }
    }

    /** Whether {@code object} is one of several: a block argument (not a parameter) or a call that may return an argument. */
    private boolean isMerge(Value object) {
        return object instanceof BlockArg arg ? arg.block() != function.entry() : calls.containsKey(object);
    }

    private record Pair(Value a, Value b) {
    }

    /**
     * Whether {@code a} and {@code b}, both current at one point, are one object on every path
     * ({@code always}) or on some path. The later of two merges is followed into its predecessors, where the
     * earlier value is still current. A merge is never an object made after it: what reaches a loop
     * header from the loop's body is the object of an earlier iteration. A call that may return an argument
     * is followed into its arguments the same way.
     */
    private boolean sameObject(Value a, Value b, boolean always, List<Pair> visited) {
        var x = object(a);
        var y = object(b);
        if (x == y) {
            return true;
        }
        if (visited.stream().anyMatch(p -> p.a() == x && p.b() == y)) {
            return always; // no path so far tells them apart (always), or joins them
        }
        visited.add(new Pair(x, y));
        List<Value> left;
        List<Value> right;
        if (isMerge(x) && isMerge(y) && x instanceof BlockArg p && y instanceof BlockArg q && p.block() == q.block()) {
            left = incoming(x);
            right = incoming(y);
        } else if (isMerge(x) && definedBefore(y, x)) {
            left = incoming(x);
            right = Collections.nCopies(left.size(), y);
        } else if (isMerge(y) && definedBefore(x, y)) {
            right = incoming(y);
            left = Collections.nCopies(right.size(), x);
        } else {
            return false;
        }
        if (always && (isOther(x) || isOther(y))) {
            return false;
        }
        for (int i = 0; i < left.size(); i++) {
            if (sameObject(left.get(i), right.get(i), always, visited) != always) {
                return !always;
            }
        }
        return always;
    }

    private boolean isOther(Value object) {
        return calls.containsKey(object) && calls.get(object).other();
    }

    private boolean definedBefore(Value v, Value w) {
        var a = blockOf(v);
        var b = blockOf(w);
        if (a == b) {
            return w instanceof Inst later && (!(v instanceof Inst earlier) || a.insts().indexOf(earlier) < a.insts().indexOf(later));
        }
        if (dominators == null) {
            dominators = new DominatorTree(function);
        }
        return dominators.dominates(a, b);
    }

    private static Block blockOf(Value v) {
        return v instanceof BlockArg arg ? arg.block() : ((Inst) v).block().orElseThrow();
    }

    /**
     * The values a merge may be: those passed to a block argument, one per edge, in the same order for all
     * arguments of the block, or the arguments a call may return.
     */
    private List<Value> incoming(Value merge) {
        if (merge instanceof Inst call) {
            var returned = calls.get(call);
            return returned.sometimes().stream().map(call::operand).toList();
        }
        var arg = (BlockArg) merge;
        int index = arg.block().args().indexOf(arg);
        var values = new ArrayList<Value>();
        for (var block : function.blocks()) {
            block.terminator().ifPresent(term -> term.successors().stream().filter(s -> s.target() == arg.block()).forEach(s -> values.add(s.args().get(index))));
        }
        return values;
    }

    /** The first instruction that reads the contents of {@code marker}, through merges, copies and setters. */
    private Optional<Inst> read(Inst marker) {
        Set<Value> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        var work = new ArrayDeque<Value>(List.of(marker));
        while (!work.isEmpty()) {
            var value = work.pop();
            if (!seen.add(value)) {
                continue;
            }
            for (var user : value.users()) {
                if (isIntrinsic(user, MARKER)) {
                    if (user.operand(0) == value) { // the other operands only say which object it is
                        work.add(user);
                    }
                } else if (isIntrinsic(user, COPY) || previous.containsKey(user) && user.operandCount() > 0 && user.operand(0) == value) {
                    work.add(user);
                } else if (user.operands().contains(value)) {
                    return Optional.of(user);
                }
                for (var successor : user.successors()) {
                    for (int i = 0; i < successor.args().size(); i++) {
                        if (successor.args().get(i) == value) {
                            work.add(successor.target().args().get(i));
                        }
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static boolean isIntrinsic(Inst inst, String intrinsic) {
        return inst.opcode() instanceof Opcode.Intrinsic(var name) && name.equals(intrinsic);
    }
}
