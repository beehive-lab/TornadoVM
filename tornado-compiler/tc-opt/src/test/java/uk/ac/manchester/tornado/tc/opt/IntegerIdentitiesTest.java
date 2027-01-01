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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IrParser;
import uk.ac.manchester.tornado.tc.ir.IrPrinter;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Verifier;
import uk.ac.manchester.tornado.tc.ir.interp.Bits;
import uk.ac.manchester.tornado.tc.ir.interp.Interpreter;

/**
 * Each identity of {@link IntegerIdentities} applies, and gives what the interpreter computes without it, for
 * extreme values too; random code gives the same results before and after, and does not grow.
 */
public class IntegerIdentitiesTest {

    private static final int FUNCTIONS = 4000;
    private static final int INPUTS = 60;
    private static final long[] EDGES = { 0, 1, -1, 2, -2, 7, 8, 13, 31, 32, 33, 63, 64, 127, 128, -128, 255, 32767, 32768, -32768, 65535, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE + 1L,
            0xFFFF_FFFFL, Long.MAX_VALUE, Long.MIN_VALUE };

    /** The body of a function of {@code %x: i32, %y: i32, %w: i64} that returns {@code %r}, and how many operations may be left. */
    private record Case(int left, String body) {
    }

    private static final List<Case> CASES = List.of(
            new Case(0, "%r = sub %x, %x : i32"), new Case(0, "%r = xor %x, %x : i32"), new Case(0, "%r = and %x, %x : i32"), new Case(0, "%r = or %x, %x : i32"),
            new Case(0, "%c = const 0 : i32; %r = mul %c, %x : i32"), new Case(0, "%c = const 0 : i32; %r = and %x, %c : i32"), new Case(0, "%c = const -1 : i32; %r = or %c, %x : i32"),
            new Case(0, "%c = const 1 : i32; %r = div %x, %c : i32"), new Case(0, "%c = const 1 : i32; %r = rem %x, %c : i32"), new Case(0, "%c = const -1 : i64; %r = rem %w, %c : i64"),
            new Case(1, "%c = const 7 : i32; %d = const 2147483647 : i32; %a = add %x, %c : i32; %r = add %a, %d : i32"),
            new Case(1, "%c = const 7 : i32; %a = sub %x, %c : i32; %r = add %a, %c : i32; %s = add %x, %r : i32"),
            new Case(1, "%c = const 9 : i64; %a = sub %w, %c : i64; %r = sub %a, %c : i64"), new Case(1, "%c = const 9 : i32; %d = const 4 : i32; %a = add %c, %x : i32; %r = sub %a, %d : i32"),
            new Case(1, "%c = const 65537 : i32; %a = mul %x, %c : i32; %r = mul %c, %a : i32"), new Case(1, "%c = const 12 : i32; %d = const 10 : i32; %a = and %x, %c : i32; %r = and %a, %d : i32"),
            new Case(1, "%c = const 12 : i32; %d = const 10 : i32; %a = or %x, %c : i32; %r = or %a, %d : i32"), new Case(0, "%c = const 12 : i32; %a = xor %x, %c : i32; %r = xor %a, %c : i32"),
            new Case(1, "%c = const 12 : i32; %d = const 10 : i32; %a = shl %x, %c : i32; %r = shl %a, %d : i32"), new Case(0, "%c = const 20 : i32; %a = ushr %x, %c : i32; %r = ushr %a, %c : i32"),
            new Case(1, "%c = const 20 : i32; %a = shr %x, %c : i32; %r = shr %a, %c : i32"), new Case(1, "%c = const 40 : i64; %d = const 9 : i64; %a = shr %w, %c : i64; %r = shr %a, %d : i64"),
            new Case(1, "%c = const 32 : i32; %d = const 2 : i32; %a = div %x, %c : i32; %r = div %a, %d : i32"),
            new Case(1, "%n = neg %y : i32; %r = sub %x, %n : i32"), new Case(1, "%n = neg %y : i32; %r = add %x, %n : i32"), new Case(1, "%n = neg %x : i32; %r = add %n, %y : i32"),
            new Case(0, "%q = div %x, %y : i32; %m = mul %q, %y : i32; %k = rem %x, %y : i32; %r = add %m, %k : i32"),
            new Case(0, "%c = const 8 : i32; %q = div %x, %c : i32; %m = mul %c, %q : i32; %k = rem %x, %c : i32; %r = add %k, %m : i32"),
            new Case(1, "%q = div %x, %y : i32; %m = mul %y, %q : i32; %r = sub %x, %m : i32"),
            new Case(2, "%c = const 13 : i32; %q = div %x, %c : i32; %m = mul %q, %c : i32; %r = icmp.eq %m, %x : i1"), new Case(2, "%q = div %x, %y : i32; %m = mul %q, %y : i32; %r = icmp.ne %x, %m : i1"),
            new Case(1, "%c = const 4294967295 : i64; %s = sext %x : i64; %r = and %s, %c : i64"), new Case(2, "%c = const 65535 : i32; %h = trunc %x : i16; %s = zext %h : i32; %r = and %s, %c : i32"),
            new Case(0, "%c = const 32 : i64; %s = zext %x : i64; %r = ushr %s, %c : i64"), new Case(1, "%a = trunc %w : i32; %r = trunc %a : i8"), new Case(1, "%s = sext %x : i64; %r = trunc %s : i16"),
            new Case(2, "%h = trunc %x : i16; %s = sext %h : i32; %r = sext %s : i64"), new Case(2, "%h = trunc %x : i16; %s = zext %h : i32; %r = sext %s : i64"),
            new Case(2, "%h = trunc %x : i8; %s = zext %h : i64; %r = trunc %s : i32"), new Case(1, "%s = sext %x : i64; %r = i2f %s : f32"), new Case(0, "%d = i2f %x : f64; %r = f2i.sat %d : i32"),
            new Case(1, "%a = sext %x : i64; %b = sext %y : i64; %r = icmp.sge %a, %b : i1"), new Case(1, "%a = sext %x : i64; %b = sext %y : i64; %r = icmp.ult %a, %b : i1"),
            new Case(1, "%c = const -5 : i64; %a = sext %x : i64; %r = icmp.ugt %a, %c : i1"));

