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

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.ProfilerMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.tile.FftLayout;
import uk.ac.manchester.tornado.api.tile.PartitionView;
import uk.ac.manchester.tornado.api.tile.Tile;
import uk.ac.manchester.tornado.api.tile.TileContext;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;

/**
 * Batched 1-D linear convolution with cuFFTDx inside a tile kernel (MathDx Tile): the Java port of
 * NVIDIA's CUDALibrarySamples MathDx/Tile/cpp/cufftdx/fft_convolution_1d.cu. Each row holds a signal of
 * 8 and a filter of 5, zero-padded to N = 16; one tile block transforms 16 rows of each, multiplies
 * the spectra and transforms back, all in one kernel. 16 rows and one worker warp are what the sample's
 * {@code suggested_tile_config} chooses for this transform on sm_89.
 *
 * <pre>
 * tornado --jvm="-Dtornado.cuda.mathdx.home=/path/to/mathdx-tile" -m tornado.examples/uk.ac.manchester.tornado.examples.tile.TileFftConvolution1D [rows]
 * </pre>
 */
public class TileFftConvolution1D {

    private static final int N = 16;
    private static final int SIGNAL = 8;
    private static final int FILTER = 5;
    private static final int ROWS_PER_BLOCK = 16;
    private static final int RUNS = 20;

    public static void convolution(TileContext tc, FloatArray signals, FloatArray filters, FloatArray outputs, int rows) {
        tc.hintWorkerWarps(1);
        int block = tc.bidX();
        PartitionView sv = tc.partition(tc.view(signals, rows, N), ROWS_PER_BLOCK, N);
        PartitionView fv = tc.partition(tc.view(filters, rows, N), ROWS_PER_BLOCK, N);
        PartitionView ov = tc.partition(tc.view(outputs, rows, N), ROWS_PER_BLOCK, N);
        Tile signal = tc.fft().rfft(sv.load(block, 0), 1, FftLayout.FULL);
        Tile filter = tc.fft().rfft(fv.load(block, 0), 1, FftLayout.FULL);
        Tile product = tc.fft().complexMul(signal, filter);
        ov.store(tc.mul(tc.fft().irfft(product, 1, FftLayout.FULL), 1.0 / N), block, 0);
    }

    public static void main(String[] args) throws TornadoExecutionPlanException {
        int rows = args.length > 0 ? Integer.parseInt(args[0]) : 1024;
        if (rows % ROWS_PER_BLOCK != 0) {
            throw new IllegalArgumentException("rows must be a multiple of " + ROWS_PER_BLOCK);
        }
        final float[] signalValues = { 1, 2, 3, 4, 5, 6, 7, 8 };
        final float[] filterValues = { 0.5f, -1.0f, 0.25f, 2.0f, -0.5f };
        FloatArray signals = new FloatArray(rows * N);
        FloatArray filters = new FloatArray(rows * N);
        FloatArray outputs = new FloatArray(rows * N);
        for (int row = 0; row < rows; row++) {
            for (int i = 0; i < SIGNAL; i++) {
                signals.set(row * N + i, (row % 1024 + 1) * signalValues[i]);
            }
            for (int i = 0; i < FILTER; i++) {
                filters.set(row * N + i, filterValues[i]);
            }
        }

        WorkerGrid1D worker = new WorkerGrid1D(rows / ROWS_PER_BLOCK);
        worker.setLocalWork(1, 1, 1);
        TaskGraph graph = new TaskGraph("conv") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, signals, filters) //
                .task("fft", TileFftConvolution1D::convolution, new TileContext(), signals, filters, outputs, rows) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, outputs);

        var kernelMs = new double[RUNS];
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(new GridScheduler("conv.fft", worker)).withProfiler(ProfilerMode.SILENT);
            TornadoExecutionResult result = null;
            plan.execute(); // compile and warm up
            for (int i = 0; i < RUNS; i++) {
                result = plan.execute();
                kernelMs[i] = result.getProfilerResult().getDeviceKernelTime() / 1e6;
            }
            result.transferToHost(outputs);
        }

        double worst = 0;
        for (int row = 0; row < rows; row++) {
            for (int n = 0; n < N; n++) {
                double expected = 0;
                for (int k = 0; k < FILTER; k++) {
                    int s = n - k;
                    if (s >= 0 && s < SIGNAL) {
                        expected += (row % 1024 + 1) * signalValues[s] * filterValues[k];
                    }
                }
                worst = Math.max(worst, Math.abs(expected - outputs.get(row * N + n)) / ((row % 1024 + 1) * 40.0));
            }
        }
        Arrays.sort(kernelMs);
        System.out.printf("fft_convolution_1d: %d rows of N = %d, worst relative error %.3g%n", rows, N, worst);
        System.out.printf("kernel time median %.4f ms (min %.4f, max %.4f) over %d runs (TornadoVM profiler; use nsys for kernel-only time)%n", kernelMs[RUNS / 2], kernelMs[0],
                kernelMs[RUNS - 1], RUNS);
        if (worst > 1e-5) {
            throw new IllegalStateException("wrong result");
        }
    }
}
