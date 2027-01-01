/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester.
 *
 * Portions of this file are derived from NVIDIA CUDALibrarySamples
 * (https://github.com/NVIDIA/CUDALibrarySamples), Copyright (c) 2026 NVIDIA CORPORATION
 * & AFFILIATES. All rights reserved. Used under the Apache License, Version 2.0.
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
package uk.ac.manchester.tornado.unittests.tile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static uk.ac.manchester.tornado.unittests.tile.MathDxTestSupport.floats;
import static uk.ac.manchester.tornado.unittests.tile.MathDxTestSupport.plan;
import static uk.ac.manchester.tornado.unittests.tile.MathDxTestSupport.random;

import java.util.Random;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.tile.EigVectors;
import uk.ac.manchester.tornado.api.tile.FillMode;
import uk.ac.manchester.tornado.api.tile.PartitionView;
import uk.ac.manchester.tornado.api.tile.SvdVectors;
import uk.ac.manchester.tornado.api.tile.Tile;
import uk.ac.manchester.tornado.api.tile.TileContext;
import uk.ac.manchester.tornado.api.tile.TileResults;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * The rest of NVIDIA's cuSolverDx simple samples (CUDALibrarySamples MathDx/Tile/cpp/cusolverdx/simple): LQ,
 * modified LU, tridiagonal solve, the tridiagonal and generalized symmetric eigensolvers, and the SVD of a general
 * and of a bidiagonal matrix. Each test checks the defining property of the result on the device output, and the
 * JVM execution of the same kernel where the result is unique.
 *
 * <pre>
 * tornado-test -V --jvm="-Dtornado.cuda.mathdx.home=/path/to/mathdx-tile" uk.ac.manchester.tornado.unittests.tile.TestTileMathDxSolverMore
 * </pre>
 */
public class TestTileMathDxSolverMore extends TornadoTestBase {

    private static final int M = 8;
    private static final int N = 16;
    private static final int K = 4;

    @BeforeEach
    public void mathDxMustBeAvailable() {
        TileSupport.requireMathDxSupport();
    }

    // -------------------------------------------------------------------------------------
    // Kernels
    // -------------------------------------------------------------------------------------

    /** lq: factor a wide matrix and form its Q; L is the lower triangle of the factors. */
    public static void lq(TileContext tc, FloatArray a, FloatArray q) {
        PartitionView av = tc.partition(tc.view(a, M, N), M, N);
        PartitionView qv = tc.partition(tc.view(q, M, N), M, N);
        TileResults factored = tc.solver().lqFactor(av.load(0, 0));
        qv.store(tc.solver().lqGenerateQ(factored.get(0), factored.get(1)), 0, 0);
        av.store(tc.blas().tril(factored.get(0)), 0, 0);
    }

    public static void modifiedLu(TileContext tc, FloatArray a, FloatArray signs) {
        PartitionView av = tc.partition(tc.view(a, N, M), N, M);
        PartitionView sv = tc.partition(tc.view(signs, M), M);
        TileResults factored = tc.solver().modifiedLuFactor(av.load(0, 0));
        av.store(factored.get(0), 0, 0);
        sv.store(factored.get(1), 0);
    }

    public static void tridiagonal(TileContext tc, FloatArray dl, FloatArray d, FloatArray du, FloatArray b, IntArray info) {
        PartitionView lv = tc.partition(tc.view(dl, N), N);
        PartitionView dv = tc.partition(tc.view(d, N), N);
        PartitionView uv = tc.partition(tc.view(du, N), N);
        PartitionView bv = tc.partition(tc.view(b, N, K), N, K);
        PartitionView iv = tc.partition(tc.view(info, 1), 1);
        TileResults solved = tc.solver().tridiagonalSolve(lv.load(0), dv.load(0), uv.load(0), bv.load(0, 0));
        bv.store(solved.get(0), 0, 0);
        iv.store(tc.reshape(solved.get(1), 1), 0);
    }

    public static void eigTridiagonal(TileContext tc, FloatArray d, FloatArray e, FloatArray w, FloatArray v) {
        PartitionView dv = tc.partition(tc.view(d, N), N);
        PartitionView ev = tc.partition(tc.view(e, N), N);
        PartitionView wv = tc.partition(tc.view(w, N), N);
        PartitionView vv = tc.partition(tc.view(v, N, N), N, N);
        TileResults eig = tc.solver().eigHermitianTridiagonal(dv.load(0), ev.load(0), EigVectors.ALL);
        wv.store(eig.get(0), 0);
        vv.store(eig.get(1), 0, 0);
    }

    /** generalized_eigh: in one call, and again by hand (cholesky_factor, reduce to standard, eig_hermitian). */
    public static void generalized(TileContext tc, FloatArray a, FloatArray b, FloatArray w, FloatArray v, FloatArray wByHand) {
        PartitionView av = tc.partition(tc.view(a, N, N), N, N);
        PartitionView bv = tc.partition(tc.view(b, N, N), N, N);
        PartitionView wv = tc.partition(tc.view(w, N), N);
        PartitionView vv = tc.partition(tc.view(v, N, N), N, N);
        PartitionView hv = tc.partition(tc.view(wByHand, N), N);
        Tile at = av.load(0, 0);
        Tile bt = bv.load(0, 0);
        TileResults eig = tc.solver().generalizedEigHermitian(at, bt, 1, FillMode.LOWER, EigVectors.ALL);
        wv.store(eig.get(0), 0);
        vv.store(eig.get(1), 0, 0);
        Tile factor = tc.solver().choleskyFactor(bt, FillMode.LOWER).get(0);
        Tile standard = tc.solver().generalizedToStandardEigHermitian(at, factor, 1, FillMode.LOWER);
        hv.store(tc.solver().eigHermitian(standard, FillMode.LOWER, EigVectors.NONE).get(0), 0);
    }

    /** svd: the thin SVD of a tall matrix, and the singular values alone. */
    public static void svd(TileContext tc, FloatArray a, FloatArray u, FloatArray s, FloatArray vt, FloatArray sOnly) {
        PartitionView av = tc.partition(tc.view(a, N, M), N, M);
        PartitionView uv = tc.partition(tc.view(u, N, M), N, M);
        PartitionView sv = tc.partition(tc.view(s, M), M);
        PartitionView vv = tc.partition(tc.view(vt, M, M), M, M);
        PartitionView ov = tc.partition(tc.view(sOnly, M), M);
        Tile at = av.load(0, 0);
        TileResults full = tc.solver().svd(at, SvdVectors.THIN, SvdVectors.THIN);
        uv.store(full.get(0), 0, 0);
        sv.store(full.get(1), 0);
        vv.store(full.get(2), 0, 0);
        ov.store(tc.solver().svd(at, SvdVectors.NONE, SvdVectors.NONE).get(0), 0);
    }

    public static void svdBidiagonal(TileContext tc, FloatArray d, FloatArray e, FloatArray u, FloatArray s, FloatArray vt) {
        PartitionView dv = tc.partition(tc.view(d, N), N);
        PartitionView ev = tc.partition(tc.view(e, N), N);
        PartitionView uv = tc.partition(tc.view(u, N, N), N, N);
        PartitionView sv = tc.partition(tc.view(s, N), N);
        PartitionView vv = tc.partition(tc.view(vt, N, N), N, N);
        TileResults full = tc.solver().svdBidiagonal(dv.load(0), ev.load(0), SvdVectors.ALL, SvdVectors.ALL);
        uv.store(full.get(0), 0, 0);
        sv.store(full.get(1), 0);
        vv.store(full.get(2), 0, 0);
    }

    // -------------------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------------------

    private static void runOnce(String name, TaskGraph graph) throws TornadoExecutionPlanException {
        try (TornadoExecutionPlan plan = plan(graph, name + ".k", 1)) {
            plan.execute();
        }
    }

    /** (rows x inner) * (inner x columns), all row-major FloatArrays. */
    private static double entry(FloatArray a, FloatArray b, int inner, int columnsOfB, int i, int j, int columnsOfA) {
        double s = 0;
        for (int k = 0; k < inner; k++) {
            s += a.get(i * columnsOfA + k) * b.get(k * columnsOfB + j);
        }
        return s;
    }

    private static double[] spd(int n, Random random) {
        var m = random(n * n, random);
        var a = new double[n * n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                double s = i == j ? n : 0.0;
                for (int k = 0; k < n; k++) {
                    s += m[i * n + k] * m[j * n + k];
                }
                a[i * n + j] = s;
            }
        }
        return a;
    }

    // -------------------------------------------------------------------------------------
    // Tests
    // -------------------------------------------------------------------------------------

    @Test
    public void testLq() throws TornadoExecutionPlanException {
        var original = random(M * N, new Random(4601));
        FloatArray a = floats(original);
        FloatArray q = new FloatArray(M * N);
        runOnce("mdxLq", new TaskGraph("mdxLq").transferToDevice(DataTransferMode.EVERY_EXECUTION, a) //
                .task("k", TestTileMathDxSolverMore::lq, new TileContext(), a, q).transferToHost(DataTransferMode.EVERY_EXECUTION, a, q));
        for (int i = 0; i < M; i++) {
            for (int j = 0; j < M; j++) {
                double dot = 0;
                for (int c = 0; c < N; c++) {
                    dot += q.get(i * N + c) * q.get(j * N + c);
                }
                assertEquals(i == j ? 1.0 : 0.0, dot, 1e-5, "Q Q^T (" + i + "," + j + ")");
            }
        }
        // L (the M x M lower block of the stored triangle) times Q is A.
        for (int i = 0; i < M; i++) {
            for (int c = 0; c < N; c++) {
                double s = 0;
                for (int k = 0; k < M; k++) {
                    s += a.get(i * N + k) * q.get(k * N + c);
                }
                assertEquals(original[i * N + c], s, 1e-5, "L Q (" + i + "," + c + ")");
            }
        }
    }

    @Test
    public void testModifiedLu() throws TornadoExecutionPlanException {
        // Orthonormal columns, the input this factorization exists for (Householder reconstruction).
        var random = new Random(4602);
        FloatArray seed = floats(random(N * M, random));
        FloatArray q = new FloatArray(N * M);
        TestTileMathDxSolver.qr(new TileContext(), seed, q);
        var original = new double[N * M];
        for (int i = 0; i < N * M; i++) {
            original[i] = q.get(i);
        }
        FloatArray a = floats(original);
        FloatArray signs = new FloatArray(M);
        runOnce("mdxMlu", new TaskGraph("mdxMlu").transferToDevice(DataTransferMode.EVERY_EXECUTION, a) //
                .task("k", TestTileMathDxSolverMore::modifiedLu, new TileContext(), a, signs).transferToHost(DataTransferMode.EVERY_EXECUTION, a, signs));
        FloatArray aJvm = floats(original);
        FloatArray signsJvm = new FloatArray(M);
        modifiedLu(new TileContext(), aJvm, signsJvm);
        for (int j = 0; j < M; j++) {
            assertEquals(signsJvm.get(j), signs.get(j), "S[" + j + "] (JVM vs device)");
        }
        // A - diag(S) = L U, with L unit lower (N x M) and U upper (M x M) from the packed factors.
        for (int i = 0; i < N; i++) {
            for (int j = 0; j < M; j++) {
                double s = 0;
                for (int k = 0; k <= Math.min(i, j); k++) {
                    double l = k == i ? 1.0 : a.get(i * M + k);
                    s += l * a.get(k * M + j);
                }
                double expected = original[i * M + j] - (i == j ? signs.get(j) : 0.0);
                assertEquals(expected, s, 1e-5, "L U (" + i + "," + j + ")");
            }
        }
    }

    @Test
    public void testTridiagonalSolve() throws TornadoExecutionPlanException {
        var random = new Random(4603);
        FloatArray dl = new FloatArray(N);
        FloatArray d = new FloatArray(N);
        FloatArray du = new FloatArray(N);
        for (int i = 0; i < N; i++) {
            dl.set(i, i == N - 1 ? 0 : (float) (random.nextDouble() - 0.5));
            du.set(i, i == N - 1 ? 0 : (float) (random.nextDouble() - 0.5));
            d.set(i, (float) (3 + random.nextDouble()));
        }
        var expected = random(N * K, random);
        FloatArray b = new FloatArray(N * K);
        for (int i = 0; i < N; i++) {
            for (int c = 0; c < K; c++) {
                double s = d.get(i) * expected[i * K + c];
                if (i > 0) {
                    s += dl.get(i - 1) * expected[(i - 1) * K + c];
                }
                if (i < N - 1) {
                    s += du.get(i) * expected[(i + 1) * K + c];
                }
                b.set(i * K + c, (float) s);
            }
        }
        FloatArray bJvm = MathDxTestSupport.copy(b);
        IntArray info = new IntArray(1);
        info.set(0, -1);
        runOnce("mdxGtsv", new TaskGraph("mdxGtsv").transferToDevice(DataTransferMode.EVERY_EXECUTION, dl, d, du, b, info) //
                .task("k", TestTileMathDxSolverMore::tridiagonal, new TileContext(), dl, d, du, b, info).transferToHost(DataTransferMode.EVERY_EXECUTION, b, info));
        assertEquals(0, info.get(0), "info");
        tridiagonal(new TileContext(), dl, d, du, bJvm, new IntArray(1));
        for (int i = 0; i < N * K; i++) {
            assertEquals(expected[i], b.get(i), 1e-5, "x[" + i + "]");
            assertEquals(expected[i], bJvm.get(i), 1e-5, "x[" + i + "] (JVM)");
        }
    }

    @Test
    public void testEigHermitianTridiagonal() throws TornadoExecutionPlanException {
        var random = new Random(4604);
        FloatArray d = floats(random(N, random));
        FloatArray e = floats(random(N, random));
        e.set(N - 1, 0.0f);
        FloatArray w = new FloatArray(N);
        FloatArray v = new FloatArray(N * N);
        runOnce("mdxStev", new TaskGraph("mdxStev").transferToDevice(DataTransferMode.EVERY_EXECUTION, d, e) //
                .task("k", TestTileMathDxSolverMore::eigTridiagonal, new TileContext(), d, e, w, v).transferToHost(DataTransferMode.EVERY_EXECUTION, w, v));
        FloatArray wJvm = new FloatArray(N);
        eigTridiagonal(new TileContext(), d, e, wJvm, new FloatArray(N * N));
        for (int i = 0; i < N; i++) {
            assertEquals(wJvm.get(i), w.get(i), 1e-5, "eigenvalue " + i + " (JVM vs device)");
            // T v_i = w_i v_i.
            for (int r = 0; r < N; r++) {
                double s = d.get(r) * v.get(r * N + i);
                if (r > 0) {
                    s += e.get(r - 1) * v.get((r - 1) * N + i);
                }
                if (r < N - 1) {
                    s += e.get(r) * v.get((r + 1) * N + i);
                }
                assertEquals(w.get(i) * v.get(r * N + i), s, 1e-5, "T v = w v, column " + i + " row " + r);
            }
        }
    }

    @Test
    public void testGeneralizedEigHermitian() throws TornadoExecutionPlanException {
        var random = new Random(4605);
        var aValues = spd(N, random);
        var bValues = spd(N, random);
        FloatArray a = floats(aValues);
        FloatArray b = floats(bValues);
        FloatArray w = new FloatArray(N);
        FloatArray v = new FloatArray(N * N);
        FloatArray wByHand = new FloatArray(N);
        runOnce("mdxSygv", new TaskGraph("mdxSygv").transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b) //
                .task("k", TestTileMathDxSolverMore::generalized, new TileContext(), a, b, w, v, wByHand).transferToHost(DataTransferMode.EVERY_EXECUTION, w, v, wByHand));
        FloatArray wJvm = new FloatArray(N);
        generalized(new TileContext(), a, b, wJvm, new FloatArray(N * N), new FloatArray(N));
        for (int i = 0; i < N; i++) {
            assertEquals(wJvm.get(i), w.get(i), 1e-4 * Math.abs(wJvm.get(i)), "eigenvalue " + i + " (JVM vs device)");
            assertEquals(w.get(i), wByHand.get(i), 1e-4 * Math.abs(w.get(i)), "eigenvalue " + i + " (one call vs by hand)");
            // A v_i = w_i B v_i.
            for (int r = 0; r < N; r++) {
                double av = entry(a, v, N, N, r, i, N);
                double bv = entry(b, v, N, N, r, i, N);
                assertEquals(w.get(i) * bv, av, 1e-3 * N, "A v = w B v, column " + i + " row " + r);
            }
        }
    }

    @Test
    public void testSvd() throws TornadoExecutionPlanException {
        var original = random(N * M, new Random(4606));
        FloatArray a = floats(original);
        FloatArray u = new FloatArray(N * M);
        FloatArray s = new FloatArray(M);
        FloatArray vt = new FloatArray(M * M);
        FloatArray sOnly = new FloatArray(M);
        runOnce("mdxSvd", new TaskGraph("mdxSvd").transferToDevice(DataTransferMode.EVERY_EXECUTION, a) //
                .task("k", TestTileMathDxSolverMore::svd, new TileContext(), a, u, s, vt, sOnly).transferToHost(DataTransferMode.EVERY_EXECUTION, u, s, vt, sOnly));
        FloatArray sJvm = new FloatArray(M);
        svd(new TileContext(), a, new FloatArray(N * M), sJvm, new FloatArray(M * M), new FloatArray(M));
        for (int k = 0; k < M; k++) {
            assertEquals(sJvm.get(k), s.get(k), 1e-5, "singular value " + k + " (JVM vs device)");
            assertEquals(s.get(k), sOnly.get(k), 1e-5, "singular value " + k + " (with vectors vs without)");
        }
        // U diag(S) Vt = A.
        for (int i = 0; i < N; i++) {
            for (int j = 0; j < M; j++) {
                double sum = 0;
                for (int k = 0; k < M; k++) {
                    sum += u.get(i * M + k) * s.get(k) * vt.get(k * M + j);
                }
                assertEquals(original[i * M + j], sum, 1e-5, "U S Vt (" + i + "," + j + ")");
            }
        }
    }

    @Test
    public void testSvdBidiagonal() throws TornadoExecutionPlanException {
        var random = new Random(4607);
        FloatArray d = floats(random(N, random));
        FloatArray e = floats(random(N, random));
        e.set(N - 1, 0.0f);
        FloatArray u = new FloatArray(N * N);
        FloatArray s = new FloatArray(N);
        FloatArray vt = new FloatArray(N * N);
        runOnce("mdxBdsvd", new TaskGraph("mdxBdsvd").transferToDevice(DataTransferMode.EVERY_EXECUTION, d, e) //
                .task("k", TestTileMathDxSolverMore::svdBidiagonal, new TileContext(), d, e, u, s, vt).transferToHost(DataTransferMode.EVERY_EXECUTION, u, s, vt));
        FloatArray sJvm = new FloatArray(N);
        svdBidiagonal(new TileContext(), d, e, new FloatArray(N * N), sJvm, new FloatArray(N * N));
        for (int k = 0; k < N; k++) {
            assertEquals(sJvm.get(k), s.get(k), 1e-5, "singular value " + k + " (JVM vs device)");
        }
        // U diag(S) Vt = B, the upper bidiagonal matrix of d and e.
        for (int i = 0; i < N; i++) {
            for (int j = 0; j < N; j++) {
                double sum = 0;
                for (int k = 0; k < N; k++) {
                    sum += u.get(i * N + k) * s.get(k) * vt.get(k * N + j);
                }
                double expected = i == j ? d.get(i) : j == i + 1 ? e.get(i) : 0.0;
                assertEquals(expected, sum, 1e-5, "U S Vt (" + i + "," + j + ")");
            }
        }
    }
}