    /** Bodies that look like one of the identities, and must keep their operations. */
    private static final List<Case> KEPT = List.of(
            new Case(2, "%c = const 2147483648 : i64; %a = sext %x : i64; %r = icmp.slt %a, %c : i1"), new Case(2, "%c = const 65536 : i32; %a = div %x, %c : i32; %r = div %a, %c : i32"),
            new Case(2, "%c = const -3 : i32; %a = div %x, %c : i32; %r = div %a, %c : i32"), new Case(2, "%f = i2f %x : f32; %r = f2i.sat %f : i32"),
            new Case(3, "%q = div %x, %y : i32; %m = mul %q, %x : i32; %r = sub %x, %m : i32"), new Case(2, "%c = const 65535 : i64; %s = sext %x : i64; %r = and %s, %c : i64"),
            new Case(2, "%c = const 5 : i32; %d = const 3 : i32; %a = shl %x, %c : i32; %r = ushr %a, %d : i32"),
            new Case(3, "%h = trunc %x : i16; %s = sext %h : i32; %r = zext %s : i64"), new Case(2, "%s = zext %x : i64; %r = i2f %s : f32"),
            new Case(2, "%c = const 31 : i64; %s = zext %x : i64; %r = ushr %s, %c : i64"),
            new Case(4, "%c = const 3 : i32; %q = div %x, %y : i32; %m = mul %q, %y : i32; %k = rem %x, %c : i32; %r = add %m, %k : i32"));

    @Test
    public void testEachIdentity() {
        for (var c : CASES) {
            var after = compare(function(c.body()), new Random(1), 2000);
            assertTrue(operations(after) <= c.left(), () -> c.body() + "\nbecame\n" + IrPrinter.print(after));
        }
        for (var c : KEPT) {
            var after = compare(function(c.body()), new Random(1), 2000);
            assertEquals(c.left(), operations(after), () -> c.body() + "\nbecame\n" + IrPrinter.print(after));
        }
    }

    @Test
    public void testRandomCode() {
        int smaller = 0;
        for (int seed = 0; seed < FUNCTIONS; seed++) {
            var random = new Random(seed);
            var text = random(random);
            var before = IrParser.parseModule(text).functions().get(0);
            new DeadCodeElimination().run(before);
            var after = compare(text, random, INPUTS);
            assertTrue(operations(after) <= operations(before), () -> text + "\nbecame\n" + IrPrinter.print(after));
            smaller += operations(after) < operations(before) ? 1 : 0;
        }
        assertTrue(smaller > FUNCTIONS / 4, "functions that became smaller: " + smaller);
    }

    private static Function compare(String text, Random random, int inputs) {
        var before = IrParser.parseModule(text).functions().get(0);
        assertEquals(List.of(), Verifier.verify(before, Verifier.Stage.PRE_ABI), text);
        var after = before.copy();
        new Canonicalizer().run(after);
        new DeadCodeElimination().run(after);
        assertEquals(List.of(), Verifier.verify(after, Verifier.Stage.PRE_ABI), () -> text + "\nbecame\n" + IrPrinter.print(after));
        var thread = Interpreter.Thread.of(new long[] { 0, 0, 0 }, new long[] { 1, 1, 1 }, new long[] { 1, 1, 1 });
        for (int input = 0; input < inputs; input++) {
            var args = new ArrayList<Object>(List.of(Bits.wrap(value(random), Type.I32), Bits.wrap(value(random), Type.I32), value(random)));
            if (new Interpreter().run(before, new ArrayList<>(args), thread, 1000) instanceof Interpreter.Outcome.Returned expected) {
                assertEquals(expected, new Interpreter().run(after, new ArrayList<>(args), thread, 1000), () -> "for " + args + "\n" + text + "\nbecame\n" + IrPrinter.print(after));
            }
        }
        return after;
    }

