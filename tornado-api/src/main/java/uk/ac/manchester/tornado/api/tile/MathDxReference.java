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

/**
 * Plain-Java dense linear algebra behind the JVM execution of the MathDx tile routines
 * ({@link TileSolver}, {@link TileBlas}). Matrices are row-major {@code double[][]}; the algorithms are
 * the textbook (LAPACK-style) ones, so factors match cuSolverDx where the factorization is unique and
 * agree up to the usual sign and ordering freedoms elsewhere (eigenvectors).
 */
final class MathDxReference {

    private MathDxReference() {
    }

    // ------------------------------------------------------------------ tiles <-> matrices

    /** Number of independent problems in a tile: its leading extent when rank 3, else one. */
    static int batches(Tile t) {
        return t.getRank() == 3 ? t.getDimension(0) : 1;
    }

    static int rows(Tile t) {
        return t.getDimension(t.getRank() - 2);
    }

    static int columns(Tile t) {
        return t.getDimension(t.getRank() - 1);
    }

    static double[][] matrix(Tile t, int batch) {
        int m = rows(t);
        int n = columns(t);
        var out = new double[m][n];
        var data = t.getData();
        int base = batch * m * n;
        for (int i = 0; i < m; i++) {
            System.arraycopy(data, base + i * n, out[i], 0, n);
        }
        return out;
    }

    static void store(Tile t, int batch, double[][] value) {
        int m = rows(t);
        int n = columns(t);
        var data = t.getData();
        int base = batch * m * n;
        for (int i = 0; i < m; i++) {
            System.arraycopy(value[i], 0, data, base + i * n, n);
        }
    }

    /** A tile of the given matrix shape, batched like {@code like}. */
    static Tile matrixLike(Tile like, DType dtype, int m, int n) {
        return Tile.allocate(dtype, like.getRank() == 3 ? new int[] { batches(like), m, n } : new int[] { m, n });
    }

    /** A vector tile of extent {@code n} per problem: {@code (n)} or {@code (Batch, n)}. */
    static Tile vectorLike(Tile like, DType dtype, int n) {
        return Tile.allocate(dtype, like.getRank() == 3 ? new int[] { batches(like), n } : new int[] { n });
    }

    /** The status tile: scalar, or {@code (Batch)}. */
    static Tile infoLike(Tile like) {
        return Tile.allocate(DType.S32, like.getRank() == 3 ? new int[] { batches(like) } : new int[0]);
    }

    static double[] vector(Tile t, int batch) {
        int n = t.getDimension(t.getRank() - 1);
        var out = new double[n];
        System.arraycopy(t.getData(), batch * n, out, 0, n);
        return out;
    }

    static void storeVector(Tile t, int batch, double[] value) {
        System.arraycopy(value, 0, t.getData(), batch * value.length, value.length);
    }

    static void requireSquare(String routine, Tile a) {
        if (a.getRank() < 2 || a.getRank() > 3 || rows(a) != columns(a)) {
            throw new IllegalArgumentException(routine + ": A must be a square matrix or a batch of them");
        }
    }

    static void requireSystem(String routine, Tile a, Tile b) {
        requireSquare(routine, a);
        if (b.getRank() != a.getRank() || rows(b) != rows(a) || batches(a) != batches(b)) {
            throw new IllegalArgumentException(routine + ": B must have the rows and batch extent of A");
        }
    }

    // ------------------------------------------------------------------ Cholesky

    /** Factors {@code a} in place in the selected triangle; returns 0, or the 1-based order of the first non-positive leading minor. */
    static int cholesky(double[][] a, boolean lower) {
        int n = a.length;
        for (int j = 0; j < n; j++) {
            double d = a[j][j];
            for (int k = 0; k < j; k++) {
                double l = lower ? a[j][k] : a[k][j];
                d -= l * l;
            }
            if (!(d > 0.0)) {
                return j + 1;
            }
            d = Math.sqrt(d);
            a[j][j] = d;
            for (int i = j + 1; i < n; i++) {
                double s = lower ? a[i][j] : a[j][i];
                for (int k = 0; k < j; k++) {
                    s -= lower ? a[i][k] * a[j][k] : a[k][i] * a[k][j];
                }
                if (lower) {
                    a[i][j] = s / d;
                } else {
                    a[j][i] = s / d;
                }
            }
        }
        return 0;
    }

