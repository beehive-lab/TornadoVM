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
import java.util.Optional;
import java.util.Set;

import uk.ac.manchester.tornado.tc.ir.AddressSpace;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps.Dialect;

/**
 * What a C-family target spells its own way. {@link CEmitter} is the C core shared by every target
 * (statements, precedence, element access, Java integer and comparison semantics); a dialect gives
 * the kernel and function headers, pointer and special types, bit-casts and conversions, the
 * preamble and target-only statements such as device launches.
 *
 * <p>Methods that spell a type or a conversion record the {@link Feature}s it needs, so the preamble
 * comes from what was used, never from scanning the emitted text.</p>
 */
sealed interface CDialect permits CudaDialect, OpenClDialect, MetalDialect, HipDialect {

    /** Something the preamble must provide. */
    enum Feature {
        /** Floating-point contraction (FMA formation by the device compiler) is not allowed: a strict-floating-point plan. */
        NO_CONTRACT,
        /** 16-bit floats. */
        HALF,
        /** bfloat16. */
        BFLOAT16,
        /** 8-bit floats (CUDA Tile). */
        FP8,
        /** CUDA Tile C++. */
        TILES,
        /** CUDA Tile C++ calling cuSolverDx through MathDx Tile ({@code cusolverdx_tile.hpp}, the cusolverdx tilelib). */
        MATHDX_CUSOLVERDX,
        /** CUDA Tile C++ calling cuBLASDx through MathDx Tile ({@code cublasdx_tile.hpp}, the cublasdx tilelib). */
        MATHDX_CUBLASDX,
        /** CUDA Tile C++ calling cuFFTDx through MathDx Tile ({@code cufftdx_tile.hpp}, the cufftdx tilelib). */
        MATHDX_CUFFTDX,
        /** Reinterpreting half bits where the dialect has no built-in for it (OpenCL without full cl_khr_fp16). */
        HALF_BITS,
        /** Four-lane half vectors where the dialect has no built-in type (CUDA: a struct). */
        HALF4
    }

    /** One device launch ({@code KernelContext.launch}), its operands already printed. */
    record Launch(String child, String mode, List<String> global, List<String> globalAsUnsigned, List<String> local, List<String> arguments, String reportLabel, String shortName) {
    }

    static CDialect of(Dialect dialect) {
        return switch (dialect) {
            case CUDA -> new CudaDialect();
            case OPENCL -> new OpenClDialect();
            case METAL -> new MetalDialect();
            case HIP -> new HipDialect();
        };
    }

    Dialect id();

    /** The integer type of {@code bits} (1 = boolean): {@code long long} in CUDA, {@code long} in OpenCL C. */
    String integerName(int bits);

    /** The unsigned integer type of {@code bits}. */
    String unsignedName(int bits);

    /** The suffix of a 64-bit integer literal: {@code LL} in CUDA, {@code L} in OpenCL C. */
    String longSuffix();

    /** The kernel's qualifiers up to its name: {@code extern "C" __global__ void }. */
    String kernelPrefix(boolean tiles);

    /** The runtime's leading kernel parameters (kernel context, constant, local and atomics regions). */
    String abiParameters();

    /** How many arguments {@link #abiParameters} binds: the kernel's own parameters start at this index. */
    default int abiParameterCount() {
        return 4;
    }

    /**
     * The declaration of the kernel parameter {@code name} at argument {@code index} ({@code declaration}
     * is the core's {@code type name}): Metal adds the buffer index the runtime binds it at.
     */
    default String kernelParameter(Type type, String declaration, String name, int index) {
        return declaration;
    }

    /**
     * The qualifier of a pointer parameter whose memory no other parameter overlaps, or an empty string
     * where TC does not use one (OpenCL: NVIDIA's compiler fails on some kernels that have it).
     */
    default String restrictQualifier() {
        return "";
    }

    /** Parameters after the kernel's own (Metal's thread positions and grid size), from argument {@code nextIndex}; with a leading comma. */
    default String trailingKernelParameters(int nextIndex) {
        return "";
    }

    /** Whether the target can print from a kernel ({@code Debug.printf}). */
    /**
     * A value rounded to half (Java's HalfFloat and HAT's F16 round after every operation). A dialect
     * whose compiler may fuse across that rounding records what the kernel needs to forbid it.
     */
    default void halfRounding(Set<Feature> features) {
    }

    /**
     * The function for a half {@code +}, {@code -} or {@code *} ({@code op}: "+", "-", "*") that the
     * device compiler must not contract into an fma, or empty to print the C operator. Java rounds every
     * half operation; a dialect printing the operator records what forbids contraction.
     */
    default Optional<String> halfArithmetic(String op, Set<Feature> features) {
        halfRounding(features);
        return Optional.empty();
    }

    /**
     * Under {@link Feature#NO_CONTRACT}, the function for a {@code float} ({@code dbl} false) or
     * {@code double} multiply that the device compiler must not contract into an fma, or empty when the
     * preamble already forbids contraction for the whole source (a pragma) and the operator is printed.
     */
    default Optional<String> strictMultiply(boolean dbl) {
        return Optional.empty();
    }

    default boolean printf() {
        return true;
    }

    /**
     * Whether the target compiles with fast math, which assumes no NaN: {@code x != x} folds to false
     * and an unordered comparison to its ordered inverse. NaN tests are then spelled with {@code isnan}.
     */
    default boolean fastMath() {
        return false;
    }

