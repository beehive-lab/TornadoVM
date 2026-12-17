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
package uk.ac.manchester.tornado.unittests.tile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.tile.DType;
import uk.ac.manchester.tornado.api.tile.EigVectors;
import uk.ac.manchester.tornado.api.tile.FillMode;
import uk.ac.manchester.tornado.api.tile.PartitionView;
import uk.ac.manchester.tornado.api.tile.PivotMode;
import uk.ac.manchester.tornado.api.tile.Tile;
import uk.ac.manchester.tornado.api.tile.TileContext;
import uk.ac.manchester.tornado.api.tile.TileResults;
import uk.ac.manchester.tornado.api.tile.TransposeMode;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * cuSolverDx routines called from tile kernels through MathDx Tile ({@code TileContext.solver()}).
 * The kernels follow NVIDIA's MathDx Tile samples (CUDALibrarySamples, MathDx/Tile/cpp/cusolverdx):
 * one tile block per problem, the whole matrix in one tile, and the routine's results stored back.
 *
 * <p>
 * Needs CUDA 13.5 and the MathDx Tile package ({@code -Dtornado.cuda.mathdx.home}); without them
 * every test reports UNSUPPORTED.
 * </p>
 *
 * <pre>
 * tornado-test -V --jvm="-Dtornado.cuda.mathdx.home=/path/to/mathdx-tile" uk.ac.manchester.tornado.unittests.tile.TestTileMathDxSolver
 * </pre>
 */
public class TestTileMathDxSolver extends TornadoTestBase {

    private static final int N = 32;
    private static final int K = 4;
    private static final int BATCH = 4;
    private static final int TALL = 16;
    private static final int WIDE = 8;

    @BeforeEach
    public void mathDxMustBeAvailable() {
        TileSupport.requireMathDxSupport();
    }

    // -------------------------------------------------------------------------------------
    // Kernels
    // -------------------------------------------------------------------------------------

    /** The cholesky_solve sample: factor and solve in one call, then store X and info. */
    public static void choleskySolve(TileContext tc, FloatArray a, FloatArray b, IntArray info) {
        PartitionView av = tc.partition(tc.view(a, N, N), N, N);
        PartitionView bv = tc.partition(tc.view(b, N, K), N, K);
        PartitionView iv = tc.partition(tc.view(info, 1), 1);
        TileResults solved = tc.solver().choleskySolve(av.load(0, 0), bv.load(0, 0), FillMode.LOWER);
        bv.store(solved.get(0), 0, 0);
        iv.store(tc.reshape(solved.get(1), 1), 0);
    }

    /** The factor_reuse sample: factor once, then solve with the factor (upper triangle this time). */
    public static void choleskyFactorThenSolve(TileContext tc, DoubleArray a, DoubleArray b, IntArray info) {
        PartitionView av = tc.partition(tc.view(a, N, N), N, N);
        PartitionView bv = tc.partition(tc.view(b, N, K), N, K);
        PartitionView iv = tc.partition(tc.view(info, 1), 1);
        TileResults factored = tc.solver().choleskyFactor(av.load(0, 0), FillMode.UPPER);
        Tile x = tc.solver().choleskySolveUsingFactor(factored.get(0), bv.load(0, 0), FillMode.UPPER);
        bv.store(x, 0, 0);
        iv.store(tc.reshape(factored.get(1), 1), 0);
    }

    /** A batch of systems in one call: a rank-3 tile per block, one status per problem. */
    public static void batchedCholeskySolve(TileContext tc, FloatArray a, FloatArray b, IntArray info) {
        PartitionView av = tc.partition(tc.view(a, BATCH, N, N), BATCH, N, N);
        PartitionView bv = tc.partition(tc.view(b, BATCH, N, K), BATCH, N, K);
        PartitionView iv = tc.partition(tc.view(info, BATCH), BATCH);
        TileResults solved = tc.solver().choleskySolve(av.load(0, 0, 0), bv.load(0, 0, 0), FillMode.LOWER);
        bv.store(solved.get(0), 0, 0, 0);
        iv.store(solved.get(1), 0);
    }

    /** LU with partial pivoting, factor then solve with the factors and pivots. */
    public static void luFactorThenSolve(TileContext tc, FloatArray a, FloatArray b, IntArray pivots, IntArray info) {
        PartitionView av = tc.partition(tc.view(a, N, N), N, N);
        PartitionView bv = tc.partition(tc.view(b, N, K), N, K);
        PartitionView pv = tc.partition(tc.view(pivots, N), N);
        PartitionView iv = tc.partition(tc.view(info, 1), 1);
        TileResults lu = tc.solver().luFactor(av.load(0, 0), PivotMode.PARTIAL);
        bv.store(tc.solver().luSolveUsingFactor(lu.get(0), lu.get(1), bv.load(0, 0)), 0, 0);
        av.store(lu.get(0), 0, 0);
        pv.store(lu.get(1), 0);
        iv.store(tc.reshape(lu.get(2), 1), 0);
    }

