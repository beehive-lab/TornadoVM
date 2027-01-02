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

import java.util.Map;
import java.util.function.Supplier;

import uk.ac.manchester.tornado.tc.ir.AddressSpace;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;

/**
 * The intrinsics the interpreter models: launch geometry, math (computed with {@code StrictMath}
 * in double and rounded to the result type: a reference, not the device's library), vector lanes,
 * constant tables, atomics on arrays, asynchronous copies, and barriers and shared arrays of a {@link WorkGroup}.
 */
final class Intrinsics {

    private Intrinsics() {
    }

    static Object execute(Interpreter interpreter, Inst inst, String name, Map<Value, Object> env, Interpreter.Thread thread) {
        var type = inst.type();
        switch (name) {
            case "tornado.thread_id.global":
                return Bits.wrap(thread.global()[dim(inst)], type);
            case "tornado.thread_id.local":
                return Bits.wrap(thread.local()[dim(inst)], type);
            case "tornado.group_id":
                return Bits.wrap(thread.group()[dim(inst)], type);
            case "tornado.group_size.local":
                return Bits.wrap(thread.localSize()[dim(inst)], type);
            case "tornado.global_size":
                return Bits.wrap(thread.globalSize()[dim(inst)], type);
            case "tornado.group_count": {
                int d = dim(inst);
                return Bits.wrap((thread.globalSize()[d] + thread.localSize()[d] - 1) / thread.localSize()[d], type);
            }
            case "tornado.barrier.local", "tornado.barrier.global":
                if (interpreter.group() != null) {
                    interpreter.group().barrier();
                } else if (!thread.singleThreadGroups()) {
                    throw new Interpreter.UnsupportedException(name + " in a work-group of more than one thread");
                }
                return null;
            case "tornado.sched_barrier":
                return null; // for the instruction scheduler only
            case "tornado.async_copy":
                asyncCopy(inst, env);
                return null;
            case "tornado.async_copy.commit", "tornado.async_copy.wait":
                return null; // the copy is complete when it starts
            case "tornado.local_array":
                return localArray(interpreter, inst, Interpreter.asLong(env.get(inst.operand(0))));
            case "tornado.local_array.length":
                return Bits.wrap(Interpreter.ref(env.get(inst.operand(0))).block().length(), type);
            case "tornado.printf":
                return null;
            case "tornado.vector.make": {
                var lanes = new long[inst.operandCount()];
                for (int i = 0; i < lanes.length; i++) {
                    lanes[i] = Interpreter.asLong(env.get(inst.operand(i)));
                }
                return lanes;
            }
            case "tornado.vector.lane": {
                var lanes = (long[]) env.get(inst.operand(0));
                return lanes[lane(lanes, inst.immediates().integer("lane").orElseThrow())];
            }
            case "tornado.vector.lane_at": {
                var lanes = (long[]) env.get(inst.operand(0));
                return lanes[lane(lanes, Interpreter.asLong(env.get(inst.operand(1))))];
            }
            case "tornado.vector.insert": {
                var lanes = ((long[]) env.get(inst.operand(0))).clone();
                lanes[lane(lanes, inst.immediates().integer("lane").orElseThrow())] = Interpreter.asLong(env.get(inst.operand(1)));
                return lanes;
            }
            case "tornado.vector.insert_at": {
                var lanes = ((long[]) env.get(inst.operand(0))).clone();
                lanes[lane(lanes, Interpreter.asLong(env.get(inst.operand(1))))] = Interpreter.asLong(env.get(inst.operand(2)));
                return lanes;
            }
            case "tc.table":
                return new Memory.Ref(interpreter.table(inst, () -> table(inst)), 0);
            default:
                if (name.startsWith("tornado.atomic.")) {
                    return atomic(inst, name.substring("tornado.atomic.".length()), env);
                }
                if (name.startsWith("math.")) {
                    return math(inst, name.substring(5), env);
                }
                throw new Interpreter.UnsupportedException("intrinsic " + name);
        }
    }

