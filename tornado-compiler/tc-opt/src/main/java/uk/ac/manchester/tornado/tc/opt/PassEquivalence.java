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

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Random;

import uk.ac.manchester.tornado.tc.ir.AddressSpace;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.interp.Bits;
import uk.ac.manchester.tornado.tc.ir.interp.Interpreter;
import uk.ac.manchester.tornado.tc.ir.interp.Interpreter.Outcome;
import uk.ac.manchester.tornado.tc.ir.interp.Memory;
import uk.ac.manchester.tornado.tc.ir.interp.Values;

/**
 * Checks that a pass did not change what a function computes: it interprets the function before and
 * after the pass on the same seeded inputs and compares the results and every argument array, bit for
 * bit by default (any two NaNs are equal). With a positive {@code maxUlps} tolerance, two finite floats
 * sharing a sign bit may differ by at most that many adjacent IEEE-754 encodings (signed zeros remain
 * distinct; NaN vs non-NaN and Inf vs finite always fail). It needs no GPU, and it names the pass,
 * the input and the first difference ({@code TC-E9004}).
 *
 * <p>An input on which the function before the pass traps (division by zero, an index out of bounds)
 * or reaches an operation the interpreter does not model is skipped: the IR leaves the result
 * undefined there, or the interpreter cannot tell. If the function after the pass traps where it did
 * not before, the pass is wrong.</p>
 *
 * <p>Inputs: integers from edge values (0, ±1, the extremes) or small values, so that loops end and
 * indices fall inside arrays; floats from edge values (±0.0, ±1, NaN, infinities, the extremes) and
 * random ones; arrays of 8 random elements. The function runs as threads 0 to 3 of a launch of 4
 * one-thread work-groups, the threads one after another on the same arrays.</p>
 */
public final class PassEquivalence {

    /** A pass changed what the function computes. */
    public static final String CODE = "TC-E9004";

    private static final long[] EDGE_INTS = { 0, 1, -1, 2, 7, Integer.MAX_VALUE, Integer.MIN_VALUE, Long.MAX_VALUE, Long.MIN_VALUE, 255, -128, 0x5555_5555L };
    private static final double[] EDGE_FLOATS = { 0.0, -0.0, 1.0, -1.0, 0.5, 3.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1e30, -1e-30, 65504.0, Float.MIN_VALUE };
    private static final int THREADS = 4;
    private static final int ARRAY_LENGTH = 8;

    /** Counts over every comparison this checker made. */
    public static final class Stats {
        public int compared;
        public int inputsChecked;
        public int inputsSkipped;
        public final List<String> skipReasons = new ArrayList<>();

        @Override
        public String toString() {
            return compared + " pass results compared on " + inputsChecked + " inputs (" + inputsSkipped + " inputs skipped)";
        }
    }

    private final int inputs;
    private final long seed;
    private final long fuel;
    private final long maxUlps;
    private final Stats stats = new Stats();

    public PassEquivalence() {
        this(12, 0x7C55A, 200_000, 0);
    }

    /** @param inputs inputs per comparison; @param seed the first input's seed; @param fuel instructions one run may execute */
    public PassEquivalence(int inputs, long seed, long fuel) {
        this(inputs, seed, fuel, 0);
    }

    /**
     * @param maxUlps maximum allowed distance in adjacent IEEE-754 encodings for finite floats sharing
     *     the same sign bit (may cross zero/subnormal or subnormal/normal boundaries); 0 means bit-exact.
     *     Any two NaNs compare equal regardless of sign or payload; signed zeros, NaN vs non-NaN, and
     *     Inf vs finite always fail.
     */
    public PassEquivalence(int inputs, long seed, long fuel, long maxUlps) {
        if (maxUlps < 0) {
            throw new IllegalArgumentException("maxUlps must be non-negative: " + maxUlps);
        }
        this.inputs = inputs;
        this.seed = seed;
        this.fuel = fuel;
        this.maxUlps = maxUlps;
    }

    /** Returns a checker with the same settings except the allowed float ULP tolerance. */
    public PassEquivalence withMaxUlps(long ulps) {
        return new PassEquivalence(inputs, seed, fuel, ulps);
    }

    public Stats stats() {
        return stats;
    }

