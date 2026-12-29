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

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps.Dialect;

/**
 * The intrinsic registry: one row per TC intrinsic, with a source template per dialect and, where
 * the spelling depends on it, per result type. Templates use {@code $0}, {@code $1}, ... for operands.
 * Spellings come from the vendor specifications (CUDA C++ Programming Guide, OpenCL C 3.0, Metal
 * Shading Language Specification), never from another compiler's tables. A template may name a
 * Java-semantics helper from {@link Helpers}; the emitter then adds that helper to the preamble.
 */
public final class Intrinsics {

    /** One spelling: the template and the helper it needs, if any. */
    public record Spelling(String template, Optional<String> helper) {
        static Spelling of(String template) {
            return new Spelling(template, Optional.empty());
        }

        static Spelling withHelper(String template, String helper) {
            return new Spelling(template, Optional.of(helper));
        }
    }

    private record Key(String name, Dialect dialect, String type) {
    }

    private static final Map<Key, Spelling> TABLE = new HashMap<>();

    static {
        // Thread indexing (KernelContext and @Parallel lowering).
        // {dim|xyz}: the dimension immediate as x, y or z.
        cuda("tornado.thread_id.global", "(int) (blockIdx.{dim|xyz} * blockDim.{dim|xyz} + threadIdx.{dim|xyz})");
        cuda("tornado.thread_id.local", "(int) threadIdx.{dim|xyz}");
        cuda("tornado.group_id", "(int) blockIdx.{dim|xyz}");
        cuda("tornado.group_size.local", "(int) blockDim.{dim|xyz}");
        cuda("tornado.group_count", "(int) gridDim.{dim|xyz}");
        cuda("tornado.global_size", "(int) (gridDim.{dim|xyz} * blockDim.{dim|xyz})");
        // Warp operations: every lane of the warp takes part (full mask). simdSum is a butterfly (XOR)
        // reduction, so every lane receives the sum.
        TABLE.put(new Key("tornado.simd.sum", Dialect.CUDA, ""), Spelling.withHelper("tc_warp_sum($0)", "tc_warp_sum"));
        cuda("tornado.simd.shuffle_down", "__shfl_down_sync(0xffffffffu, $0, $1)");
        cuda("tornado.simd.shuffle", "__shfl_sync(0xffffffffu, $0, $1)");
        cuda("tornado.simd.broadcast_first", "__shfl_sync(0xffffffffu, $0, 0)");
        cuda("tornado.simd.any", "(__any_sync(0xffffffffu, $0) != 0)");
        cuda("tornado.simd.all", "(__all_sync(0xffffffffu, $0) != 0)");
        cuda("tornado.simd.ballot", "(int) __ballot_sync(0xffffffffu, $0)");
        // Lanes of a register vector (vector types, fragment element reads at a constant index), and
        // a vector with one lane replaced (setX on a vector value).
        cuda("tornado.vector.lane", "$0.{lane|xyzw}");
        TABLE.put(new Key("tornado.vector.insert", Dialect.CUDA, ""), Spelling.withHelper("tc_with_{lane|xyzw}($0, $1)", "tc_with"));
        // A vector at consecutive floats: one 64/128-bit access when the address is aligned for it,
        // lane by lane otherwise (Java allows any element index).
        for (int n : new int[] { 2, 4 }) {
            String vec = new Type.VectorType(Type.F32, n).text();
            TABLE.put(new Key("tornado.vector.load", Dialect.CUDA, vec), Spelling.withHelper("tc_vload_float" + n + "((const char *) ($0) + ($1))", "tc_vload_float" + n));
            TABLE.put(new Key("tornado.vector.store", Dialect.CUDA, vec), Spelling.withHelper("tc_vstore_float" + n + "((char *) ($0) + ($1), $2)", "tc_vstore_float" + n));
        }
        // AtomicInteger counters: slot $0 of the kernel's atomics region (AtomicSlots), operand $1.
        cuda("tornado.atomic_int.add_get", "atomicAdd(&_atomics[$0], $1) + $1");
        cuda("tornado.atomic_int.get_add", "atomicAdd(&_atomics[$0], $1)");
        cuda("tornado.atomic_int.sub_get", "atomicSub(&_atomics[$0], $1) - $1");
        cuda("tornado.atomic_int.get_sub", "atomicSub(&_atomics[$0], $1)");
        cuda("tornado.atomic_int.get", "((volatile int *) _atomics)[$0]");
        cuda("tornado.atomic_int.set", "atomicExch(&_atomics[$0], $1)");
        // Tensor cores, m16n8k16 (PTX ISA fragment layouts); helpers written from the PTX ISA.
        TABLE.put(new Key("tornado.mma.fragment", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_fragment($0)", "tc_mma_fragment"));
        TABLE.put(new Key("tornado.mma.load_a", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_a((const int *) $0, $1, 2)", "tc_mma_load_a"));
        TABLE.put(new Key("tornado.mma.load_b", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_b((const int *) $0, $1)", "tc_mma_load_b"));
        // From registers: the fragment is the int4 / int2 mma.sync reads, built from its lanes.
        TABLE.put(new Key("tornado.mma.fragment_a", Dialect.CUDA, ""), Spelling.of("make_int4($0, $1, $2, $3)"));
        TABLE.put(new Key("tornado.mma.fragment_b", Dialect.CUDA, ""), Spelling.of("make_int2($0, $1)"));
        // With a byte offset: the tile base moves by that many bytes (a warp's sub-tile).
        TABLE.put(new Key("tornado.mma.load_a.global", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_a_global((const unsigned short *) ($0), $1, $2, $3)", "tc_mma_load_a_global"));
        TABLE.put(new Key("tornado.mma.load_b.global", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_b_global((const unsigned short *) ($0), $1, $2, $3)", "tc_mma_load_b_global"));
        // Column-major sources (element (r, c) at [row + r + (col + c) * ld]), for model frontends (HAT's Tensor).
        TABLE.put(new Key("tornado.mma.load_a.global_col", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_a_global_col((const unsigned short *) ($0), $1, $2, $3)", "tc_mma_load_a_global_col"));
        TABLE.put(new Key("tornado.mma.load_b.global_col", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_b_global_col((const unsigned short *) ($0), $1, $2, $3)", "tc_mma_load_b_global_col"));
        TABLE.put(new Key("tornado.mma.load_a.offset", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_a((const int *) ((const char *) $0 + $2), $1, 2)", "tc_mma_load_a"));
        TABLE.put(new Key("tornado.mma.load_b.offset", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_b((const int *) ((const char *) $0 + $2), $1)", "tc_mma_load_b"));
        // Swizzled B tiles (fp16, stride-32 permutation: byte b -> b ^ (((b >> 7) & 7) << 4)).
        TABLE.put(new Key("tornado.mma.load_b.swizzled", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_b_swizzled($0, $1, 0)", "tc_mma_load_b_swizzled"));
        TABLE.put(new Key("tornado.mma.load_b.swizzled.offset", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_b_swizzled($0, $1, $2)", "tc_mma_load_b_swizzled"));
        TABLE.put(new Key("tornado.mma.store_b.swizzled", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_store_b_swizzled($0, $1, $2, $3, $4, $5)", "tc_mma_store_b_swizzled"));
        // int8: m16n8k32, s8 inputs, s32 accumulators; tiles hold k one-byte elements per row.
        TABLE.put(new Key("tornado.mma.fragment_int", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_fragment_int($0)", "tc_mma_fragment_int"));
        TABLE.put(new Key("tornado.mma.load_a_s8", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_a((const int *) $0, $1, 1)", "tc_mma_load_a"));
        TABLE.put(new Key("tornado.mma.load_a_s8.offset", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_a((const int *) ((const char *) $0 + $2), $1, 1)", "tc_mma_load_a"));
        TABLE.put(new Key("tornado.mma.load_b_s8", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_b((const int *) $0, $1)", "tc_mma_load_b"));
        TABLE.put(new Key("tornado.mma.load_b_s8.offset", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_b((const int *) ((const char *) $0 + $2), $1)", "tc_mma_load_b"));
        TABLE.put(new Key("tornado.mma.m16n8k32_s8", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_m16n8k32_s8($0, $1, $2)", "tc_mma_m16n8k32_s8"));
        TABLE.put(new Key("tornado.mma.store_int", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_store_int($0, (int *) ($1), $2, $3, $4)", "tc_mma_store_int"));
        TABLE.put(new Key("tornado.mma.m16n8k16_bf16", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_m16n8k16_bf16($0, $1, $2)", "tc_mma_m16n8k16_bf16"));
        // TF32 m16n8k8: f32 tiles read as ldmatrix b16 pairs (A row-major, B n-major), each value rounded to TF32.
        TABLE.put(new Key("tornado.mma.load_a_tf32", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_a_tf32((const int *) ((const char *) $0 + $2), $1)", "tc_mma_load_a_tf32"));
        TABLE.put(new Key("tornado.mma.load_b_tf32", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_b_tf32((const int *) ((const char *) $0 + $2), $1)", "tc_mma_load_b_tf32"));
        TABLE.put(new Key("tornado.mma.fragment_a_tf32", Dialect.CUDA, ""), Spelling.withHelper("make_int4(tc_tf32($0), tc_tf32($1), tc_tf32($2), tc_tf32($3))", "tc_tf32"));
        TABLE.put(new Key("tornado.mma.fragment_b_tf32", Dialect.CUDA, ""), Spelling.withHelper("make_int2(tc_tf32($0), tc_tf32($1))", "tc_tf32"));
        TABLE.put(new Key("tornado.mma.m16n8k8_tf32", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_m16n8k8_tf32($0, $1, $2)", "tc_mma_m16n8k8_tf32"));
        TABLE.put(new Key("tornado.mma.round_local_tf32", Dialect.CUDA, ""), Spelling.withHelper("tc_round_local_tf32((float *) $0 + $1)", "tc_round_local_tf32"));
        TABLE.put(new Key("tornado.mma.load_a_tf32.unrounded", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_a_tf32_raw((const int *) $0, $2, $1 * 4, 0)", "tc_mma_load_a_tf32_raw"));
        TABLE.put(new Key("tornado.mma.load_a_tf32.unrounded.swizzled", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_a_tf32_raw((const int *) $0, $2, $1 * 4, 1)", "tc_mma_load_a_tf32_raw"));
        TABLE.put(new Key("tornado.mma.fragment_b_tf32.unrounded", Dialect.CUDA, ""), Spelling.of("make_int2(__float_as_int($0), __float_as_int($1))"));
        TABLE.put(new Key("tornado.mma.load_a.swizzled", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_a_swz((const int *) $0, $2, $1 * 2)", "tc_mma_load_a_swz"));
        TABLE.put(new Key("tornado.mma.load_a_tf32.swizzled", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_a_tf32_swz((const int *) $0, $2, $1 * 4)", "tc_mma_load_a_tf32_swz"));
        TABLE.put(new Key("tornado.mma.load_b.pair", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_b_pair((const int *) ((const char *) $0 + $2), $1)", "tc_mma_load_b_pair"));
        TABLE.put(new Key("tornado.mma.load_b.pair.swizzled", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_load_b_pair_swz((const int *) $0, $2, $1 * 2)", "tc_mma_load_b_pair_swz"));
        TABLE.put(new Key("tornado.mma.pair_low", Dialect.CUDA, ""), Spelling.of("make_int2(($0).x, ($0).y)"));
        TABLE.put(new Key("tornado.mma.pair_high", Dialect.CUDA, ""), Spelling.of("make_int2(($0).z, ($0).w)"));
        // The same split for TF32 B pairs, named apart so that HIP allows it without matrix cores, as the rest of TF32.
        TABLE.put(new Key("tornado.mma.pair_low_tf32", Dialect.CUDA, ""), Spelling.of("make_int2(($0).x, ($0).y)"));
        TABLE.put(new Key("tornado.mma.pair_high_tf32", Dialect.CUDA, ""), Spelling.of("make_int2(($0).z, ($0).w)"));
        TABLE.put(new Key("tornado.local.load_float4", Dialect.CUDA, ""), Spelling.of("(*(const float4 *) ((const float *) ($0) + ($1)))"));
        TABLE.put(new Key("tornado.local.load_float4", Dialect.OPENCL, ""), Spelling.of("(*(__local const float4 *) ((__local const float *) ($0) + ($1)))"));
        TABLE.put(new Key("tornado.local.load_float4", Dialect.METAL, ""), Spelling.of("(*(threadgroup const float4 *) ((threadgroup const float *) ($0) + ($1)))"));
        TABLE.put(new Key("tornado.mma.m16n8k32_e4m3", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_m16n8k32_e4m3($0, $1, $2)", "tc_mma_m16n8k32_e4m3"));
        TABLE.put(new Key("tornado.mma.m16n8k32_e5m2", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_m16n8k32_e5m2($0, $1, $2)", "tc_mma_m16n8k32_e5m2"));
        TABLE.put(new Key("tornado.mma.m16n8k16", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_m16n8k16($0, $1, $2)", "tc_mma_m16n8k16"));
        TABLE.put(new Key("tornado.mma.store", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_store($0, (float *) ($1), $2, $3, $4)", "tc_mma_store"));
        TABLE.put(new Key("tornado.mma.store_col", Dialect.CUDA, ""), Spelling.withHelper("tc_mma_store_col($0, (float *) ($1), $2, $3, $4)", "tc_mma_store_col"));
        // Atomics: $&0 is the address of the element ($0 is its pointer); typed by the value.
        for (var t : List.of("i32", "i64", "f32", "f64")) {
            cudaTyped("tornado.atomic.add", t, t.equals("i64") ? "atomicAdd((unsigned long long *) $&0, (unsigned long long) $1)" : "atomicAdd($&0, $1)");
        }
        cudaTyped("tornado.atomic.cas", "i32", "atomicCAS($&0, $1, $2)");
        cudaTyped("tornado.atomic.exchange", "i32", "atomicExch($&0, $1)");
        cudaTyped("tornado.atomic.min", "i32", "atomicMin($&0, $1)");
        cudaTyped("tornado.atomic.min", "i64", "atomicMin((long long *) $&0, (long long) $1)");
        cudaTyped("tornado.atomic.max", "i32", "atomicMax($&0, $1)");
        // cp.async (sm_80+) of a 4- or 16-byte slot into a shared int[]; the source index counts elements of elem_bytes each.
        TABLE.put(new Key("tornado.async_copy", Dialect.CUDA, ""),
                Spelling.withHelper("tc_cp_async_{bytes}((int *) $0 + $1, (const char *) $2 + (long long) $3 * {elem_bytes})", "tc_cp_async_{bytes}"));
        TABLE.put(new Key("tornado.async_copy.commit", Dialect.CUDA, ""), Spelling.withHelper("tc_cp_async_commit()", "tc_cp_async_commit"));
        TABLE.put(new Key("tornado.async_copy.wait", Dialect.CUDA, ""), Spelling.withHelper("tc_cp_async_wait($0)", "tc_cp_async_wait"));
        // DP4A (sm_61+): operands are the int8 data pointers (+ byte offsets) or packed words.
        cuda("tornado.dp4a", "__dp4a(*((const int *) ((const char *) $0 + $1)), *((const int *) ((const char *) $2 + $3)), $4)");
        cuda("tornado.dp4a.packed", "__dp4a($0, $1, $2)");
        // Synchronisation.
        cuda("tornado.barrier.local", "__syncthreads()");
        cuda("tornado.barrier.global", "__syncthreads()");
        // A compiler scheduling fence only: nothing to emit where the device compiler has no such hint.
        cuda("tornado.sched_barrier", "((void) 0)");
        // Math, f32 then f64. Java semantics where CUDA differs (min/max with NaN and signed zeros).
        unaryMath("math.sqrt", "sqrtf", "sqrt");
        unaryMath("math.rsqrt", "rsqrtf", "rsqrt");
        unaryMath("math.exp", "expf", "exp");
        unaryMath("math.log", "logf", "log");
        unaryMath("math.sin", "sinf", "sin");
        unaryMath("math.cos", "cosf", "cos");
        unaryMath("math.tan", "tanf", "tan");
        unaryMath("math.tanh", "tanhf", "tanh");
        unaryMath("math.abs", "fabsf", "fabs");
        unaryMath("math.floor", "floorf", "floor");
        unaryMath("math.ceil", "ceilf", "ceil");
        unaryMath("math.rint", "rintf", "rint");
        for (var fn : new String[] { "atan", "asin", "acos", "sinh", "cosh", "asinh", "acosh", "atanh", "cbrt", "log10" }) {
            unaryMath("math." + fn, fn + "f", fn);
        }
        unaryMath("math.sinpi", "sinpif", "sinpi");
        unaryMath("math.cospi", "cospif", "cospi");
        cudaTyped("math.toRadians", "f32", "($0 * 0.017453292519943295f)");
        cudaTyped("math.toRadians", "f64", "($0 * 0.017453292519943295)");
        cudaTyped("math.atan2", "f32", "atan2f($0, $1)");
        cudaTyped("math.atan2", "f64", "atan2($0, $1)");
        cudaTyped("math.pow", "f32", "powf($0, $1)");
        cudaTyped("math.pow", "f64", "pow($0, $1)");
        cudaTyped("math.fma", "f32", "fmaf($0, $1, $2)");
        cudaTyped("math.fma", "f64", "fma($0, $1, $2)");
        TABLE.put(new Key("math.min", Dialect.CUDA, "f32"), Spelling.withHelper("java_fminf($0, $1)", "java_fminf"));
        TABLE.put(new Key("math.max", Dialect.CUDA, "f32"), Spelling.withHelper("java_fmaxf($0, $1)", "java_fmaxf"));
        TABLE.put(new Key("math.min", Dialect.CUDA, "f64"), Spelling.withHelper("java_fmin($0, $1)", "java_fmin"));
        TABLE.put(new Key("math.max", Dialect.CUDA, "f64"), Spelling.withHelper("java_fmax($0, $1)", "java_fmax"));
        cudaTyped("math.min", "i32", "min($0, $1)");
        cudaTyped("math.max", "i32", "max($0, $1)");
        cudaTyped("math.min", "i64", "llmin($0, $1)");
        cudaTyped("math.max", "i64", "llmax($0, $1)");
        // Integer abs without the built-ins: Java wraps abs(MIN_VALUE) to MIN_VALUE; C leaves it undefined and
        // device compilers assume a non-negative result (Intel OpenCL: max(abs(MIN_VALUE), 2) gave MIN_VALUE).
        cudaTyped("math.abs", "i32", "($0 < 0 ? (int) (0u - (unsigned int) $0) : $0)");
        cudaTyped("math.abs", "i64", "($0 < 0 ? (long long) (0ull - (unsigned long long) $0) : $0)");
        openCl();
        metal();
        // The lane and group come from the thread's linear index in its work-group, which is how the hardware
        // forms warps (x fastest), so a 2D or 3D work-group splits into the same groups as its warps.
        var cudaLinear = "(threadIdx.x + blockDim.x * (threadIdx.y + blockDim.y * threadIdx.z))";
        var openclLinear = "(get_local_id(0) + get_local_size(0) * (get_local_id(1) + get_local_size(1) * get_local_id(2)))";
        var metalLinear = "(_thread_position_in_threadgroup.x + _local_size.x * (_thread_position_in_threadgroup.y + _local_size.y * _thread_position_in_threadgroup.z))";
        fragments(Dialect.CUDA, "(int) (" + cudaLinear + " & 31)", "(int) (" + cudaLinear + " >> 5)", "", "", "", "");
        fragments(Dialect.OPENCL, "(int) (" + openclLinear + " & 31)", "(int) (" + openclLinear + " >> 5)", "__global ", "__local ", "__global ", "__local ");
        fragments(Dialect.METAL, "(int) (" + metalLinear + " & 31u)", "(int) (" + metalLinear + " >> 5)", "device ", "threadgroup ", "device ", "threadgroup ");
        hip();
    }

    /**
     * HIP C++ spellings where they differ from CUDA's; {@link #lookup} falls back to the CUDA row for
     * every other intrinsic. A KernelContext warp is 32 lanes, which on a 64-wide wavefront is one half
     * of it: shuffles name a width of 32, and votes read the half of the wavefront's ballot that holds
     * the lane, so the results are those of a 32-lane warp at either width.
     */
    private static void hip() {
        TABLE.put(new Key("tornado.simd.sum", Dialect.HIP, ""), Spelling.withHelper("tc_warp_sum($0)", "tc_warp_sum"));
        hipRow("tornado.simd.shuffle_down", "__shfl_down($0, $1, 32)");
        hipRow("tornado.simd.shuffle", "__shfl($0, $1, 32)");
        hipRow("tornado.simd.broadcast_first", "__shfl($0, 0, 32)");
        hipRow("tornado.sched_barrier", "__builtin_amdgcn_sched_barrier(0)");
        TABLE.put(new Key("tornado.simd.any", Dialect.HIP, ""), Spelling.withHelper("(tc_warp_bits(__ballot($0)) != 0u)", "tc_warp_bits"));
        TABLE.put(new Key("tornado.simd.all", Dialect.HIP, ""), Spelling.withHelper("(tc_warp_bits(__ballot($0)) == tc_warp_bits(__ballot(1)))", "tc_warp_bits"));
        TABLE.put(new Key("tornado.simd.ballot", Dialect.HIP, ""), Spelling.withHelper("(int) tc_warp_bits(__ballot($0))", "tc_warp_bits"));
        TABLE.put(new Key("tornado.dp4a", Dialect.HIP, ""),
                Spelling.withHelper("tc_dp4a(*((const int *) ((const char *) $0 + $1)), *((const int *) ((const char *) $2 + $3)), $4)", "tc_dp4a"));
        TABLE.put(new Key("tornado.dp4a.packed", Dialect.HIP, ""), Spelling.withHelper("tc_dp4a($0, $1, $2)", "tc_dp4a"));
        TABLE.put(new Key("math.min", Dialect.HIP, "i64"), Spelling.withHelper("tc_llmin($0, $1)", "tc_llmin"));
        TABLE.put(new Key("math.max", Dialect.HIP, "i64"), Spelling.withHelper("tc_llmax($0, $1)", "tc_llmax"));
    }

    private static void hipRow(String name, String template) {
        TABLE.put(new Key(name, Dialect.HIP, ""), Spelling.of(template));
    }

    /** OpenCL C 1.2 spellings (OpenCL C specification, built-in functions). */
    private static void openCl() {
        opencl("tornado.thread_id.global", "(int) get_global_id({dim})");
        opencl("tornado.thread_id.local", "(int) get_local_id({dim})");
        opencl("tornado.group_id", "(int) get_group_id({dim})");
        opencl("tornado.group_size.local", "(int) get_local_size({dim})");
        opencl("tornado.group_count", "(int) get_num_groups({dim})");
        opencl("tornado.global_size", "(int) get_global_size({dim})");
        // Vector lanes by number (.s0 to .sf works for every width; .x/.y/.z/.w only up to four).
        opencl("tornado.vector.lane", "$0.s{lane|0123456789abcdef}");
        // vloadn/vstoren need only element alignment, and use wide accesses where they can.
        for (int n : new int[] { 2, 4 }) {
            String vec = new Type.VectorType(Type.F32, n).text();
            openclTyped("tornado.vector.load", vec, "vload" + n + "(0, (__global const float *) ((__global const char *) ($0) + ($1)))");
            openclTyped("tornado.vector.store", vec, "vstore" + n + "($2, 0, (__global float *) ((__global char *) ($0) + ($1)))");
        }
        // AtomicInteger counters in the atomics region.
        opencl("tornado.atomic_int.add_get", "atomic_add(&_atomics[$0], $1) + $1");
        opencl("tornado.atomic_int.get_add", "atomic_add(&_atomics[$0], $1)");
        opencl("tornado.atomic_int.sub_get", "atomic_sub(&_atomics[$0], $1) - $1");
        opencl("tornado.atomic_int.get_sub", "atomic_sub(&_atomics[$0], $1)");
        opencl("tornado.atomic_int.get", "((volatile __global int *) _atomics)[$0]");
        opencl("tornado.atomic_int.set", "atomic_xchg(&_atomics[$0], $1)");
        // Atomics on array elements ($&0: the element's address, global or local).
        openclTyped("tornado.atomic.add", "i32", "atomic_add($&0, $1)");
        openclTyped("tornado.atomic.add", "i64", "atom_add($&0, $1)"); // cl_khr_int64_base_atomics
        TABLE.put(new Key("tornado.atomic.add", Dialect.OPENCL, "f32"), Spelling.withHelper("tc_atomic_add_f32($&0, $1)", "tc_atomic_add_f32"));
        TABLE.put(new Key("tornado.atomic.add", Dialect.OPENCL, "f64"), Spelling.withHelper("tc_atomic_add_f64($&0, $1)", "tc_atomic_add_f64"));
        openclTyped("tornado.atomic.cas", "i32", "atomic_cmpxchg($&0, $1, $2)");
        openclTyped("tornado.atomic.exchange", "i32", "atomic_xchg($&0, $1)");
        openclTyped("tornado.atomic.min", "i32", "atomic_min($&0, $1)");
        openclTyped("tornado.atomic.max", "i32", "atomic_max($&0, $1)");
        opencl("tornado.barrier.local", "barrier(CLK_LOCAL_MEM_FENCE)");
        opencl("tornado.barrier.global", "barrier(CLK_GLOBAL_MEM_FENCE)");
        // AMD's OpenCL compiler has the same scheduling fence as HIP; other OpenCL compilers get nothing.
        TABLE.put(new Key("tornado.sched_barrier", Dialect.OPENCL, ""), Spelling.withHelper("tc_sched_barrier()", "tc_sched_barrier"));
        // Math: OpenCL C built-ins are overloaded for float and double.
        for (var fn : new String[] { "sqrt", "rsqrt", "exp", "log", "sin", "cos", "tan", "tanh", "floor", "ceil", "rint", "atan", "asin", "acos", "sinh", "cosh", "asinh", "acosh",
                "atanh", "cbrt", "log10" }) {
            openclTyped("math." + fn, "f32", fn + "($0)");
            openclTyped("math." + fn, "f64", fn + "($0)");
        }
        for (var t : List.of("f32", "f64")) {
            openclTyped("math.sinpi", t, "sinpi($0)");
            openclTyped("math.cospi", t, "cospi($0)");
            openclTyped("math.toRadians", t, "radians($0)");
        }
        openclTyped("math.abs", "f32", "fabs($0)");
        openclTyped("math.abs", "f64", "fabs($0)");
        for (var t : List.of("f32", "f64")) {
            openclTyped("math.atan2", t, "atan2($0, $1)");
            openclTyped("math.pow", t, "pow($0, $1)");
            openclTyped("math.fma", t, "fma($0, $1, $2)");
        }
        // Java Math.min/max on floats: NaN and signed zeros (fmin/fmax differ), so helpers.
        TABLE.put(new Key("math.min", Dialect.OPENCL, "f32"), Spelling.withHelper("java_fminf($0, $1)", "java_fminf"));
        TABLE.put(new Key("math.max", Dialect.OPENCL, "f32"), Spelling.withHelper("java_fmaxf($0, $1)", "java_fmaxf"));
        TABLE.put(new Key("math.min", Dialect.OPENCL, "f64"), Spelling.withHelper("java_fmin($0, $1)", "java_fmin"));
        TABLE.put(new Key("math.max", Dialect.OPENCL, "f64"), Spelling.withHelper("java_fmax($0, $1)", "java_fmax"));
        for (var t : List.of("i32", "i64")) {
            openclTyped("math.min", t, "min($0, $1)");
            openclTyped("math.max", t, "max($0, $1)");
        }
        // abs returns the unsigned type in OpenCL C; Java keeps MIN_VALUE, which the cast back restores.
        openclTyped("math.abs", "i32", "($0 < 0 ? (int) (0u - (uint) $0) : $0)");
        openclTyped("math.abs", "i64", "($0 < 0 ? (long) (0ul - (ulong) $0) : $0)");
    }

    /**
     * The generic matrix-fragment spellings (helper {@code tc_fragment}): a fragment group of 32 lanes on every
     * dialect, the lane and group from the thread's linear index in its work-group. HIP uses the CUDA rows.
     */
    private static void fragments(Dialect d, String lane, String group, String g, String l, String gw, String lw) {
        var h = "tc_fragment";
        java.util.function.BiConsumer<String, String> put = (name, template) -> TABLE.put(new Key(name, d, ""), Spelling.withHelper(template, h));
        TABLE.put(new Key("tornado.fragment.group_size", d, ""), Spelling.of("32"));
        TABLE.put(new Key("tornado.fragment.group_id", d, ""), Spelling.of(group));
        TABLE.put(new Key("tornado.fragment.group_lane", d, ""), Spelling.of(lane));
        TABLE.put(new Key("tornado.fragment.elements", d, ""), Spelling.of("8"));
        put.accept("tornado.fragment.zero", "tc_frag_fill(0.0f)");
        put.accept("tornado.fragment.fill", "tc_frag_fill($0)");
        for (var space : new String[][] { { "", "g", g }, { ".local", "l", l } }) {
            var src = "(" + space[2] + "const unsigned short *) ($0)";
            put.accept("tornado.fragment.load_a" + space[0], "tc_frag_load_a_" + space[1] + "(" + lane + ", " + src + ", $1, $2, $3)");
            put.accept("tornado.fragment.load_b_k" + space[0], "tc_frag_load_bk_" + space[1] + "(" + lane + ", " + src + ", $1, $2, $3)");
            put.accept("tornado.fragment.load_b_n" + space[0], "tc_frag_load_bn_" + space[1] + "(" + lane + ", " + src + ", $1, $2, $3)");
        }
        put.accept("tornado.fragment.mma", "tc_frag_mma($0, $1, $2)");
        put.accept("tornado.fragment.store", "tc_frag_store_g(" + lane + ", $0, (" + gw + "float *) ($1), $2, $3, $4)");
        put.accept("tornado.fragment.store.local", "tc_frag_store_l(" + lane + ", $0, (" + lw + "float *) ($1), $2, $3, $4)");
        put.accept("tornado.fragment.row_of", "tc_frag_row_of(" + lane + ", $0)");
        put.accept("tornado.fragment.col_of", "tc_frag_col_of(" + lane + ", $0)");
        put.accept("tornado.fragment.get", "($0).v[$1]");
        put.accept("tornado.fragment.set", "tc_frag_set($0, $1, $2)");
    }

    /** Metal Shading Language spellings (MSL specification); thread positions are the kernel's system-value parameters. */
    private static void metal() {
        metal("tornado.thread_id.global", "(int) _thread_position_in_grid.{dim|xyz}");
        metal("tornado.thread_id.local", "(int) _thread_position_in_threadgroup.{dim|xyz}");
        metal("tornado.group_id", "(int) _threadgroup_position_in_grid.{dim|xyz}");
        metal("tornado.group_size.local", "(int) _local_size.{dim|xyz}");
        metal("tornado.group_count", "(int) _threadgroups_per_grid.{dim|xyz}");
        metal("tornado.global_size", "(int) _global_sizes[{dim}]");
        // Vector lanes by index (.x-.w and [] work for every MSL width, at most four).
        metal("tornado.vector.lane", "$0[{lane}]");
        // AtomicInteger counters in the atomics region (a device int array).
        metal("tornado.atomic_int.add_get", "atomic_fetch_add_explicit((device atomic_int *) &_atomics[$0], $1, memory_order_relaxed) + $1");
        metal("tornado.atomic_int.get_add", "atomic_fetch_add_explicit((device atomic_int *) &_atomics[$0], $1, memory_order_relaxed)");
        metal("tornado.atomic_int.sub_get", "atomic_fetch_sub_explicit((device atomic_int *) &_atomics[$0], $1, memory_order_relaxed) - $1");
        metal("tornado.atomic_int.get_sub", "atomic_fetch_sub_explicit((device atomic_int *) &_atomics[$0], $1, memory_order_relaxed)");
        metal("tornado.atomic_int.get", "atomic_load_explicit((device atomic_int *) &_atomics[$0], memory_order_relaxed)");
        metal("tornado.atomic_int.set", "atomic_exchange_explicit((device atomic_int *) &_atomics[$0], $1, memory_order_relaxed)");
        // Atomics on array elements: overloaded helpers for device and threadgroup addresses.
        for (var op : List.of("add", "cas", "exchange", "min", "max")) {
            TABLE.put(new Key("tornado.atomic." + op, Dialect.METAL, "i32"), Spelling.withHelper("tc_atomic_" + op + "($&0, $1" + (op.equals("cas") ? ", $2" : "") + ")", "tc_atomic_" + op + "_i32"));
        }
        TABLE.put(new Key("tornado.atomic.add", Dialect.METAL, "f32"), Spelling.withHelper("tc_atomic_add($&0, $1)", "tc_atomic_add_f32"));
        TABLE.put(new Key("tornado.atomic.add", Dialect.METAL, "i64"), Spelling.withHelper("tc_atomic_add($&0, $1)", "tc_atomic_add_i64"));
        // QuantizationUtils.dp4a: MSL has no dp4a instruction; four int8 products in a helper.
        TABLE.put(new Key("tornado.dp4a", Dialect.METAL, ""), Spelling.withHelper("tc_dp4a($0, $1, $2, $3, $4)", "tc_dp4a"));
        TABLE.put(new Key("tornado.dp4a.packed", Dialect.METAL, ""), Spelling.withHelper("tc_dp4a_packed($0, $1, $2)", "tc_dp4a_packed"));
        // simdgroup_float8x8 / simdgroup_half8x8 fragments (Matrix8x8Float / Matrix8x8Half values).
        metal("tornado.simdgroup_matrix.zero", "make_filled_simdgroup_matrix<float, 8, 8>(0.0f)");
        for (var transposed : new boolean[] { false, true }) {
            var suffix = transposed ? "_transposed" : "";
            var t = ", " + transposed + ")";
            TABLE.put(new Key("tornado.simdgroup_matrix.load" + suffix, Dialect.METAL, ""), Spelling.withHelper("tc_simdgroup_load((device const float *) ($0), $1, $2" + t, "tc_simdgroup_matrix"));
            TABLE.put(new Key("tornado.simdgroup_matrix.load_local" + suffix, Dialect.METAL, ""), Spelling.withHelper("tc_simdgroup_load($0, $1, $2" + t, "tc_simdgroup_matrix"));
            TABLE.put(new Key("tornado.simdgroup_matrix.load_half" + suffix, Dialect.METAL, ""),
                    Spelling.withHelper("tc_simdgroup_load_half((device const half *) ($0), $1, $2" + t, "tc_simdgroup_matrix"));
            TABLE.put(new Key("tornado.simdgroup_matrix.load_half_local" + suffix, Dialect.METAL, ""), Spelling.withHelper("tc_simdgroup_load_half($0, $1, $2" + t, "tc_simdgroup_matrix"));
        }
        TABLE.put(new Key("tornado.simdgroup_matrix.mma", Dialect.METAL, ""), Spelling.withHelper("tc_simdgroup_mma($0, $1, $2)", "tc_simdgroup_matrix"));
        TABLE.put(new Key("tornado.simdgroup_matrix.store", Dialect.METAL, ""), Spelling.withHelper("tc_simdgroup_store($0, (device float *) ($1), $2, $3)", "tc_simdgroup_matrix"));
        TABLE.put(new Key("tornado.simdgroup_matrix.store_local", Dialect.METAL, ""), Spelling.withHelper("tc_simdgroup_store($0, $1, $2, $3)", "tc_simdgroup_matrix"));
        metal("tornado.barrier.local", "threadgroup_barrier(mem_flags::mem_threadgroup)");
        metal("tornado.barrier.global", "threadgroup_barrier(mem_flags::mem_device)");
        metal("tornado.sched_barrier", "((void) 0)");
        // SIMD-group (warp) functions.
        metal("tornado.simd.sum", "simd_sum($0)");
        metal("tornado.simd.shuffle_down", "simd_shuffle_down($0, (ushort) $1)");
        metal("tornado.simd.shuffle", "simd_shuffle($0, (ushort) $1)");
        metal("tornado.simd.broadcast_first", "simd_broadcast_first($0)");
        metal("tornado.simd.any", "(int) simd_any($0 != 0)");
        metal("tornado.simd.all", "(int) simd_all($0 != 0)");
        // Math (MSL has no double and no cbrt).
        for (var fn : new String[] { "sqrt", "rsqrt", "exp", "log", "sin", "cos", "tan", "tanh", "floor", "ceil", "rint", "atan", "asin", "acos", "sinh", "cosh", "asinh", "acosh",
                "atanh", "log10", "sinpi", "cospi" }) {
            metalTyped("math." + fn, "f32", fn + "($0)");
            metalTyped("math." + fn, "f16", fn + "($0)");
        }
        // Metal compiles with fast math, and fast tanh is computed through exp(2x): on Apple GPUs (M3 Pro) it
        // returned 0 at x = 44 and NaN from x = 89 up, where Java's tanh saturates to 1. precise::tanh keeps the
        // full range at any math mode. Half is not affected: its range ends before exp(2x) can overflow a float.
        metalTyped("math.tanh", "f32", "precise::tanh($0)");
        metalTyped("math.toRadians", "f32", "($0 * 0.017453292519943295f)");
        metalTyped("math.abs", "f32", "fabs($0)");
        metalTyped("math.atan2", "f32", "atan2($0, $1)");
        metalTyped("math.pow", "f32", "pow($0, $1)");
        metalTyped("math.fma", "f32", "fma($0, $1, $2)");
        TABLE.put(new Key("math.min", Dialect.METAL, "f32"), Spelling.withHelper("java_fminf($0, $1)", "java_fminf"));
        TABLE.put(new Key("math.max", Dialect.METAL, "f32"), Spelling.withHelper("java_fmaxf($0, $1)", "java_fmaxf"));
        for (var t : List.of("i32", "i64")) {
            metalTyped("math.min", t, "min($0, $1)");
            metalTyped("math.max", t, "max($0, $1)");
        }
        // abs of an integer returns the unsigned type in MSL; Java keeps MIN_VALUE, which the cast restores.
        metalTyped("math.abs", "i32", "($0 < 0 ? (int) (0u - (uint) $0) : $0)");
        metalTyped("math.abs", "i64", "($0 < 0 ? (long) (0ul - (ulong) $0) : $0)");
    }

    private static void metal(String name, String template) {
        TABLE.put(new Key(name, Dialect.METAL, ""), Spelling.of(template));
    }

    private static void metalTyped(String name, String type, String template) {
        TABLE.put(new Key(name, Dialect.METAL, type), Spelling.of(template));
    }

    private static void opencl(String name, String template) {
        TABLE.put(new Key(name, Dialect.OPENCL, ""), Spelling.of(template));
    }

    private static void openclTyped(String name, String type, String template) {
        TABLE.put(new Key(name, Dialect.OPENCL, type), Spelling.of(template));
    }

    private Intrinsics() {
    }

    private static void cuda(String name, String template) {
        TABLE.put(new Key(name, Dialect.CUDA, ""), Spelling.of(template));
    }

    private static void cudaTyped(String name, String type, String template) {
        TABLE.put(new Key(name, Dialect.CUDA, type), Spelling.of(template));
    }

    private static void unaryMath(String name, String f32, String f64) {
        cudaTyped(name, "f32", f32 + "($0)");
        cudaTyped(name, "f64", f64 + "($0)");
    }

    /** Every template of {@code dialect} (what {@link Naming} scans for the names it calls). */
    static List<String> templates(Dialect dialect) {
        var own = TABLE.entrySet().stream().filter(e -> e.getKey().dialect() == dialect).map(e -> e.getValue().template());
        if (dialect == Dialect.HIP) {
            return java.util.stream.Stream.concat(own, templates(Dialect.CUDA).stream()).toList();
        }
        return own.toList();
    }

    /** The spelling of {@code name} for {@code dialect}, preferring a row for {@code type}. */
    public static Optional<Spelling> lookup(String name, Dialect dialect, Type type) {
        var typed = TABLE.get(new Key(name, dialect, type.text()));
        if (typed != null) {
            return Optional.of(typed);
        }
        var untyped = TABLE.get(new Key(name, dialect, ""));
        if (untyped == null && dialect == Dialect.HIP) {
            return lookup(name, Dialect.CUDA, type);
        }
        return Optional.ofNullable(untyped);
    }

    /**
     * Fills a template's immediate placeholders: {@code {key}} is the immediate's value and
     * {@code {key|xyz}} the character at that index (a dimension or lane as x, y, z, w; or 0-9a-f).
     */
    static String fillImmediates(String template, uk.ac.manchester.tornado.tc.ir.Immediates immediates) {
        var m = java.util.regex.Pattern.compile("\\{([a-z_]+)(?:\\|([a-z0-9]+))?}").matcher(template);
        var out = new StringBuilder();
        while (m.find()) {
            var key = m.group(1);
            String value;
            if (m.group(2) != null) {
                int index = immediates.requireInt(key);
                if (index < 0 || index >= m.group(2).length()) {
                    throw new CEmitter.EmitException("TC-E9001", "immediate " + key + " = " + index + " out of range for " + m.group(2));
                }
                value = String.valueOf(m.group(2).charAt(index));
            } else {
                value = immediates.values().containsKey(key) ? immediates.values().get(key).toString() : null;
                if (value == null) {
                    throw new CEmitter.EmitException("TC-E9001", "missing immediate " + key);
                }
            }
            m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(value));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Fills a template's {@code $i} placeholders; operands are already printed expressions. */
    /**
     * Substitutes operands into a spelling template. An operand that fills a whole call argument
     * ({@code f($0, $1)}) is inserted as it is; anywhere else ({@code (long long) $3 * 2},
     * {@code x - $1}) it is parenthesised unless {@code atomic} says it is a single token, so a
     * folded {@code i + j} keeps its meaning.
     */
    static String expand(String template, List<String> operands, java.util.function.IntPredicate atomic) {
        var out = new StringBuilder();
        for (int p = 0; p < template.length(); p++) {
            char c = template.charAt(p);
            if (c == '$' && p + 1 < template.length() && Character.isDigit(template.charAt(p + 1))) {
                int q = p + 1;
                while (q < template.length() && Character.isDigit(template.charAt(q))) {
                    q++;
                }
                int i = Integer.parseInt(template.substring(p + 1, q));
                var text = operands.get(i);
                boolean wholeArgument = previousNonSpace(template, p) == '(' || previousNonSpace(template, p) == ',';
                wholeArgument = wholeArgument && (nextNonSpace(template, q) == ',' || nextNonSpace(template, q) == ')');
                out.append(wholeArgument || atomic.test(i) ? text : "(" + text + ")");
                p = q - 1;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    static String expand(String template, List<String> operands) {
        return expand(template, operands, i -> true);
    }

    private static char previousNonSpace(String s, int at) {
        for (int k = at - 1; k >= 0; k--) {
            if (s.charAt(k) != ' ') {
                return s.charAt(k);
            }
        }
        return 0;
    }

    private static char nextNonSpace(String s, int from) {
        for (int k = from; k < s.length(); k++) {
            if (s.charAt(k) != ' ') {
                return s.charAt(k);
            }
        }
        return 0;
    }

    /**
     * Whether an expanded template is one call, {@code name(...)} with the closing parenthesis last:
     * then it binds like an atom; any other template (an operator, a cast) binds loosest.
     */
    static boolean isSingleCall(String text) {
        int open = text.indexOf('(');
        if (open <= 0 || !text.substring(0, open).matches("[A-Za-z_][A-Za-z0-9_:<>, ]*") || !text.endsWith(")")) {
            return false;
        }
        int depth = 0;
        for (int k = open; k < text.length(); k++) {
            depth += text.charAt(k) == '(' ? 1 : text.charAt(k) == ')' ? -1 : 0;
            if (depth == 0 && k != text.length() - 1) {
                return false;
            }
        }
        return true;
    }
}
