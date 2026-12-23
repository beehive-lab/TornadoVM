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
import static uk.ac.manchester.tornado.api.tile.MathDxReference.infoLike;
import static uk.ac.manchester.tornado.api.tile.MathDxReference.matrix;
import static uk.ac.manchester.tornado.api.tile.MathDxReference.matrixLike;
import static uk.ac.manchester.tornado.api.tile.MathDxReference.rounded;
import static uk.ac.manchester.tornado.api.tile.MathDxReference.rows;
import static uk.ac.manchester.tornado.api.tile.MathDxReference.store;
import static uk.ac.manchester.tornado.api.tile.MathDxReference.storeVector;
import static uk.ac.manchester.tornado.api.tile.MathDxReference.vector;
import static uk.ac.manchester.tornado.api.tile.MathDxReference.vectorLike;

/**
 * Dense solvers from cuSolverDx, called inside a tile kernel through MathDx Tile
 * ({@code cusolverdx::tiles} in CUDA Tile C++, {@code nvmath.tile.linalg} in Python). Obtained with
 * {@link TileContext#solver()}.
 *
 * <p>
 * Each call is compiled into the kernel: {@code tileiras} inlines a cuSolverDx SIMT implementation
 * chosen for the tile shape, precision and CTA size, so a factorization can follow a tile
 * {@code matmul} without a kernel boundary or a round trip through global memory.
 * </p>
 *
 * <p>
 * Operands are F32 or F64 tiles whose extents are powers of two. A matrix has shape {@code (M, N)};
 * a tile of shape {@code (Batch, M, N)} holds {@code Batch} independent problems solved in one call.
 * A routine with several results returns them as {@link TileResults}, in the order given below.
 * {@code info} is an S32 tile, a scalar or one value per problem: 0 on success, and positive
 * otherwise (typically the failing step). The routines do not check it.
 * </p>
 *
 * <p>
 * Compiling these calls needs CUDA 13.5 and the MathDx Tile package (see the tile API
 * documentation). On the JVM they run plain-Java reference implementations.
 * </p>
 */
public final class TileSolver {

    TileSolver() {
    }

    /**
     * Cholesky factorization of a symmetric positive-definite matrix.
     *
     * @param a
     *     {@code (M, M)} or {@code (Batch, M, M)}; only the selected triangle is read
     * @param fill
     *     the triangle holding {@code A} and receiving the factor
     * @return {@code (factor, info)}: {@code A = L L^T} (lower) or {@code U^T U} (upper)
     */
    public TileResults choleskyFactor(Tile a, FillMode fill) {
        MathDxReference.requireSquare("choleskyFactor", a);
        var factor = matrixLike(a, a.getDType(), rows(a), columns(a));
        var info = infoLike(a);
        for (int p = 0; p < batches(a); p++) {
            var m = matrix(a, p);
            info.getData()[p] = MathDxReference.cholesky(m, fill == FillMode.LOWER);
            store(factor, p, m);
        }
        return new TileResults(rounded(factor), info);
    }

    /**
     * Factors a symmetric positive-definite {@code A} and solves {@code A X = B}.
     *
     * @param a
     *     {@code (M, M)} or {@code (Batch, M, M)}
     * @param b
     *     {@code (M, K)} or {@code (Batch, M, K)}
     * @param fill
     *     the triangle of {@code A} to read
     * @return {@code (X, info)}, {@code X} shaped like {@code B}
     */
    public TileResults choleskySolve(Tile a, Tile b, FillMode fill) {
        MathDxReference.requireSystem("choleskySolve", a, b);
        var x = matrixLike(b, b.getDType(), rows(b), columns(b));
        var info = infoLike(a);
        for (int p = 0; p < batches(a); p++) {
            var f = matrix(a, p);
            var rhs = matrix(b, p);
            int status = MathDxReference.cholesky(f, fill == FillMode.LOWER);
            info.getData()[p] = status;
            if (status == 0) {
                MathDxReference.choleskySolve(f, rhs, fill == FillMode.LOWER);
            }
            store(x, p, rhs);
        }
        return new TileResults(rounded(x), info);
    }

