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
package uk.ac.manchester.tornado.tc.ir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.analysis.IntRanges;
import uk.ac.manchester.tornado.tc.ir.interp.Interpreter;

/**
 * Compares {@link IntRanges} with the interpreter, whose results have to lie in the ranges: for each operation on all
 * values of small intervals, and on random code with branches and loops.
 */
public class IntRangesTest {

    private static final int FUNCTIONS = 1500;
    private static final int INPUTS = 30;
    private static final long[] EDGES = { 0, 1, -1, 2, 3, 7, 31, 32, 33, 100, 255, 511, 512, 4096, 32767, 46340, 46341, 65535, 65536, Integer.MAX_VALUE - 1L, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE + 1L };

    @Test
    public void testRangesContainWhatTheInterpreterComputes() {
        int bounded = 0;
        for (int seed = 0; seed < FUNCTIONS; seed++) {
            int number = seed;
            var random = new Random(seed);
            var text = function(random);
            var function = IrParser.parseModule(text).functions().get(0);
            assertEquals(List.of(), Verifier.verify(function, Verifier.Stage.PRE_ABI), text);
            var result = function.blocks().get(function.blocks().size() - 1);
            var range = new IntRanges(function).at(result.args().get(0), result);
            if (range.lo() > Integer.MIN_VALUE || range.hi() < Integer.MAX_VALUE) {
                bounded++;
            }
            for (int input = 0; input < INPUTS; input++) {
                var args = new ArrayList<Object>(List.of(edge(random), edge(random)));
                var thread = Interpreter.Thread.of(new long[] { 0, 0, 0 }, new long[] { 1, 1, 1 }, new long[] { 1, 1, 1 });
                if (new Interpreter().run(function, args, thread, 20_000) instanceof Interpreter.Outcome.Returned(var value)) {
                    long v = (Long) value;
                    assertTrue(range.lo() <= v && v <= range.hi(), () -> v + " is not in " + range + " for " + args + " (seed " + number + ")\n" + text);
                }
            }
        }
        assertTrue(bounded > FUNCTIONS / 4, "functions with a range smaller than int: " + bounded);
    }

    @Test
    public void testEachOperationOnSmallIntervals() {
        long[] offsets = { -9, -2, 1, 30 };
        for (var op : List.of("add", "sub", "mul", "div", "rem", "and", "or", "xor", "shl", "shr", "ushr")) {
            for (long p : offsets) {
                for (long q : offsets) {
                    for (int n : new int[] { 1, 8 }) {
                        for (int m : new int[] { 1, 8 }) {
                            contained("  %r = " + op + " %a, %b : i32\n", p, n, q, m);
                        }
                    }
                }
            }
        }
        for (long p : new long[] { -32772, -130, -9, -2, 1, 124, 252, 32764, 65532, Integer.MIN_VALUE, Integer.MAX_VALUE - 7L }) {
            for (var body : List.of("  %r = neg %a : i32\n", "  %r = not %a : i32\n", "  %s = trunc %a : i8\n  %r = sext %s : i32\n", "  %s = trunc %a : i16\n  %r = zext %s : i32\n",
                    "  %s = trunc %a : i16\n  %r = sext %s : i32\n", "  %t = icmp.slt %a, %b : i1\n  %r = select %t, %a, %b : i32\n")) {
                contained(body, p, 8, 1, 8);
            }
        }
    }

    /** Runs {@code body} for all {@code %a} in {@code p..p+n-1} and {@code %b} in {@code q..q+m-1}; {@code n} and {@code m} are powers of two. */
    private static void contained(String body, long p, int n, long q, int m) {
        var text = "device @f(%x: i32, %y: i32) -> i32 {\n^entry:\n  %n = const " + (n - 1) + " : i32\n  %m = const " + (m - 1) + " : i32\n  %p = const " + p + " : i32\n  %q = const " + q
                + " : i32\n  %xn = and %x, %n : i32\n  %ym = and %y, %m : i32\n  %a = add %xn, %p : i32\n  %b = add %ym, %q : i32\n" + body + "  ret %r\n}\n";
        var function = IrParser.parseModule(text).functions().get(0);
        var result = function.entry().terminator().orElseThrow().operand(0);
        var range = new IntRanges(function).at(result, function.entry());
        var thread = Interpreter.Thread.of(new long[] { 0, 0, 0 }, new long[] { 1, 1, 1 }, new long[] { 1, 1, 1 });
        for (long x = 0; x < n; x++) {
            for (long y = 0; y < m; y++) {
                if (new Interpreter().run(function, new ArrayList<>(List.of(x, y)), thread, 100) instanceof Interpreter.Outcome.Returned(var value)) {
                    long v = (Long) value;
                    assertTrue(range.lo() <= v && v <= range.hi(), v + " is not in " + range + "\n" + text);
                }
            }
        }
    }

