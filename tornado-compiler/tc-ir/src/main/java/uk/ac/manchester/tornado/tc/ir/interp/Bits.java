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

import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type;

/**
 * Scalar semantics of TC-SSA on raw bits, the same rules the constant folder applies: integers wrap
 * at their width, {@code div} and {@code rem} truncate and trap on zero, shift counts are masked to 31
 * (63 for {@code i64}), {@code i8} and {@code i16} compute as {@code int} and wrap, float arithmetic is
 * IEEE 754 in the operand's precision (f16 and bf16 widen to float and round back).
 */
public final class Bits {

    private Bits() {
    }

    /** {@code v} truncated to {@code type}'s width and sign-extended ({@code i1} is 0 or 1). */
    public static long wrap(long v, Type type) {
        if (!(type instanceof Type.IntType(var bits))) {
            return v;
        }
        return switch (bits) {
            case 1 -> v & 1;
            case 8 -> (byte) v;
            case 16 -> (short) v;
            case 32 -> (int) v;
            default -> v;
        };
    }

    /** The bits of an integer of {@code type}, zero-extended. */
    public static long widthMask(Type type) {
        return switch (type) {
            case Type.IntType(var bits) -> bits == 64 ? -1L : (1L << bits) - 1;
            case Type.FloatType f -> f.bits() == 64 ? -1L : (1L << f.bits()) - 1;
            default -> -1L;
        };
    }

    public static long signBit(Type.FloatType type) {
        return 1L << (type.bits() - 1);
    }

    /** The raw bits of {@code v} rounded to {@code type}. */
    public static long fromDouble(double v, Type.FloatType type) {
        return switch (type.kind()) {
            case F64 -> Double.doubleToRawLongBits(v);
            case F32 -> Float.floatToRawIntBits((float) v) & 0xffff_ffffL;
            case F16 -> Float.floatToFloat16((float) v) & 0xffffL;
            case BF16 -> bfloat16((float) v);
        };
    }

    public static long fromFloat(float v, Type.FloatType type) {
        return switch (type.kind()) {
            case F64 -> Double.doubleToRawLongBits(v);
            case F32 -> Float.floatToRawIntBits(v) & 0xffff_ffffL;
            case F16 -> Float.floatToFloat16(v) & 0xffffL;
            case BF16 -> bfloat16(v);
        };
    }

    /** The value of the raw bits {@code bits} of {@code type}. */
    public static double toDouble(long bits, Type.FloatType type) {
        return switch (type.kind()) {
            case F64 -> Double.longBitsToDouble(bits);
            default -> toFloat(bits, type);
        };
    }

    public static float toFloat(long bits, Type.FloatType type) {
        return switch (type.kind()) {
            case F64 -> (float) Double.longBitsToDouble(bits);
            case F32 -> Float.intBitsToFloat((int) bits);
            case F16 -> Float.float16ToFloat((short) bits);
            case BF16 -> Float.intBitsToFloat((int) (bits << 16));
        };
    }

    /** Float to bfloat16, round to nearest even; a NaN stays a (quiet) NaN. */
    private static long bfloat16(float v) {
        int bits = Float.floatToRawIntBits(v);
        if (Float.isNaN(v)) {
            return ((bits >>> 16) | 0x40) & 0xffffL;
        }
        bits += 0x7fff + ((bits >>> 16) & 1);
        return (bits >>> 16) & 0xffffL;
    }

    public static long intBinary(Opcode.BinaryOp op, long a, long b, Type type) {
        boolean wide = type instanceof Type.IntType(var bits) && bits == 64;
        int mask = wide ? 63 : 31;
        long result = switch (op) {
            case ADD -> a + b;
            case SUB -> a - b;
            case MUL -> a * b;
            case DIV, REM -> {
                if (b == 0) {
                    throw new Interpreter.TrapException("integer division by zero");
                }
                if (wide) {
                    yield op == Opcode.BinaryOp.DIV ? a / b : a % b;
                }
                int ia = (int) a;
                int ib = (int) b;
                yield op == Opcode.BinaryOp.DIV ? ia / ib : ia % ib;
            }
            case AND -> a & b;
            case OR -> a | b;
            case XOR -> a ^ b;
            case SHL -> wide ? a << (b & mask) : (int) a << (b & mask);
            case SHR -> wide ? a >> (b & mask) : (int) a >> (b & mask);
            case USHR -> wide ? a >>> (b & mask) : (int) a >>> (b & mask);
            default -> throw new IllegalStateException(op.text);
        };
        return wrap(result, type);
    }

    /** True when {@code a op b} overflows {@code type} as signed integers (what {@code nsw} promises never happens). */
    public static boolean signedOverflow(Opcode.BinaryOp op, long a, long b, Type type) {
        if (!(type instanceof Type.IntType(var bits)) || bits == 1) {
            return false;
        }
        try {
            long exact = switch (op) {
                case ADD -> Math.addExact(a, b);
                case SUB -> Math.subtractExact(a, b);
                case MUL -> Math.multiplyExact(a, b);
                default -> wrap(intBinary(op, a, b, type), type);
            };
            return exact != wrap(exact, type);
        } catch (ArithmeticException e) {
            return true;
        }
    }

