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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.Opcode.BinaryOp;
import uk.ac.manchester.tornado.tc.ir.Opcode.ConvertOp;
import uk.ac.manchester.tornado.tc.ir.Opcode.FloatPredicate;
import uk.ac.manchester.tornado.tc.ir.Type;

/** The interpreter's scalar operations agree with Java's on edge values and random ones. */
public class BitsTest {

    private static final int[] INTS = { 0, 1, -1, 2, -2, 31, 32, 33, 63, 64, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE - 1, Integer.MIN_VALUE + 1, 0x5555_5555, 0xAAAA_AAAA };
    private static final long[] LONGS = { 0, 1, -1, 63, 64, 65, Long.MAX_VALUE, Long.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, 0x5555_5555_5555_5555L };
    private static final float[] FLOATS = { 0f, -0f, 1f, -1f, 0.1f, Float.MIN_VALUE, -Float.MIN_VALUE, Float.MIN_NORMAL, Float.MAX_VALUE, -Float.MAX_VALUE, Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY, Float.NaN, 16777216f, 2.5f, -2.5f, 1e10f, -1e10f, 3e9f };

    @Test
    public void intArithmeticIsJavas() {
        var random = new Random(42);
        for (int round = 0; round < 2000; round++) {
            int a = round < INTS.length * INTS.length ? INTS[round % INTS.length] : random.nextInt();
            int b = round < INTS.length * INTS.length ? INTS[round / INTS.length % INTS.length] : random.nextInt();
            assertEquals(a + b, Bits.intBinary(BinaryOp.ADD, a, b, Type.I32));
            assertEquals(a - b, Bits.intBinary(BinaryOp.SUB, a, b, Type.I32));
            assertEquals(a * b, Bits.intBinary(BinaryOp.MUL, a, b, Type.I32));
            assertEquals(a << b, Bits.intBinary(BinaryOp.SHL, a, b, Type.I32));
            assertEquals(a >> b, Bits.intBinary(BinaryOp.SHR, a, b, Type.I32));
            assertEquals(a >>> b, Bits.intBinary(BinaryOp.USHR, a, b, Type.I32));
            if (b != 0) {
                assertEquals(a / b, Bits.intBinary(BinaryOp.DIV, a, b, Type.I32), a + " / " + b);
                assertEquals(a % b, Bits.intBinary(BinaryOp.REM, a, b, Type.I32), a + " % " + b);
            }
            assertEquals((byte) ((byte) a + (byte) b), Bits.intBinary(BinaryOp.ADD, (byte) a, (byte) b, Type.I8));
            assertEquals((short) ((short) a * (short) b), Bits.intBinary(BinaryOp.MUL, (short) a, (short) b, Type.I16));
        }
    }

    @Test
    public void longArithmeticIsJavas() {
        for (long a : LONGS) {
            for (long b : LONGS) {
                assertEquals(a + b, Bits.intBinary(BinaryOp.ADD, a, b, Type.I64));
                assertEquals(a * b, Bits.intBinary(BinaryOp.MUL, a, b, Type.I64));
                assertEquals(a << b, Bits.intBinary(BinaryOp.SHL, a, b, Type.I64));
                assertEquals(a >>> b, Bits.intBinary(BinaryOp.USHR, a, b, Type.I64));
                if (b != 0) {
                    assertEquals(a / b, Bits.intBinary(BinaryOp.DIV, a, b, Type.I64));
                    assertEquals(a % b, Bits.intBinary(BinaryOp.REM, a, b, Type.I64));
                }
            }
        }
        assertThrows(Interpreter.TrapException.class, () -> Bits.intBinary(BinaryOp.DIV, 1, 0, Type.I64));
    }

    @Test
    public void floatArithmeticIsJavas() {
        for (float a : FLOATS) {
            for (float b : FLOATS) {
                long x = Bits.fromFloat(a, Type.F32);
                long y = Bits.fromFloat(b, Type.F32);
                same(a + b, Bits.floatBinary(BinaryOp.FADD, x, y, Type.F32));
                same(a - b, Bits.floatBinary(BinaryOp.FSUB, x, y, Type.F32));
                same(a * b, Bits.floatBinary(BinaryOp.FMUL, x, y, Type.F32));
                same(a / b, Bits.floatBinary(BinaryOp.FDIV, x, y, Type.F32));
                same(a % b, Bits.floatBinary(BinaryOp.FREM, x, y, Type.F32));
                assertEquals(a < b, Bits.compare(FloatPredicate.OLT, a, b));
                assertEquals(!(a >= b), Bits.compare(FloatPredicate.ULT, a, b));
                assertEquals(a != b, Bits.compare(FloatPredicate.UNE, a, b));
            }
        }
    }

    @Test
    public void conversionsAreJavas() {
        for (float a : FLOATS) {
            long x = Bits.fromFloat(a, Type.F32);
            assertEquals((int) a, Bits.convert(ConvertOp.F2I_SAT, x, Type.F32, Type.I32), "(int) " + a);
            assertEquals((long) a, Bits.convert(ConvertOp.F2I_SAT, x, Type.F32, Type.I64), "(long) " + a);
            assertEquals(Double.doubleToRawLongBits(a), Bits.convert(ConvertOp.FEXT, x, Type.F32, Type.F64), "(double) " + a);
            assertEquals(Float.floatToFloat16(a) & 0xffffL, Bits.convert(ConvertOp.FTRUNC, x, Type.F32, Type.F16), "half " + a);
        }
        for (long v : LONGS) {
            assertEquals(Float.floatToRawIntBits((float) v) & 0xffff_ffffL, Bits.convert(ConvertOp.I2F, v, Type.I64, Type.F32), "(float) " + v);
            assertEquals((int) v, Bits.convert(ConvertOp.TRUNC, v, Type.I64, Type.I32));
            assertEquals(v & 0xffff_ffffL, Bits.convert(ConvertOp.ZEXT, (int) v, Type.I32, Type.I64));
        }
    }

    /** A NaN keeps its payload through bitcasts; signalling NaNs included. */
    @Test
    public void bitcastsKeepNaNPayloads() {
        for (int bits : new int[] { 0x7f800001, 0x7fc00000, 0xffc00001, 0x7fbfffff }) {
            var f = Bits.bitcast((long) bits, Type.I32, Type.F32);
            assertEquals(bits & 0xffff_ffffL, f);
            assertEquals((long) bits, Bits.bitcast(f, Type.F32, Type.I32));
        }
        var lanes = (long[]) Bits.bitcast(0x3c00_4000L, Type.I32, new Type.VectorType(Type.F16, 2));
        assertEquals(0x4000L, lanes[0]);
        assertEquals(0x3c00L, lanes[1]);
    }

    @Test
    public void nswOverflowIsDetected() {
        assertTrue(Bits.signedOverflow(BinaryOp.ADD, Integer.MAX_VALUE, 1, Type.I32));
        assertTrue(!Bits.signedOverflow(BinaryOp.ADD, Integer.MAX_VALUE, 0, Type.I32));
        assertTrue(Bits.signedOverflow(BinaryOp.MUL, Long.MAX_VALUE, 2, Type.I64));
        assertTrue(Bits.signedOverflow(BinaryOp.SUB, Byte.MIN_VALUE, 1, Type.I8));
    }

    private static void same(float expected, long actual) {
        long e = Float.floatToRawIntBits(expected) & 0xffff_ffffL;
        assertTrue(Values.sameFloat(e, actual, Type.F32), "expected " + expected + " got " + Values.formatFloat(actual, Type.F32));
    }
}
