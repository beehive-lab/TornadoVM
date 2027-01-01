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
package uk.ac.manchester.tornado.tc.opt;

import static uk.ac.manchester.tornado.tc.ir.analysis.Constants.integer;
import static uk.ac.manchester.tornado.tc.ir.analysis.Constants.isInteger;

import java.util.Optional;

import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IrBuilder;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Opcode.BinaryOp;
import uk.ac.manchester.tornado.tc.ir.Opcode.ConvertOp;
import uk.ac.manchester.tornado.tc.ir.Opcode.IntPredicate;
import uk.ac.manchester.tornado.tc.ir.Opcode.UnaryOp;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;

/**
 * Identities of Java's integer arithmetic that involve more than one instruction, for {@link Canonicalizer}. All
 * of them hold for every input: addition, multiplication and the bit operations are arithmetic modulo a power
 * of two, so constants combine even when the result wraps. A divisor of zero is the only exception, where the result is
 * undefined in TC-SSA (Java throws). A rule never adds an instruction: one that would leave the inner
 * instruction alive, because it has other users, does not apply.
 */
final class IntegerIdentities {

    private IntegerIdentities() {
    }

    /** A value equal to {@code inst}, computed by fewer or cheaper instructions, if a rule applies. */
    static Optional<Value> simplify(Inst inst) {
        return switch (inst.opcode()) {
            case Opcode.Binary(var op) when !op.isFloat && inst.type() instanceof Type.IntType -> binary(inst, op, inst.operand(0), inst.operand(1));
            case Opcode.Convert(var op) -> convert(inst, op, inst.operand(0));
            case Opcode.ICmp(var predicate) -> compare(inst, predicate, inst.operand(0), inst.operand(1));
            default -> Optional.empty();
        };
    }

    private static Optional<Value> binary(Inst inst, BinaryOp op, Value a, Value b) {
        if (commutes(op) && integer(a).isPresent() && integer(b).isEmpty()) {
            return binary(inst, op, b, a);
        }
        if (a == b) {
            switch (op) {
                case SUB, XOR -> {
                    return zero(inst);
                }
                case AND, OR -> {
                    return Optional.of(a);
                }
                default -> {
                }
            }
        }
        if (isInteger(b, 0) && (op == BinaryOp.MUL || op == BinaryOp.AND) || (isInteger(b, 1) || isInteger(b, -1)) && op == BinaryOp.REM) {
            return zero(inst);
        }
        if (isInteger(b, 1) && op == BinaryOp.DIV || isInteger(b, -1) && op == BinaryOp.OR && !inst.type().equals(Type.I1)) {
            return Optional.of(op == BinaryOp.DIV ? a : b);
        }
        return integer(b).isPresent() ? withConstant(inst, op, a, integer(b).getAsLong()) : withoutConstant(inst, op, a, b);
    }