    /**
     * Solves {@code A X = B} with a factor from {@link #choleskyFactor}.
     *
     * @param factor
     *     the Cholesky factor, {@code (M, M)} or {@code (Batch, M, M)}
     * @param b
     *     {@code (M, K)} or {@code (Batch, M, K)}
     * @param fill
     *     the triangle the factor is in (as given to the factorization)
     * @return {@code X}, shaped like {@code B}
     */
    public Tile choleskySolveUsingFactor(Tile factor, Tile b, FillMode fill) {
        MathDxReference.requireSystem("choleskySolveUsingFactor", factor, b);
        var x = matrixLike(b, b.getDType(), rows(b), columns(b));
        for (int p = 0; p < batches(factor); p++) {
            var rhs = matrix(b, p);
            MathDxReference.choleskySolve(matrix(factor, p), rhs, fill == FillMode.LOWER);
            store(x, p, rhs);
        }
        return rounded(x);
    }

    /**
     * LU factorization, packed: unit-lower {@code L} below the diagonal and {@code U} on and above it.
     *
     * @param a
     *     {@code (M, N)} or {@code (Batch, M, N)}
     * @param pivot
     *     partial pivoting or none
     * @return {@code (LU, pivots, info)} with partial pivoting, where {@code pivots} is S32 of extent
     *     {@code min(M, N)} per problem (row {@code i} was interchanged with row {@code pivots[i]},
     *     1-based as in LAPACK); {@code (LU, info)} without
     */
    public TileResults luFactor(Tile a, PivotMode pivot) {
        int r = Math.min(rows(a), columns(a));
        var lu = matrixLike(a, a.getDType(), rows(a), columns(a));
        var pivots = vectorLike(a, DType.S32, r);
        var info = infoLike(a);
        for (int p = 0; p < batches(a); p++) {
            var m = matrix(a, p);
            var ipiv = pivot == PivotMode.PARTIAL ? new int[r] : null;
            info.getData()[p] = MathDxReference.lu(m, ipiv);
            store(lu, p, m);
            if (ipiv != null) {
                storeVector(pivots, p, java.util.Arrays.stream(ipiv).asDoubleStream().toArray());
            }
        }
        return pivot == PivotMode.PARTIAL ? new TileResults(rounded(lu), pivots, info) : new TileResults(rounded(lu), info);
    }

    /**
     * Factors {@code A} by LU and solves {@code A X = B}.
     *
     * @param a
     *     {@code (M, M)} or {@code (Batch, M, M)}
     * @param b
     *     {@code (M, K)} or {@code (Batch, M, K)}
     * @param pivot
     *     partial pivoting or none
     * @return {@code (X, info)}
     */
    public TileResults luSolve(Tile a, Tile b, PivotMode pivot) {
        MathDxReference.requireSystem("luSolve", a, b);
        var x = matrixLike(b, b.getDType(), rows(b), columns(b));
        var info = infoLike(a);
        for (int p = 0; p < batches(a); p++) {
            var m = matrix(a, p);
            var rhs = matrix(b, p);
            var ipiv = pivot == PivotMode.PARTIAL ? new int[rows(a)] : null;
            int status = MathDxReference.lu(m, ipiv);
            info.getData()[p] = status;
            if (status == 0) {
                MathDxReference.luSolve(m, ipiv, rhs);
            }
            store(x, p, rhs);
        }
        return new TileResults(rounded(x), info);
    }

    /**
     * Solves {@code A X = B} with partial-pivot factors from {@link #luFactor}.
     *
     * @param lu
     *     packed factors, {@code (M, M)} or {@code (Batch, M, M)}
     * @param pivots
     *     the pivots of the factorization
     * @param b
     *     {@code (M, K)} or {@code (Batch, M, K)}
     * @return {@code X}
     */
    public Tile luSolveUsingFactor(Tile lu, Tile pivots, Tile b) {
        MathDxReference.requireSystem("luSolveUsingFactor", lu, b);
        var x = matrixLike(b, b.getDType(), rows(b), columns(b));
        for (int p = 0; p < batches(lu); p++) {
            var rhs = matrix(b, p);
            var ipiv = java.util.Arrays.stream(vector(pivots, p)).mapToInt(v -> (int) v).toArray();
            MathDxReference.luSolve(matrix(lu, p), ipiv, rhs);
            store(x, p, rhs);
        }
        return rounded(x);
    }

