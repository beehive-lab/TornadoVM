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
import static uk.ac.manchester.tornado.unittests.tile.MathDxTestSupport.floats;
import static uk.ac.manchester.tornado.unittests.tile.MathDxTestSupport.random;

import java.util.Random;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.math.TornadoMath;
import uk.ac.manchester.tornado.api.tile.DType;
import uk.ac.manchester.tornado.api.tile.FftLayout;
import uk.ac.manchester.tornado.api.tile.FillMode;
import uk.ac.manchester.tornado.api.tile.PartitionView;
import uk.ac.manchester.tornado.api.tile.Tile;
import uk.ac.manchester.tornado.api.tile.TileContext;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.cublas.CuBlas;
import uk.ac.manchester.tornado.cublas.enums.CuBlasOperation;
import uk.ac.manchester.tornado.cublas.provider.CuBlasLibraryProvider;
import uk.ac.manchester.tornado.cufft.CuFft;
import uk.ac.manchester.tornado.cufft.provider.CuFftLibraryProvider;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;
import uk.ac.manchester.tornado.unittests.common.TornadoVMCUDANotSupported;

/**
 * MathDx Tile routines inside realistic pipelines: each task graph chains JIT KernelContext kernels,
 * CUDA Tile kernels that call cuSolverDx or cuFFTDx, and native cuBLAS or cuFFT library tasks, passing
 * device buffers from stage to stage on one stream with no host round trip in between.
 *
 * <ul>
 * <li>{@link #testGaussianProcessRegression}: KernelContext builds batched RBF kernel matrices, a tile
 * kernel Cholesky-solves each system, cuBLAS (strided batched GEMM) forms the predictive means, and a
 * KernelContext kernel de-standardises them.</li>
 * <li>{@link #testLevenbergMarquardtFit}: batched nonlinear least squares, iterated. KernelContext
 * evaluates residuals and Jacobians, cuBLAS forms {@code J^T J} and {@code J^T r} for every problem,
 * a tile kernel solves the damped normal equations, and KernelContext updates the parameters, which
 * stay on the device between iterations.</li>
 * <li>{@link #testSpectralFeaturePipeline}: cuFFT transforms the filters, KernelContext windows the
 * signals, a tile kernel does the FFT convolution with cuFFTDx (rfft, product with the cuFFT spectra,
 * irfft), cuBLAS projects the result onto a feature basis, and KernelContext applies a ReLU.</li>
 * </ul>
 *
 * <pre>
 * tornado-test -V --jvm="-Dtornado.cuda.mathdx.home=/path/to/mathdx-tile" uk.ac.manchester.tornado.unittests.tile.TestTileMathDxChains
 * </pre>
 */
public class TestTileMathDxChains extends TornadoTestBase {

    @BeforeEach
    public void librariesMustBeAvailable() {
        TileSupport.requireMathDxSupport();
        if (!CuBlasLibraryProvider.isAvailable() || !CuFftLibraryProvider.isAvailable()) {
            throw new TornadoVMCUDANotSupported("cuBLAS and cuFFT are needed for the mixed chains");
        }
    }

    private static WorkerGrid threads(int global, int local) {
        WorkerGrid1D grid = new WorkerGrid1D(global);
        grid.setLocalWork(local, 1, 1);
        return grid;
    }

    private static WorkerGrid tileBlocks(int blocks) {
        WorkerGrid1D grid = new WorkerGrid1D(blocks);
        grid.setLocalWork(1, 1, 1);
        return grid;
    }

    // =====================================================================================
    // Gaussian process regression: KernelContext -> tile cholesky_solve -> cuBLAS -> KernelContext
    // =====================================================================================

    private static final int GP_PROBLEMS = 64;
    private static final int GP_TRAIN = 32;
    private static final int GP_QUERIES = 24;
    private static final float GP_LENGTH = 0.25f;
    private static final float GP_NOISE = 1e-2f;

    /** K[b, i, j] = exp(-(x_i - x_j)^2 / (2 l^2)) + noise * [i == j] for every problem b. */
    public static void gpTrainKernel(KernelContext context, FloatArray x, FloatArray k) {
        int id = context.globalIdx;
        int b = id / (GP_TRAIN * GP_TRAIN);
        int i = (id / GP_TRAIN) % GP_TRAIN;
        int j = id % GP_TRAIN;
        float d = x.get(b * GP_TRAIN + i) - x.get(b * GP_TRAIN + j);
        float value = TornadoMath.exp(-d * d / (2.0f * GP_LENGTH * GP_LENGTH));
        k.set(id, i == j ? value + GP_NOISE : value);
    }