    /** {@code a op c}, where {@code a} may itself be an operation with a constant. */
    private static Optional<Value> withConstant(Inst inst, BinaryOp op, Value a, long c) {
        var type = inst.type();
        int width = ((Type.IntType) type).bits();
        // The low bits of an extended value are the value itself.
        if (op == BinaryOp.AND && extension(a) != null && c == mask(extension(a).type())) {
            return Optional.of(build(inst).convert(ConvertOp.ZEXT, extension(a), type));
        }
        if (op == BinaryOp.USHR && isConvert(a, ConvertOp.ZEXT) && (c & width - 1) >= bits(((Inst) a).operand(0))) {
            return zero(inst);
        }
        if (!(a instanceof Inst inner) || !(inner.opcode() instanceof Opcode.Binary(var first)) || inner.users().size() != 1) {
            return Optional.empty();
        }
        boolean constantLeft = commutes(first) && integer(inner.operand(0)).isPresent();
        var x = inner.operand(constantLeft ? 1 : 0);
        var other = integer(inner.operand(constantLeft ? 0 : 1));
        if (other.isEmpty()) {
            return Optional.empty();
        }
        long d = other.getAsLong();
        boolean additive = op == BinaryOp.ADD || op == BinaryOp.SUB;
        if (additive && (first == BinaryOp.ADD || first == BinaryOp.SUB)) {
            // x + MIN is how the JDK turns a signed comparison into an unsigned one; Canonicalizer looks for it.
            if (c == Canonicalizer.wrap(1L << width - 1, type)) {
                return Optional.empty();
            }
            boolean subtract = op == BinaryOp.SUB && first == BinaryOp.SUB;
            long sum = subtract ? d + c : (first == BinaryOp.SUB ? -d : d) + (op == BinaryOp.SUB ? -c : c);
            return combined(inst, subtract ? BinaryOp.SUB : BinaryOp.ADD, x, sum);
        }
        if (op != first) {
            return Optional.empty();
        }
        return switch (op) {
            case MUL -> combined(inst, op, x, c * d);
            case AND -> combined(inst, op, x, c & d);
            case OR -> combined(inst, op, x, c | d);
            case XOR -> combined(inst, op, x, c ^ d);
            case SHL, SHR, USHR -> {
                if (width < 32) {
                    yield Optional.empty(); // the count is masked as for an int, and the value is widened first
                }
                long count = (c & width - 1) + (d & width - 1);
                yield count < width ? combined(inst, op, x, count) : op == BinaryOp.SHR ? combined(inst, op, x, width - 1) : zero(inst);
            }
            // Truncating twice is truncating once, for positive divisors whose product fits the type.
            case DIV -> c > 0 && d > 0 && c <= (mask(type) >>> 1) / d ? combined(inst, op, x, c * d) : Optional.empty();
            default -> Optional.empty();
        };
    }

    private static Optional<Value> withoutConstant(Inst inst, BinaryOp op, Value a, Value b) {
        if (op == BinaryOp.SUB && negated(b) != null) {
            return Optional.of(build(inst).binary(BinaryOp.ADD, a, negated(b)));
        }
        if (op == BinaryOp.ADD && (negated(a) != null || negated(b) != null)) {
            return Optional.of(negated(b) != null ? build(inst).binary(BinaryOp.SUB, a, negated(b)) : build(inst).binary(BinaryOp.SUB, b, negated(a)));
        }
        // x / y * y + x % y is x, by the definition of the remainder (JLS 15.17.3).
        if (op == BinaryOp.ADD) {
            for (var pair : new Value[][] { { a, b }, { b, a } }) {
                var division = roundedDown(pair[0], false);
                if (division != null && isBinary(pair[1], BinaryOp.REM) && ((Inst) pair[1]).operand(0) == division.operand(0) && ((Inst) pair[1]).operand(1) == division.operand(1)) {
                    return Optional.of(division.operand(0));
                }
            }
        }
        // x - x / y * y is x % y.
        if (op == BinaryOp.SUB) {
            var division = roundedDown(b, true);
            if (division != null && division.operand(0) == a) {
                return Optional.of(build(inst).binary(BinaryOp.REM, a, division.operand(1)));
            }
        }
        return Optional.empty();
    }

    private static Optional<Value> convert(Inst inst, ConvertOp op, Value v) {
        if (!(v instanceof Inst inner) || !(inner.opcode() instanceof Opcode.Convert(var first))) {
            return Optional.empty();
        }
        var x = inner.operand(0);
        var type = inst.type();
        boolean extended = first == ConvertOp.SEXT || first == ConvertOp.ZEXT;
        return switch (op) {
            case TRUNC -> first == ConvertOp.TRUNC || extended && bits(x) > bits(inst) ? Optional.of(build(inst).convert(ConvertOp.TRUNC, x, type))
                    : extended && bits(x) < bits(inst) ? Optional.of(build(inst).convert(first, x, type)) : Optional.empty();
            // Once a value is zero-extended its sign is clear, so the outer extension adds zeros either way.
            case SEXT -> extended && bits(x) < bits(inner) ? Optional.of(build(inst).convert(first, x, type)) : Optional.empty();
            case ZEXT -> first == ConvertOp.ZEXT ? Optional.of(build(inst).convert(first, x, type)) : Optional.empty();
            case I2F -> first == ConvertOp.SEXT && x.type().equals(Type.I32) ? Optional.of(build(inst).convert(op, x, type)) : Optional.empty();
            // Every int is a double, so the round trip changes nothing.
            case F2I_SAT -> first == ConvertOp.I2F && x.type().equals(Type.I32) && inner.type().equals(Type.F64) && type.equals(Type.I32) ? Optional.of(x) : Optional.empty();
            default -> Optional.empty();
        };
    }

