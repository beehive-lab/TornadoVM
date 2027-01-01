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
package uk.ac.manchester.tornado.tc.codegen;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type.TileType;
import uk.ac.manchester.tornado.tc.ir.Value;
import uk.ac.manchester.tornado.tc.ir.analysis.Constants;

/**
 * CUDA Tile C++ ({@code cuda_tile.h}, namespace {@code ct}) for the {@code tile.*} intrinsics of a
 * TileContext kernel. Tiles have static types ({@code ct::tile<float, ct::shape<64, 64>>}); views
 * are {@code ct::partition_view}s over {@code ct::tensor_span}s and are only ever declared with
 * {@code auto}. FP8 has no arithmetic in CUDA Tile: operands widen to float and results round back
 * after every operation, so chained operations see the API's FP8 values. Scalar FP8 conversions are
 * {@code __host__ __device__} and not callable from a {@code __tile_global__} function, so FP8 only
 * ever converts through {@code ct::element_cast} on tiles.
 */
public final class TileSpellings {

    static final String PRELUDE = """
            #include "cuda_tile.h"
            namespace ct = cuda::tiles;
            using namespace ct::literals;
            """;

    private static final Map<String, String> CPP = Map.of("F16", "__half", "BF16", "__nv_bfloat16", "F32", "float", "F64", "double", "TF32", "__nv_tf32", "FP8_E4M3", "__nv_fp8_e4m3",
            "FP8_E5M2", "__nv_fp8_e5m2", "S8", "signed char", "S32", "int", "PRED", "bool");

    private static final Map<String, String> OPERATORS = Map.ofEntries(Map.entry("add", "+"), Map.entry("sub", "-"), Map.entry("mul", "*"), Map.entry("div", "/"),
            Map.entry("bitwiseAnd", "&"), Map.entry("bitwiseOr", "|"), Map.entry("bitwiseXor", "^"), Map.entry("shiftLeft", "<<"), Map.entry("shiftRight", ">>"),
            Map.entry("logicalAnd", "&"), Map.entry("logicalOr", "|"), Map.entry("lessThan", "<"), Map.entry("lessOrEqual", "<="), Map.entry("greaterThan", ">"),
            Map.entry("greaterOrEqual", ">="), Map.entry("equalTo", "=="), Map.entry("notEqualTo", "!="));

    private static final Map<String, String> CALLS = Map.of("maximum", "max", "minimum", "min", "atan2", "atan2", "pow", "pow", "remainder", "remainder", "floorDiv", "floordiv",
            "ceilDiv", "ceildiv", "mulhi", "mulhi", "matmul", "matmul");

    private static final Map<String, String> REDUCTIONS = Map.ofEntries(Map.entry("sum", "sum"), Map.entry("max", "reduce_max"), Map.entry("min", "reduce_min"),
            Map.entry("prod", "prod"), Map.entry("reduceBitAnd", "reduce_bitand"), Map.entry("reduceBitOr", "reduce_bitor"), Map.entry("reduceBitXor", "reduce_bitxor"),
            Map.entry("allOf", "all_of"), Map.entry("anyOf", "any_of"), Map.entry("prefixSum", "partial_sum"), Map.entry("prefixProduct", "partial_prod"));

    private static final Map<String, String> ATOMICS = Map.of("add", "atomic_add", "sub", "atomic_sub", "min", "atomic_min", "max", "atomic_max", "and", "atomic_and", "or",
            "atomic_or", "xor", "atomic_xor", "exchange", "atomic_xchg");

    private static final String STRIDED_EXTENTS = "ct::extents<uint32_t, ct::dynamic_extent, ct::dynamic_extent>";

    private TileSpellings() {
    }

    static String cpp(String dtype) {
        return required(CPP, dtype, "element type");
    }

    /** A table entry that must exist: a missing one is an error, never the text "null". */
    private static String required(Map<String, String> table, String key, String what) {
        var value = table.get(key);
        if (value == null) {
            throw new CEmitter.EmitException("TC-E9001", "no CUDA Tile spelling for " + what + " " + key);
        }
        return value;
    }

