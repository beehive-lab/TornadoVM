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
package uk.ac.manchester.tornado.tc.tornado;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.TileLibrary;
import uk.ac.manchester.tornado.tc.ir.Type.TileType;
import uk.ac.manchester.tornado.tc.ir.Value;

/**
 * The typing rule of each tile operation: the TileContext contract as a table. A rule returns the
 * result type, empty while an operand is not typed yet (a loop-carried tile), or throws a
 * {@link TileTypeError}. Exact intrinsic names are looked up first, then operation families by prefix.
 */
final class TileTypeRules {

    /** One operation's rule. */
    @FunctionalInterface
    interface Rule {
        Optional<TileType> apply(Operands in);
    }

    private static final Map<String, Rule> EXACT = new LinkedHashMap<>();
    private static final Map<String, Rule> FAMILIES = new LinkedHashMap<>();

    static {
        EXACT.put("tile.view", TileTypeRules::view);
        EXACT.put("tile.view_strided", TileTypeRules::view);
        EXACT.put("tile.partition", in -> in.tile(0).map(v -> TileTypes.view(v.dtype(), in.shape(1, in.count()))));
        for (var name : List.of("tile.zeros", "tile.ones", "tile.iota")) {
            EXACT.put(name, in -> Optional.of(TileTypes.tile(in.dtype(0), in.shape(1, in.count()))));
        }
        EXACT.put("tile.full", in -> Optional.of(TileTypes.tile(in.dtype(0), in.shape(2, in.count()))));
        for (var name : List.of("tile.load", "tile.load_masked", "tile.atomic_load")) {
            EXACT.put(name, in -> in.tile(0).map(v -> TileTypes.tile(v.dtype(), v.shape())));
        }
        EXACT.put("tile.broadcast", TileTypeRules::reshape);
        EXACT.put("tile.reshape", TileTypeRules::reshape);
        EXACT.put("tile.extract", in -> {
            int rank = in.immediate("rank");
            return in.tile(0).map(t -> TileTypes.tile(t.dtype(), in.shape(1, 1 + rank)));
        });
        EXACT.put("tile.select", in -> in.tiles(0, 1, 2).map(t -> TileTypes.tile(t.get(1).dtype(), in.shapes(() -> TileShapes.broadcast(t.get(1).shape(), t.get(2).shape())))));
        EXACT.put("tile.fma", in -> in.tiles(0, 1, 2).map(t -> TileTypes.tile(t.get(0).dtype(), in.shapes(() -> TileShapes.broadcast(t.stream().map(TileType::shape).toList())))));
        EXACT.put("tile.mma", in -> in.tile(2).map(acc -> TileTypes.tile(acc.dtype(), acc.shape())));
        EXACT.put("tile.scale", TileTypeRules::sameAsFirst);
        EXACT.put("tile.cast", TileTypeRules::convert);
        EXACT.put("tile.bitcast", TileTypeRules::convert);
        EXACT.put("tile.concat", in -> in.tiles(0, 1).map(t -> {
            int axis = in.axis(2, t.get(0).shape().size());
            return TileTypes.tile(t.get(0).dtype(), TileShapes.concat(t.get(0).shape(), t.get(1).shape(), axis));
        }));
        EXACT.put("tile.permute", TileTypeRules::permute);
        EXACT.put("tile.gather", TileTypeRules::gather);
        EXACT.put("tile.gather_masked", TileTypeRules::gather);

        EXACT.put(TileLibrary.GET, TileTypeRules::libraryResult);
        EXACT.put("tile.complex_mul", in -> in.tiles(0, 1).map(t -> {
            var shape = t.get(0).shape();
            if (!shape.equals(t.get(1).shape()) || shape.isEmpty() || shape.get(shape.size() - 1) != 2 || !t.get(0).dtype().equals(t.get(1).dtype())) {
                throw in.error(TileTypeError.MISMATCH, "complexMul takes two complex tiles of one shape, (..., 2), got " + t.get(0).text() + " and " + t.get(1).text());
            }
            return TileTypes.tile(t.get(0).dtype(), shape);
        }));

        FAMILIES.put(TileLibrary.PREFIX, in -> libraryResults(in, in.inst()).map(r -> {
            if (r.size() != 1) {
                throw in.error(TileTypeError.MISMATCH, in.name() + " has " + r.size() + " results: read them from its TileResults");
            }
            return r.get(0);
        }));
        FAMILIES.put("tile.binary_scalar.", TileTypeRules::sameAsFirst);
        FAMILIES.put("tile.binary.", TileTypeRules::binary);
        FAMILIES.put("tile.compare_scalar.", in -> in.tile(0).map(t -> TileTypes.tile("PRED", t.shape())));
        FAMILIES.put("tile.compare.", in -> in.tiles(0, 1).map(t -> TileTypes.tile("PRED", in.shapes(() -> TileShapes.broadcast(t.get(0).shape(), t.get(1).shape())))));
        FAMILIES.put("tile.unary.", TileTypeRules::unary);
        FAMILIES.put("tile.reduce.", TileTypeRules::reduce);
    }

