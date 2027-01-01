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
package uk.ac.manchester.tornado.examples.tile;

import java.util.Arrays;
import java.util.Random;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.ProfilerMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.tile.DType;
import uk.ac.manchester.tornado.api.tile.FillMode;
import uk.ac.manchester.tornado.api.tile.PartitionView;
import uk.ac.manchester.tornado.api.tile.Tile;
import uk.ac.manchester.tornado.api.tile.TileContext;
import uk.ac.manchester.tornado.api.tile.TileResults;
import uk.ac.manchester.tornado.api.tile.TransposeMode;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/**
 * Batched regularised least squares with a cuSolverDx Cholesky solve inside a tile kernel (MathDx
 * Tile). The Java port of {@code normal_equations_kernel} in NVIDIA's CUDALibrarySamples
 * MathDx/Tile/cpp/cusolverdx/advanced/reg_least_squares.cu, with the same sizes: 10000 problems of
 * 100 x 8, each loaded as a zero-padded 128 x 8 tile. Per problem, one tile block forms
 * {@code G = A^T A + lambda I} and {@code v = A^T b} with tile matmuls and solves {@code G x = v} in
 * registers, all in one kernel. The sample's second kernel solves the same problem by Householder QR
 * ({@code least_squares_solve}) on the augmented system; both run here and are checked against a host reference.
 *
 * <pre>
 * tornado --jvm="-Dtornado.cuda.mathdx.home=/path/to/mathdx-tile" -m tornado.examples/uk.ac.manchester.tornado.examples.tile.TileRegLeastSquares
 * </pre>
 */
public class TileRegLeastSquares {

    private static final int M = 100;
    private static final int M_TILE = 128;
    private static final int N = 8;
    private static final int BATCHES = 10000;
    private static final float LAMBDA = 0.1f;
    private static final int RUNS = 20;

    public static void normalEquations(TileContext tc, FloatArray a, FloatArray b, FloatArray x, IntArray info, float lambda) {
        int batch = tc.bidX();
        PartitionView av = tc.partition(tc.view(a, BATCHES * M_TILE, N), M_TILE, N);
        PartitionView bv = tc.partition(tc.view(b, BATCHES * M_TILE, 1), M_TILE, 1);
        PartitionView xv = tc.partition(tc.view(x, BATCHES * N, 1), N, 1);
        PartitionView iv = tc.partition(tc.view(info, BATCHES), 1);
        Tile aTile = av.load(batch, 0);
        Tile aTransposed = tc.transpose(aTile);
        // lambda on the diagonal and zero elsewhere, from a row-major iota (as the C++ sample does).
        Tile index = tc.iota(DType.S32, N, N);
        Tile diagonal = tc.equalTo(tc.div(index, tc.full(DType.S32, N, N, N)), tc.remainder(index, tc.full(DType.S32, N, N, N)));
        Tile regulariser = tc.select(diagonal, tc.full(DType.F32, lambda, N, N), tc.zeros(DType.F32, N, N));
        Tile g = tc.add(tc.matmul(aTransposed, aTile), regulariser);
        Tile v = tc.matmul(aTransposed, bv.load(batch, 0));
        TileResults solved = tc.solver().choleskySolve(g, v, FillMode.LOWER);
        xv.store(solved.get(0), batch, 0);
        iv.store(tc.reshape(solved.get(1), 1), batch);
    }

    /**
     * The same problem as a plain least-squares solve of the augmented system {@code [A; sqrt(lambda) I] x = [b; 0]},
     * whose normal equations are the ones above (the sample's {@code householder_kernel}). Rows {@code M} to
     * {@code M + N} of each zero-padded tile become the regulariser, so the system is assembled in registers.
     */
    public static void householder(TileContext tc, FloatArray a, FloatArray b, FloatArray x, float scale) {
        int batch = tc.bidX();
        PartitionView av = tc.partition(tc.view(a, BATCHES * M_TILE, N), M_TILE, N);
        PartitionView bv = tc.partition(tc.view(b, BATCHES * M_TILE, 1), M_TILE, 1);
        PartitionView xv = tc.partition(tc.view(x, BATCHES * N, 1), N, 1);
        Tile index = tc.iota(DType.S32, M_TILE, N);
        Tile row = tc.sub(tc.div(index, tc.full(DType.S32, N, M_TILE, N)), tc.full(DType.S32, M, M_TILE, N));
        Tile column = tc.remainder(index, tc.full(DType.S32, N, M_TILE, N));
        Tile regulariser = tc.select(tc.equalTo(row, column), tc.full(DType.F32, scale, M_TILE, N), tc.zeros(DType.F32, M_TILE, N));
        Tile augmented = tc.add(av.load(batch, 0), regulariser);
        TileResults solved = tc.solver().leastSquaresSolve(augmented, bv.load(batch, 0), TransposeMode.NO_TRANS);
        xv.store(solved.get(2), batch, 0);
    }

