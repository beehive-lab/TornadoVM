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

import java.util.List;

import uk.ac.manchester.tornado.tc.ir.Diagnostic;
import uk.ac.manchester.tornado.tc.ir.Function;

/**
 * Static types for CUDA Tile values (TileContext kernels). The frontend leaves tiles and views as
 * opaque objects; once arguments are specialised, every shape, axis and element type is a constant,
 * and each {@code tile.*} value gets its {@code tile<DTYPE, shape>} (or {@code tileview<...>}) type,
 * because the shape is part of a CUDA Tile C++ type.
 *
 * <p>The pass is two steps over the function:</p>
 * <ol>
 * <li>{@link TileTypeInference} applies the typing rules of {@link TileTypeRules} (the TileContext
 * contract: elementwise operations broadcast extents of 1, reductions keep the reduced axis as 1,
 * comparisons give PRED tiles, matmul widens per element type, mma keeps the accumulator's type;
 * the shape algebra is {@link TileShapes}) until every value, loop-carried tiles included, is typed;</li>
 * <li>{@link TileAccessLowering} rewrites the memory accesses that need those types (masked edges,
 * element pointers for atomics, gather and scatter).</li>
 * </ol>
 *
 * <p>Error codes: {@code TC-E3401} a shape, axis or element type is not a constant (or a shape is
 * not a power of two), {@code TC-E3402} operands that do not fit together, {@code TC-E3403} an
 * unknown or unsupported tile operation. The pass reports the first error.</p>
 */
public final class TileTyping {

    /** {@code DType} constants in declaration order: the frontend passes a DType as its ordinal. */
    public static final List<String> DTYPES = List.of("F16", "BF16", "F32", "F64", "TF32", "FP8_E4M3", "FP8_E5M2", "S8", "S32", "PRED");

    private TileTyping() {
    }

    /** Whether {@code function} uses CUDA Tile (it is then emitted as a {@code __tile_global__} kernel). */
    public static boolean usesTiles(Function function) {
        return function.blocks().stream().flatMap(b -> b.insts().stream()).anyMatch(i -> TileTypes.tileIntrinsic(i).isPresent());
    }

    /** Types and lowers the tile values of {@code function}; the diagnostics are empty on success. */
    public static List<Diagnostic> run(Function function) {
        try {
            new TileTypeInference(function).infer();
            new TileAccessLowering(function).lower();
            return List.of();
        } catch (TileTypeError e) {
            return List.of(e.diagnostic());
        }
    }

    /** The device must run CUDA Tile (sm_80+), and fp8 tiles need sm_90+ ({@code computeCapability} as 89 for 8.9). */
    public static List<Diagnostic> checkTarget(Function function, int computeCapability) {
        return TileTarget.check(function, computeCapability);
    }
}
