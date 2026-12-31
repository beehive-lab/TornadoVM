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
import uk.ac.manchester.tornado.api.tile.DiagMode;
import uk.ac.manchester.tornado.api.tile.FillMode;
import uk.ac.manchester.tornado.api.tile.PartitionView;
import uk.ac.manchester.tornado.api.tile.SideMode;
import uk.ac.manchester.tornado.api.tile.Tile;
import uk.ac.manchester.tornado.api.tile.TileContext;
import uk.ac.manchester.tornado.api.tile.TileResults;
import uk.ac.manchester.tornado.api.tile.TransposeMode;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/**
 * Batched blocked Cholesky of matrices too large for one solver call, with cuSolverDx and cuBLASDx inside a
 * tile kernel (MathDx Tile): the Java port of NVIDIA's CUDALibrarySamples
 * MathDx/Tile/cpp/cusolverdx/advanced/blocked_potrf.cu. Each tile block factors one 512 x 512 double
 * matrix, A = U^T U, walking 32 x 32 tiles left-looking: it brings each diagonal tile up to date with tile
 * matmuls, factors it with {@code cholesky_factor}, and solves the row panel to its right with
 * {@code triangular_solve}. Only the upper triangle is read and written.
 *
 * <pre>
 * tornado --jvm="-Dtornado.cuda.mathdx.home=/path/to/mathdx-tile" -m tornado.examples/uk.ac.manchester.tornado.examples.tile.TileBlockedPotrf [batches]
 * </pre>
 */
public class TileBlockedPotrf {

    private static final int N = 512;
    private static final int NB = 32;
    private static final int TILES = N / NB;
    private static final int RUNS = 10;

    public static void blockedPotrf(TileContext tc, DoubleArray a, IntArray info, int batches) {
        PartitionView av = tc.partition(tc.view(a, batches * N, N), NB, NB);
        PartitionView iv = tc.partition(tc.view(info, batches), 1);
        int batch = tc.bidX();
        // The batch is folded into the row-tile coordinate: matrix `batch` owns tile rows [batch * TILES, (batch + 1) * TILES).
        int base = batch * TILES;
        Tile status = tc.zeros(DType.S32, 1);
        for (int k = 0; k < TILES; k++) {
            // The diagonal tile, brought up to date with every panel already computed.
            Tile akk = av.load(base + k, k);
            for (int i = 0; i < k; i++) {
                Tile aik = av.load(base + i, k);
                akk = tc.sub(akk, tc.matmul(tc.transpose(aik), aik));
            }
            TileResults factored = tc.solver().choleskyFactor(akk, FillMode.UPPER);
            Tile ukk = factored.get(0);
            av.store(ukk, base + k, k);
            status = tc.add(status, tc.reshape(factored.get(1), 1));
            // The row panel to the right of the diagonal tile.
            for (int j = k + 1; j < TILES; j++) {
                Tile akj = av.load(base + k, j);
                for (int i = 0; i < k; i++) {
                    akj = tc.sub(akj, tc.matmul(tc.transpose(av.load(base + i, k)), av.load(base + i, j)));
                }
                av.store(tc.blas().triangularSolve(ukk, akj, FillMode.UPPER, DiagMode.NON_UNIT, SideMode.LEFT, TransposeMode.TRANS), base + k, j);
            }
        }
        iv.store(status, batch);
    }

    public static void main(String[] args) throws TornadoExecutionPlanException {
        int batches = args.length > 0 ? Integer.parseInt(args[0]) : 400;
        // Symmetric and diagonally dominant, so positive definite.
        var random = new Random(512);
        DoubleArray original = new DoubleArray((long) batches * N * N);
        for (int b = 0; b < batches; b++) {
            long base = (long) b * N * N;
            for (int i = 0; i < N; i++) {
                original.set(base + (long) i * N + i, N + random.nextDouble());
                for (int j = i + 1; j < N; j++) {
                    double v = random.nextDouble() - 0.5;
                    original.set(base + (long) i * N + j, v);
                    original.set(base + (long) j * N + i, v);
                }
            }
        }
        DoubleArray a = new DoubleArray((long) batches * N * N);
        IntArray info = new IntArray(batches);

        WorkerGrid1D worker = new WorkerGrid1D(batches);
        worker.setLocalWork(1, 1, 1);
        // The factorization overwrites its input, so every run starts from a fresh copy of the matrices.
        TaskGraph graph = new TaskGraph("potrf") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a) //
                .task("factor", TileBlockedPotrf::blockedPotrf, new TileContext(), a, info, batches) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, a, info);

        var kernelMs = new double[RUNS];
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(new GridScheduler("potrf.factor", worker)).withProfiler(ProfilerMode.SILENT);
            TornadoExecutionResult result = null;
            for (int run = -1; run < RUNS; run++) {
                a.getSegment().copyFrom(original.getSegment());
                result = plan.execute();
                if (run >= 0) {
                    kernelMs[run] = result.getProfilerResult().getDeviceKernelTime() / 1e6;
                }
            }
            result.transferToHost(a, info);
        }

        int failed = 0;
        for (int b = 0; b < batches; b++) {
            failed += info.get(b) == 0 ? 0 : 1;
        }
        // Check U^T U = A on the first and last matrices.
        double worst = 0;
        for (int b : new int[] { 0, batches - 1 }) {
            long base = (long) b * N * N;
            for (int i = 0; i < N; i++) {
                for (int j = i; j < N; j++) {
                    double s = 0;
                    for (int k = 0; k <= i; k++) {
                        s += a.get(base + (long) k * N + i) * a.get(base + (long) k * N + j);
                    }
                    worst = Math.max(worst, Math.abs(s - original.get(base + (long) i * N + j)) / N);
                }
            }
        }
        Arrays.sort(kernelMs);
        double flops = batches * (N / 3.0 * N * N);
        System.out.printf("blocked_potrf: %d matrices of %d x %d in %d x %d tiles, info != 0: %d, max |U^T U - A| / n %.3g%n", batches, N, N, NB, NB, failed, worst);
        System.out.printf("kernel time median %.3f ms (min %.3f) over %d runs, %.1f GFLOP/s (TornadoVM profiler; use nsys for kernel-only time)%n", kernelMs[RUNS / 2],
                kernelMs[0], RUNS, flops / (kernelMs[RUNS / 2] * 1e6));
        if (failed != 0 || worst > 1e-12) {
            throw new IllegalStateException("wrong result");
        }
    }
}