    private TileTypeRules() {
    }

    /** The rule for intrinsic {@code name}, if TC compiles it. */
    static Optional<Rule> lookup(String name) {
        var exact = EXACT.get(name);
        if (exact != null) {
            return Optional.of(exact);
        }
        return FAMILIES.entrySet().stream().filter(e -> name.startsWith(e.getKey())).map(Map.Entry::getValue).findFirst();
    }

    // ---------------------------------------------------------------- rules

    /** {@code tile.view<elem = "F32">(array, ...)}, or {@code tile.view(array, dtype, ...)} when the element type is a DType operand. */
    private static Optional<TileType> view(Operands in) {
        var element = in.inst().immediates().string("elem");
        return Optional.of(TileTypes.view(element.isPresent() ? element.get() : in.dtype(1), List.of()));
    }

    private static Optional<TileType> reshape(Operands in) {
        return in.tile(0).map(t -> TileTypes.tile(t.dtype(), in.shape(1, in.count())));
    }

    private static Optional<TileType> sameAsFirst(Operands in) {
        return in.tile(0).map(t -> TileTypes.tile(t.dtype(), t.shape()));
    }

    private static Optional<TileType> convert(Operands in) {
        return in.tile(0).map(t -> TileTypes.tile(in.dtype(1), t.shape()));
    }

    /** {@code permute(tile, axes...)}: constant axis operands, or an "order" immediate ("1,0") from a model frontend. */
    private static Optional<TileType> permute(Operands in) {
        var text = in.inst().immediates().string("order");
        var order = new ArrayList<Integer>();
        if (text.isPresent()) {
            for (var s : text.get().split(",")) {
                order.add(Integer.parseInt(s.trim()));
            }
        } else {
            for (int i = 1; i < in.count(); i++) {
                order.add((int) in.constant(i, "axis"));
            }
        }
        return in.tile(0).map(t -> TileTypes.tile(t.dtype(), in.shapes(() -> TileShapes.permute(t.shape(), order))));
    }

    /** {@code gather(view, index tiles...[, mask, padding])}: the view's element type over the broadcast index (and mask) shape. */
    private static Optional<TileType> gather(Operands in) {
        int rank = in.immediate("rank");
        boolean masked = in.name().endsWith("masked");
        int[] shaped = java.util.stream.IntStream.range(1, 1 + rank + (masked ? 1 : 0)).toArray();
        var view = in.tile(0);
        var tiles = in.tiles(shaped);
        if (view.isEmpty() || tiles.isEmpty()) {
            return Optional.empty();
        }
        for (var index : tiles.get().subList(0, rank)) {
            in.checkIndex(index);
        }
        return Optional.of(TileTypes.tile(view.get().dtype(), in.shapes(() -> TileShapes.broadcast(tiles.get().stream().map(TileType::shape).toList()))));
    }

    /** {@code tile.lib.get(results, index)}: result {@code index} of the routine call that produced {@code results}. */
    private static Optional<TileType> libraryResult(Operands in) {
        if (!(in.operand(0) instanceof Inst call) || TileLibrary.routine(TileTypes.tileIntrinsic(call).orElse("")).isEmpty()) {
            throw in.error(TileTypeError.UNSUPPORTED, "TileResults.get must read the results of a MathDx tile routine called in this kernel");
        }
        int index = (int) in.constant(1, "result index");
        return libraryResults(in, call).map(results -> {
            if (index < 0 || index >= results.size()) {
                throw in.error(TileTypeError.MISMATCH, "result " + index + " of a routine with " + results.size() + " results");
            }
            return results.get(index);
        });
    }

    /** The result types of MathDx routine call {@code call}; empty while a tile operand is not typed yet. */
    private static Optional<List<TileType>> libraryResults(Operands in, Inst call) {
        var routine = TileLibrary.routine(TileTypes.tileIntrinsic(call).orElseThrow()).orElseThrow();
        if (call.operandCount() != routine.tiles() + routine.modes().size()) {
            throw in.error(TileTypeError.MISMATCH, routine.cpp() + " takes " + routine.tiles() + " tiles and " + routine.modes().size() + " modes");
        }
        var tiles = new ArrayList<TileType>();
        for (int i = 0; i < routine.tiles(); i++) {
            var t = TileTypes.of(call.operand(i));
            if (t.isEmpty()) {
                return Optional.empty();
            }
            tiles.add(t.get());
        }
        var modes = new ArrayList<Integer>();
        for (int i = routine.tiles(); i < call.operandCount(); i++) {
            if (!(call.operand(i) instanceof Inst c && c.opcode() instanceof Opcode.ConstInt(var value))) {
                throw in.error(TileTypeError.NOT_CONSTANT, "the mode arguments of " + routine.cpp() + " must be compile-time constants");
            }
            modes.add((int) value);
        }
        try {
            return Optional.of(TileLibrary.results(routine, tiles, modes).stream().map(r -> TileTypes.tile(r.dtype(), r.shape())).toList());
        } catch (IllegalArgumentException e) {
            throw in.error(TileTypeError.MISMATCH, e.getMessage());
        }
    }