    /**
     * Solves {@code A X = B} with no-pivot factors from {@link #luFactor}.
     *
     * @param lu
     *     packed factors, {@code (M, M)} or {@code (Batch, M, M)}
     * @param b
     *     {@code (M, K)} or {@code (Batch, M, K)}
     * @return {@code X}
     */
    public Tile luSolveUsingFactor(Tile lu, Tile b) {
        MathDxReference.requireSystem("luSolveUsingFactor", lu, b);
        var x = matrixLike(b, b.getDType(), rows(b), columns(b));
        for (int p = 0; p < batches(lu); p++) {
            var rhs = matrix(b, p);
            MathDxReference.luSolve(matrix(lu, p), null, rhs);
            store(x, p, rhs);
        }
        return rounded(x);
    }

    /**
     * Householder QR factorization, {@code M >= N}, packed as in LAPACK: {@code R} on and above the
     * diagonal, the reflectors below it.
     *
     * @param a
     *     {@code (M, N)} or {@code (Batch, M, N)}
     * @return {@code (QR, tau)}, {@code tau} of extent {@code N} per problem
     */
    public TileResults qrFactor(Tile a) {
        if (rows(a) < columns(a)) {
            throw new IllegalArgumentException("qrFactor needs M >= N");
        }
        var qr = matrixLike(a, a.getDType(), rows(a), columns(a));
        var tau = vectorLike(a, a.getDType(), columns(a));
        for (int p = 0; p < batches(a); p++) {
            var m = matrix(a, p);
            storeVector(tau, p, MathDxReference.qr(m));
            store(qr, p, m);
        }
        return new TileResults(rounded(qr), rounded(tau));
    }

    /**
     * Forms the thin {@code Q} of factors from {@link #qrFactor}.
     *
     * @param qr
     *     packed factors, {@code (M, N)} or {@code (Batch, M, N)}
     * @param tau
     *     their reflector scales
     * @return {@code Q}, {@code (M, N)} with orthonormal columns
     */
    public Tile qrGenerateQ(Tile qr, Tile tau) {
        var q = matrixLike(qr, qr.getDType(), rows(qr), columns(qr));
        for (int p = 0; p < batches(qr); p++) {
            store(q, p, MathDxReference.generateQ(matrix(qr, p), vector(tau, p)));
        }
        return rounded(q);
    }

    /**
     * Applies the implicit {@code op(Q)} of factors from {@link #qrFactor} to {@code C}.
     *
     * @param qr
     *     packed factors, {@code (M, N)} or {@code (Batch, M, N)}
     * @param tau
     *     their reflector scales
     * @param c
     *     {@code (M, K)} for the left side, {@code (K, M)} for the right
     * @param side
     *     {@code op(Q) C} or {@code C op(Q)}
     * @param transpose
     *     {@code op(Q)} is {@code Q} or {@code Q^T}
     * @return the product, shaped like {@code C}
     */
    public Tile qrMultiplyByQ(Tile qr, Tile tau, Tile c, SideMode side, TransposeMode transpose) {
        var out = matrixLike(c, c.getDType(), rows(c), columns(c));
        for (int p = 0; p < batches(qr); p++) {
            store(out, p, MathDxReference.multiplyByQ(matrix(qr, p), vector(tau, p), matrix(c, p), side == SideMode.LEFT, transpose == TransposeMode.TRANS));
        }
        return rounded(out);
    }