    /**
     * Compares {@code before} (a copy taken before the pass) with {@code after}; the first difference, if
     * any, as a message naming the pass and the input.
     */
    public Optional<String> compare(String pass, Function before, Function after) {
        stats.compared++;
        var params = before.params();
        for (var p : params) {
            if (!supported(p.type())) {
                skip("parameter of type " + p.type().text());
                return Optional.empty();
            }
        }
        var interpreter = new Interpreter();
        for (int input = 0; input < inputs; input++) {
            var random = new Random(seed + input);
            var args = new ArrayList<Object>();
            for (int i = 0; i < params.size(); i++) {
                args.add(argument(params.get(i).type(), "%" + params.get(i).name(), random, input));
            }
            var beforeArgs = copy(args);
            var afterArgs = copy(args);
            String verdict = null;
            boolean skipped = false;
            for (int t = 0; t < THREADS && verdict == null && !skipped; t++) {
                var thread = Interpreter.Thread.of(new long[] { t, 0, 0 }, new long[] { THREADS, 1, 1 }, new long[] { 1, 1, 1 });
                var x = interpreter.run(before, beforeArgs, thread, fuel);
                if (!(x instanceof Outcome.Returned rx)) {
                    skip(reason(x));
                    skipped = true;
                    break;
                }
                var y = interpreter.run(after, afterArgs, thread, 4 * fuel);
                switch (y) {
                    case Outcome.Returned ry -> {
                        if (!sameValue(rx.value(), ry.value(), before.returnType())) {
                            verdict = "thread " + t + " returned " + Values.format(rx.value(), before.returnType()) + " before and " + Values.format(ry.value(), before.returnType()) + " after";
                        }
                    }
                    case Outcome.Trapped(var why, var at) -> verdict = "thread " + t + " traps after it (" + why + " at " + at + ") but not before";
                    case Outcome.OutOfFuel f -> verdict = "thread " + t + " ran out of fuel after it but not before";
                    case Outcome.Unsupported u -> {
                        skip(reason(y));
                        skipped = true;
                    }
                }
            }
            if (skipped) {
                continue;
            }
            if (verdict == null) {
                for (int i = 0; i < args.size() && verdict == null; i++) {
                    if (beforeArgs.get(i) instanceof Memory.Ref a && afterArgs.get(i) instanceof Memory.Ref b) {
                        verdict = blockDifference(a.block(), b.block()).orElse(null);
                    }
                }
            }
            stats.inputsChecked++;
            if (verdict != null) {
                return Optional.of("pass '" + pass + "' changed what @" + before.name() + " computes (" + CODE + "): " + verdict + "; input " + describe(args, params) + " (seed "
                        + (seed + input) + ")");
            }
        }
        return Optional.empty();
    }

    private boolean sameValue(Object a, Object b, Type type) {
        if (maxUlps == 0 || a == null || b == null) {
            return Values.same(a, b, type);
        }
        return switch (type) {
            case Type.FloatType f -> sameFloatWithinUlps((Long) a, (Long) b, f, maxUlps);
            case Type.VectorType(var element, var length) -> {
                var x = (long[]) a;
                var y = (long[]) b;
                for (int i = 0; i < length; i++) {
                    if (!sameValue(x[i], y[i], element)) {
                        yield false;
                    }
                }
                yield true;
            }
            default -> Values.same(a, b, type);
        };
    }

    private Optional<String> blockDifference(Memory.Block a, Memory.Block b) {
        if (maxUlps == 0) {
            return Values.difference(a, b);
        }
        if (a.data().length != b.data().length) {
            return Optional.of("sizes " + a.data().length + " and " + b.data().length + " bytes");
        }
        var element = a.element();
        int size = Memory.size(element);
        for (long i = 0; i < a.length(); i++) {
            long x = a.read(i * size, size);
            long y = b.read(i * size, size);
            if (!sameValue(Bits.wrap(x, element), Bits.wrap(y, element), element)) {
                return Optional.of(a.name() + "[" + i + "]: " + Values.format(Bits.wrap(x, element), element) + " vs " + Values.format(Bits.wrap(y, element), element));
            }
        }
        return Optional.empty();
    }

    /** True when two raw floats match, are both NaN (any sign/payload), or are finite with the same sign within {@code maxUlps} encodings. */
    private static boolean sameFloatWithinUlps(long rawA, long rawB, Type.FloatType f, long maxUlps) {
        long mask = Bits.widthMask(f);
        long a = rawA & mask;
        long b = rawB & mask;
        if (a == b) {
            return true;
        }
        double da = Bits.toDouble(a, f);
        double db = Bits.toDouble(b, f);
        if (Double.isNaN(da) && Double.isNaN(db)) {
            return true;
        }
        if (Double.isNaN(da) || Double.isNaN(db) || Double.isInfinite(da) || Double.isInfinite(db)) {
            return false;
        }
        long sign = Bits.signBit(f);
        if ((a & sign) != (b & sign)) {
            return false;
        }
        long dist = Long.compareUnsigned(a, b) >= 0 ? a - b : b - a;
        return Long.compareUnsigned(dist, maxUlps) <= 0;
    }