    /** Solves {@code A X = B} from the Cholesky factor in the selected triangle of {@code f}; overwrites {@code b}. */
    static void choleskySolve(double[][] f, double[][] b, boolean lower) {
        // A = L L^T: L y = b, then L^T x = y. With the upper factor U = L^T.
        triangularSolveLeft(f, b, lower, false, !lower);
        triangularSolveLeft(f, b, lower, false, lower);
    }

    // ------------------------------------------------------------------ LU

    /** LU with partial pivoting in place; {@code pivots} receives 1-based row interchanges (LAPACK). Returns info. */
    static int lu(double[][] a, int[] pivots) {
        int m = a.length;
        int n = a[0].length;
        int info = 0;
        for (int j = 0; j < Math.min(m, n); j++) {
            int p = j;
            if (pivots != null) {
                for (int i = j + 1; i < m; i++) {
                    if (Math.abs(a[i][j]) > Math.abs(a[p][j])) {
                        p = i;
                    }
                }
                pivots[j] = p + 1;
                if (p != j) {
                    var row = a[p];
                    a[p] = a[j];
                    a[j] = row;
                }
            }
            if (a[j][j] == 0.0) {
                if (info == 0) {
                    info = j + 1;
                }
                continue;
            }
            for (int i = j + 1; i < m; i++) {
                a[i][j] /= a[j][j];
                for (int k = j + 1; k < n; k++) {
                    a[i][k] -= a[i][j] * a[j][k];
                }
            }
        }
        return info;
    }

    /** Solves {@code A X = B} from packed LU factors (and 1-based pivots, or null); overwrites {@code b}. */
    static void luSolve(double[][] lu, int[] pivots, double[][] b) {
        if (pivots != null) {
            for (int i = 0; i < pivots.length; i++) {
                int p = pivots[i] - 1;
                if (p != i) {
                    var row = b[p];
                    b[p] = b[i];
                    b[i] = row;
                }
            }
        }
        triangularSolveLeft(lu, b, true, true, false);
        triangularSolveLeft(lu, b, false, false, false);
    }

    // ------------------------------------------------------------------ triangular

    /**
     * Solves {@code op(T) X = B} in place, where {@code T} is the selected triangle of {@code a}.
     *
     * @param lower
     *     read the lower triangle (else the upper)
     * @param unit
     *     take the diagonal as ones
     * @param transpose
     *     solve with {@code T^T}
     */
    static void triangularSolveLeft(double[][] a, double[][] b, boolean lower, boolean unit, boolean transpose) {
        int n = a.length;
        int k = b[0].length;
        // op(T) is lower triangular, solved top-down, when exactly one of lower and transpose holds.
        boolean forward = lower != transpose;
        for (int c = 0; c < k; c++) {
            for (int step = 0; step < n; step++) {
                int i = forward ? step : n - 1 - step;
                double s = b[i][c];
                for (int j = 0; j < n; j++) {
                    if ((forward && j < i) || (!forward && j > i)) {
                        s -= (transpose ? a[j][i] : a[i][j]) * b[j][c];
                    }
                }
                b[i][c] = unit ? s : s / a[i][i];
            }
        }
    }

    static double[][] transpose(double[][] a) {
        var t = new double[a[0].length][a.length];
        for (int i = 0; i < a.length; i++) {
            for (int j = 0; j < a[0].length; j++) {
                t[j][i] = a[i][j];
            }
        }
        return t;
    }

    // ------------------------------------------------------------------ Householder QR