    /** A NaN test of a float value of the given type that the target's fast math keeps, as an expression that needs no parentheses. */
    default String isNaN(String value, Type type) {
        return "isnan(" + value + ")";
    }

    /** Whether the language has {@code goto}; without it the emitter leaves loops through a jump flag. */
    default boolean gotos() {
        return true;
    }

    /**
     * Whether a loop that stores into private memory at an address depending on a variable is
     * marked {@code #pragma unroll}. NVIDIA's OpenCL compiler can refuse such a kernel with
     * "unsupported operation" (beehive-lab/TornadoVM#1297); unrolled, the addresses are constants.
     */
    default boolean unrollPrivateStoreLoops() {
        return false;
    }

    /**
     * Whether a loop TC marked {@code [unroll]} (a constant trip count, too large for TC's own
     * unroller) is written with {@code #pragma unroll}, so the target compiler unrolls it fully.
     */
    default boolean unrollHints() {
        return false;
    }

    /** The same regions as arguments, passed on by a device launch. */
    String abiArguments();

    /** A device function's qualifiers before its return type. */
    String functionPrefix();

    /** The qualifier of a kernel-local array declaration in {@code space} (with a trailing space). */
    String arrayQualifier(AddressSpace space);

    /** Alignment, in bytes, required for local (work-group shared) arrays by this dialect. */
    int LOCAL_ARRAY_ALIGNMENT = 16;

    /**
     * The attribute that follows the declarator of an array in {@code space}. Dialects that align every
     * local array use {@link #LOCAL_ARRAY_ALIGNMENT} bytes because 16-byte asynchronous copies and
     * tensor-core fragment loads read whole chunks. OpenCL aligns only local arrays read by
     * {@code loadLocalFloat4}; that intrinsic's supported local array type is {@code float[]} (as in the
     * KernelContext API). Reinterpreting a narrower local element type for this load is unsupported: NVIDIA
     * OpenCL rejects some aligned local {@code short} declarations.
     *
     * @param wideAccess whether the kernel reads this array with a 16-byte access (see
     *            {@link #alignsEveryLocalArray()})
     */
    default String arrayAlignment(AddressSpace space, boolean wideAccess) {
        return space == AddressSpace.SHARED && (wideAccess || alignsEveryLocalArray()) ? " __attribute__((aligned(" + LOCAL_ARRAY_ALIGNMENT + ")))" : "";
    }

    /**
     * Whether every local array is aligned, or only those read with a 16-byte access. CUDA, HIP and Metal
     * align them all (their asynchronous copies and fragment loads go through helpers that take any local
     * pointer). OpenCL's only 16-byte local access is {@code tornado.local.load_float4}, and NVIDIA's OpenCL
     * compiler rejects some kernels with an aligned local {@code short} array ("unsupported operation":
     * HAT's flashAttentionF16 through the Babylon frontend), so it aligns only the arrays such a load reads.
     */
    default boolean alignsEveryLocalArray() {
        return true;
    }

    /**
     * The pointee of a pointer to {@code element} (an already spelled type) in {@code space}, with any
     * address-space qualifier: {@code float} on CUDA; the core adds the {@code *}.
     */
    String pointee(AddressSpace space, String element);

    /**
     * How a read-only table of constants ({@code tc.table}) is declared inside the function, before
     * its element type: {@code static const } on CUDA. Empty where the dialect cannot declare one there.
     */
    default Optional<String> tableQualifier() {
        return Optional.empty();
    }

    /**
     * The declaration of one dynamic shared-memory buffer of bytes named {@code name}, aligned to
     * {@code alignment} bytes and sized by the runtime at launch, for kernels whose local arrays exceed the
     * static shared-memory limit; empty when the dialect has none (the arrays then stay static).
     */
    default Optional<String> dynamicSharedBuffer(String name, int alignment) {
        return Optional.empty();
    }

    /** A local array of {@code element} named {@code name} placed {@code offset} bytes into the dynamic buffer {@code buffer}. */
    default String dynamicSharedArray(String element, String name, String buffer, long offset) {
        return element + " *" + name + " = (" + element + " *) (" + buffer + " + " + offset + ");";
    }

    /** A type the C core does not spell itself (half, bfloat16, vectors); empty if unsupported. */
    Optional<String> typeName(Type type, Set<Feature> features);

    /** A vector value from its lanes. */
    String vector(String typeName, List<String> lanes);

    /** The function reinterpreting the bits of {@code from} as {@code to}. */
    String bitcast(Type from, Type to, Set<Feature> features);

    /** Java's saturating float-to-integer conversion (NaN to 0). */
    String saturatingToInt(Type from, Type to, Set<Feature> features);

    /**
     * A conversion of {@code value} (of type {@code from}) the C cast does not express: to f16 or bf16,
     * rounding to nearest once (a double converts directly, never through float); else empty.
     */
    Optional<String> convertTo(Type from, Type to, String value, Set<Feature> features);

    /** A tile-programming expression ({@code tile.*} intrinsics; CUDA Tile on CUDA); TC-E4001 where the target has none. */
    String tileExpression(String name, uk.ac.manchester.tornado.tc.ir.Inst inst, List<String> operands);

    /** The type of a tile value; TC-E4001 where the target has none. */
    String tileType(Type.TileType type);

    /** The statement for a point control cannot reach. */
    String unreachable();

    /** The lines of a device launch; TC-E4001 where the target has none. */
    List<String> deviceLaunch(Launch launch, Set<String> helpers);

    /** The preamble lines (includes) for {@code features}. */
    List<String> preamble(Set<Feature> features);
}
