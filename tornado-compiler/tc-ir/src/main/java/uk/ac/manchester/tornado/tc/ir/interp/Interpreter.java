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
package uk.ac.manchester.tornado.tc.ir.interp;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import uk.ac.manchester.tornado.tc.ir.AddressSpace;
import uk.ac.manchester.tornado.tc.ir.Block;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IrModule;
import uk.ac.manchester.tornado.tc.ir.IrPrinter;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;

/**
 * A reference interpreter for TC-SSA, following the semantics in {@code tornado-compiler/docs/tc-ssa-semantics.md}.
 * It runs one thread of a launch, or the threads of one work-group, on the host, with no GPU: a reference
 * to compare a function with itself before and after a pass, bit for bit.
 *
 * <p>Values: integers are {@link Long}s sign-extended from their width ({@code i1} is 0 or 1); floats
 * are {@link Long}s holding their raw bits, so NaN payloads survive every move; vectors are
 * {@code long[]} lanes; pointers and Java arrays are {@link Memory.Ref}s. Arithmetic on f16 and bf16
 * widens to float, computes and rounds back, as Java does for the types it emulates.</p>
 *
 * <p>Not interpreted ({@link Outcome.Unsupported}): calls to functions the module does not hold,
 * object fields, AtomicInteger counters, warp, tensor-core, fragment and tile operations, and math
 * functions outside a fixed list. Barriers and shared memory need {@link #runGroup} if the work-group has
 * more than one thread. Errors the IR's semantics leave
 * undefined end the run as {@link Outcome.Trapped}: an access outside a block, a store to constant
 * memory, a division by zero, {@code unreachable}, or a signed overflow of an {@code nsw} operation.</p>
 */
public final class Interpreter {

    /** How a run ended. */
    public sealed interface Outcome {
        /** The function returned; {@code value} is null for {@code void}. */
        record Returned(Object value) implements Outcome {
        }

        /** The IR reached an operation with no defined result. */
        record Trapped(String why, String at) implements Outcome {
        }

        /** The interpreter does not model an operation the run reached. */
        record Unsupported(String what, String at) implements Outcome {
        }

        /** More instructions than the fuel allowed: probably a loop that does not end. */
        record OutOfFuel() implements Outcome {
        }
    }

    /** One thread of a launch: indices and sizes per dimension (x, y, z). */
    public record Thread(long[] global, long[] local, long[] group, long[] globalSize, long[] localSize) {

        /** The only thread of a one-thread launch. */
        public static Thread single() {
            return of(new long[] { 0, 0, 0 }, new long[] { 1, 1, 1 }, new long[] { 1, 1, 1 });
        }

        /** Thread {@code global} of a launch of {@code globalSize} threads in groups of {@code localSize}. */
        public static Thread of(long[] global, long[] globalSize, long[] localSize) {
            var local = new long[3];
            var group = new long[3];
            for (int d = 0; d < 3; d++) {
                local[d] = global[d] % localSize[d];
                group[d] = global[d] / localSize[d];
            }
            return new Thread(global.clone(), local, group, globalSize.clone(), localSize.clone());
        }

        boolean singleThreadGroups() {
            return localSize[0] * localSize[1] * localSize[2] == 1;
        }
    }

    static final class UnsupportedException extends RuntimeException {
        UnsupportedException(String message) {
            super(message, null, false, false);
        }
    }

    static final class TrapException extends RuntimeException {
        TrapException(String message) {
            super(message, null, false, false);
        }
    }

    private static final class FuelException extends RuntimeException {
        FuelException() {
            super(null, null, false, false);
        }
    }

    private final IrModule module;
    private final Map<Inst, Memory.Block> tables = new IdentityHashMap<>();
    private long fuel;
    private int depth;
    private Inst current;
    /** The work-group this thread belongs to, or null if it runs alone. */
    private WorkGroup group;

    /** Calls deeper than this end the run as unsupported (TC rejects recursion; the interpreter must not overflow). */
    private static final int MAX_DEPTH = 64;

    /** An interpreter for functions that call nothing (or only functions of {@code module}, when given). */
    public Interpreter(IrModule module) {
        this.module = module;
    }

    public Interpreter() {
        this(null);
    }