    /** Householder QR in place (LAPACK geqrf layout: R on and above the diagonal, reflectors below with an implicit unit head). */
    static double[] qr(double[][] a) {
        int m = a.length;
        int n = a[0].length;
        int r = Math.min(m, n);
        var tau = new double[r];
        for (int j = 0; j < r; j++) {
            double alpha = a[j][j];
            double norm = 0;
            for (int i = j + 1; i < m; i++) {
                norm += a[i][j] * a[i][j];
            }
            if (norm == 0.0) {
                tau[j] = 0.0;
                continue;
            }
            double beta = -Math.copySign(Math.sqrt(alpha * alpha + norm), alpha);
            tau[j] = (beta - alpha) / beta;
            double scale = 1.0 / (alpha - beta);
            for (int i = j + 1; i < m; i++) {
                a[i][j] *= scale;
            }
            a[j][j] = beta;
            // Apply H = I - tau v v^T to the trailing columns.
            for (int c = j + 1; c < n; c++) {
                double s = a[j][c];
                for (int i = j + 1; i < m; i++) {
                    s += a[i][j] * a[i][c];
                }
                s *= tau[j];
                a[j][c] -= s;
                for (int i = j + 1; i < m; i++) {
                    a[i][c] -= s * a[i][j];
                }
            }
        }
        return tau;
    }

    /** Applies reflector {@code j} of {@code (qr, tau)} to the rows of {@code c} from the left: {@code c = H_j c}. */
    private static void reflectLeft(double[][] qr, double[] tau, int j, double[][] c) {
        int m = qr.length;
        for (int col = 0; col < c[0].length; col++) {
            double s = c[j][col];
            for (int i = j + 1; i < m; i++) {
                s += qr[i][j] * c[i][col];
            }
            s *= tau[j];
            c[j][col] -= s;
            for (int i = j + 1; i < m; i++) {
                c[i][col] -= s * qr[i][j];
            }
        }
    }

    /** {@code op(Q) C} for left, else {@code C op(Q)}, with {@code Q = H_0 H_1 ... H_{r-1}}. */
    static double[][] multiplyByQ(double[][] qr, double[] tau, double[][] c, boolean left, boolean transpose) {
        if (!left) {
            // C op(Q) = (op(Q)^T C^T)^T.
            return transpose(multiplyByQ(qr, tau, transpose(c), true, !transpose));
        }
        var out = new double[c.length][];
        for (int i = 0; i < c.length; i++) {
            out[i] = c[i].clone();
        }
        int r = tau.length;
        // Q C applies H_{r-1} first; Q^T C applies H_0 first (each H is symmetric).
        for (int step = 0; step < r; step++) {
            reflectLeft(qr, tau, transpose ? step : r - 1 - step, out);
        }
        return out;
    }

    /** The thin {@code Q} (M x N) of packed QR factors. */
    static double[][] generateQ(double[][] qr, double[] tau) {
        int m = qr.length;
        int n = qr[0].length;
        var identity = new double[m][n];
        for (int i = 0; i < Math.min(m, n); i++) {
            identity[i][i] = 1.0;
        }
        return multiplyByQ(qr, tau, identity, true, false);
    }

    // ------------------------------------------------------------------ symmetric eigenproblem