    /** A local array whose length is a value: shared by the work-group if it is in the shared space. */
    private static Memory.Ref localArray(Interpreter interpreter, Inst inst, long count) {
        var element = scalar(inst.immediates().requireString("elem"));
        boolean shared = inst.immediates().requireString("space").equals(AddressSpace.SHARED.text());
        if (count < 0) {
            throw new Interpreter.TrapException("a local array of " + count + " elements");
        }
        if (count > MAX_LOCAL_BYTES / Memory.size(element)) {
            throw new Interpreter.UnsupportedException("a local array of " + count + " elements");
        }
        Supplier<Memory.Block> make = () -> new Memory.Block("local_array", shared ? AddressSpace.SHARED : AddressSpace.PRIVATE, element, (int) count * Memory.size(element));
        return new Memory.Ref(shared && interpreter.group() != null ? interpreter.group().shared(inst, make) : make.get(), 0);
    }

    private static final int MAX_LOCAL_BYTES = 1 << 24;

    /** Copies {@code bytes} bytes from an element of a global array to a 4-byte slot of a shared one. */
    private static void asyncCopy(Inst inst, Map<Value, Object> env) {
        int bytes = Math.toIntExact(inst.immediates().requireInt("bytes"));
        var target = Interpreter.ref(env.get(inst.operand(0)));
        var source = Interpreter.ref(env.get(inst.operand(2)));
        long to = target.offset() + Interpreter.asLong(env.get(inst.operand(1))) * Integer.BYTES;
        long from = source.offset() + Interpreter.asLong(env.get(inst.operand(3))) * inst.immediates().requireInt("elem_bytes");
        if (to % bytes != 0 || from % bytes != 0) {
            throw new Interpreter.TrapException("an asynchronous copy to byte " + to + " from byte " + from + ", which are not multiples of " + bytes);
        }
        for (int i = 0; i < bytes; i += Integer.BYTES) {
            Interpreter.store(new Memory.Ref(target.block(), to + i), Type.I32, Interpreter.load(new Memory.Ref(source.block(), from + i), Type.I32));
        }
    }

    /**
     * An atomic operation on an element, given as (array, index) before ABI lowering or as its address. Only
     * one thread runs at a time, so a load and a store are enough. Returns the previous value.
     */
    private static Object atomic(Inst inst, String op, Map<Value, Object> env) {
        int values = op.equals("cas") ? 2 : 1;
        int first = inst.operandCount() - values;
        var ref = Interpreter.ref(env.get(inst.operand(0)));
        if (first == 2) {
            ref = Interpreter.element(ref, inst.operand(0).type(), Interpreter.asLong(env.get(inst.operand(1))));
        }
        var type = inst.operand(first).type();
        long previous = Interpreter.asLong(Interpreter.load(ref, type));
        long value = Interpreter.asLong(env.get(inst.operand(first)));
        long next = switch (op) {
            case "add" -> type instanceof Type.FloatType f ? Bits.floatBinary(Opcode.BinaryOp.FADD, previous, value, f) : Bits.wrap(previous + value, type);
            case "min" -> Math.min(previous, value);
            case "max" -> Math.max(previous, value);
            case "exchange" -> value;
            case "cas" -> previous == value ? Interpreter.asLong(env.get(inst.operand(first + 1))) : previous;
            default -> throw new Interpreter.UnsupportedException("tornado.atomic." + op);
        };
        Interpreter.store(ref, type, next);
        return previous;
    }

    private static int dim(Inst inst) {
        long d = inst.immediates().integer("dim").orElse(0L);
        if (d < 0 || d > 2) {
            throw new Interpreter.TrapException("dimension " + d);
        }
        return (int) d;
    }

    private static int lane(long[] lanes, long lane) {
        if (lane < 0 || lane >= lanes.length) {
            throw new Interpreter.TrapException("vector lane " + lane + " outside a vector of " + lanes.length + " lanes");
        }
        return (int) lane;
    }

    private static Memory.Block table(Inst inst) {
        var element = scalar(inst.immediates().requireString("elem"));
        int count = inst.immediates().requireInt("count");
        var block = new Memory.Block("tc.table", AddressSpace.PRIVATE, element, count * Memory.size(element));
        var values = inst.immediates().requireString("values").split(",");
        for (int i = 0; i < count && i < values.length; i++) {
            block.write((long) i * Memory.size(element), Memory.size(element), Long.parseLong(values[i].trim()));
        }
        // Read-only from here: a store into it traps.
        var constant = new Memory.Block("tc.table", AddressSpace.CONSTANT, element, block.data().length);
        System.arraycopy(block.data(), 0, constant.data(), 0, block.data().length);
        return constant;
    }