    /** Ks[b, q, i] = exp(-(xq_q - x_i)^2 / (2 l^2)). */
    public static void gpCrossKernel(KernelContext context, FloatArray x, FloatArray queries, FloatArray ks) {
        int id = context.globalIdx;
        int b = id / (GP_QUERIES * GP_TRAIN);
        int q = (id / GP_TRAIN) % GP_QUERIES;
        int i = id % GP_TRAIN;
        float d = queries.get(b * GP_QUERIES + q) - x.get(b * GP_TRAIN + i);
        ks.set(id, TornadoMath.exp(-d * d / (2.0f * GP_LENGTH * GP_LENGTH)));
    }

    /** alpha_b = K_b^-1 y_b: one tile block per problem, the factorization in registers (cuSolverDx). */
    public static void gpSolve(TileContext tc, FloatArray k, FloatArray y, FloatArray alpha) {
        int b = tc.bidX();
        PartitionView kv = tc.partition(tc.view(k, GP_PROBLEMS, GP_TRAIN, GP_TRAIN), 1, GP_TRAIN, GP_TRAIN);
        PartitionView yv = tc.partition(tc.view(y, GP_PROBLEMS, GP_TRAIN, 1), 1, GP_TRAIN, 1);
        PartitionView av = tc.partition(tc.view(alpha, GP_PROBLEMS, GP_TRAIN, 1), 1, GP_TRAIN, 1);
        Tile system = tc.reshape(kv.load(b, 0, 0), GP_TRAIN, GP_TRAIN);
        Tile rhs = tc.reshape(yv.load(b, 0, 0), GP_TRAIN, 1);
        Tile solution = tc.solver().choleskySolve(system, rhs, FillMode.LOWER).get(0);
        av.store(tc.reshape(solution, 1, GP_TRAIN, 1), b, 0, 0);
    }

    /** Targets were standardised; map the predictive means back: out = mean * scale + offset. */
    public static void gpDestandardise(KernelContext context, FloatArray mean, FloatArray out, float scale, float offset) {
        int id = context.globalIdx;
        out.set(id, mean.get(id) * scale + offset);
    }