    /** The same normal equations in double on the host, for checking. */
    private static double[] reference(FloatArray a, FloatArray b, int batch) {
        var g = new double[N][N];
        var v = new double[N];
        for (int r = 0; r < M; r++) {
            for (int i = 0; i < N; i++) {
                double ari = a.get((batch * M_TILE + r) * N + i);
                v[i] += ari * b.get(batch * M_TILE + r);
                for (int j = 0; j < N; j++) {
                    g[i][j] += ari * a.get((batch * M_TILE + r) * N + j);
                }
            }
        }
        for (int i = 0; i < N; i++) {
            g[i][i] += LAMBDA;
        }
        // Gaussian elimination: G is small and symmetric positive definite.
        for (int k = 0; k < N; k++) {
            for (int i = k + 1; i < N; i++) {
                double f = g[i][k] / g[k][k];
                for (int j = k; j < N; j++) {
                    g[i][j] -= f * g[k][j];
                }
                v[i] -= f * v[k];
            }
        }
        var x = new double[N];
        for (int i = N - 1; i >= 0; i--) {
            double s = v[i];
            for (int j = i + 1; j < N; j++) {
                s -= g[i][j] * x[j];
            }
            x[i] = s / g[i][i];
        }
        return x;
    }

    /** Runs one solver kernel RUNS times; returns the median TornadoVM kernel time in ms and copies {@code outputs} to the host. */
    private static double run(TaskGraph graph, String task, Object... outputs) throws TornadoExecutionPlanException {
        WorkerGrid1D worker = new WorkerGrid1D(BATCHES);
        worker.setLocalWork(1, 1, 1);
        var kernelMs = new double[RUNS];
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(new GridScheduler(task, worker)).withProfiler(ProfilerMode.SILENT);
            TornadoExecutionResult result = null;
            plan.execute(); // compile and warm up
            for (int i = 0; i < RUNS; i++) {
                result = plan.execute();
                kernelMs[i] = result.getProfilerResult().getDeviceKernelTime() / 1e6;
            }
            result.transferToHost(outputs);
        }
        Arrays.sort(kernelMs);
        return kernelMs[RUNS / 2];
    }

    /** Worst relative error of x against the host reference over all problems. */
    private static double worstError(FloatArray a, FloatArray b, FloatArray x) {
        double worst = 0;
        for (int batch = 0; batch < BATCHES; batch++) {
            var expected = reference(a, b, batch);
            double error = 0;
            double norm = 0;
            for (int i = 0; i < N; i++) {
                error += (x.get(batch * N + i) - expected[i]) * (x.get(batch * N + i) - expected[i]);
                norm += expected[i] * expected[i];
            }
            worst = Math.max(worst, Math.sqrt(error / norm));
        }
        return worst;
    }

    public static void main(String[] args) throws TornadoExecutionPlanException {
        var random = new Random(2026);
        FloatArray a = new FloatArray(BATCHES * M_TILE * N);
        FloatArray b = new FloatArray(BATCHES * M_TILE);
        FloatArray x = new FloatArray(BATCHES * N);
        FloatArray xQr = new FloatArray(BATCHES * N);
        IntArray info = new IntArray(BATCHES);
        info.init(-1);
        for (int batch = 0; batch < BATCHES; batch++) {
            for (int r = 0; r < M; r++) {
                for (int c = 0; c < N; c++) {
                    a.set((batch * M_TILE + r) * N + c, random.nextFloat() * 2 - 1);
                }
                b.set(batch * M_TILE + r, random.nextFloat() * 2 - 1);
            }
        }

        TaskGraph normal = new TaskGraph("rls") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("normal", TileRegLeastSquares::normalEquations, new TileContext(), a, b, x, info, LAMBDA) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, x, info);
        TaskGraph qr = new TaskGraph("rlsQr") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("householder", TileRegLeastSquares::householder, new TileContext(), a, b, xQr, (float) Math.sqrt(LAMBDA)) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, xQr);
        double normalMs = run(normal, "rls.normal", x, info);
        double qrMs = run(qr, "rlsQr.householder", xQr);

        int failed = 0;
        for (int batch = 0; batch < BATCHES; batch++) {
            failed += info.get(batch) == 0 ? 0 : 1;
        }
        double normalError = worstError(a, b, x);
        double qrError = worstError(a, b, xQr);
        System.out.printf("reg_least_squares: %d problems of %d x %d, lambda %.2f%n", BATCHES, M, N, LAMBDA);
        System.out.printf("  normal equations (cholesky_solve):  median %.4f ms, worst relative error %.3g, info != 0: %d%n", normalMs, normalError, failed);
        System.out.printf("  Householder (least_squares_solve):  median %.4f ms, worst relative error %.3g%n", qrMs, qrError);
        System.out.println("  (TornadoVM profiler kernel time over " + RUNS + " runs; use nsys for kernel-only time)");
        if (failed != 0 || normalError > 1e-4 || qrError > 1e-4) {
            throw new IllegalStateException("wrong result");
        }
    }
}