    private static String function(String body) {
        var last = body.substring(body.lastIndexOf("%r = "));
        var type = last.split(";")[0].replaceAll(".* : ", "").strip();
        return "device @f(%x: i32, %y: i32, %w: i64) -> " + type + " {\n^entry:\n  " + body.replace("; ", "\n  ") + "\n  ret %r\n}\n";
    }

    /** Integer operations on few values, so that the same operands and constants meet often. */
    private static String random(Random random) {
        var out = new StringBuilder("device @f(%x: i32, %y: i32, %w: i64) -> i64 {\n^entry:\n");
        var ints = new ArrayList<>(List.of("%x", "%y"));
        var longs = new ArrayList<>(List.of("%w"));
        for (int i = 0; i < 3; i++) {
            out.append("  %c").append(i).append(" = const ").append(Bits.wrap(value(random), Type.I32)).append(" : i32\n  %d").append(i).append(" = const ").append(value(random)).append(" : i64\n");
            ints.add("%c" + i);
            longs.add("%d" + i);
        }
        int count = 3 + random.nextInt(8);
        for (int i = 0; i < count; i++) {
            boolean wide = random.nextInt(3) == 0;
            var values = wide ? longs : ints;
            var type = wide ? "i64" : "i32";
            var name = "%v" + i;
            switch (random.nextInt(12)) {
                case 0 -> out.append("  ").append(name).append(random.nextBoolean() ? " = neg " : " = not ").append(pick(values, random)).append(" : ").append(type).append('\n');
                case 1 -> out.append("  ").append(name).append(wide ? random.nextBoolean() ? " = sext " : " = zext " : " = trunc ").append(pick(wide ? ints : longs, random)).append(" : ").append(type)
                        .append('\n');
                case 2 -> {
                    var narrow = random.nextBoolean() ? "i8" : "i16";
                    out.append("  %n").append(i).append(" = trunc ").append(pick(values, random)).append(" : ").append(narrow).append("\n  ").append(name).append(random.nextBoolean() ? " = sext" : " = zext")
                            .append(" %n").append(i).append(" : ").append(type).append('\n');
                }
                case 3 -> out.append("  %t").append(i).append(" = icmp.").append(List.of("eq", "ne", "slt", "sle", "sgt", "sge", "ult", "ule", "ugt", "uge").get(random.nextInt(10))).append(' ')
                        .append(pick(longs, random)).append(", ").append(pick(longs, random)).append(" : i1\n  ").append(name).append(" = select %t").append(i).append(", ").append(pick(values, random))
                        .append(", ").append(pick(values, random)).append(" : ").append(type).append('\n');
                case 4 -> {
                    var x = pick(values, random);
                    var y = pick(values, random);
                    out.append("  %q").append(i).append(" = div ").append(x).append(", ").append(y).append(" : ").append(type).append("\n  %m").append(i).append(" = mul %q").append(i).append(", ").append(y)
                            .append(" : ").append(type).append("\n  ").append(name).append(" = sub ").append(random.nextInt(4) == 0 ? y : x).append(", %m").append(i).append(" : ").append(type).append('\n');
                }
                default -> out.append("  ").append(name).append(" = ").append(List.of("add", "sub", "mul", "div", "rem", "and", "or", "xor", "shl", "shr", "ushr").get(random.nextInt(11))).append(' ')
                        .append(pick(values, random)).append(", ").append(pick(values, random)).append(" : ").append(type).append('\n');
            }
            values.add(name);
        }
        return out.append("  %e = sext ").append(ints.get(ints.size() - 1)).append(" : i64\n  %r = xor %e, ").append(longs.get(longs.size() - 1)).append(" : i64\n  ret %r\n}\n").toString();
    }

    private static int operations(Function function) {
        return (int) function.blocks().stream().flatMap(b -> b.insts().stream()).filter(Inst::producesValue).filter(i -> !(i.opcode() instanceof Opcode.ConstInt)).count();
    }

    private static long value(Random random) {
        return switch (random.nextInt(4)) {
            case 0 -> EDGES[random.nextInt(EDGES.length)];
            case 1 -> random.nextInt(80) - 40;
            case 2 -> random.nextLong();
            default -> random.nextInt();
        };
    }

    private static String pick(List<String> values, Random random) {
        return values.get(random.nextInt(values.size()));
    }
}
