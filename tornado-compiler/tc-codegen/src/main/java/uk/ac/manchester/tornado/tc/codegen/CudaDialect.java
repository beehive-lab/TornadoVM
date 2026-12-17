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

import uk.ac.manchester.tornado.tc.ir.ApiTypes;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import uk.ac.manchester.tornado.tc.ir.AddressSpace;
import uk.ac.manchester.tornado.tc.ir.TileLibrary;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps.Dialect;

/** CUDA C++ for NVRTC (and CUDA Tile C++ for nvcc). Address spaces are implicit in pointers. */
final class CudaDialect implements CDialect {

    private static final String ABI_PARAMETERS = "long long *_kernel_context, unsigned char *_constant_region, unsigned char *_local_region, int *_atomics";

    @Override
    public Dialect id() {
        return Dialect.CUDA;
    }

    @Override
    public boolean unrollHints() {
        return true;
    }

    @Override
    public String integerName(int bits) {
        return switch (bits) {
            case 1 -> "bool";
            case 8 -> "signed char"; // Java byte; plain char's signedness is implementation-defined
            case 16 -> "short";
            case 32 -> "int";
            default -> "long long";
        };
    }

    @Override
    public String unsignedName(int bits) {
        return switch (bits) {
            case 8 -> "unsigned char";
            case 16 -> "unsigned short";
            case 64 -> "unsigned long long";
            default -> "unsigned int";
        };
    }

    @Override
    public String longSuffix() {
        return "LL";
    }

    @Override
    public String kernelPrefix(boolean tiles) {
        // A TileContext kernel is CUDA Tile C++, compiled by nvcc (the runtime looks for __tile_global__).
        return tiles ? "extern \"C\" __tile_global__ void " : "extern \"C\" __global__ void ";
    }

    @Override
    public String abiParameters() {
        return ABI_PARAMETERS;
    }

    @Override
    public String abiArguments() {
        return "_kernel_context, _constant_region, _local_region, _atomics";
    }

    @Override
    public String functionPrefix() {
        return "__device__ static ";
    }

    /** Above 48 KB per block, local arrays need dynamic shared memory (up to the device's opt-in limit). */
    @Override
    public Optional<String> dynamicSharedBuffer(String name, int alignment) {
        return Optional.of("extern __shared__ __align__(" + alignment + ") unsigned char " + name + "[];");
    }

    @Override
    public String arrayQualifier(AddressSpace space) {
        return space == AddressSpace.SHARED ? "__shared__ " : "";
    }

    /** A function-scope static: initialised once with the module, not per thread. */
    @Override
    public Optional<String> tableQualifier() {
        return Optional.of("static const ");
    }

    @Override
    public String pointee(AddressSpace space, String element) {
        return element; // generic addressing: CUDA pointers carry no address space
    }

    @Override
    public Optional<String> typeName(Type type, Set<Feature> features) {
        return switch (type) {
            case Type.ObjectType o when o.equals(ApiTypes.MATRIX_FRAGMENT_A) -> Optional.of("tc_frag_a");
            case Type.ObjectType o when o.equals(ApiTypes.MATRIX_FRAGMENT_B) -> Optional.of("tc_frag_b");
            case Type.ObjectType o when o.equals(ApiTypes.MATRIX_FRAGMENT_ACC) -> Optional.of("tc_frag_acc");
            case Type.FloatType f when f.kind() == Type.FloatType.Kind.F16 -> {
                features.add(Feature.HALF);
                yield Optional.of("half");
            }
            case Type.FloatType f when f.kind() == Type.FloatType.Kind.BF16 -> {
                features.add(Feature.BFLOAT16);
                yield Optional.of("__nv_bfloat16");
            }
            case Type.VectorType(var element, var length) when element.equals(Type.F16) && length == 2 -> {
                features.add(Feature.HALF);
                yield Optional.of("half2");
            }
            // CUDA has no half4: an 8-byte-aligned struct of four halves, lanes x..w (see preamble).
            case Type.VectorType(var element, var length) when element.equals(Type.F16) && length == 4 -> {
                features.add(Feature.HALF);
                features.add(Feature.HALF4);
                yield Optional.of("half4");
            }
            // Register vectors (tensor-core fragments): the CUDA built-in vector types; charN lanes are signed char.
            case Type.VectorType(var element, var length) when length >= 2 && length <= 4 && element instanceof Type.IntType(var bits) && bits > 1 ->
                Optional.of((bits == 8 ? "char" : bits == 16 ? "short" : bits == 32 ? "int" : "longlong") + length);
            case Type.VectorType(var element, var length) when length >= 2 && length <= 4 && (element.equals(Type.F32) || element.equals(Type.F64)) ->
                Optional.of((element.equals(Type.F32) ? "float" : "double") + length);
            default -> Optional.empty();
        };
    }