    /** {@code ct::tile<float, ct::shape<64, 64>>}. */
    static String tileType(TileType t) {
        return "ct::tile<" + cpp(t.dtype()) + ", " + shapeType(t.shape()) + ">";
    }

    static String shapeType(List<Integer> shape) {
        return "ct::shape<" + shape.stream().map(String::valueOf).collect(Collectors.joining(", ")) + ">";
    }

    private static String shapeValue(List<Integer> shape) {
        return "ct::shape{" + shape.stream().map(n -> n + "_ic").collect(Collectors.joining(", ")) + "}";
    }

    private static boolean fp8(String dtype) {
        return dtype.startsWith("FP8");
    }

    private static String operand(String dtype, String text) {
        return fp8(dtype) ? "ct::element_cast<float>(" + text + ")" : text;
    }

    private static String result(String dtype, String expression) {
        return fp8(dtype) ? "ct::element_cast<" + cpp(dtype) + ">(" + expression + ")" : expression;
    }

    private static boolean integer(String dtype) {
        return dtype.equals("S32") || dtype.equals("S8");
    }

    /** The operations that can overflow. Signed overflow is undefined in CUDA Tile, and wraps in Java. */
    private static final Set<String> WRAPPING = Set.of("add", "sub", "mul", "sum", "prod", "prefixSum", "prefixProduct");

    private static boolean wraps(String op, String dtype) {
        return integer(dtype) && WRAPPING.contains(op);
    }

    private static String unsignedType(String dtype) {
        return dtype.equals("S8") ? "unsigned char" : "unsigned int";
    }

    /** An integer tile with its bits read as unsigned, so that arithmetic on it wraps. */
    private static String bits(String dtype, String text) {
        return "ct::element_bitcast<" + unsignedType(dtype) + ">(" + text + ")";
    }

    /** A scalar operand is a double in the API. It converts through the signed type: a negative double has no unsigned value. */
    private static String unsignedScalar(String dtype, String text) {
        return "(" + unsignedType(dtype) + ") (" + cpp(dtype) + ") (" + text + ")";
    }

    private static String signed(String dtype, String expression) {
        return "ct::element_bitcast<" + cpp(dtype) + ">(" + expression + ")";
    }

    /** Math.max and Math.min return NaN if an operand is NaN; ct::max and ct::min return the other operand by default. */
    private static String nanMode(String op, String dtype) {
        boolean minMax = op.equals("maximum") || op.equals("minimum") || op.equals("max") || op.equals("min");
        return minMax && !integer(dtype) ? ", ct::propagate_nan_t{}" : "";
    }

    private static TileType tile(Value v) {
        return (TileType) v.type();
    }

    /** A constant operand (an axis, a fill value): TileTyping guarantees it; anything else is an error, never 0. */
    static long intConstant(Value v) {
        return Constants.integer(v).orElseThrow(() -> new CEmitter.EmitException("TC-E3401", "a tile axis must be a compile-time constant"));
    }

    private static double floatConstant(Value v) {
        if (v instanceof Inst c && c.opcode() instanceof Opcode.ConstFloat(var d)) {
            return d;
        }
        if (v instanceof Inst c && c.opcode() instanceof Opcode.ConstInt(var n)) {
            return n;
        }
        throw new CEmitter.EmitException("TC-E3401", "a tile fill value must be a compile-time constant");
    }

    /** The kernel parameters (by name) the runtime found non-aliasing (attribute {@code noalias}). */
    static java.util.Set<String> noAliasParameters(uk.ac.manchester.tornado.tc.ir.Function f) {
        return f.attributes().stream().filter(a -> a.name().equals("noalias")).flatMap(a -> a.values().string("params").stream())
                .flatMap(text -> java.util.Arrays.stream(text.split(","))).map(String::trim).filter(t -> !t.isEmpty()).collect(Collectors.toSet());
    }

