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
import java.util.List;
import java.util.Optional;

import uk.ac.manchester.tornado.tc.ir.AddressSpace;
import uk.ac.manchester.tornado.tc.ir.Type;

/**
 * Interpreter values as text, and the equality two runs are compared with: integers and pointers
 * exactly, floats bit for bit except that any two NaNs are equal (an arithmetic NaN's payload is not
 * specified; a NaN moved without arithmetic keeps its bits in both runs anyway).
 */
public final class Values {

    private Values() {
    }

    /**
     * An argument of {@code type} from text: an integer, a float ({@code 1.5}, {@code nan}, {@code -0.0},
     * or raw bits as {@code 0x7fc00001}), or for an array or global pointer a list {@code [1,2,3]}.
     */
    public static Object parse(String text, Type type, String name) {
        return switch (type) {
            case Type.IntType t -> Bits.wrap(Long.decode(text), t);
            case Type.FloatType f -> parseFloat(text, f);
            case Type.ArrayType(var element) -> array(name, AddressSpace.GLOBAL, element, list(text), element);
            case Type.PointerType(var space) -> {
                // A pointer argument has no element type: integers as i32 unless a float appears.
                var items = list(text);
                var element = items.stream().anyMatch(s -> s.contains(".") || s.contains("nan") || s.contains("inf")) ? Type.F32 : (Type) Type.I32;
                yield array(name, space, element, items, element);
            }
            default -> throw new IllegalArgumentException("cannot pass an argument of type " + type.text());
        };
    }

    private static long parseFloat(String text, Type.FloatType f) {
        if (text.startsWith("0x")) {
            return Long.parseUnsignedLong(text.substring(2), 16);
        }
        double d = switch (text) {
            case "nan" -> Double.NaN;
            case "inf" -> Double.POSITIVE_INFINITY;
            case "-inf" -> Double.NEGATIVE_INFINITY;
            default -> Double.parseDouble(text);
        };
        return Bits.fromDouble(d, f);
    }

    private static List<String> list(String text) {
        var body = text.strip();
        if (!body.startsWith("[") || !body.endsWith("]")) {
            throw new IllegalArgumentException("an array is written [a,b,...]: " + text);
        }
        body = body.substring(1, body.length() - 1).strip();
        var items = new ArrayList<String>();
        if (!body.isEmpty()) {
            for (var s : body.split(",")) {
                items.add(s.strip());
            }
        }
        return items;
    }

    private static Memory.Ref array(String name, AddressSpace space, Type element, List<String> items, Type parseAs) {
        int size = Memory.size(element);
        var block = new Memory.Block(name, space, element, items.size() * size);
        for (int i = 0; i < items.size(); i++) {
            Object v = parse(items.get(i), parseAs, name);
            block.write((long) i * size, size, (Long) v);
        }
        return new Memory.Ref(block, 0);
    }

    /** A value as text: integers in decimal, floats as Java prints them (a NaN with its bits), vectors as {@code <a, b>}. */
    public static String format(Object value, Type type) {
        if (value == null) {
            return "void";
        }
        return switch (type) {
            case Type.IntType t -> Long.toString((Long) value);
            case Type.FloatType f -> formatFloat((Long) value, f);
            case Type.VectorType(var element, var length) -> {
                var lanes = (long[]) value;
                var parts = new ArrayList<String>();
                for (long lane : lanes) {
                    parts.add(format(lane, element));
                }
                yield "<" + String.join(", ", parts) + ">";
            }
            default -> value.toString();
        };
    }

    public static String formatFloat(long bits, Type.FloatType f) {
        double d = Bits.toDouble(bits, f);
        if (Double.isNaN(d)) {
            return "nan(0x" + Long.toHexString(bits) + ")";
        }
        return f.kind() == Type.FloatType.Kind.F64 ? Double.toString(d) : Float.toString((float) d);
    }

    /** The elements of a block as text, read as its element type. */
    public static String formatBlock(Memory.Block block) {
        var element = block.element();
        int size = Memory.size(element);
        var parts = new ArrayList<String>();
        for (long i = 0; i < block.length(); i++) {
            parts.add(format(Interpreter.load(new Memory.Ref(block, i * size), element), element));
        }
        return "[" + String.join(", ", parts) + "]";
    }

    /** True when two values of {@code type} are the same under the comparison above. */
    public static boolean same(Object a, Object b, Type type) {
        if (a == null || b == null) {
            return a == b;
        }
        return switch (type) {
            case Type.FloatType f -> sameFloat((Long) a, (Long) b, f);
            case Type.VectorType(var element, var length) -> {
                var x = (long[]) a;
                var y = (long[]) b;
                for (int i = 0; i < length; i++) {
                    if (!same(x[i], y[i], element)) {
                        yield false;
                    }
                }
                yield true;
            }
            case Type.PointerType p -> a instanceof Memory.Ref x && b instanceof Memory.Ref y && x.offset() == y.offset() && x.block().name().equals(y.block().name());
            default -> a.equals(b);
        };
    }

    static boolean sameFloat(long a, long b, Type.FloatType f) {
        return a == b || Double.isNaN(Bits.toDouble(a, f)) && Double.isNaN(Bits.toDouble(b, f));
    }

    /**
     * The first element where two blocks differ, read as {@code a}'s element type, or empty when they are
     * the same. Floats compare as {@link #same} does.
     */
    public static Optional<String> difference(Memory.Block a, Memory.Block b) {
        if (a.data().length != b.data().length) {
            return Optional.of("sizes " + a.data().length + " and " + b.data().length + " bytes");
        }
        var element = a.element();
        int size = Memory.size(element);
        for (long i = 0; i < a.length(); i++) {
            var x = Interpreter.load(new Memory.Ref(a, i * size), element);
            var y = Interpreter.load(new Memory.Ref(b, i * size), element);
            if (!same(x, y, element)) {
                return Optional.of(a.name() + "[" + i + "]: " + format(x, element) + " vs " + format(y, element));
            }
        }
        return Optional.empty();
    }
}