    private void skip(String reason) {
        stats.inputsSkipped++;
        if (stats.skipReasons.size() < 200) {
            stats.skipReasons.add(reason);
        }
    }

    private static String reason(Outcome outcome) {
        return switch (outcome) {
            case Outcome.Trapped(var why, var at) -> "trap: " + why;
            case Outcome.Unsupported(var what, var at) -> "unsupported: " + what;
            case Outcome.OutOfFuel f -> "out of fuel";
            case Outcome.Returned r -> "returned";
        };
    }

    private static boolean supported(Type type) {
        return switch (type) {
            case Type.IntType t -> true;
            case Type.FloatType f -> true;
            case Type.VectorType v -> true;
            case Type.ArrayType(var element) -> element instanceof Type.IntType || element instanceof Type.FloatType;
            case Type.PointerType(var space) -> space == AddressSpace.GLOBAL || space == AddressSpace.CONSTANT;
            default -> false;
        };
    }

    /** Odd inputs draw integers from small values (bounds, lengths, indices), even ones from edge values too. */
    private static Object argument(Type type, String name, Random random, int input) {
        return switch (type) {
            case Type.IntType t -> Bits.wrap(integer(random, input % 2 == 1 || input < 2), t);
            case Type.FloatType f -> Bits.fromDouble(floating(random), f);
            case Type.VectorType(var element, var length) -> {
                var lanes = new long[length];
                for (int i = 0; i < length; i++) {
                    lanes[i] = (Long) argument(element, name, random, input);
                }
                yield lanes;
            }
            case Type.ArrayType(var element) -> array(name, AddressSpace.GLOBAL, element, random, input);
            // A pointer carries no element type: i32 elements, so float data in it compares bit for bit.
            case Type.PointerType(var space) -> array(name, space, Type.I32, random, input);
            default -> throw new IllegalArgumentException(type.text());
        };
    }

    private static Memory.Ref array(String name, AddressSpace space, Type element, Random random, int input) {
        int size = Memory.size(element);
        var block = new Memory.Block(name, space, element, ARRAY_LENGTH * size);
        for (int i = 0; i < ARRAY_LENGTH; i++) {
            long v = element instanceof Type.FloatType f ? Bits.fromDouble(floating(random), f) : Bits.wrap(integer(random, true), element) & Bits.widthMask(element);
            block.write((long) i * size, size, v);
        }
        return new Memory.Ref(block, 0);
    }

    private static long integer(Random random, boolean small) {
        if (small) {
            return random.nextInt(ARRAY_LENGTH);
        }
        return random.nextInt(3) == 0 ? random.nextLong() : EDGE_INTS[random.nextInt(EDGE_INTS.length)];
    }

    private static double floating(Random random) {
        return random.nextInt(3) == 0 ? EDGE_FLOATS[random.nextInt(EDGE_FLOATS.length)] : (random.nextDouble() - 0.5) * 200;
    }

    /** Copies the arrays among {@code args}; one block passed twice stays one block. */
    private static List<Object> copy(List<Object> args) {
        var blocks = new IdentityHashMap<Memory.Block, Memory.Block>();
        var out = new ArrayList<Object>();
        for (var a : args) {
            if (a instanceof Memory.Ref ref) {
                out.add(new Memory.Ref(blocks.computeIfAbsent(ref.block(), Memory.Block::copy), ref.offset()));
            } else if (a instanceof long[] lanes) {
                out.add(lanes.clone());
            } else {
                out.add(a);
            }
        }
        return out;
    }

    private static String describe(List<Object> args, List<? extends uk.ac.manchester.tornado.tc.ir.Value> params) {
        var parts = new ArrayList<String>();
        for (int i = 0; i < args.size(); i++) {
            var a = args.get(i);
            parts.add(a instanceof Memory.Ref ref ? Values.formatBlock(ref.block()) : Values.format(a, params.get(i).type()));
        }
        return "(" + String.join(", ", parts) + ")";
    }
}