    /**
     * Least-squares or minimum-norm solution of {@code op(A) X = B}.
     *
     * @param a
     *     {@code (M, N)} or {@code (Batch, M, N)}
     * @param b
     *     {@code (M, K)} without transpose, {@code (N, K)} with
     * @param transpose
     *     {@code op(A)}
     * @return {@code (factors, tau, X)}: the QR (or LQ) factors of {@code A}, their scales, and
     *     {@code X} of shape {@code (N, K)} without transpose or {@code (M, K)} with
     */
    public TileResults leastSquaresSolve(Tile a, Tile b, TransposeMode transpose) {
        int m = rows(a);
        int n = columns(a);
        int k = columns(b);
        boolean trans = transpose == TransposeMode.TRANS;
        var factors = matrixLike(a, a.getDType(), m, n);
        var tau = vectorLike(a, a.getDType(), Math.min(m, n));
        var x = matrixLike(a, a.getDType(), trans ? m : n, k);
        for (int p = 0; p < batches(a); p++) {
            var matrix = matrix(a, p);
            // The factors of A itself: QR when tall, LQ (the QR of A^T, transposed) when wide.
            var f = m >= n ? matrix : MathDxReference.transpose(matrix);
            storeVector(tau, p, MathDxReference.qr(f));
            store(factors, p, m >= n ? f : MathDxReference.transpose(f));
            store(x, p, leastSquares(trans ? MathDxReference.transpose(matrix(a, p)) : matrix(a, p), matrix(b, p)));
        }
        return new TileResults(rounded(factors), rounded(tau), rounded(x));
    }

    /** {@code argmin ||op X - B||}, or the minimum-norm solution when {@code op} is wide. */
    private static double[][] leastSquares(double[][] op, double[][] b) {
        int rows = op.length;
        int cols = op[0].length;
        if (rows >= cols) {
            var f = op;
            var tau = MathDxReference.qr(f);
            var qtb = MathDxReference.multiplyByQ(f, tau, b, true, true);
            var x = new double[cols][];
            for (int i = 0; i < cols; i++) {
                x[i] = qtb[i];
            }
            MathDxReference.triangularSolveLeft(java.util.Arrays.copyOf(f, cols), x, false, false, false);
            return x;
        }
        // Wide: op^T = Q R, op = R^T Q^T; solve R^T y = b, then x = Q y.
        var f = MathDxReference.transpose(op);
        var tau = MathDxReference.qr(f);
        var square = new double[rows][];
        for (int i = 0; i < rows; i++) {
            square[i] = java.util.Arrays.copyOf(f[i], rows);
        }
        var y = new double[cols][b[0].length];
        var top = new double[rows][];
        for (int i = 0; i < rows; i++) {
            top[i] = b[i].clone();
        }
        MathDxReference.triangularSolveLeft(square, top, false, false, true);
        for (int i = 0; i < rows; i++) {
            y[i] = top[i];
        }
        return MathDxReference.multiplyByQ(f, tau, y, true, false);
    }

    /**
     * Eigenvalues (and eigenvectors) of a real symmetric matrix.
     *
     * @param a
     *     {@code (N, N)} or {@code (Batch, N, N)}; only the selected triangle is read
     * @param fill
     *     the triangle holding {@code A}
     * @param vectors
     *     whether to compute eigenvectors
     * @return {@code (w, info)} or, with vectors, {@code (w, V, info)}: {@code w} ascending, of extent
     *     {@code N} per problem; {@code V} holds the eigenvectors as columns
     */
    public TileResults eigHermitian(Tile a, FillMode fill, EigVectors vectors) {
        MathDxReference.requireSquare("eigHermitian", a);
        int n = rows(a);
        var w = vectorLike(a, a.getDType(), n);
        var v = matrixLike(a, a.getDType(), n, n);
        var info = infoLike(a);
        for (int p = 0; p < batches(a); p++) {
            var columnsOfV = vectors == EigVectors.ALL ? new double[n][n] : null;
            storeVector(w, p, MathDxReference.symmetricEigen(matrix(a, p), fill == FillMode.LOWER, columnsOfV));
            if (columnsOfV != null) {
                store(v, p, columnsOfV);
            }
        }
        return vectors == EigVectors.ALL ? new TileResults(rounded(w), rounded(v), info) : new TileResults(rounded(w), info);
    }

    /**
     * Householder LQ factorization, {@code M <= N}: {@code L} on and below the diagonal, the reflectors above it.
     *
     * @param a
     *     {@code (M, N)} or {@code (Batch, M, N)}
     * @return {@code (LQ, tau)}, {@code tau} of extent {@code M} per problem
     */
    public TileResults lqFactor(Tile a) {
        if (rows(a) > columns(a)) {
            throw new IllegalArgumentException("lqFactor needs M <= N");
        }
        var lq = matrixLike(a, a.getDType(), rows(a), columns(a));
        var tau = vectorLike(a, a.getDType(), rows(a));
        for (int p = 0; p < batches(a); p++) {
            // A^T = Q R, so A = R^T Q^T = L Q with the reflectors of A^T.
            var t = MathDxReference.transpose(matrix(a, p));
            storeVector(tau, p, MathDxReference.qr(t));
            store(lq, p, MathDxReference.transpose(t));
        }
        return new TileResults(rounded(lq), rounded(tau));
    }