    /** {@code unsigned char *a} as {@code unsigned char *__restrict__ a}. */
    static String restrict(String declaration, String name) {
        return declaration.endsWith(name) ? declaration.substring(0, declaration.length() - name.length()) + "__restrict__ " + name : declaration;
    }

    private static volatile java.util.function.Supplier<String> rangeLoops = () -> "auto";

    private static volatile java.util.function.Supplier<String> globalHints = () -> "";

    /**
     * Where {@code tornado.cuda.tile.hints} ({@code key=value,...} for every tile kernel) is read from. The
     * runtime installs its flag; without it there are none.
     */
    public static void hintsFrom(java.util.function.Supplier<String> flag) {
        globalHints = java.util.Objects.requireNonNull(flag);
    }

    /**
     * Where {@code tornado.cuda.tile.range.loops} ({@code auto}, {@code always} or {@code never}) is read from.
     * The runtime installs its flag; without it, {@code auto} is used.
     */
    public static void rangeLoopsFrom(java.util.function.Supplier<String> flag) {
        rangeLoops = java.util.Objects.requireNonNull(flag);
    }

    /**
     * Whether a counted tile loop is emitted as a {@code ct::irange} loop. {@code auto} (the default): when it
     * multiplies 16-bit or narrower tiles. Measured on sm_89 (nvcc 13.3) with {@code __restrict__} arrays: an F16
     * GEMM (64 x 64 x 16 tiles) runs 64 -> 29.9 us at 1024 and 4.13 -> 1.75 ms at 4096 as a range loop (Babylon
     * HAT's spelling, and its speed), while an F32 GEMM runs 192 -> 238 us and 12.9 -> 14.4 ms, so it stays a
     * while loop. {@code always} / {@code never} override.
     */
    static boolean rangeLoop(boolean narrowMultiply) {
        return switch (rangeLoops.get()) {
            case "always" -> true;
            case "never" -> false;
            default -> narrowMultiply;
        };
    }

    /** 16-bit or narrower floating-point elements. */
    static boolean narrow(String dtype) {
        return dtype.equals("F16") || dtype.equals("BF16") || dtype.startsWith("FP8");
    }

    /** A CUDA Tile range loop header: {@code for (auto it : ct::irange(lo, hi))}. */
    static String rangeLoop(String iterator, String lo, String hi) {
        return "for (auto " + iterator + " : ct::irange(" + lo + ", " + hi + "))";
    }

    private static final Map<String, Integer> ELEMENT_BYTES = Map.of("F16", 2, "BF16", 2, "F32", 4, "F64", 8, "S8", 1, "S32", 4, "FP8_E4M3", 1, "FP8_E5M2", 1);

    /**
     * Whether a strided view {@code (array[, dtype], offset, rows, columns, row stride)} is contiguous with
     * constant extents and a 16-byte aligned constant element offset (the array's payload is 32-byte aligned).
     */
    private static boolean contiguousAligned(List<Value> values, int first, String dtype) {
        var offset = Constants.integer(values.get(first));
        var columns = Constants.integer(values.get(first + 2));
        var stride = Constants.integer(values.get(first + 3));
        var rows = Constants.integer(values.get(first + 1));
        var bytes = ELEMENT_BYTES.get(dtype);
        return bytes != null && offset.isPresent() && rows.isPresent() && columns.isPresent() && stride.isPresent() && columns.getAsLong() == stride.getAsLong()
                && (offset.getAsLong() * bytes) % 16 == 0;
    }

    private static boolean isConstant(Value v) {
        return v instanceof Inst c && (c.opcode() instanceof Opcode.ConstFloat || c.opcode() instanceof Opcode.ConstInt);
    }

    /** The axis order of a permute: an "order" immediate, or its constant axis operands. */
    private static String permutation(Inst inst, List<Value> values) {
        var order = inst.immediates().string("order");
        if (order.isPresent()) {
            return order.get().replace(",", ", ");
        }
        return values.subList(1, values.size()).stream().map(v -> Long.toString(intConstant(v))).collect(Collectors.joining(", "));
    }