    @Test
    public void testGaussianProcessRegression() throws TornadoExecutionPlanException {
        var random = new Random(4501);
        final float scale = 2.5f;
        final float offset = -0.75f;
        var x = new double[GP_PROBLEMS * GP_TRAIN];
        var y = new double[GP_PROBLEMS * GP_TRAIN];
        var xq = new double[GP_PROBLEMS * GP_QUERIES];
        for (int b = 0; b < GP_PROBLEMS; b++) {
            double phase = random.nextDouble() * Math.PI;
            for (int i = 0; i < GP_TRAIN; i++) {
                x[b * GP_TRAIN + i] = random.nextDouble() * 2;
                y[b * GP_TRAIN + i] = Math.sin(3 * x[b * GP_TRAIN + i] + phase) + 0.05 * random.nextGaussian();
            }
            for (int q = 0; q < GP_QUERIES; q++) {
                xq[b * GP_QUERIES + q] = random.nextDouble() * 2;
            }
        }
        FloatArray xa = floats(x);
        FloatArray ya = floats(y);
        FloatArray qa = floats(xq);
        FloatArray k = new FloatArray(GP_PROBLEMS * GP_TRAIN * GP_TRAIN);
        FloatArray ks = new FloatArray(GP_PROBLEMS * GP_QUERIES * GP_TRAIN);
        FloatArray alpha = new FloatArray(GP_PROBLEMS * GP_TRAIN);
        FloatArray mean = new FloatArray(GP_PROBLEMS * GP_QUERIES);
        FloatArray out = new FloatArray(GP_PROBLEMS * GP_QUERIES);

        GridScheduler grid = new GridScheduler();
        grid.addWorkerGrid("gp.trainKernel", threads(GP_PROBLEMS * GP_TRAIN * GP_TRAIN, 256));
        grid.addWorkerGrid("gp.crossKernel", threads(GP_PROBLEMS * GP_QUERIES * GP_TRAIN, 256));
        grid.addWorkerGrid("gp.solve", tileBlocks(GP_PROBLEMS));
        grid.addWorkerGrid("gp.destandardise", threads(GP_PROBLEMS * GP_QUERIES, 64));
        TaskGraph graph = new TaskGraph("gp") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, xa, ya, qa) //
                .task("trainKernel", TestTileMathDxChains::gpTrainKernel, new KernelContext(), xa, k) //
                .task("crossKernel", TestTileMathDxChains::gpCrossKernel, new KernelContext(), xa, qa, ks) //
                .task("solve", TestTileMathDxChains::gpSolve, new TileContext(), k, ya, alpha) //
                // mean_b (1 x Q) = alpha_b^T (1 x N) * Ks_b^T: Ks_b is (Q x N) row-major, so (N x Q) column-major.
                .libraryTask("means", CuBlas::cublasSgemmStridedBatched, //
                        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                        1, GP_QUERIES, GP_TRAIN, 1.0f, alpha, 1, (long) GP_TRAIN, ks, GP_TRAIN, (long) GP_QUERIES * GP_TRAIN, //
                        0.0f, mean, 1, (long) GP_QUERIES, GP_PROBLEMS) //
                .task("destandardise", TestTileMathDxChains::gpDestandardise, new KernelContext(), mean, out, scale, offset) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid).execute();
        }

        // Reference: the same GP in double on the host (Cholesky through the JVM tile routines' algorithm).
        double worst = 0;
        for (int b = 0; b < GP_PROBLEMS; b++) {
            var kb = new double[GP_TRAIN][GP_TRAIN];
            for (int i = 0; i < GP_TRAIN; i++) {
                for (int j = 0; j < GP_TRAIN; j++) {
                    double d = x[b * GP_TRAIN + i] - x[b * GP_TRAIN + j];
                    kb[i][j] = Math.exp(-d * d / (2.0 * GP_LENGTH * GP_LENGTH)) + (i == j ? GP_NOISE : 0.0);
                }
            }
            var a = solveSpd(kb, java.util.Arrays.copyOfRange(y, b * GP_TRAIN, (b + 1) * GP_TRAIN));
            for (int q = 0; q < GP_QUERIES; q++) {
                double m = 0;
                for (int i = 0; i < GP_TRAIN; i++) {
                    double d = xq[b * GP_QUERIES + q] - x[b * GP_TRAIN + i];
                    m += Math.exp(-d * d / (2.0 * GP_LENGTH * GP_LENGTH)) * a[i];
                }
                worst = Math.max(worst, Math.abs(m * scale + offset - out.get(b * GP_QUERIES + q)));
            }
        }
        assertEquals(0.0, worst, 5e-3, "GP predictive mean vs double-precision host reference");
    }

    /** Solves a small SPD system in double by Cholesky (host reference). */
    private static double[] solveSpd(double[][] a, double[] b) {
        int n = b.length;
        var l = new double[n][n];
        for (int j = 0; j < n; j++) {
            double s = a[j][j];
            for (int k = 0; k < j; k++) {
                s -= l[j][k] * l[j][k];
            }
            l[j][j] = Math.sqrt(s);
            for (int i = j + 1; i < n; i++) {
                double t = a[i][j];
                for (int k = 0; k < j; k++) {
                    t -= l[i][k] * l[j][k];
                }
                l[i][j] = t / l[j][j];
            }
        }
        var z = new double[n];
        for (int i = 0; i < n; i++) {
            double s = b[i];
            for (int k = 0; k < i; k++) {
                s -= l[i][k] * z[k];
            }
            z[i] = s / l[i][i];
        }
        var x = new double[n];
        for (int i = n - 1; i >= 0; i--) {
            double s = z[i];
            for (int k = i + 1; k < n; k++) {
                s -= l[k][i] * x[k];
            }
            x[i] = s / l[i][i];
        }
        return x;
    }

    // =====================================================================================
    // Levenberg-Marquardt: KernelContext -> cuBLAS (J^T J, J^T r) -> tile cholesky_solve -> KernelContext, iterated
    // =====================================================================================

    private static final int LM_PROBLEMS = 256;
    private static final int LM_SAMPLES = 64;
    private static final int LM_PARAMS = 4;
    private static final float LM_DAMPING = 1e-6f;
    private static final int LM_ITERATIONS = 12;

    /** Model f(t) = a exp(-b t) + c t + d: residual r = y - f and the Jacobian row df/d(a, b, c, d) at each sample. */
    public static void lmResidualJacobian(KernelContext context, FloatArray t, FloatArray y, FloatArray params, FloatArray r, FloatArray jacobian) {
        int id = context.globalIdx;
        int b = id / LM_SAMPLES;
        float a = params.get(b * LM_PARAMS);
        float rate = params.get(b * LM_PARAMS + 1);
        float slope = params.get(b * LM_PARAMS + 2);
        float level = params.get(b * LM_PARAMS + 3);
        float ti = t.get(id % LM_SAMPLES);
        float decay = TornadoMath.exp(-rate * ti);
        r.set(id, y.get(id) - (a * decay + slope * ti + level));
        jacobian.set(id * LM_PARAMS, decay);
        jacobian.set(id * LM_PARAMS + 1, -a * ti * decay);
        jacobian.set(id * LM_PARAMS + 2, ti);
        jacobian.set(id * LM_PARAMS + 3, 1.0f);
    }

    /** delta_b = (J^T J + damping I)^-1 J^T r: one tile block per problem (cuSolverDx). */
    public static void lmStep(TileContext tc, FloatArray normal, FloatArray gradient, FloatArray delta) {
        int b = tc.bidX();
        PartitionView nv = tc.partition(tc.view(normal, LM_PROBLEMS, LM_PARAMS, LM_PARAMS), 1, LM_PARAMS, LM_PARAMS);
        PartitionView gv = tc.partition(tc.view(gradient, LM_PROBLEMS, LM_PARAMS, 1), 1, LM_PARAMS, 1);
        PartitionView dv = tc.partition(tc.view(delta, LM_PROBLEMS, LM_PARAMS, 1), 1, LM_PARAMS, 1);
        Tile rows = tc.iota(DType.S32, LM_PARAMS, 1);
        Tile columns = tc.iota(DType.S32, 1, LM_PARAMS);
        Tile diagonal = tc.equalTo(tc.broadcast(rows, LM_PARAMS, LM_PARAMS), tc.broadcast(columns, LM_PARAMS, LM_PARAMS));
        Tile damping = tc.select(diagonal, tc.full(DType.F32, LM_DAMPING, LM_PARAMS, LM_PARAMS),
                tc.zeros(DType.F32, LM_PARAMS, LM_PARAMS));
        Tile system = tc.add(tc.reshape(nv.load(b, 0, 0), LM_PARAMS, LM_PARAMS), damping);
        Tile step = tc.solver().choleskySolve(system, tc.reshape(gv.load(b, 0, 0), LM_PARAMS, 1), FillMode.LOWER).get(0);
        dv.store(tc.reshape(step, 1, LM_PARAMS, 1), b, 0, 0);
    }

    public static void lmUpdate(KernelContext context, FloatArray params, FloatArray delta) {
        int id = context.globalIdx;
        params.set(id, params.get(id) + delta.get(id));
    }

    @Test
    public void testLevenbergMarquardtFit() throws TornadoExecutionPlanException {
        var random = new Random(4502);
        FloatArray t = new FloatArray(LM_SAMPLES);
        for (int i = 0; i < LM_SAMPLES; i++) {
            // Over [0, 4] the decay is distinguishable from the linear terms; on [0, 2] they are close to collinear and
            // about a fifth of the problems need over 30 iterations (checked on the host with the same algorithm).
            t.set(i, 4.0f * i / (LM_SAMPLES - 1));
        }
        var truth = new double[LM_PROBLEMS * LM_PARAMS];
        FloatArray y = new FloatArray(LM_PROBLEMS * LM_SAMPLES);
        FloatArray params = new FloatArray(LM_PROBLEMS * LM_PARAMS);
        for (int b = 0; b < LM_PROBLEMS; b++) {
            double[] p = { 1 + random.nextDouble(), 0.5 + random.nextDouble(), random.nextDouble() - 0.5, 2 * random.nextDouble() - 1 };
            for (int k = 0; k < LM_PARAMS; k++) {
                truth[b * LM_PARAMS + k] = p[k];
                // Start 20% away from the truth.
                params.set(b * LM_PARAMS + k, (float) (p[k] * (0.8 + 0.4 * random.nextDouble())));
            }
            for (int i = 0; i < LM_SAMPLES; i++) {
                double ti = t.get(i);
                y.set(b * LM_SAMPLES + i, (float) (p[0] * Math.exp(-p[1] * ti) + p[2] * ti + p[3]));
            }
        }
        FloatArray r = new FloatArray(LM_PROBLEMS * LM_SAMPLES);
        FloatArray jacobian = new FloatArray(LM_PROBLEMS * LM_SAMPLES * LM_PARAMS);
        FloatArray normal = new FloatArray(LM_PROBLEMS * LM_PARAMS * LM_PARAMS);
        FloatArray gradient = new FloatArray(LM_PROBLEMS * LM_PARAMS);
        FloatArray delta = new FloatArray(LM_PROBLEMS * LM_PARAMS);

        int op = CuBlasOperation.CUBLAS_OP_N.operation();
        int opT = CuBlasOperation.CUBLAS_OP_T.operation();
        GridScheduler grid = new GridScheduler();
        grid.addWorkerGrid("lm.residual", threads(LM_PROBLEMS * LM_SAMPLES, 256));
        grid.addWorkerGrid("lm.step", tileBlocks(LM_PROBLEMS));
        grid.addWorkerGrid("lm.update", threads(LM_PROBLEMS * LM_PARAMS, 64));
        // J_b is (S x P) row-major, i.e. Jc = J_b^T is (P x S) column-major with ld P. J^T J = Jc Jc^T and J^T r = Jc r.
        TaskGraph graph = new TaskGraph("lm") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, t, y, params) //
                .task("residual", TestTileMathDxChains::lmResidualJacobian, new KernelContext(), t, y, params, r, jacobian) //
                .libraryTask("normal", CuBlas::cublasSgemmStridedBatched, op, opT, LM_PARAMS, LM_PARAMS, LM_SAMPLES, //
                        1.0f, jacobian, LM_PARAMS, (long) LM_SAMPLES * LM_PARAMS, jacobian, LM_PARAMS, (long) LM_SAMPLES * LM_PARAMS, //
                        0.0f, normal, LM_PARAMS, (long) LM_PARAMS * LM_PARAMS, LM_PROBLEMS) //
                .libraryTask("gradient", CuBlas::cublasSgemmStridedBatched, op, op, LM_PARAMS, 1, LM_SAMPLES, //
                        1.0f, jacobian, LM_PARAMS, (long) LM_SAMPLES * LM_PARAMS, r, LM_SAMPLES, (long) LM_SAMPLES, //
                        0.0f, gradient, LM_PARAMS, (long) LM_PARAMS, LM_PROBLEMS) //
                .task("step", TestTileMathDxChains::lmStep, new TileContext(), normal, gradient, delta) //
                .task("update", TestTileMathDxChains::lmUpdate, new KernelContext(), params, delta) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, params);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid);
            TornadoExecutionResult result = null;
            for (int iteration = 0; iteration < LM_ITERATIONS; iteration++) {
                result = plan.execute();
            }
            result.transferToHost(params);
        }
        double worst = 0;
        for (int i = 0; i < LM_PROBLEMS * LM_PARAMS; i++) {
            worst = Math.max(worst, Math.abs(params.get(i) - truth[i]));
        }
        assertEquals(0.0, worst, 1e-3, "fitted parameters vs truth after " + LM_ITERATIONS + " iterations");
    }

    // =====================================================================================
    // Spectral features: cuFFT -> KernelContext -> tile (cuFFTDx rfft, product, irfft) -> cuBLAS -> KernelContext
    // =====================================================================================

    private static final int SP_ROWS = 1024;
    private static final int SP_N = 64;
    private static final int SP_ROWS_PER_BLOCK = 4;
    private static final int SP_FEATURES = 32;

    /** A Hann window over each row of the signals. */
    public static void spWindow(KernelContext context, FloatArray signals, FloatArray windowed) {
        int id = context.globalIdx;
        int n = id % SP_N;
        float w = 0.5f - 0.5f * TornadoMath.cos(2.0f * TornadoMath.floatPI() * n / SP_N);
        windowed.set(id, signals.get(id) * w);
    }

    /** Circular convolution of each row with its filter: rfft, product with the cuFFT filter spectrum, irfft, 1/N (cuFFTDx). */
    public static void spConvolve(TileContext tc, FloatArray windowed, FloatArray filterSpectra, FloatArray convolved) {
        int block = tc.bidX();
        PartitionView sv = tc.partition(tc.view(windowed, SP_ROWS, SP_N), SP_ROWS_PER_BLOCK, SP_N);
        PartitionView fv = tc.partition(tc.view(filterSpectra, SP_ROWS, SP_N, 2), SP_ROWS_PER_BLOCK, SP_N, 2);
        PartitionView cv = tc.partition(tc.view(convolved, SP_ROWS, SP_N), SP_ROWS_PER_BLOCK, SP_N);
        Tile spectrum = tc.fft().rfft(sv.load(block, 0), 1, FftLayout.FULL);
        Tile product = tc.fft().complexMul(spectrum, fv.load(block, 0, 0));
        cv.store(tc.mul(tc.fft().irfft(product, 1, FftLayout.FULL), 1.0 / SP_N), block, 0);
    }

    public static void spRelu(KernelContext context, FloatArray in, FloatArray out) {
        int id = context.globalIdx;
        out.set(id, TornadoMath.max(in.get(id), 0.0f));
    }

    @Test
    public void testSpectralFeaturePipeline() throws TornadoExecutionPlanException {
        var random = new Random(4503);
        var signals = random(SP_ROWS * SP_N, random);
        var taps = new double[SP_ROWS * SP_N];
        for (int row = 0; row < SP_ROWS; row++) {
            for (int i = 0; i < 8; i++) {
                taps[row * SP_N + i] = random.nextDouble() - 0.5;
            }
        }
        var basis = random(SP_N * SP_FEATURES, random);
        FloatArray signalArray = floats(signals);
        FloatArray filters = new FloatArray(SP_ROWS * SP_N * 2);
        for (int i = 0; i < SP_ROWS * SP_N; i++) {
            filters.set(2 * i, (float) taps[i]);
        }
        FloatArray basisArray = floats(basis);
        FloatArray filterSpectra = new FloatArray(SP_ROWS * SP_N * 2);
        FloatArray windowed = new FloatArray(SP_ROWS * SP_N);
        FloatArray convolved = new FloatArray(SP_ROWS * SP_N);
        FloatArray projected = new FloatArray(SP_ROWS * SP_FEATURES);
        FloatArray features = new FloatArray(SP_ROWS * SP_FEATURES);

        int op = CuBlasOperation.CUBLAS_OP_N.operation();
        GridScheduler grid = new GridScheduler();
        grid.addWorkerGrid("spectral.window", threads(SP_ROWS * SP_N, 256));
        grid.addWorkerGrid("spectral.convolve", tileBlocks(SP_ROWS / SP_ROWS_PER_BLOCK));
        grid.addWorkerGrid("spectral.relu", threads(SP_ROWS * SP_FEATURES, 256));
        TaskGraph graph = new TaskGraph("spectral") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, signalArray, filters, basisArray) //
                .libraryTask("filterFft", CuFft::cufftForwardC2C, filters, filterSpectra, SP_N, SP_ROWS) //
                .task("window", TestTileMathDxChains::spWindow, new KernelContext(), signalArray, windowed) //
                .task("convolve", TestTileMathDxChains::spConvolve, new TileContext(), windowed, filterSpectra, convolved) //
                // projected (R x F) = convolved (R x N) * basis (N x F), row-major: projected^T = basis^T convolved^T column-major.
                .libraryTask("project", CuBlas::cublasSgemm, op, op, SP_FEATURES, SP_ROWS, SP_N, 1.0f, basisArray, SP_FEATURES, convolved, SP_N, 0.0f, projected,
                        SP_FEATURES) //
                .task("relu", TestTileMathDxChains::spRelu, new KernelContext(), projected, features) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, features);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid).execute();
        }

        double worst = 0;
        double scale = 0;
        var conv = new double[SP_N];
        for (int row = 0; row < SP_ROWS; row++) {
            for (int n = 0; n < SP_N; n++) {
                double s = 0;
                for (int k = 0; k < SP_N; k++) {
                    int m = Math.floorMod(n - k, SP_N);
                    double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * m / SP_N);
                    s += taps[row * SP_N + k] * signals[row * SP_N + m] * w;
                }
                conv[n] = s;
            }
            for (int f = 0; f < SP_FEATURES; f++) {
                double s = 0;
                for (int n = 0; n < SP_N; n++) {
                    s += conv[n] * basis[n * SP_FEATURES + f];
                }
                double expected = Math.max(s, 0.0);
                scale = Math.max(scale, Math.abs(expected));
                worst = Math.max(worst, Math.abs(expected - features.get(row * SP_FEATURES + f)));
            }
        }
        assertEquals(0.0, worst / scale, 1e-4, "spectral features vs double-precision host reference");
    }
}