    /** LU solve in one call. */
    public static void luSolve(TileContext tc, FloatArray a, FloatArray b, IntArray info) {
        PartitionView av = tc.partition(tc.view(a, N, N), N, N);
        PartitionView bv = tc.partition(tc.view(b, N, K), N, K);
        PartitionView iv = tc.partition(tc.view(info, 1), 1);
        TileResults solved = tc.solver().luSolve(av.load(0, 0), bv.load(0, 0), PivotMode.PARTIAL);
        bv.store(solved.get(0), 0, 0);
        iv.store(tc.reshape(solved.get(1), 1), 0);
    }

    /** The qr sample: factor a tall matrix, then form the thin Q. R stays in the upper triangle of a. */
    public static void qr(TileContext tc, FloatArray a, FloatArray q) {
        PartitionView av = tc.partition(tc.view(a, TALL, WIDE), TALL, WIDE);
        PartitionView qv = tc.partition(tc.view(q, TALL, WIDE), TALL, WIDE);
        TileResults factored = tc.solver().qrFactor(av.load(0, 0));
        qv.store(tc.solver().qrGenerateQ(factored.get(0), factored.get(1)), 0, 0);
        av.store(tc.blas().triu(factored.get(0)), 0, 0);
    }

    /** The least_squares_solve sample: an overdetermined system. */
    public static void leastSquares(TileContext tc, FloatArray a, FloatArray b, FloatArray x) {
        PartitionView av = tc.partition(tc.view(a, TALL, WIDE), TALL, WIDE);
        PartitionView bv = tc.partition(tc.view(b, TALL, K), TALL, K);
        PartitionView xv = tc.partition(tc.view(x, WIDE, K), WIDE, K);
        TileResults solved = tc.solver().leastSquaresSolve(av.load(0, 0), bv.load(0, 0), TransposeMode.NO_TRANS);
        xv.store(solved.get(2), 0, 0);
    }

    /** The eig_hermitian sample: eigenvalues and eigenvectors of a symmetric matrix. */
    public static void eigen(TileContext tc, FloatArray a, FloatArray w, FloatArray v, IntArray info) {
        PartitionView av = tc.partition(tc.view(a, TALL, TALL), TALL, TALL);
        PartitionView wv = tc.partition(tc.view(w, TALL), TALL);
        PartitionView vv = tc.partition(tc.view(v, TALL, TALL), TALL, TALL);
        PartitionView iv = tc.partition(tc.view(info, 1), 1);
        TileResults eig = tc.solver().eigHermitian(av.load(0, 0), FillMode.LOWER, EigVectors.ALL);
        wv.store(eig.get(0), 0);
        vv.store(eig.get(1), 0, 0);
        iv.store(tc.reshape(eig.get(2), 1), 0);
    }

    /**
     * The fused half of the reg_least_squares sample: build the regularised normal equations
     * {@code (A^T A + lambda I) x = A^T b} with tile matmuls and solve them in registers, with no
     * kernel boundary between the matmul and the factorization. One block per problem.
     */
    public static void regularisedLeastSquares(TileContext tc, FloatArray a, FloatArray b, FloatArray x, float lambda) {
        int problem = tc.bidX();
        PartitionView av = tc.partition(tc.view(a, BATCH, TALL, WIDE), 1, TALL, WIDE);
        PartitionView bv = tc.partition(tc.view(b, BATCH, TALL, 1), 1, TALL, 1);
        PartitionView xv = tc.partition(tc.view(x, BATCH, WIDE, 1), 1, WIDE, 1);
        Tile at = tc.transpose(tc.reshape(av.load(problem, 0, 0), TALL, WIDE));
        Tile rhs = tc.reshape(bv.load(problem, 0, 0), TALL, 1);
        Tile rows = tc.iota(DType.S32, WIDE, 1);
        Tile columns = tc.iota(DType.S32, 1, WIDE);
        Tile identity = tc.select(tc.equalTo(tc.broadcast(rows, WIDE, WIDE), tc.broadcast(columns, WIDE, WIDE)), tc.full(DType.F32, lambda, WIDE, WIDE), tc.zeros(DType.F32, WIDE, WIDE));
        Tile normal = tc.add(tc.matmul(at, tc.transpose(at)), identity);
        TileResults solved = tc.solver().choleskySolve(normal, tc.matmul(at, rhs), FillMode.LOWER);
        xv.store(tc.reshape(solved.get(0), 1, WIDE, 1), problem, 0, 0);
    }