    /**
     * Forms the explicit {@code Q} (orthonormal rows) of factors from {@link #lqFactor}.
     *
     * @param lq
     *     packed factors, {@code (M, N)} or {@code (Batch, M, N)}
     * @param tau
     *     their reflector scales
     * @return {@code Q}, {@code (M, N)}
     */
    public Tile lqGenerateQ(Tile lq, Tile tau) {
        var q = matrixLike(lq, lq.getDType(), rows(lq), columns(lq));
        for (int p = 0; p < batches(lq); p++) {
            store(q, p, MathDxReference.transpose(MathDxReference.generateQ(MathDxReference.transpose(matrix(lq, p)), vector(tau, p))));
        }
        return rounded(q);
    }

    /**
     * Applies the implicit {@code op(Q)} of factors from {@link #lqFactor} to {@code C}.
     *
     * @param lq
     *     packed factors, {@code (M, N)} or {@code (Batch, M, N)}
     * @param tau
     *     their reflector scales
     * @param c
     *     {@code (N, K)} for the left side, {@code (K, N)} for the right
     * @param side
     *     {@code op(Q) C} or {@code C op(Q)}
     * @param transpose
     *     {@code op(Q)} is {@code Q} or {@code Q^T}
     * @return the product, shaped like {@code C}
     */
    public Tile lqMultiplyByQ(Tile lq, Tile tau, Tile c, SideMode side, TransposeMode transpose) {
        var out = matrixLike(c, c.getDType(), rows(c), columns(c));
        for (int p = 0; p < batches(lq); p++) {
            // Q is the transpose of the QR factors' Q of A^T, so op(Q) swaps the transpose.
            store(out, p, MathDxReference.multiplyByQ(MathDxReference.transpose(matrix(lq, p)), vector(tau, p), matrix(c, p), side == SideMode.LEFT,
                    transpose != TransposeMode.TRANS));
        }
        return rounded(out);
    }

    /**
     * LAPACK's modified no-pivot LU, {@code M >= N}: {@code A - diag(S) = L U} with {@code S[j] = -sign} of the
     * updated diagonal at step {@code j} (the reconstruction step of Householder QR from orthonormal columns).
     *
     * @param a
     *     {@code (M, N)} or {@code (Batch, M, N)}
     * @return {@code (LU, S)}, {@code S} of extent {@code N} per problem
     */
    public TileResults modifiedLuFactor(Tile a) {
        var lu = matrixLike(a, a.getDType(), rows(a), columns(a));
        var signs = vectorLike(a, a.getDType(), columns(a));
        for (int p = 0; p < batches(a); p++) {
            var m = matrix(a, p);
            storeVector(signs, p, MathDxReference.modifiedLu(m));
            store(lu, p, m);
        }
        return new TileResults(rounded(lu), signs);
    }