    @Override
    public String vector(String typeName, List<String> lanes) {
        return "make_" + typeName + "(" + String.join(", ", lanes) + ")";
    }

    @Override
    public String bitcast(Type from, Type to, Set<Feature> features) {
        if (from.equals(Type.F16) || to.equals(Type.F16)) {
            features.add(Feature.HALF);
        }
        return switch (from.text() + "->" + to.text()) {
            case "f32->i32" -> "__float_as_int";
            case "i32->f32" -> "__int_as_float";
            case "f64->i64" -> "__double_as_longlong";
            case "i64->f64" -> "__longlong_as_double";
            case "f16->i16" -> "__half_as_short";
            case "i16->f16" -> "__short_as_half";
            default -> throw new CEmitter.EmitException("TC-E4001", "bitcast " + from.text() + " to " + to.text() + " is not supported on CUDA yet");
        };
    }

    @Override
    public String saturatingToInt(Type from, Type to, Set<Feature> features) {
        // The CUDA round-toward-zero conversions saturate; only __float2int_rz maps NaN to 0, so the
        // emitter tests NaN first for the others (see CEmitter, F2I_SAT).
        if (from.equals(Type.F16)) {
            features.add(Feature.HALF);
            return to.equals(Type.I64) ? "__half2ll_rz" : "__half2int_rz";
        }
        return (from.equals(Type.F64) ? "__double2" : "__float2") + (to.equals(Type.I64) ? "ll_rz" : "int_rz");
    }

    @Override
    public Optional<String> convertTo(Type from, Type to, String value, Set<Feature> features) {
        boolean fromDouble = from.equals(Type.F64);
        if (to.equals(Type.F16)) {
            features.add(Feature.HALF);
            return Optional.of((fromDouble ? "__double2half(" : "__float2half_rn(") + value + ")");
        }
        if (to.equals(Type.BF16)) {
            features.add(Feature.BFLOAT16);
            return Optional.of((fromDouble ? "__double2bfloat16(" : "__float2bfloat16_rn(") + value + ")");
        }
        return Optional.empty();
    }

    /** CUDA Tile C++ ({@link TileSpellings}), compiled by nvcc. */
    @Override
    public String tileExpression(String name, uk.ac.manchester.tornado.tc.ir.Inst inst, List<String> operands) {
        return TileSpellings.expression(name, inst, operands);
    }

    @Override
    public String tileType(Type.TileType type) {
        return TileSpellings.tileType(type);
    }

    @Override
    public String unreachable() {
        return "__builtin_unreachable();";
    }