    /**
     * Cyclic Jacobi on the symmetric matrix formed from the selected triangle of {@code a}; returns the
     * eigenvalues in ascending order and, if {@code vectors} is not null, the matching eigenvectors as its columns.
     */
    static double[] symmetricEigen(double[][] a, boolean lower, double[][] vectors) {
        int n = a.length;
        var s = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                boolean stored = lower ? i >= j : i <= j;
                s[i][j] = stored ? a[i][j] : a[j][i];
            }
        }
        var v = new double[n][n];
        for (int i = 0; i < n; i++) {
            v[i][i] = 1.0;
        }
        for (int sweep = 0; sweep < 100; sweep++) {
            double off = 0;
            for (int p = 0; p < n; p++) {
                for (int q = p + 1; q < n; q++) {
                    off += s[p][q] * s[p][q];
                }
            }
            if (off < 1e-30) {
                break;
            }
            for (int p = 0; p < n; p++) {
                for (int q = p + 1; q < n; q++) {
                    if (s[p][q] == 0.0) {
                        continue;
                    }
                    double theta = (s[q][q] - s[p][p]) / (2 * s[p][q]);
                    double t = Math.copySign(1.0, theta) / (Math.abs(theta) + Math.sqrt(theta * theta + 1));
                    double c = 1 / Math.sqrt(t * t + 1);
                    double sn = t * c;
                    for (int k = 0; k < n; k++) {
                        double skp = s[k][p];
                        double skq = s[k][q];
                        s[k][p] = c * skp - sn * skq;
                        s[k][q] = sn * skp + c * skq;
                    }
                    for (int k = 0; k < n; k++) {
                        double spk = s[p][k];
                        double sqk = s[q][k];
                        s[p][k] = c * spk - sn * sqk;
                        s[q][k] = sn * spk + c * sqk;
                    }
                    for (int k = 0; k < n; k++) {
                        double vkp = v[k][p];
                        double vkq = v[k][q];
                        v[k][p] = c * vkp - sn * vkq;
                        v[k][q] = sn * vkp + c * vkq;
                    }
                }
            }
        }
        var order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        java.util.Arrays.sort(order, (x, y) -> Double.compare(s[x][x], s[y][y]));
        var w = new double[n];
        for (int i = 0; i < n; i++) {
            w[i] = s[order[i]][order[i]];
            if (vectors != null) {
                for (int k = 0; k < n; k++) {
                    vectors[k][i] = v[k][order[i]];
                }
            }
        }
        return w;
    }

    // ------------------------------------------------------------------ modified LU, tridiagonal

    /**
     * LAPACK's modified no-pivot LU (dlaorhr_col_getrfnp): at each step {@code s_j = -sign(a_jj)} (+1 for zero) is
     * subtracted from the diagonal before eliminating, so {@code A - diag(S) = L U}. Factors in place; returns S.
     */
    static double[] modifiedLu(double[][] a) {
        int m = a.length;
        int n = a[0].length;
        var s = new double[n];
        for (int j = 0; j < n; j++) {
            s[j] = a[j][j] >= 0 ? -1.0 : 1.0;
            a[j][j] -= s[j];
            for (int i = j + 1; i < m; i++) {
                a[i][j] /= a[j][j];
                for (int k = j + 1; k < n; k++) {
                    a[i][k] -= a[i][j] * a[j][k];
                }
            }
        }
        return s;
    }

    /**
     * Solves a tridiagonal system without pivoting (Thomas algorithm). As in LAPACK, {@code dl[i]} is {@code A[i+1][i]}
     * and {@code du[i]} is {@code A[i][i+1]}, the last entry of each padding. Overwrites {@code b}; returns info.
     */
    static int tridiagonalSolve(double[] dl, double[] d, double[] du, double[][] b) {
        int n = d.length;
        var c = new double[n];
        var diag = d.clone();
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                double w = dl[i - 1] / diag[i - 1];
                diag[i] -= w * du[i - 1];
                for (int k = 0; k < b[0].length; k++) {
                    b[i][k] -= w * b[i - 1][k];
                }
            }
            if (diag[i] == 0.0) {
                return i + 1;
            }
        }
        for (int i = n - 1; i >= 0; i--) {
            for (int k = 0; k < b[0].length; k++) {
                double v = b[i][k] - (i + 1 < n ? du[i] * b[i + 1][k] : 0.0);
                b[i][k] = v / diag[i];
            }
        }
        return 0;
    }

    /** The symmetric tridiagonal matrix of diagonal {@code d} and off-diagonal {@code e} ({@code e[i] = T[i][i+1]}). */
    static double[][] tridiagonal(double[] d, double[] e) {
        int n = d.length;
        var t = new double[n][n];
        for (int i = 0; i < n; i++) {
            t[i][i] = d[i];
            if (i + 1 < n) {
                t[i][i + 1] = e[i];
                t[i + 1][i] = e[i];
            }
        }
        return t;
    }

    /** The upper bidiagonal matrix of diagonal {@code d} and superdiagonal {@code e} ({@code e[i] = B[i][i+1]}). */
    static double[][] bidiagonal(double[] d, double[] e) {
        int n = d.length;
        var b = new double[n][n];
        for (int i = 0; i < n; i++) {
            b[i][i] = d[i];
            if (i + 1 < n) {
                b[i][i + 1] = e[i];
            }
        }
        return b;
    }

    // ------------------------------------------------------------------ generalized symmetric-definite eigenproblem

    static double[][] multiply(double[][] a, double[][] b) {
        var c = new double[a.length][b[0].length];
        for (int i = 0; i < a.length; i++) {
            for (int k = 0; k < b.length; k++) {
                for (int j = 0; j < b[0].length; j++) {
                    c[i][j] += a[i][k] * b[k][j];
                }
            }
        }
        return c;
    }

    /** The lower Cholesky factor L of a factor stored in the selected triangle (the upper U gives L = U^T); zero elsewhere. */
    static double[][] lowerFactor(double[][] factor, boolean lower) {
        int n = factor.length;
        var l = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j <= i; j++) {
                l[i][j] = lower ? factor[i][j] : factor[j][i];
            }
        }
        return l;
    }

    /** {@code L^-1 M} for lower-triangular L. */
    static double[][] lowerSolve(double[][] l, double[][] m) {
        var x = new double[m.length][];
        for (int i = 0; i < m.length; i++) {
            x[i] = m[i].clone();
        }
        triangularSolveLeft(l, x, true, false, false);
        return x;
    }

    /** {@code L^-T M} for lower-triangular L. */
    static double[][] lowerTransposeSolve(double[][] l, double[][] m) {
        var x = new double[m.length][];
        for (int i = 0; i < m.length; i++) {
            x[i] = m[i].clone();
        }
        triangularSolveLeft(l, x, true, false, true);
        return x;
    }

    /** The symmetric matrix formed from the selected triangle of {@code a}. */
    static double[][] symmetric(double[][] a, boolean lower) {
        int n = a.length;
        var s = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                boolean stored = lower ? i >= j : i <= j;
                s[i][j] = stored ? a[i][j] : a[j][i];
            }
        }
        return s;
    }

    /**
     * The standard problem of a generalized one (LAPACK hegst) given B's Cholesky factor L: type 1,
     * {@code L^-1 A L^-T}; types 2 and 3, {@code L^T A L}.
     */
    static double[][] generalizedToStandard(double[][] a, double[][] l, int type) {
        if (type == 1) {
            return transpose(lowerSolve(l, transpose(lowerSolve(l, a))));
        }
        return multiply(multiply(transpose(l), a), l);
    }

    // ------------------------------------------------------------------ SVD (one-sided Jacobi)

    /**
     * The SVD of {@code a} (M x N) by one-sided Jacobi. Returns S (descending), and fills {@code u} (M x M or M x R)
     * and {@code vt} (N x N or R x N) when they are not null, completing the bases when they are square.
     */
    static double[] svd(double[][] a, double[][] u, double[][] vt) {
        int m = a.length;
        int n = a[0].length;
        if (m < n) {
            // A^T = V S U^T: swap the roles.
            double[][] ut = vt == null ? null : new double[vt[0].length][vt.length];
            double[][] v = u == null ? null : new double[u[0].length][u.length];
            var s = svd(transpose(a), ut, v);
            if (vt != null) {
                copyInto(vt, transpose(ut));
            }
            if (u != null) {
                copyInto(u, transpose(v));
            }
            return s;
        }
        var w = new double[m][];
        for (int i = 0; i < m; i++) {
            w[i] = a[i].clone();
        }
        var v = new double[n][n];
        for (int i = 0; i < n; i++) {
            v[i][i] = 1.0;
        }
        for (int sweep = 0; sweep < 60; sweep++) {
            double off = 0;
            for (int p = 0; p < n; p++) {
                for (int q = p + 1; q < n; q++) {
                    double alpha = 0;
                    double beta = 0;
                    double gamma = 0;
                    for (int i = 0; i < m; i++) {
                        alpha += w[i][p] * w[i][p];
                        beta += w[i][q] * w[i][q];
                        gamma += w[i][p] * w[i][q];
                    }
                    if (gamma == 0.0) {
                        continue;
                    }
                    off = Math.max(off, Math.abs(gamma) / Math.sqrt(alpha * beta));
                    double zeta = (beta - alpha) / (2 * gamma);
                    double t = Math.copySign(1.0, zeta) / (Math.abs(zeta) + Math.sqrt(1 + zeta * zeta));
                    double c = 1 / Math.sqrt(1 + t * t);
                    double sn = c * t;
                    for (int i = 0; i < m; i++) {
                        double wp = w[i][p];
                        w[i][p] = c * wp - sn * w[i][q];
                        w[i][q] = sn * wp + c * w[i][q];
                    }
                    for (int i = 0; i < n; i++) {
                        double vp = v[i][p];
                        v[i][p] = c * vp - sn * v[i][q];
                        v[i][q] = sn * vp + c * v[i][q];
                    }
                }
            }
            if (off < 1e-15) {
                break;
            }
        }
        var norms = new double[n];
        for (int j = 0; j < n; j++) {
            double s = 0;
            for (int i = 0; i < m; i++) {
                s += w[i][j] * w[i][j];
            }
            norms[j] = Math.sqrt(s);
        }
        var order = new Integer[n];
        for (int j = 0; j < n; j++) {
            order[j] = j;
        }
        java.util.Arrays.sort(order, (x, y) -> Double.compare(norms[y], norms[x]));
        var s = new double[n];
        var uCols = new double[m][n];
        for (int k = 0; k < n; k++) {
            int j = order[k];
            s[k] = norms[j];
            for (int i = 0; i < m; i++) {
                uCols[i][k] = norms[j] == 0 ? 0 : w[i][j] / norms[j];
            }
            if (vt != null) {
                for (int i = 0; i < n; i++) {
                    vt[k][i] = v[i][j];
                }
            }
        }
        if (u != null) {
            var full = complete(uCols, u[0].length);
            copyInto(u, full);
        }
        return s;
    }

    private static void copyInto(double[][] target, double[][] source) {
        for (int i = 0; i < target.length; i++) {
            System.arraycopy(source[i], 0, target[i], 0, target[i].length);
        }
    }

    /** The first {@code columns} columns of an orthonormal basis that starts with the orthonormal columns of {@code q}. */
    private static double[][] complete(double[][] q, int columns) {
        int m = q.length;
        int have = q[0].length;
        var basis = new double[m][columns];
        for (int i = 0; i < m; i++) {
            System.arraycopy(q[i], 0, basis[i], 0, Math.min(have, columns));
        }
        int next = have;
        for (int e = 0; e < m && next < columns; e++) {
            var c = new double[m];
            c[e] = 1.0;
            for (int pass = 0; pass < 2; pass++) {
                for (int k = 0; k < next; k++) {
                    double dot = 0;
                    for (int i = 0; i < m; i++) {
                        dot += basis[i][k] * c[i];
                    }
                    for (int i = 0; i < m; i++) {
                        c[i] -= dot * basis[i][k];
                    }
                }
            }
            double norm = 0;
            for (double x : c) {
                norm += x * x;
            }
            norm = Math.sqrt(norm);
            if (norm > 1e-8) {
                for (int i = 0; i < m; i++) {
                    basis[i][next] = c[i] / norm;
                }
                next++;
            }
        }
        return basis;
    }

    // ------------------------------------------------------------------ rounding

    /** Rounds every element of {@code t} to its element type, as the device result would be. */
    static Tile rounded(Tile t) {
        if (t.getDType() == DType.F32) {
            var data = t.getData();
            for (int i = 0; i < data.length; i++) {
                data[i] = (float) data[i];
            }
        }
        return t;
    }
}
