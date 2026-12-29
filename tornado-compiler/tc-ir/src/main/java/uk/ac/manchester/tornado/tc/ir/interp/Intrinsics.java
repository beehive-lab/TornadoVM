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

import uk.ac.manchester.tornado.tc.ir.AddressSpace;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;

/**
 * The intrinsics the interpreter models: launch geometry, math (computed with {@code StrictMath}
 * in double and rounded to the result type: a reference, not the device's library), vector lanes,
 * constant tables, and barriers and fences in one-thread work-groups (where they do nothing).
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
            case "tornado.barrier.local", "tornado.barrier.global", "tornado.sched_barrier":
                if (!thread.singleThreadGroups()) {
                    throw new Interpreter.UnsupportedException(name + " in a work-group of more than one thread");
                }
                return null;
            case "tornado.printf":
                return null;
            case "tornado.vector.make": {
                var lanes = new long[inst.operandCount()];
                for (int i = 0; i < lanes.length; i++) {
                    lanes[i] = Interpreter.asLong(env.get(inst.operand(i)));
                }
                return lanes;
            }
            case "tornado.vector.lane":
                return ((long[]) env.get(inst.operand(0)))[lane(inst, (int) inst.immediates().integer("lane").orElseThrow().longValue())];
            case "tornado.vector.lane_at":
                return ((long[]) env.get(inst.operand(0)))[lane(inst, (int) Interpreter.asLong(env.get(inst.operand(1))))];
            case "tornado.vector.insert": {
                var lanes = ((long[]) env.get(inst.operand(0))).clone();
                lanes[lane(inst, (int) inst.immediates().integer("lane").orElseThrow().longValue())] = Interpreter.asLong(env.get(inst.operand(1)));
                return lanes;
            }
            case "tornado.vector.insert_at": {
                var lanes = ((long[]) env.get(inst.operand(0))).clone();
                lanes[lane(inst, (int) Interpreter.asLong(env.get(inst.operand(2))))] = Interpreter.asLong(env.get(inst.operand(1)));
                return lanes;
            }
            case "tc.table":
                return new Memory.Ref(interpreter.table(inst, () -> table(inst)), 0);
            default:
                if (name.startsWith("math.")) {
                    return math(inst, name.substring(5), env);
                }
                throw new Interpreter.UnsupportedException("intrinsic " + name);
        }
    }

    private static int dim(Inst inst) {
        long d = inst.immediates().integer("dim").orElse(0L);
        if (d < 0 || d > 2) {
            throw new Interpreter.TrapException("dimension " + d);
        }
        return (int) d;
    }

    private static int lane(Inst inst, int lane) {
        if (lane < 0 || lane >= 16) {
            throw new Interpreter.TrapException("vector lane " + lane + " out of range");
        }
        return lane;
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
                case "ctz32" -> Integer.numberOfTrailingZeros((int) args[0]);
                case "ctz64" -> Long.numberOfTrailingZeros(args[0]);
                case "clz32" -> Integer.numberOfLeadingZeros((int) args[0]);
                case "clz64" -> Long.numberOfLeadingZeros(args[0]);
                case "popcount32" -> Integer.bitCount((int) args[0]);
                case "popcount64" -> Long.bitCount(args[0]);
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