    /**
     * A tile of element pointers for a gather or scatter: {@code base + offset + (rows * pitch + columns)}
     * over the broadcast {@code shape}. The appended operands start at {@code tail}: the array, then for
     * a strided view its element offset and row stride, for a plain rank-2 view its column extent. The
     * element offset is 32-bit {@code int} arithmetic: views of more than 2^31 - 1 elements are not
     * addressable this way (documented in tile-api.rst).
     */
    private static String elementPointers(Inst inst, List<String> ops, String dtype, int rank, int tail, List<Integer> shape) {
        boolean strided = inst.immediates().integer("strided").orElse(0L) == 1;
        var base = "reinterpret_cast<" + cpp(dtype) + " *>(" + ops.get(tail) + ")";
        if (strided) {
            base = "(" + base + " + " + ops.get(tail + 1) + ")";
        }
        var full = shapeType(shape) + "{}";
        String linear;
        if (rank == 1) {
            linear = "ct::broadcast(" + ops.get(1) + ", " + full + ")";
        } else {
            var pitch = strided ? ops.get(tail + 2) : ops.get(tail + 1);
            linear = "(ct::broadcast(" + ops.get(1) + ", " + full + ") * (int) (" + pitch + ") + ct::broadcast(" + ops.get(2) + ", " + full + "))";
        }
        return base + " + " + linear;
    }

    /** {@code tile} broadcast to {@code shape}: a mask narrower than the pointer tile (an extent of 1) is widened, as the masked pointer forms do not broadcast. */
    private static String broadcastTo(String tile, List<Integer> shape) {
        return "ct::broadcast(" + tile + ", " + shapeType(shape) + "{})";
    }

    /** A {@code ct::full} fill value in the tile's element type (it is part of the source, so it must fold). */
    private static String literal(String dtype, double value) {
        return switch (dtype) {
            case "S8", "S32" -> Long.toString((long) value);
            case "F64" -> Double.toString(value);
            default -> value + "f";
        };
    }

    private static String join(List<String> texts) {
        return String.join(", ", texts);
    }

    /**
     * The kernel's CUDA Tile hint attribute, {@code [[using cutile : hint(0, k = v, ...)]]}, or "" for none:
     * the kernel's own {@code tile.hint} calls ({@code TileContext.hintWorkerWarps}, {@code hintOccupancy}),
     * then {@code -Dtornado.cuda.tile.hints=k=v,...} for keys the kernel does not set. Hint keys are not
     * validated by the tile compiler, so only the API's keys come from kernels.
     */
    static String kernelHints(Function f) {
        var hints = new java.util.LinkedHashMap<String, String>();
        f.blocks().stream().flatMap(b -> b.insts().stream()).forEach(i -> {
            if (i.opcode() instanceof Opcode.Intrinsic(var name) && name.equals("tile.hint")) {
                var key = i.immediates().requireString("key");
                long value = Constants.integer(i.operand(0))
                        .orElseThrow(() -> new CEmitter.EmitException("TC-E3401", "the value of a tile hint (" + key + ") must be a compile-time constant"));
                var previous = hints.put(key, Long.toString(value));
                if (previous != null && !previous.equals(Long.toString(value))) {
                    throw new CEmitter.EmitException("TC-E3402", "conflicting values for tile hint " + key + ": " + previous + " and " + value);
                }
            }
        });
        var property = globalHints.get().strip();
        if (!property.isEmpty()) {
            for (var entry : property.split(",")) {
                var kv = entry.split("=", 2);
                if (kv.length == 2 && !kv[0].isBlank()) {
                    hints.putIfAbsent(kv[0].strip(), kv[1].strip());
                }
            }
        }
        if (hints.isEmpty()) {
            return "";
        }
        return "[[using cutile : hint(0, " + hints.entrySet().stream().map(e -> e.getKey() + " = " + e.getValue()).collect(Collectors.joining(", ")) + ")]]";
    }