    private static Optional<Value> compare(Inst inst, IntPredicate predicate, Value a, Value b) {
        // Sign extension keeps the signed and the unsigned order.
        if (isConvert(a, ConvertOp.SEXT) && !((Inst) a).operand(0).type().equals(Type.I1)) {
            var x = ((Inst) a).operand(0);
            if (isConvert(b, ConvertOp.SEXT) && ((Inst) b).operand(0).type().equals(x.type())) {
                return Optional.of(build(inst).icmp(predicate, x, ((Inst) b).operand(0)));
            }
            var c = integer(b);
            if (c.isPresent() && Canonicalizer.wrap(c.getAsLong(), x.type()) == c.getAsLong()) {
                var builder = build(inst);
                return Optional.of(builder.icmp(predicate, x, builder.constInt(x.type(), c.getAsLong())));
            }
        }
        // x / y * y == x asks whether y divides x.
        if (predicate == IntPredicate.EQ || predicate == IntPredicate.NE) {
            for (var pair : new Value[][] { { a, b }, { b, a } }) {
                var division = roundedDown(pair[0], true);
                if (division != null && division.operand(0) == pair[1]) {
                    var builder = build(inst);
                    var remainder = builder.binary(BinaryOp.REM, division.operand(0), division.operand(1));
                    return Optional.of(builder.icmp(predicate, remainder, builder.constInt(remainder.type(), 0)));
                }
            }
        }
        return Optional.empty();
    }

    /** The division {@code x / y} when {@code v} is {@code x / y * y}; with {@code alone}, only if nothing else uses the two. */
    private static Inst roundedDown(Value v, boolean alone) {
        if (!isBinary(v, BinaryOp.MUL) || alone && ((Inst) v).users().size() != 1) {
            return null;
        }
        var product = (Inst) v;
        for (int i = 0; i < 2; i++) {
            if (isBinary(product.operand(i), BinaryOp.DIV)) {
                var division = (Inst) product.operand(i);
                if (sameValue(division.operand(1), product.operand(1 - i)) && !(alone && division.users().size() != 1)) {
                    return division;
                }
            }
        }
        return null;
    }

    private static boolean sameValue(Value a, Value b) {
        return a == b || integer(a).isPresent() && integer(b).isPresent() && integer(a).getAsLong() == integer(b).getAsLong();
    }

    private static Optional<Value> combined(Inst inst, BinaryOp op, Value x, long c) {
        var builder = build(inst);
        return Optional.of(builder.binary(op, x, builder.constInt(inst.type(), Canonicalizer.wrap(c, inst.type()))));
    }

    private static Optional<Value> zero(Inst inst) {
        return Optional.of(build(inst).constInt(inst.type(), 0));
    }

    private static IrBuilder build(Inst inst) {
        return IrBuilder.insertingBefore(inst);
    }

    private static boolean commutes(BinaryOp op) {
        return switch (op) {
            case ADD, MUL, AND, OR, XOR -> true;
            default -> false;
        };
    }

    private static boolean isBinary(Value v, BinaryOp op) {
        return v instanceof Inst i && i.opcode() instanceof Opcode.Binary(var o) && o == op;
    }

    private static boolean isConvert(Value v, ConvertOp op) {
        return v instanceof Inst i && i.opcode() instanceof Opcode.Convert(var o) && o == op;
    }

    /** The value that {@code v} extends, or null. */
    private static Value extension(Value v) {
        return isConvert(v, ConvertOp.SEXT) || isConvert(v, ConvertOp.ZEXT) ? ((Inst) v).operand(0) : null;
    }

    private static Value negated(Value v) {
        return v instanceof Inst i && i.opcode() instanceof Opcode.Unary(var op) && op == UnaryOp.NEG ? i.operand(0) : null;
    }

    private static int bits(Value v) {
        return ((Type.IntType) v.type()).bits();
    }

    private static long mask(Type type) {
        int bits = ((Type.IntType) type).bits();
        return bits == 64 ? -1L : (1L << bits) - 1;
    }
}