    // -------------------------------------------------------------------------------------
    // Data and references
    // -------------------------------------------------------------------------------------

    /** A symmetric positive-definite matrix {@code M M^T + n I}, row-major. */
    private static double[] spd(int n, Random random) {
        var m = new double[n * n];
        for (int i = 0; i < m.length; i++) {
            m[i] = random.nextDouble() - 0.5;
        }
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

    private static double[] random(int count, Random random) {
        var v = new double[count];
        for (int i = 0; i < count; i++) {
            v[i] = random.nextDouble() - 0.5;
        }
        return v;
    }

    /** {@code (rows x inner) * (inner x columns)}, row-major. */
    private static double[] multiply(double[] a, double[] b, int rows, int inner, int columns) {
        var c = new double[rows * columns];
        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < columns; j++) {
                double s = 0;
                for (int k = 0; k < inner; k++) {
                    s += a[i * inner + k] * b[k * columns + j];
                }
                c[i * columns + j] = s;
            }
        }
        return c;
    }

    private static FloatArray floats(double[] values) {
        var array = new FloatArray(values.length);
        for (int i = 0; i < values.length; i++) {
            array.set(i, (float) values[i]);
        }
        return array;
    }

    private static DoubleArray doubles(double[] values) {
        var array = new DoubleArray(values.length);
        for (int i = 0; i < values.length; i++) {
            array.set(i, values[i]);
        }
        return array;
    }

    private static double relativeError(FloatArray actual, double[] expected) {
        double error = 0;
        double norm = 0;
        for (int i = 0; i < expected.length; i++) {
            error += (actual.get(i) - expected[i]) * (actual.get(i) - expected[i]);
            norm += expected[i] * expected[i];
        }
        return Math.sqrt(error / norm);
    }

    private static TornadoExecutionPlan plan(TaskGraph graph, String task, int blocks) {
        WorkerGrid1D worker = new WorkerGrid1D(blocks);
        worker.setLocalWork(1, 1, 1);
        return new TornadoExecutionPlan(graph.snapshot()).withGridScheduler(new GridScheduler(task, worker));
    }

    // -------------------------------------------------------------------------------------
    // Tests
    // -------------------------------------------------------------------------------------

    @Test
    public void testCholeskySolve() throws TornadoExecutionPlanException {
        var random = new Random(4201);
        var a = spd(N, random);
        var expected = random(N * K, random);
        FloatArray av = floats(a);
        FloatArray bv = floats(multiply(a, expected, N, N, K));
        IntArray info = new IntArray(1);
        info.set(0, -1);
        TaskGraph graph = new TaskGraph("mdxChol") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, av, bv, info) //
                .task("k", TestTileMathDxSolver::choleskySolve, new TileContext(), av, bv, info) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, bv, info);
        try (TornadoExecutionPlan plan = plan(graph, "mdxChol.k", 1)) {
            plan.execute();
        }
        assertEquals(0, info.get(0), "info");
        assertTrue(relativeError(bv, expected) < 1e-4, "relative error " + relativeError(bv, expected));
    }

    @Test
    public void testCholeskyFactorReuseDouble() throws TornadoExecutionPlanException {
        var random = new Random(4202);
        var a = spd(N, random);
        var expected = random(N * K, random);
        DoubleArray av = doubles(a);
        DoubleArray bv = doubles(multiply(a, expected, N, N, K));
        IntArray info = new IntArray(1);
        info.set(0, -1);
        TaskGraph graph = new TaskGraph("mdxCholF64") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, av, bv, info) //
                .task("k", TestTileMathDxSolver::choleskyFactorThenSolve, new TileContext(), av, bv, info) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, bv, info);
        try (TornadoExecutionPlan plan = plan(graph, "mdxCholF64.k", 1)) {
            plan.execute();
        }
        assertEquals(0, info.get(0), "info");
        for (int i = 0; i < N * K; i++) {
            assertEquals(expected[i], bv.get(i), 1e-10, "x[" + i + "]");
        }
    }

    @Test
    public void testBatchedCholeskySolve() throws TornadoExecutionPlanException {
        var random = new Random(4203);
        var a = new double[BATCH * N * N];
        var b = new double[BATCH * N * K];
        var expected = new double[BATCH * N * K];
        for (int p = 0; p < BATCH; p++) {
            var ap = spd(N, random);
            var xp = random(N * K, random);
            System.arraycopy(ap, 0, a, p * N * N, N * N);
            System.arraycopy(xp, 0, expected, p * N * K, N * K);
            System.arraycopy(multiply(ap, xp, N, N, K), 0, b, p * N * K, N * K);
        }
        FloatArray av = floats(a);
        FloatArray bv = floats(b);
        IntArray info = new IntArray(BATCH);
        info.init(-1);
        TaskGraph graph = new TaskGraph("mdxCholBatch") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, av, bv, info) //
                .task("k", TestTileMathDxSolver::batchedCholeskySolve, new TileContext(), av, bv, info) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, bv, info);
        try (TornadoExecutionPlan plan = plan(graph, "mdxCholBatch.k", 1)) {
            plan.execute();
        }
        for (int p = 0; p < BATCH; p++) {
            assertEquals(0, info.get(p), "info[" + p + "]");
        }
        assertTrue(relativeError(bv, expected) < 1e-4, "relative error " + relativeError(bv, expected));
    }

    @Test
    public void testLuFactorThenSolve() throws TornadoExecutionPlanException {
        var random = new Random(4204);
        var a = random(N * N, random);
        var expected = random(N * K, random);
        FloatArray av = floats(a);
        FloatArray bv = floats(multiply(a, expected, N, N, K));
        IntArray pivots = new IntArray(N);
        IntArray info = new IntArray(1);
        info.set(0, -1);
        TaskGraph graph = new TaskGraph("mdxLu") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, av, bv, pivots, info) //
                .task("k", TestTileMathDxSolver::luFactorThenSolve, new TileContext(), av, bv, pivots, info) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, av, bv, pivots, info);
        try (TornadoExecutionPlan plan = plan(graph, "mdxLu.k", 1)) {
            plan.execute();
        }
        assertEquals(0, info.get(0), "info");
        assertTrue(relativeError(bv, expected) < 1e-3, "relative error " + relativeError(bv, expected));

        // The JVM execution (MathDxReference) must agree with cuSolverDx on the pivots and factors.
        FloatArray aJvm = floats(a);
        FloatArray bJvm = floats(multiply(a, expected, N, N, K));
        IntArray pivotsJvm = new IntArray(N);
        IntArray infoJvm = new IntArray(1);
        luFactorThenSolve(new TileContext(), aJvm, bJvm, pivotsJvm, infoJvm);
        for (int i = 0; i < N; i++) {
            assertEquals(pivotsJvm.get(i), pivots.get(i), "pivot " + i + " (JVM vs device)");
        }
        for (int i = 0; i < N * N; i++) {
            assertEquals(aJvm.get(i), av.get(i), 1e-3f, "LU[" + i + "] (JVM vs device)");
        }
    }

    @Test
    public void testLuSolve() throws TornadoExecutionPlanException {
        var random = new Random(4205);
        var a = random(N * N, random);
        var expected = random(N * K, random);
        FloatArray av = floats(a);
        FloatArray bv = floats(multiply(a, expected, N, N, K));
        IntArray info = new IntArray(1);
        info.set(0, -1);
        TaskGraph graph = new TaskGraph("mdxLuSolve") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, av, bv, info) //
                .task("k", TestTileMathDxSolver::luSolve, new TileContext(), av, bv, info) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, bv, info);
        try (TornadoExecutionPlan plan = plan(graph, "mdxLuSolve.k", 1)) {
            plan.execute();
        }
        assertEquals(0, info.get(0), "info");
        assertTrue(relativeError(bv, expected) < 1e-3, "relative error " + relativeError(bv, expected));
    }

    @Test
    public void testQr() throws TornadoExecutionPlanException {
        var random = new Random(4206);
        var a = random(TALL * WIDE, random);
        FloatArray av = floats(a);
        FloatArray q = new FloatArray(TALL * WIDE);
        TaskGraph graph = new TaskGraph("mdxQr") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, av, q) //
                .task("k", TestTileMathDxSolver::qr, new TileContext(), av, q) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, av, q);
        try (TornadoExecutionPlan plan = plan(graph, "mdxQr.k", 1)) {
            plan.execute();
        }
        // Q has orthonormal columns and Q R = A (R is the WIDE x WIDE top of the stored triangle).
        for (int i = 0; i < WIDE; i++) {
            for (int j = 0; j < WIDE; j++) {
                double dot = 0;
                for (int r = 0; r < TALL; r++) {
                    dot += q.get(r * WIDE + i) * q.get(r * WIDE + j);
                }
                assertEquals(i == j ? 1.0 : 0.0, dot, 1e-4, "Q^T Q (" + i + "," + j + ")");
            }
        }
        for (int r = 0; r < TALL; r++) {
            for (int c = 0; c < WIDE; c++) {
                double s = 0;
                for (int k = 0; k < WIDE; k++) {
                    s += q.get(r * WIDE + k) * av.get(k * WIDE + c);
                }
                assertEquals(a[r * WIDE + c], s, 1e-4, "QR (" + r + "," + c + ")");
            }
        }
    }

    @Test
    public void testLeastSquares() throws TornadoExecutionPlanException {
        var random = new Random(4207);
        var a = random(TALL * WIDE, random);
        var b = random(TALL * K, random);
        FloatArray av = floats(a);
        FloatArray bv = floats(b);
        FloatArray x = new FloatArray(WIDE * K);
        TaskGraph graph = new TaskGraph("mdxLsq") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, av, bv) //
                .task("k", TestTileMathDxSolver::leastSquares, new TileContext(), av, bv, x) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, x);
        try (TornadoExecutionPlan plan = plan(graph, "mdxLsq.k", 1)) {
            plan.execute();
        }
        // The JVM execution (Householder QR in double) is the reference.
        FloatArray reference = new FloatArray(WIDE * K);
        leastSquares(new TileContext(), floats(a), floats(b), reference);
        var expected = new double[WIDE * K];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = reference.get(i);
        }
        assertTrue(relativeError(x, expected) < 1e-4, "relative error " + relativeError(x, expected));
    }

    @Test
    public void testEigHermitian() throws TornadoExecutionPlanException {
        var random = new Random(4208);
        var a = spd(TALL, random);
        FloatArray av = floats(a);
        FloatArray w = new FloatArray(TALL);
        FloatArray v = new FloatArray(TALL * TALL);
        IntArray info = new IntArray(1);
        info.set(0, -1);
        TaskGraph graph = new TaskGraph("mdxEig") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, av, info) //
                .task("k", TestTileMathDxSolver::eigen, new TileContext(), av, w, v, info) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, w, v, info);
        try (TornadoExecutionPlan plan = plan(graph, "mdxEig.k", 1)) {
            plan.execute();
        }
        assertEquals(0, info.get(0), "info");
        FloatArray wJvm = new FloatArray(TALL);
        eigen(new TileContext(), floats(a), wJvm, new FloatArray(TALL * TALL), new IntArray(1));
        for (int i = 0; i < TALL; i++) {
            assertEquals(wJvm.get(i), w.get(i), 1e-3 * Math.abs(wJvm.get(i)), "eigenvalue " + i + " (ascending, JVM vs device)");
            // A v_i = w_i v_i for column i.
            for (int r = 0; r < TALL; r++) {
                double s = 0;
                for (int c = 0; c < TALL; c++) {
                    s += a[r * TALL + c] * v.get(c * TALL + i);
                }
                assertEquals(w.get(i) * v.get(r * TALL + i), s, 1e-3 * TALL, "A v = w v, column " + i + " row " + r);
            }
        }
    }

    @Test
    public void testRegularisedLeastSquaresFused() throws TornadoExecutionPlanException {
        var random = new Random(4209);
        final float lambda = 0.5f;
        var a = random(BATCH * TALL * WIDE, random);
        var b = random(BATCH * TALL, random);
        FloatArray av = floats(a);
        FloatArray bv = floats(b);
        FloatArray x = new FloatArray(BATCH * WIDE);
        TaskGraph graph = new TaskGraph("mdxRls") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, av, bv) //
                .task("k", TestTileMathDxSolver::regularisedLeastSquares, new TileContext(), av, bv, x, lambda) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, x);
        try (TornadoExecutionPlan plan = plan(graph, "mdxRls.k", BATCH)) {
            plan.execute();
        }
        for (int p = 0; p < BATCH; p++) {
            // (A^T A + lambda I) x = A^T b, checked through its residual.
            for (int i = 0; i < WIDE; i++) {
                double lhs = lambda * x.get(p * WIDE + i);
                double rhs = 0;
                for (int r = 0; r < TALL; r++) {
                    double ari = a[p * TALL * WIDE + r * WIDE + i];
                    rhs += ari * b[p * TALL + r];
                    for (int j = 0; j < WIDE; j++) {
                        lhs += ari * a[p * TALL * WIDE + r * WIDE + j] * x.get(p * WIDE + j);
                    }
                }
                assertEquals(rhs, lhs, 1e-4, "problem " + p + " row " + i);
            }
        }
    }
}