    /**
     * Runs {@code function} as {@code thread} with {@code args} (one per parameter, in the
     * representation above), executing at most {@code fuel} instructions.
     */
    public Outcome run(Function function, List<Object> args, Thread thread, long fuel) {
        this.fuel = fuel;
        this.depth = 0;
        this.current = null;
        try {
            return new Outcome.Returned(call(function, args, thread));
        } catch (UnsupportedException e) {
            return new Outcome.Unsupported(e.getMessage(), where());
        } catch (TrapException e) {
            return new Outcome.Trapped(e.getMessage(), where());
        } catch (FuelException e) {
            return new Outcome.OutOfFuel();
        } catch (ArithmeticException e) {
            return new Outcome.Trapped(e.getMessage(), where());
        }
    }

    /**
     * Runs {@code function} once for each thread of one work-group of {@code localSize} threads, in the order
     * of {@link WorkGroup}. The threads share the arrays of {@code args} and the memory in the shared space.
     * Returns how the last thread ended, or the first one that did not return. Each thread may execute
     * {@code fuel} instructions. Barriers that only some threads reach end the run as trapped.
     */
    public static Outcome runGroup(IrModule module, Function function, List<Object> args, long[] localSize, long fuel) {
        int size = Math.toIntExact(localSize[0] * localSize[1] * localSize[2]);
        var group = new WorkGroup(size);
        var last = new Outcome[1];
        try {
            group.run(t -> {
                var id = new long[] { t % localSize[0], t / localSize[0] % localSize[1], t / (localSize[0] * localSize[1]) };
                var interpreter = new Interpreter(module);
                interpreter.group = group;
                var outcome = interpreter.run(function, args, Thread.of(id, localSize, localSize), fuel);
                if (!(outcome instanceof Outcome.Returned)) {
                    throw new StoppedException(outcome);
                }
                last[0] = outcome;
            });
        } catch (StoppedException e) {
            return e.outcome;
        } catch (WorkGroup.DivergentBarrierException e) {
            return new Outcome.Trapped(e.getMessage(), "@" + function.name());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return last[0];
    }

    /** A thread of a group did not return. */
    private static final class StoppedException extends Exception {
        private final transient Outcome outcome;

        StoppedException(Outcome outcome) {
            super(null, null, false, false);
            this.outcome = outcome;
        }
    }

    WorkGroup group() {
        return group;
    }

    private String where() {
        if (current == null) {
            return "";
        }
        var function = current.block().map(Block::function).orElse(null);
        if (function == null) {
            return "";
        }
        var printer = new IrPrinter(false);
        printer.printFunction(function);
        return "@" + function.name() + ": " + printer.instText(current).strip();
    }

    private Object call(Function function, List<Object> args, Thread thread) {
        var env = new IdentityHashMap<Value, Object>();
        var params = function.params();
        if (params.size() != args.size()) {
            throw new UnsupportedException("@" + function.name() + " takes " + params.size() + " arguments, given " + args.size());
        }
        for (int i = 0; i < params.size(); i++) {
            env.put(params.get(i), args.get(i));
        }
        Block block = function.entry();
        while (true) {
            Block next = null;
            for (var inst : block.insts()) {
                if (--fuel < 0) {
                    throw new FuelException();
                }
                current = inst;
                switch (inst.opcode()) {
                    case Opcode.Branch b -> next = jump(env, inst, 0);
                    case Opcode.CondBranch b -> next = jump(env, inst, asLong(env.get(inst.operand(0))) != 0 ? 0 : 1);
                    case Opcode.Switch(var keys) -> {
                        long key = asLong(env.get(inst.operand(0)));
                        int i = keys.indexOf(key);
                        next = jump(env, inst, i < 0 ? inst.successors().size() - 1 : i);
                    }
                    case Opcode.Return r -> {
                        return inst.operandCount() == 0 ? null : env.get(inst.operand(0));
                    }
                    case Opcode.Unreachable u -> throw new TrapException("unreachable executed");
                    default -> {
                        var result = execute(env, inst, thread);
                        if (inst.producesValue()) {
                            env.put(inst, result);
                        }
                    }
                }
                if (next != null) {
                    break;
                }
            }
            if (next == null) {
                throw new TrapException("block ^" + block.label() + " has no terminator");
            }
            block = next;
        }
    }

    /** Takes successor {@code index}: the target's arguments are bound together, as a parallel copy. */
    private static Block jump(Map<Value, Object> env, Inst inst, int index) {
        var successor = inst.successors().get(index);
        var values = new ArrayList<Object>();
        for (var arg : successor.args()) {
            values.add(env.get(arg));
        }
        var params = successor.target().args();
        for (int i = 0; i < params.size(); i++) {
            env.put(params.get(i), values.get(i));
        }
        return successor.target();
    }

    private Object execute(Map<Value, Object> env, Inst inst, Thread thread) {
        var type = inst.type();
        return switch (inst.opcode()) {
            case Opcode.ConstInt(var v) -> type instanceof Type.FloatType f ? Bits.fromDouble((double) v, f) : Bits.wrap(v, type);
            case Opcode.ConstFloat(var v) -> Bits.fromDouble(v, (Type.FloatType) type);
            case Opcode.Binary(var op) -> lanes(type, env.get(inst.operand(0)), env.get(inst.operand(1)), (a, b, t) -> binary(inst, op, a, b, t));
            case Opcode.Unary(var op) -> lanes(type, env.get(inst.operand(0)), null, (a, b, t) -> unary(op, a, t));
            case Opcode.ICmp(var p) -> Bits.compare(p, asLong(env.get(inst.operand(0))), asLong(env.get(inst.operand(1))), inst.operand(0).type()) ? 1L : 0L;
            case Opcode.FCmp(var p) -> Bits.compare(p, Bits.toDouble(asLong(env.get(inst.operand(0))), (Type.FloatType) inst.operand(0).type()),
                    Bits.toDouble(asLong(env.get(inst.operand(1))), (Type.FloatType) inst.operand(0).type())) ? 1L : 0L;
            case Opcode.Select s -> asLong(env.get(inst.operand(0))) != 0 ? env.get(inst.operand(1)) : env.get(inst.operand(2));
            case Opcode.Convert(var op) -> convert(op, env.get(inst.operand(0)), inst.operand(0).type(), type);
            case Opcode.ArrayLength a -> {
                var ref = ref(env.get(inst.operand(0)));
                yield Bits.wrap(ref.block().length(), type);
            }
            case Opcode.ArrayLoad a -> {
                var ref = ref(env.get(inst.operand(0)));
                yield load(element(ref, inst.operand(0).type(), asLong(env.get(inst.operand(1)))), type);
            }
            case Opcode.ArrayStore a -> {
                var ref = ref(env.get(inst.operand(0)));
                store(element(ref, inst.operand(0).type(), asLong(env.get(inst.operand(1)))), inst.operand(2).type(), env.get(inst.operand(2)));
                yield null;
            }
            case Opcode.PointerOffset p -> {
                var ref = ref(env.get(inst.operand(0)));
                yield new Memory.Ref(ref.block(), ref.offset() + asLong(env.get(inst.operand(1))));
            }
            case Opcode.PointerIndex(var element) -> {
                var ref = ref(env.get(inst.operand(0)));
                yield new Memory.Ref(ref.block(), ref.offset() + asLong(env.get(inst.operand(1))) * Memory.size(element));
            }
            case Opcode.Load l -> load(ref(env.get(inst.operand(0))), type);
            case Opcode.Store s -> {
                store(ref(env.get(inst.operand(0))), inst.operand(1).type(), env.get(inst.operand(1)));
                yield null;
            }
            case Opcode.Alloca(var space, var element, var count) -> {
                Supplier<Memory.Block> make = () -> new Memory.Block("alloca." + space.text(), space, element, count * Memory.size(element));
                yield new Memory.Ref(space == AddressSpace.SHARED && group != null ? group.shared(inst, make) : make.get(), 0);
            }
            case Opcode.Call(var callee) -> {
                var target = module == null ? null : module.functions().stream().filter(f -> f.name().equals(callee)).findFirst().orElse(null);
                if (target == null) {
                    throw new UnsupportedException("call to @" + callee + ", which the module does not hold");
                }
                var args = new ArrayList<Object>();
                for (var operand : inst.operands()) {
                    args.add(env.get(operand));
                }
                if (++depth > MAX_DEPTH) {
                    throw new UnsupportedException("calls nested deeper than " + MAX_DEPTH + " (recursion)");
                }
                var saved = current;
                var result = call(target, args, thread);
                current = saved;
                depth--;
                yield result;
            }
            case Opcode.Intrinsic(var name) -> Intrinsics.execute(this, inst, name, env, thread);
            case Opcode.FieldLoad f -> throw new UnsupportedException("object fields");
            case Opcode.FieldStore f -> throw new UnsupportedException("object fields");
            default -> throw new UnsupportedException("opcode " + inst.opcode().mnemonic());
        };
    }

    Memory.Block table(Inst inst, Supplier<Memory.Block> make) {
        return tables.computeIfAbsent(inst, i -> make.get());
    }

    @FunctionalInterface
    private interface LaneOp {
        long apply(long a, long b, Type element);
    }

    /** Applies a scalar operation to a scalar, or lane by lane to vectors. */
    private static Object lanes(Type type, Object a, Object b, LaneOp op) {
        if (type instanceof Type.VectorType(var element, var length)) {
            var x = (long[]) a;
            var y = (long[]) b;
            var out = new long[length];
            for (int i = 0; i < length; i++) {
                out[i] = op.apply(x[i], y == null ? 0 : y[i], element);
            }
            return out;
        }
        return op.apply(asLong(a), b == null ? 0 : asLong(b), type);
    }

    private static long binary(Inst inst, Opcode.BinaryOp op, long a, long b, Type type) {
        if (op.isFloat) {
            return Bits.floatBinary(op, a, b, (Type.FloatType) type);
        }
        long result = Bits.intBinary(op, a, b, type);
        if (inst.hasAttribute("nsw") && Bits.signedOverflow(op, a, b, type)) {
            throw new TrapException("signed overflow of an nsw " + op.text);
        }
        return result;
    }

    private static long unary(Opcode.UnaryOp op, long a, Type type) {
        return switch (op) {
            case NEG -> Bits.wrap(-a, type);
            case NOT -> Bits.wrap(~a, type);
            case FNEG -> a ^ Bits.signBit((Type.FloatType) type);
        };
    }

    private static Object convert(Opcode.ConvertOp op, Object value, Type from, Type to) {
        if (op == Opcode.ConvertOp.BITCAST) {
            return Bits.bitcast(value, from, to);
        }
        if (from instanceof Type.VectorType(var fe, var n) && to instanceof Type.VectorType(var te, var m) && n == m) {
            var in = (long[]) value;
            var out = new long[n];
            for (int i = 0; i < n; i++) {
                out[i] = Bits.convert(op, in[i], fe, te);
            }
            return out;
        }
        return Bits.convert(op, asLong(value), from, to);
    }

    /** The address of element {@code index} of the Java array {@code ref}, checked against its length. */
    static Memory.Ref element(Memory.Ref ref, Type arrayType, long index) {
        var element = arrayType instanceof Type.ArrayType(var e) ? e : ref.block().element();
        long length = ref.block().length();
        if (index < 0 || index >= length) {
            throw new TrapException("index " + index + " outside " + ref.block().name() + " of length " + length);
        }
        return new Memory.Ref(ref.block(), ref.offset() + index * Memory.size(element));
    }

    static Object load(Memory.Ref ref, Type type) {
        int size = Memory.size(type);
        check(ref, size);
        if (type instanceof Type.VectorType(var element, var length)) {
            int es = Memory.size(element);
            var out = new long[length];
            for (int i = 0; i < length; i++) {
                out[i] = scalarFromMemory(ref.block().read(ref.offset() + (long) i * es, es), element);
            }
            return out;
        }
        if (type instanceof Type.PointerType) {
            throw new UnsupportedException("pointers stored in memory");
        }
        return scalarFromMemory(ref.block().read(ref.offset(), size), type);
    }

    static void store(Memory.Ref ref, Type type, Object value) {
        int size = Memory.size(type);
        check(ref, size);
        if (ref.block().space() == AddressSpace.CONSTANT) {
            throw new TrapException("store to constant memory " + ref.block().name());
        }
        if (type instanceof Type.VectorType(var element, var length)) {
            int es = Memory.size(element);
            var lanes = (long[]) value;
            for (int i = 0; i < length; i++) {
                ref.block().write(ref.offset() + (long) i * es, es, lanes[i]);
            }
            return;
        }
        if (type instanceof Type.PointerType) {
            throw new UnsupportedException("pointers stored in memory");
        }
        ref.block().write(ref.offset(), size, asLong(value));
    }

    private static long scalarFromMemory(long raw, Type type) {
        return type instanceof Type.IntType ? Bits.wrap(raw, type) : raw;
    }

    private static void check(Memory.Ref ref, int size) {
        if (ref.offset() < 0 || ref.offset() + size > ref.block().data().length) {
            throw new TrapException("access of " + size + " bytes at offset " + ref.offset() + " outside " + ref.block());
        }
    }

    static long asLong(Object value) {
        if (value instanceof Long l) {
            return l;
        }
        throw new UnsupportedException("a scalar was expected, got " + (value == null ? "nothing" : value.getClass().getSimpleName()));
    }

    static Memory.Ref ref(Object value) {
        if (value instanceof Memory.Ref r) {
            return r;
        }
        throw new UnsupportedException("a pointer or array was expected, got " + (value == null ? "nothing" : value.getClass().getSimpleName()));
    }
}
