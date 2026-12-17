/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester.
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
package uk.ac.manchester.tornado.api.tile;

import static uk.ac.manchester.tornado.api.tile.MathDxReference.batches;
import static uk.ac.manchester.tornado.api.tile.MathDxReference.columns;
import static uk.ac.manchester.tornado.api.tile.MathDxReference.matrix;
import static uk.ac.manchester.tornado.api.tile.MathDxReference.matrixLike;
import static uk.ac.manchester.tornado.api.tile.MathDxReference.rounded;
import static uk.ac.manchester.tornado.api.tile.MathDxReference.rows;
import static uk.ac.manchester.tornado.api.tile.MathDxReference.store;

/**
 * Tile routines from cuBLASDx, called inside a tile kernel through MathDx Tile
 * ({@code cublasdx::tiles} in CUDA Tile C++). Obtained with {@link TileContext#blas()}. Same operand
 * rules as {@link TileSolver}: F32 or F64 tiles, power-of-two extents, an optional leading batch extent.
 */
public final class TileBlas {

    TileBlas() {
    }

    /**
     * Solves {@code op(A) X = B} (left) or {@code X op(A) = B} (right) for triangular {@code A}.
     *
     * @param a
     *     {@code (O, O)} or {@code (Batch, O, O)}; only the selected triangle is read
     * @param b
     *     {@code (O, N)} for the left side, {@code (M, O)} for the right, batched like {@code A}
     * @param fill
     *     the triangle of {@code A}
     * @param diag
     *     whether the diagonal of {@code A} is read or taken as ones
     * @param side
     *     which side {@code op(A)} acts from
     * @param transpose
     *     {@code op(A)} is {@code A} or {@code A^T}
     * @return {@code X}, shaped like {@code B}
     */
    public Tile triangularSolve(Tile a, Tile b, FillMode fill, DiagMode diag, SideMode side, TransposeMode transpose) {
        MathDxReference.requireSquare("triangularSolve", a);
        var x = matrixLike(b, b.getDType(), rows(b), columns(b));
        boolean lower = fill == FillMode.LOWER;
        boolean unit = diag == DiagMode.UNIT;
        boolean trans = transpose == TransposeMode.TRANS;
        for (int p = 0; p < batches(a); p++) {
            var rhs = matrix(b, p);
            if (side == SideMode.LEFT) {
                MathDxReference.triangularSolveLeft(matrix(a, p), rhs, lower, unit, trans);
                store(x, p, rhs);
            } else {
                // X op(A) = B  <=>  op(A)^T X^T = B^T.
                var t = MathDxReference.transpose(rhs);
                MathDxReference.triangularSolveLeft(matrix(a, p), t, lower, unit, !trans);
                store(x, p, MathDxReference.transpose(t));
            }
        }
        return rounded(x);
    }

    /**
     * @param a
     *     {@code (M, N)} or {@code (Batch, M, N)}
     * @return {@code a} with the entries above the diagonal set to zero
     */
    public Tile tril(Tile a) {
        return triangle(a, true);
    }

    /**
     * @param a
     *     {@code (M, N)} or {@code (Batch, M, N)}
     * @return {@code a} with the entries below the diagonal set to zero
     */
    public Tile triu(Tile a) {
        return triangle(a, false);
    }

    private static Tile triangle(Tile a, boolean lower) {
        var out = matrixLike(a, a.getDType(), rows(a), columns(a));
        for (int p = 0; p < batches(a); p++) {
            var m = matrix(a, p);
            for (int i = 0; i < m.length; i++) {
                for (int j = 0; j < m[0].length; j++) {
                    if (lower ? j > i : j < i) {
                        m[i][j] = 0.0;
                    }
                }
            }
            store(out, p, m);
        }
        return out;
    }
}