    private static Type scalar(String text) {
        return switch (text) {
            case "i8" -> Type.I8;
            case "i16" -> Type.I16;
            case "i32" -> Type.I32;
            case "i64" -> Type.I64;
            case "f16" -> Type.F16;
            case "bf16" -> Type.BF16;
            case "f32" -> Type.F32;
            case "f64" -> Type.F64;
            default -> throw new Interpreter.UnsupportedException("table of " + text);
        };
    }

    private static Object math(Inst inst, String function, Map<Value, Object> env) {
        var type = inst.type();
        int n = inst.operandCount();
        var args = new long[n];
        for (int i = 0; i < n; i++) {
            args[i] = Interpreter.asLong(env.get(inst.operand(i)));
        }
        if (type instanceof Type.IntType) {
            return switch (function) {
                case "abs" -> Bits.wrap(type.equals(Type.I64) ? Math.abs(args[0]) : Math.abs((int) args[0]), type);
                case "min" -> Math.min(args[0], args[1]);
                case "max" -> Math.max(args[0], args[1]);
                default -> throw new Interpreter.UnsupportedException("math." + function + " on " + type.text());
            };
        }
        if (!(type instanceof Type.FloatType f)) {
            throw new Interpreter.UnsupportedException("math." + function + " on " + type.text());
        }
        var x = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = Bits.toDouble(args[i], (Type.FloatType) inst.operand(i).type());
        }
        boolean single = f.kind() != Type.FloatType.Kind.F64;
        // abs, min and max follow Math's rules exactly (NaN, -0.0), in the operand's precision.
        double r = switch (function) {
            case "abs" -> {
                // A sign-bit clear: the bits, not the value (a NaN keeps its payload).
                yield Double.NaN;
            }
            case "min" -> single ? Math.min((float) x[0], (float) x[1]) : Math.min(x[0], x[1]);
            case "max" -> single ? Math.max((float) x[0], (float) x[1]) : Math.max(x[0], x[1]);
            case "sqrt" -> StrictMath.sqrt(x[0]);
            case "rsqrt" -> 1.0 / StrictMath.sqrt(x[0]);
            case "exp" -> StrictMath.exp(x[0]);
            case "log" -> StrictMath.log(x[0]);
            case "log10" -> StrictMath.log10(x[0]);
            case "sin" -> StrictMath.sin(x[0]);
            case "cos" -> StrictMath.cos(x[0]);
            case "tan" -> StrictMath.tan(x[0]);
            case "asin" -> StrictMath.asin(x[0]);
            case "acos" -> StrictMath.acos(x[0]);
            case "atan" -> StrictMath.atan(x[0]);
            case "atan2" -> StrictMath.atan2(x[0], x[1]);
            case "sinh" -> StrictMath.sinh(x[0]);
            case "cosh" -> StrictMath.cosh(x[0]);
            case "tanh" -> StrictMath.tanh(x[0]);
            case "sinpi" -> StrictMath.sin(Math.PI * x[0]);
            case "cospi" -> StrictMath.cos(Math.PI * x[0]);
            case "pow" -> StrictMath.pow(x[0], x[1]);
            case "floor" -> StrictMath.floor(x[0]);
            case "ceil" -> StrictMath.ceil(x[0]);
            case "rint" -> StrictMath.rint(x[0]);
            case "cbrt" -> StrictMath.cbrt(x[0]);
            case "hypot" -> StrictMath.hypot(x[0], x[1]);
            case "fma" -> single ? Math.fma((float) x[0], (float) x[1], (float) x[2]) : Math.fma(x[0], x[1], x[2]);
            default -> throw new Interpreter.UnsupportedException("math." + function);
        };
        if (function.equals("abs")) {
            return args[0] & ~Bits.signBit(f);
        }
        return Bits.fromDouble(r, f);
    }
}