    private static Optional<TileType> binary(Operands in) {
        var op = in.name().substring("tile.binary.".length());
        return in.tiles(0, 1).map(t -> {
            var a = t.get(0);
            var b = t.get(1);
            if (op.equals("matmul")) {
                return TileTypes.tile(TileShapes.matmulResult(a.dtype()), in.shapes(() -> TileShapes.matmul(a.shape(), b.shape())));
            }
            var dtype = op.equals("logicalAnd") || op.equals("logicalOr") ? "PRED" : a.dtype();
            return TileTypes.tile(dtype, in.shapes(() -> TileShapes.broadcast(a.shape(), b.shape())));
        });
    }

    private static Optional<TileType> unary(Operands in) {
        var op = in.name().substring("tile.unary.".length());
        return in.tile(0).map(t -> switch (op) {
            case "isNaN", "isInfinite", "logicalNot" -> TileTypes.tile("PRED", t.shape());
            case "transpose" -> TileTypes.tile(t.dtype(), in.shapes(() -> TileShapes.transpose(t.shape())));
            default -> TileTypes.tile(t.dtype(), t.shape());
        });
    }

    private static Optional<TileType> reduce(Operands in) {
        var op = in.name().substring("tile.reduce.".length());
        return in.tile(0).map(t -> {
            int axis = in.axis(1, t.shape().size());
            var dtype = op.equals("allOf") || op.equals("anyOf") ? "PRED" : t.dtype();
            return TileTypes.tile(dtype, TileShapes.reduce(t.shape(), axis, op.startsWith("prefix")));
        });
    }

    // ---------------------------------------------------------------- operand access

    /**
     * One tile instruction's operands as the rules read them: typed tiles, and constants (shapes,
     * axes, element types), each failure reported at the instruction.
     */
    record Operands(Function function, Inst inst, String name) {

        int count() {
            return inst.operandCount();
        }

        Value operand(int i) {
            return inst.operand(i);
        }

        int immediate(String key) {
            return inst.immediates().requireInt(key);
        }

        /** Operand {@code i} as a typed tile or view; empty while it is not typed yet. */
        Optional<TileType> tile(int i) {
            return TileTypes.of(operand(i));
        }

        /** Operands {@code indices} as typed tiles, or empty if any is not typed yet. */
        Optional<List<TileType>> tiles(int... indices) {
            var list = new ArrayList<TileType>(indices.length);
            for (int i : indices) {
                var t = tile(i);
                if (t.isEmpty()) {
                    return Optional.empty();
                }
                list.add(t.get());
            }
            return Optional.of(list);
        }

        long constant(int i, String role) {
            if (operand(i) instanceof Inst c && c.opcode() instanceof Opcode.ConstInt(var value)) {
                return value;
            }
            throw error(TileTypeError.NOT_CONSTANT, "the " + role + " of this tile operation must be a compile-time constant");
        }

        /** A DType operand (its ordinal). */
        String dtype(int i) {
            long ordinal = constant(i, "element type");
            if (ordinal < 0 || ordinal >= TileTyping.DTYPES.size()) {
                throw error(TileTypeError.MISMATCH, "unknown element type ordinal " + ordinal);
            }
            return TileTyping.DTYPES.get((int) ordinal);
        }

        /** Operands {@code [from, to)} as a tile shape: positive powers of two. */
        List<Integer> shape(int from, int to) {
            var shape = new ArrayList<Integer>(to - from);
            for (int i = from; i < to; i++) {
                long n = constant(i, "tile extent");
                if (!TileShapes.isPowerOfTwo(n)) {
                    throw error(TileTypeError.NOT_CONSTANT, "a tile extent must be a positive power of two, got " + n);
                }
                shape.add((int) n);
            }
            return shape;
        }

        int axis(int i, int rank) {
            long axis = constant(i, "axis");
            if (axis < 0 || axis >= rank) {
                throw error(TileTypeError.MISMATCH, "axis " + axis + " is out of range for a rank-" + rank + " tile");
            }
            return (int) axis;
        }

        void checkIndex(TileType index) {
            if (!TileShapes.isIndexType(index.dtype())) {
                throw error(TileTypeError.MISMATCH, "gather and scatter take S32 index tiles, got " + index.dtype() + " (cast the indices to DType.S32)");
            }
        }

        /** A shape computation, its failure reported as operands that do not fit. */
        List<Integer> shapes(java.util.function.Supplier<List<Integer>> computation) {
            try {
                return computation.get();
            } catch (IllegalArgumentException e) {
                throw error(TileTypeError.MISMATCH, e.getMessage());
            }
        }

        TileTypeError error(String code, String message) {
            return new TileTypeError(code, message, function, inst);
        }
    }
}