    private static long edge(Random random) {
        return random.nextInt(3) == 0 ? random.nextInt() : random.nextBoolean() ? random.nextInt(200) - 100 : EDGES[random.nextInt(EDGES.length)];
    }

    /** Two parameters, some operations, a branch or a loop on a comparison, and more operations in it. */
    private static String function(Random random) {
        var out = new StringBuilder("device @f(%x: i32, %y: i32) -> i32 {\n^entry:\n");
        var values = new ArrayList<>(List.of("%x", "%y"));
        for (int i = 0; i < 4; i++) {
            out.append("  %c").append(i).append(" = const ").append(edge(random)).append(" : i32\n");
            values.add("%c" + i);
        }
        operations(out, values, random, "a", 1 + random.nextInt(4));
        var predicate = List.of("eq", "ne", "slt", "sle", "sgt", "sge", "ult", "ule", "ugt", "uge").get(random.nextInt(10));
        if (random.nextBoolean()) {
            out.append("  %t = icmp.").append(predicate).append(' ').append(pick(values, random)).append(", ").append(pick(values, random)).append(" : i1\n");
            out.append("  cond_br %t, ^yes, ^no\n");
            for (var side : List.of("yes", "no")) {
                out.append('^').append(side).append(":\n");
                var local = new ArrayList<>(values);
                operations(out, local, random, side, 1 + random.nextInt(4));
                out.append("  br ^result(").append(local.get(local.size() - 1)).append(")\n");
            }
        } else {
            out.append("  br ^head(").append(pick(values, random)).append(", ").append(pick(values, random)).append(")\n^head(%i: i32, %s: i32):\n");
            out.append("  %t = icmp.").append(predicate).append(" %i, ").append(pick(values, random)).append(" : i1\n  cond_br %t, ^body, ^result(").append(random.nextBoolean() ? "%i" : "%s").append(")\n^body:\n");
            values.addAll(List.of("%i", "%s", "%i"));
            operations(out, values, random, "b", 2 + random.nextInt(4));
            out.append("  %step = const ").append(random.nextInt(4) == 0 ? -1 : 1 + random.nextInt(64)).append(" : i32\n  %next = add %i, %step : i32\n  br ^head(%next, ").append(values.get(values.size() - 1)).append(")\n");
        }
        return out.append("^result(%r: i32):\n  ret %r\n}\n").toString();
    }

    private static void operations(StringBuilder out, List<String> values, Random random, String prefix, int count) {
        for (int i = 0; i < count; i++) {
            var name = "%" + prefix + i;
            var a = pick(values, random);
            var b = pick(values, random);
            switch (random.nextInt(14)) {
                case 0 -> out.append("  %p").append(prefix).append(i).append(" = icmp.").append(random.nextBoolean() ? "slt " : "sge ").append(a).append(", ").append(b).append(" : i1\n  ").append(name)
                        .append(" = select %p").append(prefix).append(i).append(", ").append(a).append(", ").append(b).append(" : i32\n");
                case 1 -> out.append("  ").append(name).append(random.nextBoolean() ? " = neg " : " = not ").append(a).append(" : i32\n");
                case 2 -> out.append("  %w").append(prefix).append(i).append(" = trunc ").append(a).append(" : i16\n  ").append(name)
                        .append(random.nextBoolean() ? " = sext %w" : " = zext %w").append(prefix).append(i).append(" : i32\n");
                // A small interval anywhere, also below zero: (a & mask) + offset.
                case 3, 4 -> out.append("  %k").append(prefix).append(i).append(" = const ").append((1 << random.nextInt(5)) - 1).append(" : i32\n  %o").append(prefix).append(i).append(" = const ")
                        .append(random.nextInt(60) - 30).append(" : i32\n  %l").append(prefix).append(i).append(" = and ").append(a).append(", %k").append(prefix).append(i).append(" : i32\n  ").append(name)
                        .append(" = add %l").append(prefix).append(i).append(", %o").append(prefix).append(i).append(" : i32\n");
                default -> out.append("  ").append(name).append(" = ").append(List.of("add", "sub", "mul", "div", "rem", "and", "or", "xor", "shl", "shr", "ushr").get(random.nextInt(11))).append(' ')
                        .append(a).append(", ").append(b).append(" : i32\n");
            }
            values.add(name);
        }
    }

    private static String pick(List<String> values, Random random) {
        return values.get(random.nextInt(values.size()));
    }
}