    /**
     * Grid = ceil(global / local) per dimension (a global size of 1 is one block); the child gets its
     * parent's ABI regions; TAIL and FIRE_AND_FORGET use the CUDA named streams; a failed launch is
     * reported and, with --threadInfo, the launching thread prints the host's "Task info" block.
     */
    @Override
    public List<String> deviceLaunch(Launch l, Set<String> helpers) {
        var stream = switch (l.mode()) {
            case "tail" -> ", 0, cudaStreamTailLaunch";
            case "fire_and_forget" -> ", 0, cudaStreamFireAndForget";
            default -> "";
        };
        var grid = new ArrayList<String>();
        for (int d = 0; d < 3; d++) {
            var c = "xyz".charAt(d);
            grid.add(l.global().get(d).equals("1") ? "1" : "(" + l.globalAsUnsigned().get(d) + " + _dp_block." + c + " - 1) / _dp_block." + c);
        }
        var args = new StringBuilder(abiArguments());
        l.arguments().forEach(a -> args.append(", ").append(a));
        helpers.add("tc_device_launch_check");
        return List.of("dim3 _dp_block(" + String.join(", ", l.local()) + ");",
                "dim3 _dp_grid(" + String.join(", ", grid) + ");",
                CEmitter.deviceKernelEntry(l.child()) + "<<<_dp_grid, _dp_block" + stream + ">>>(" + args + ");",
                "tc_device_launch_check(_kernel_context, \"" + l.shortName() + "\", \"" + l.reportLabel() + "\", " + String.join(", ", l.global()) + ", _dp_grid, _dp_block);");
    }

    @Override
    public List<String> preamble(Set<Feature> features) {
        var lines = new ArrayList<String>();
        if (features.contains(Feature.TILES)) {
            lines.add(TileSpellings.PRELUDE.strip());
            var libraries = new ArrayList<TileLibrary.Library>();
            if (features.contains(Feature.MATHDX_CUSOLVERDX)) {
                libraries.add(TileLibrary.Library.CUSOLVERDX);
            }
            if (features.contains(Feature.MATHDX_CUBLASDX)) {
                libraries.add(TileLibrary.Library.CUBLASDX);
            }
            if (features.contains(Feature.MATHDX_CUFFTDX)) {
                libraries.add(TileLibrary.Library.CUFFTDX);
            }
            lines.addAll(TileSpellings.libraryPrelude(libraries));
        }
        // cuda_fp8.h builds on cuda_fp16.h.
        if (features.contains(Feature.HALF) || features.contains(Feature.FP8)) {
            lines.add("#include <cuda_fp16.h>");
        }
        if (features.contains(Feature.HALF4)) {
            lines.add("struct __align__(8) half4 { half x, y, z, w; };");
            lines.add("static __device__ __forceinline__ half4 make_half4(half x, half y, half z, half w) { half4 v; v.x = x; v.y = y; v.z = z; v.w = w; return v; }");
        }
        if (features.contains(Feature.BFLOAT16)) {
            lines.add("#include <cuda_bf16.h>");
        }
        if (features.contains(Feature.FP8)) {
            lines.add("#include <cuda_fp8.h>");
        }
        return lines;
    }

    /**
     * NVRTC contracts {@code a * b + c} unless it is given {@code --fmad=false}, and has no pragma to
     * forbid it in the source. The runtime adds the flag for a strict plan, but source printed by
     * {@code tc emit} is compiled by whoever takes it (cudf's JIT, say) with their own flags, so the
     * source has to be strict by itself: the {@code _rn} multiplies are never contracted.
     */
    @Override
    public Optional<String> strictMultiply(boolean dbl) {
        return Optional.of(dbl ? "__dmul_rn" : "__fmul_rn");
    }

    /**
     * As for {@code float}, a half product may be contracted with an add into {@code __hfma} unless
     * the plan is strict: {@code __hadd}, {@code __hsub} and {@code __hmul} let nvcc fuse them
     * (cuda_fp16.h), the {@code _rn} forms used under {@link Feature#NO_CONTRACT} never do, so a strict
     * plan rounds after every operation as Java's HalfFloat does.
     */
    @Override
    public Optional<String> halfArithmetic(String op, Set<Feature> features) {
        return Optional.of(features.contains(Feature.NO_CONTRACT) ? roundedHalfArithmetic(op) : switch (op) {
            case "+" -> "__hadd";
            case "-" -> "__hsub";
            default -> "__hmul";
        });
    }

    /** The {@code _rn} form of a half {@code +}, {@code -} or {@code *}: correctly rounded, never contracted into {@code __hfma}. */
    static String roundedHalfArithmetic(String op) {
        return switch (op) {
            case "+" -> "__hadd_rn";
            case "-" -> "__hsub_rn";
            default -> "__hmul_rn";
        };
    }
}