    public static long floatBinary(Opcode.BinaryOp op, long a, long b, Type.FloatType type) {
        if (type.kind() == Type.FloatType.Kind.F64) {
            double x = Double.longBitsToDouble(a);
            double y = Double.longBitsToDouble(b);
            return Double.doubleToRawLongBits(switch (op) {
                case FADD -> x + y;
                case FSUB -> x - y;
                case FMUL -> x * y;
                case FDIV -> x / y;
                case FREM -> x % y;
                default -> throw new IllegalStateException(op.text);
            });
        }
        float x = toFloat(a, type);
        float y = toFloat(b, type);
        return fromFloat(switch (op) {
            case FADD -> x + y;
            case FSUB -> x - y;
            case FMUL -> x * y;
            case FDIV -> x / y;
            case FREM -> x % y;
            default -> throw new IllegalStateException(op.text);
        }, type);
    }

    public static boolean compare(Opcode.IntPredicate p, long a, long b, Type type) {
        long ua = a & widthMask(type);
        long ub = b & widthMask(type);
        return switch (p) {
            case EQ -> a == b;
            case NE -> a != b;
            case SLT -> a < b;
            case SLE -> a <= b;
            case SGT -> a > b;
            case SGE -> a >= b;
            case ULT -> Long.compareUnsigned(ua, ub) < 0;
            case ULE -> Long.compareUnsigned(ua, ub) <= 0;
            case UGT -> Long.compareUnsigned(ua, ub) > 0;
            case UGE -> Long.compareUnsigned(ua, ub) >= 0;
        };
    }

    /** Ordered predicates are false when an operand is NaN; unordered ones are true. */
    public static boolean compare(Opcode.FloatPredicate p, double a, double b) {
        boolean unordered = Double.isNaN(a) || Double.isNaN(b);
        return switch (p) {
            case OEQ -> !unordered && a == b;
            case ONE -> !unordered && a != b;
            case OLT -> !unordered && a < b;
            case OLE -> !unordered && a <= b;
            case OGT -> !unordered && a > b;
            case OGE -> !unordered && a >= b;
            case UEQ -> unordered || a == b;
            case UNE -> unordered || a != b;
            case ULT -> unordered || a < b;
            case ULE -> unordered || a <= b;
            case UGT -> unordered || a > b;
            case UGE -> unordered || a >= b;
            case ORD -> !unordered;
            case UNO -> unordered;
        };
    }

    public static long convert(Opcode.ConvertOp op, long v, Type from, Type to) {
        return switch (op) {
            case SEXT, TRUNC -> wrap(v, to);
            case ZEXT -> wrap(v & widthMask(from), to);
            case F2I_SAT -> {
                double d = toDouble(v, (Type.FloatType) from);
                if (to.equals(Type.I32)) {
                    yield (int) d;
                }
                if (to.equals(Type.I64)) {
                    yield (long) d;
                }
                throw new Interpreter.UnsupportedException("f2i.sat to " + to.text());
            }
            case I2F -> {
                var f = (Type.FloatType) to;
                yield f.kind() == Type.FloatType.Kind.F64 ? Double.doubleToRawLongBits((double) v) : fromFloat((float) v, f);
            }
            case FEXT, FTRUNC -> {
                var f = (Type.FloatType) from;
                var t = (Type.FloatType) to;
                if (f.kind() == Type.FloatType.Kind.F64) {
                    yield fromDouble(Double.longBitsToDouble(v), t);
                }
                float x = toFloat(v, f);
                yield t.kind() == Type.FloatType.Kind.F64 ? Double.doubleToRawLongBits(x) : fromFloat(x, t);
            }
            case BITCAST -> throw new IllegalStateException("bitcast is not a lane conversion");
        };
    }

    /** Reinterprets the bytes of {@code value} ({@code from}) as {@code to}: scalars and vectors of the same size. */
    public static Object bitcast(Object value, Type from, Type to) {
        int size = Memory.size(from);
        if (size != Memory.size(to)) {
            throw new Interpreter.UnsupportedException("bitcast between sizes " + from.text() + " -> " + to.text());
        }
        var scratch = new Memory.Block("bitcast", uk.ac.manchester.tornado.tc.ir.AddressSpace.PRIVATE, Type.I8, size);
        var ref = new Memory.Ref(scratch, 0);
        if (from instanceof Type.IntType) {
            Interpreter.store(ref, from, value instanceof Long l ? l & widthMask(from) : value);
        } else {
            Interpreter.store(ref, from, value);
        }
        return Interpreter.load(ref, to);
    }
}