    /** The C++ expression of tile intrinsic {@code name}; {@code ops} are the operand texts. */
    static String expression(String name, Inst inst, List<String> ops) {
        var values = inst.operands();
        var mathDx = MathDxSpellings.expression(name, inst, ops);
        if (mathDx.isPresent()) {
            return mathDx.get();
        }
        var type = inst.type() instanceof TileType t ? t : null;
        // A view's element type is an immediate, or else a DType operand after the array.
        int first = inst.immediates().has("elem") ? 1 : 2;
        if (name.equals("tile.view_strided") && contiguousAligned(values, first, type.dtype())) {
            // A strided view whose rows are contiguous (row stride = columns) at a 16-byte aligned constant
            // offset is an ordinary aligned tensor: the plain spelling keeps loads TMA eligible, where the
            // strided mapping hides the layout (a HAT F16 GEMM ran 5x slower that way).
            var pointer = "ct::assume_aligned(reinterpret_cast<" + cpp(type.dtype()) + " *>(" + ops.get(0) + ") + " + ops.get(first) + ", 16_ic)";
            return "ct::tensor_span{" + pointer + ", ct::extents{" + ops.get(first + 1) + ", " + ops.get(first + 2) + "}}";
        }
        if (name.equals("tile.view_strided")) {
            var pointer = "(reinterpret_cast<" + cpp(type.dtype()) + " *>(" + ops.get(0) + ") + " + ops.get(first) + ")";
            return "ct::tensor_span{" + pointer + ", ct::layout_strided_mapping<" + STRIDED_EXTENTS + ", " + STRIDED_EXTENTS + ">{" + STRIDED_EXTENTS + "{(uint32_t) "
                    + ops.get(first + 1) + ", (uint32_t) " + ops.get(first + 2) + "}, " + STRIDED_EXTENTS + "{(uint32_t) " + ops.get(first + 3) + ", 1u}}}";
        }
        if (name.equals("tile.view")) {
            // The payload is 32-byte aligned by the runtime: the hint keeps loads TMA eligible.
            return "ct::tensor_span{ct::assume_aligned(reinterpret_cast<" + cpp(type.dtype()) + " *>(" + ops.get(0) + "), 16_ic), ct::extents{" + join(ops.subList(first, ops.size()))
                    + "}}";
        }
        switch (name) {
            case "tile.bid" -> {
                return Intrinsics.fillImmediates("ct::bid().{dim|xyz}", inst.immediates());
            }
            case "tile.num_blocks" -> {
                return Intrinsics.fillImmediates("ct::num_blocks().{dim|xyz}", inst.immediates());
            }
            case "tile.partition" -> {
                return "ct::partition_view{" + ops.get(0) + ", " + shapeValue(type.shape()) + "}";
            }
            case "tile.load", "tile.load_masked" -> {
                return ops.get(0) + "." + (name.endsWith("masked") ? "load_masked(" : "load(") + join(ops.subList(1, ops.size())) + ")";
            }
            case "tile.atomic_load" -> {
                // atomic_load's memory-order parameter has no default.
                return ops.get(0) + ".atomic_load(ct::memory_order_relaxed_t{}, " + join(ops.subList(1, ops.size())) + ")";
            }
            case "tile.store", "tile.store_masked" -> {
                return ops.get(0) + "." + (name.endsWith("masked") ? "store_masked(" : "store(") + join(ops.subList(1, ops.size())) + ")";
            }
            case "tile.atomic_store" -> {
                return ops.get(0) + ".atomic_store(" + ops.get(1) + ", ct::memory_order_relaxed_t{}, " + join(ops.subList(2, ops.size())) + ")";
            }
            case "tile.zeros" -> {
                return "ct::full<" + tileType(type) + ">(" + literal(type.dtype(), 0) + ")";
            }
            case "tile.ones" -> {
                return "ct::full<" + tileType(type) + ">(" + literal(type.dtype(), 1) + ")";
            }
            case "tile.full" -> {
                // A constant fill folds into a literal; a run-time value (a kernel argument, a block
                // index) is converted to the element type, as ct::full takes any scalar.
                if (isConstant(values.get(1))) {
                    return "ct::full<" + tileType(type) + ">(" + literal(type.dtype(), floatConstant(values.get(1))) + ")";
                }
                if (fp8(type.dtype())) {
                    return "ct::element_cast<" + cpp(type.dtype()) + ">(ct::full<" + tileType(new TileType("F32", type.shape(), false)) + ">((float) (" + ops.get(1) + ")))";
                }
                return "ct::full<" + tileType(type) + ">((" + cpp(type.dtype()) + ") (" + ops.get(1) + "))";
            }
            case "tile.permute" -> {
                return "ct::permute(" + ops.get(0) + ", ct::dimension_map<" + permutation(inst, values) + ">{})";
            }
            case "tile.gather", "tile.gather_masked" -> {
                // gather(view, indices...[, mask, padding], array, offset|extent...): element pointers
                // from the index tiles, then a pointer-tile load (masked lanes read the padding).
                int rank = inst.immediates().requireInt("rank");
                var pointers = elementPointers(inst, ops, type.dtype(), rank, rank + 1 + (name.endsWith("masked") ? 2 : 0), type.shape());
                if (name.endsWith("masked")) {
                    var padding = "ct::full<" + tileType(type) + ">((" + cpp(type.dtype()) + ") (" + ops.get(rank + 2) + "))";
                    return "ct::load_masked(" + pointers + ", " + broadcastTo(ops.get(rank + 1), type.shape()) + ", " + padding + ")";
                }
                return "ct::load(" + pointers + ")";
            }
            case "tile.scatter", "tile.scatter_masked" -> {
                // scatter(view, indices..., values[, mask], array, offset|extent...)
                int rank = inst.immediates().requireInt("rank");
                var valuesType = tile(values.get(1 + rank));
                var viewType = tile(values.get(0));
                var pointers = elementPointers(inst, ops, viewType.dtype(), rank, rank + 2 + (name.endsWith("masked") ? 1 : 0), valuesType.shape());
                var stored = valuesType.dtype().equals(viewType.dtype()) ? ops.get(1 + rank) : "ct::element_cast<" + cpp(viewType.dtype()) + ">(" + ops.get(1 + rank) + ")";
                if (name.endsWith("masked")) {
                    return "ct::store_masked(" + pointers + ", " + stored + ", " + broadcastTo(ops.get(rank + 2), valuesType.shape()) + ")";
                }
                return "ct::store(" + pointers + ", " + stored + ")";
            }
            case "tile.iota" -> {
                // ct::iota has integer tiles only, and requires that the element type holds the last index.
                var indices = "ct::iota<" + tileType(new TileType("S32", type.shape(), false)) + ">()";
                return type.dtype().equals("S32") ? indices : "ct::element_cast<" + cpp(type.dtype()) + ">(" + indices + ")";
            }
            case "tile.broadcast", "tile.reshape" -> {
                return "ct::" + name.substring(5) + "(" + ops.get(0) + ", " + shapeType(type.shape()) + "{})";
            }
            case "tile.extract" -> {
                int rank = type.shape().size();
                return "ct::extract(" + ops.get(0) + ", " + shapeType(type.shape()) + "{}, " + join(ops.subList(1 + rank, ops.size())) + ")";
            }
            case "tile.select" -> {
                return "ct::select(" + join(ops) + ")";
            }
            case "tile.fma" -> {
                var d = type.dtype();
                if (integer(d)) {
                    // ct::fma has floating-point tiles only.
                    return signed(d, bits(d, ops.get(0)) + " * " + bits(d, ops.get(1)) + " + " + bits(d, ops.get(2)));
                }
                return result(d, "ct::fma(" + operand(d, ops.get(0)) + ", " + operand(d, ops.get(1)) + ", " + operand(d, ops.get(2)) + ")");
            }
            case "tile.mma" -> {
                return "ct::mma(" + join(ops) + ")";
            }
            case "tile.scale" -> {
                var d = type.dtype();
                if (fp8(d)) {
                    // The factor rounds to FP8 like any other operand, through a float tile.
                    var factor = "ct::full<" + tileType(new TileType("F32", type.shape(), false)) + ">((float) (" + ops.get(1) + "))";
                    return result(d, operand(d, ops.get(0)) + " * " + operand(d, result(d, factor)));
                }
                if (integer(d)) {
                    return signed(d, bits(d, ops.get(0)) + " * " + unsignedScalar(d, ops.get(1)));
                }
                return ops.get(0) + " * (" + cpp(d) + ") " + ops.get(1);
            }
            case "tile.cast" -> {
                if (tile(values.get(0)).dtype().equals(type.dtype())) {
                    return ops.get(0); // a cast to the tile's own element type (a front end's implicit conversion)
                }
                return "ct::element_cast<" + cpp(type.dtype()) + ">(" + ops.get(0) + ")";
            }
            case "tile.bitcast" -> {
                return "ct::element_bitcast<" + cpp(type.dtype()) + ">(" + ops.get(0) + ")";
            }
            case "tile.concat" -> {
                return "ct::cat(" + ops.get(0) + ", " + ops.get(1) + ", " + intConstant(values.get(2)) + "_ic)";
            }
            default -> {
            }
        }
        if (name.startsWith("tile.binary.")) {
            var op = name.substring("tile.binary.".length());
            var d = tile(values.get(0)).dtype();
            if (CALLS.containsKey(op)) {
                var call = "ct::" + required(CALLS, op, "call") + "(" + operand(d, ops.get(0)) + ", " + operand(d, ops.get(1)) + nanMode(op, d) + ")";
                return op.equals("matmul") ? "ct::matmul(" + ops.get(0) + ", " + ops.get(1) + ")" : result(d, call);
            }
            if (wraps(op, d)) {
                return signed(d, bits(d, ops.get(0)) + " " + required(OPERATORS, op, "operator") + " " + bits(d, ops.get(1)));
            }
            // Java uses the low five bits of a shift count; a tile shift by 32 or more gives 0 or the sign.
            var right = op.startsWith("shift") ? "(" + ops.get(1) + " & (" + cpp(d) + ") 31)" : operand(d, ops.get(1));
            var expression = operand(d, ops.get(0)) + " " + required(OPERATORS, op, "operator") + " " + right;
            return op.startsWith("logical") ? expression : result(d, expression);
        }
        if (name.startsWith("tile.binary_scalar.")) {
            // tile op scalar (reversed=1: scalar op tile); the scalar takes the tile's element type.
            var op = name.substring("tile.binary_scalar.".length());
            var d = tile(values.get(0)).dtype();
            var scalar = "(" + (fp8(d) ? "float" : cpp(d)) + ") (" + ops.get(1) + ")";
            boolean reversed = inst.immediates().integer("reversed").orElse(0L) == 1;
            if (CALLS.containsKey(op)) {
                var call = "ct::" + required(CALLS, op, "call") + "(" + (reversed ? scalar + ", " + operand(d, ops.get(0)) : operand(d, ops.get(0)) + ", " + scalar) + nanMode(op, d) + ")";
                return result(d, call);
            }
            var operator = " " + required(OPERATORS, op, "operator") + " ";
            if (wraps(op, d)) {
                var number = unsignedScalar(d, ops.get(1));
                return signed(d, reversed ? number + operator + bits(d, ops.get(0)) : bits(d, ops.get(0)) + operator + number);
            }
            return result(d, reversed ? scalar + operator + operand(d, ops.get(0)) : operand(d, ops.get(0)) + operator + scalar);
        }
        if (name.startsWith("tile.compare.")) {
            var d = tile(values.get(0)).dtype();
            return operand(d, ops.get(0)) + " " + required(OPERATORS, name.substring("tile.compare.".length()), "comparison") + " " + operand(d, ops.get(1));
        }
        if (name.startsWith("tile.compare_scalar.")) {
            // FP8 tiles have no comparison operators: compare in float against the unrounded scalar.
            var d = tile(values.get(0)).dtype();
            return operand(d, ops.get(0)) + " " + required(OPERATORS, name.substring("tile.compare_scalar.".length()), "comparison") + " (" + (fp8(d) ? "float" : cpp(d)) + ") "
                    + ops.get(1);
        }
        if (name.startsWith("tile.unary.")) {
            var op = name.substring("tile.unary.".length());
            var d = tile(values.get(0)).dtype();
            if (op.equals("abs") && integer(d)) {
                // ct::abs of the smallest integer is undefined; Math.abs returns it unchanged.
                return "ct::max(" + ops.get(0) + ", " + signed(d, "(" + unsignedType(d) + ") 0 - " + bits(d, ops.get(0))) + ")";
            }
            return switch (op) {
                case "bitwiseNot" -> "~" + ops.get(0);
                case "logicalNot" -> "!" + ops.get(0);
                case "isNaN" -> "ct::isnan(" + ops.get(0) + ")";
                case "isInfinite" -> "ct::isinf(" + ops.get(0) + ")";
                case "transpose" -> "ct::transpose(" + ops.get(0) + ")";
                default -> result(d, "ct::" + op + "(" + operand(d, ops.get(0)) + ")");
            };
        }
        if (name.startsWith("tile.reduce.")) {
            var op = name.substring("tile.reduce.".length());
            var d = tile(values.get(0)).dtype();
            if (wraps(op, d)) {
                return signed(d, "ct::" + required(REDUCTIONS, op, "reduction") + "(" + bits(d, ops.get(0)) + ", " + intConstant(values.get(1)) + "_ic)");
            }
            var call = "ct::" + required(REDUCTIONS, op, "reduction") + "(" + operand(d, ops.get(0)) + ", " + intConstant(values.get(1)) + "_ic" + nanMode(op, d) + ")";
            return d.equals("PRED") ? call : result(d, call);
        }
        if (name.startsWith("tile.atomic.")) {
            // tile.atomic.<op>(view, tile, block indices..., buffer, row extent): CUDA Tile has no
            // read-modify-write on a partition view, so the element pointers are built from iotas.
            var view = tile(values.get(0));
            var shape = view.shape();
            int rank = shape.size();
            var base = "reinterpret_cast<" + cpp(view.dtype()) + " *>(" + ops.get(2 + rank) + ")";
            String pointers;
            if (rank == 1) {
                pointers = base + " + (ct::iota<" + tileType(new TileType("S32", shape, false)) + ">() + " + ops.get(2) + " * " + shape.get(0) + ")";
            } else {
                var full = shapeType(shape) + "{}";
                var rows = "ct::broadcast(ct::iota<" + tileType(new TileType("S32", List.of(shape.get(0), 1), false)) + ">(), " + full + ")";
                var columns = "ct::broadcast(ct::iota<" + tileType(new TileType("S32", List.of(1, shape.get(1)), false)) + ">(), " + full + ")";
                pointers = base + " + ((" + rows + " + " + ops.get(2) + " * " + shape.get(0) + ") * " + ops.get(3 + rank) + " + (" + columns + " + " + ops.get(3) + " * " + shape.get(1)
                        + "))";
            }
            return "ct::" + required(ATOMICS, name.substring("tile.atomic.".length()), "atomic") + "(" + pointers + ", " + ops.get(1) + ", ct::memory_order_relaxed_t{}, ct::thread_scope_device_t{})";
        }
        throw new CEmitter.EmitException("TC-E3403", "no CUDA Tile spelling for " + name);
    }
}