    /**
     * Solves a tridiagonal system without pivoting.
     *
     * @param dl
     *     subdiagonal, {@code (N)}: {@code dl[i] = A[i+1][i]}, {@code dl[N-1]} unused (LAPACK's layout, padded)
     * @param d
     *     diagonal, {@code (N)}
     * @param du
     *     superdiagonal, {@code (N)}: {@code du[i] = A[i][i+1]}, {@code du[N-1]} unused
     * @param b
     *     right-hand side {@code (N)} or right-hand sides {@code (N, K)}
     * @return {@code (X, info)}, {@code X} shaped like {@code B}
     */
    public TileResults tridiagonalSolve(Tile dl, Tile d, Tile du, Tile b) {
        int n = d.getDimension(0);
        int k = b.getRank() == 1 ? 1 : b.getDimension(1);
        var rhs = new double[n][k];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < k; j++) {
                rhs[i][j] = b.getData()[i * k + j];
            }
        }
        var info = Tile.allocate(DType.S32, new int[0]);
        info.getData()[0] = MathDxReference.tridiagonalSolve(vector(dl, 0), vector(d, 0), vector(du, 0), rhs);
        var x = Tile.allocate(b.getDType(), b.getShape().clone());
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < k; j++) {
                x.getData()[i * k + j] = rhs[i][j];
            }
        }
        return new TileResults(rounded(x), info);
    }

    /**
     * Eigenvalues (and eigenvectors) of a symmetric tridiagonal matrix.
     *
     * @param d
     *     diagonal, {@code (N)}
     * @param e
     *     off-diagonal, {@code (N)}: {@code e[i] = T[i][i+1]}, {@code e[N-1]} unused
     * @param vectors
     *     whether to compute eigenvectors
     * @return {@code (w, info)} or {@code (w, V, info)}, {@code w} ascending, {@code V} with the eigenvectors as columns
     */
    public TileResults eigHermitianTridiagonal(Tile d, Tile e, EigVectors vectors) {
        int n = d.getDimension(0);
        var columnsOfV = vectors == EigVectors.ALL ? new double[n][n] : null;
        var w = Tile.allocate(d.getDType(), new int[] { n });
        storeVector(w, 0, MathDxReference.symmetricEigen(MathDxReference.tridiagonal(vector(d, 0), vector(e, 0)), true, columnsOfV));
        var info = Tile.allocate(DType.S32, new int[0]);
        if (columnsOfV == null) {
            return new TileResults(rounded(w), info);
        }
        var v = Tile.allocate(d.getDType(), new int[] { n, n });
        store(v, 0, columnsOfV);
        return new TileResults(rounded(w), rounded(v), info);
    }

    /**
     * Reduces a generalized symmetric-definite eigenproblem to a standard one, given the Cholesky factor of {@code B}
     * from {@link #choleskyFactor}: type 1 ({@code A x = w B x}) gives {@code L^-1 A L^-T}; types 2 ({@code A B x = w x})
     * and 3 ({@code B A x = w x}) give {@code L^T A L}. Only the selected triangle of the result is meaningful.
     *
     * @param a
     *     symmetric, {@code (N, N)} or {@code (Batch, N, N)}; the selected triangle is read
     * @param bFactor
     *     the Cholesky factor of {@code B}, in the selected triangle
     * @param type
     *     the problem type, 1, 2 or 3, a compile-time constant
     * @param fill
     *     the triangle of {@code A} and of the factor
     * @return the standard-problem matrix
     */
    public Tile generalizedToStandardEigHermitian(Tile a, Tile bFactor, int type, FillMode fill) {
        MathDxReference.requireSquare("generalizedToStandardEigHermitian", a);
        boolean lower = fill == FillMode.LOWER;
        var c = matrixLike(a, a.getDType(), rows(a), columns(a));
        for (int p = 0; p < batches(a); p++) {
            var l = MathDxReference.lowerFactor(matrix(bFactor, p), lower);
            store(c, p, MathDxReference.generalizedToStandard(MathDxReference.symmetric(matrix(a, p), lower), l, type));
        }
        return rounded(c);
    }

    /**
     * Eigenvalues (and B-orthonormal eigenvectors) of a generalized symmetric-definite eigenproblem: type 1,
     * {@code A x = w B x}; type 2, {@code A B x = w x}; type 3, {@code B A x = w x}.
     *
     * @param a
     *     symmetric, {@code (N, N)} or {@code (Batch, N, N)}; the selected triangle is read
     * @param b
     *     symmetric positive definite, the same shape; the selected triangle is read
     * @param type
     *     the problem type, 1, 2 or 3, a compile-time constant
     * @param fill
     *     the triangle of {@code A} and {@code B}
     * @param vectors
     *     whether to compute eigenvectors
     * @return {@code (w, info)} or {@code (w, V, info)}, {@code w} ascending
     */
    public TileResults generalizedEigHermitian(Tile a, Tile b, int type, FillMode fill, EigVectors vectors) {
        MathDxReference.requireSquare("generalizedEigHermitian", a);
        boolean lower = fill == FillMode.LOWER;
        int n = rows(a);
        var w = vectorLike(a, a.getDType(), n);
        var v = matrixLike(a, a.getDType(), n, n);
        var info = MathDxReference.infoLike(a);
        for (int p = 0; p < batches(a); p++) {
            var factor = matrix(b, p);
            info.getData()[p] = MathDxReference.cholesky(factor, lower);
            var l = MathDxReference.lowerFactor(factor, lower);
            var c = MathDxReference.generalizedToStandard(MathDxReference.symmetric(matrix(a, p), lower), l, type);
            var y = vectors == EigVectors.ALL ? new double[n][n] : null;
            storeVector(w, p, MathDxReference.symmetricEigen(c, true, y));
            if (y != null) {
                // Back-transform: types 1 and 2, x = L^-T y; type 3, x = L y.
                store(v, p, type == 3 ? MathDxReference.multiply(l, y) : MathDxReference.lowerTransposeSolve(l, y));
            }
        }
        return vectors == EigVectors.ALL ? new TileResults(rounded(w), rounded(v), info) : new TileResults(rounded(w), info);
    }

    /**
     * Singular value decomposition {@code A = U diag(S) Vt}.
     *
     * @param a
     *     {@code (M, N)} or {@code (Batch, M, N)}
     * @param leftVectors
     *     the left singular vectors to compute
     * @param rightVectors
     *     the right singular vectors to compute; {@code NONE} only with {@code NONE}
     * @return {@code (S, info)} without vectors, else {@code (U, S, Vt, info)}: {@code S} descending, of extent
     *     {@code R = min(M, N)}; {@code U} is {@code (M, R)} thin or {@code (M, M)}; {@code Vt} is {@code (R, N)} thin or {@code (N, N)}
     */
    public TileResults svd(Tile a, SvdVectors leftVectors, SvdVectors rightVectors) {
        int m = rows(a);
        int n = columns(a);
        int r = Math.min(m, n);
        boolean none = leftVectors == SvdVectors.NONE;
        if (none != (rightVectors == SvdVectors.NONE)) {
            throw new IllegalArgumentException("svd: the jobs must both be NONE, or each THIN or ALL");
        }
        int uColumns = leftVectors == SvdVectors.ALL ? m : r;
        int vtRows = rightVectors == SvdVectors.ALL ? n : r;
        var s = vectorLike(a, a.getDType(), r);
        var u = matrixLike(a, a.getDType(), m, uColumns);
        var vt = matrixLike(a, a.getDType(), vtRows, n);
        var info = MathDxReference.infoLike(a);
        for (int p = 0; p < batches(a); p++) {
            var uM = none ? null : new double[m][uColumns];
            var vtM = none ? null : new double[vtRows][n];
            storeVector(s, p, java.util.Arrays.copyOf(MathDxReference.svd(matrix(a, p), uM, vtM), r));
            if (!none) {
                store(u, p, uM);
                store(vt, p, vtM);
            }
        }
        return none ? new TileResults(rounded(s), info) : new TileResults(rounded(u), rounded(s), rounded(vt), info);
    }

    /**
     * Singular value decomposition of an upper bidiagonal matrix.
     *
     * @param d
     *     diagonal, {@code (N)}
     * @param e
     *     superdiagonal, {@code (N)}: {@code e[i] = B[i][i+1]}, {@code e[N-1]} unused
     * @param leftVectors
     *     the left singular vectors to compute
     * @param rightVectors
     *     the right singular vectors to compute; {@code NONE} only with {@code NONE}
     * @return {@code (S, info)} or {@code (U, S, Vt, info)} with {@code U} and {@code Vt} {@code (N, N)}
     */
    public TileResults svdBidiagonal(Tile d, Tile e, SvdVectors leftVectors, SvdVectors rightVectors) {
        int n = d.getDimension(0);
        var b = Tile.allocate(d.getDType(), new int[] { n, n });
        store(b, 0, MathDxReference.bidiagonal(vector(d, 0), vector(e, 0)));
        var results = svd(b, leftVectors, rightVectors);
        var info = Tile.allocate(DType.S32, new int[0]);
        return results.size() == 2 ? new TileResults(results.get(0), info) : new TileResults(results.get(0), results.get(1), results.get(2), info);
    }
}
