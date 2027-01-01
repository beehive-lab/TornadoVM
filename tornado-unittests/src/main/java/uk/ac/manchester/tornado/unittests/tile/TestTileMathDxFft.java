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
import static uk.ac.manchester.tornado.unittests.tile.MathDxTestSupport.plan;
import static uk.ac.manchester.tornado.unittests.tile.MathDxTestSupport.randomFloats;
import static uk.ac.manchester.tornado.unittests.tile.MathDxTestSupport.relativeMaxError;

import java.util.Random;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.tile.DType;
import uk.ac.manchester.tornado.api.tile.FftLayout;
import uk.ac.manchester.tornado.api.tile.PartitionView;
import uk.ac.manchester.tornado.api.tile.Tile;
import uk.ac.manchester.tornado.api.tile.TileContext;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * cuFFTDx transforms called from tile kernels through MathDx Tile ({@code TileContext.fft()}). The
 * convolutions and the mixed-precision transform follow NVIDIA's fft_convolution_1d, fft_convolution_3d,
 * fft_convolution_3d_real, fft_convolution_3d_split (three kernels staged through device memory) and
 * mixed_precision_fft_1d samples (CUDALibrarySamples MathDx/Tile); the other
 * tests check the transforms against the JVM execution of the same kernel (a direct DFT).
 *
 * <pre>
 * tornado-test -V --jvm="-Dtornado.cuda.mathdx.home=/path/to/mathdx-tile" uk.ac.manchester.tornado.unittests.tile.TestTileMathDxFft
 * </pre>
 */
public class TestTileMathDxFft extends TornadoTestBase {

    /** fft_convolution_1d: signals of 8 and filters of 5, zero-padded to N = 16 so the convolution is linear. */
    private static final int N = 16;
    private static final int SIGNAL = 8;
    private static final int FILTER = 5;
    private static final int BATCH = 1024;
    private static final int ROWS = 16;

    private static final int LINE = 64;
    private static final int LINES = 8;
    private static final int SIDE = 16;
    private static final int LARGE = 16384;

    @BeforeEach
    public void mathDxMustBeAvailable() {
        TileSupport.requireMathDxSupport();
    }

    // -------------------------------------------------------------------------------------
    // Kernels
    // -------------------------------------------------------------------------------------

    /** The fft_convolution_1d sample: rfft both rows, multiply the spectra, irfft, scale by 1/N. */
    public static void convolution(TileContext tc, FloatArray signals, FloatArray filters, FloatArray outputs) {
        int block = tc.bidX();
        PartitionView sv = tc.partition(tc.view(signals, BATCH, N), ROWS, N);
        PartitionView fv = tc.partition(tc.view(filters, BATCH, N), ROWS, N);
        PartitionView ov = tc.partition(tc.view(outputs, BATCH, N), ROWS, N);
        Tile signal = tc.fft().rfft(sv.load(block, 0), 1, FftLayout.FULL);
        Tile filter = tc.fft().rfft(fv.load(block, 0), 1, FftLayout.FULL);
        Tile product = tc.fft().complexMul(signal, filter);
        ov.store(tc.mul(tc.fft().irfft(product, 1, FftLayout.FULL), 1.0 / N), block, 0);
    }

    /** Forward transform of LINES complex lines of LINE points, stored, and the round trip ifft(fft(x)) / N. */
    public static void roundTrip(TileContext tc, FloatArray data, FloatArray spectrum, FloatArray back) {
        PartitionView dv = tc.partition(tc.view(data, LINES, LINE, 2), LINES, LINE, 2);
        PartitionView sv = tc.partition(tc.view(spectrum, LINES, LINE, 2), LINES, LINE, 2);
        PartitionView bv = tc.partition(tc.view(back, LINES, LINE, 2), LINES, LINE, 2);
        Tile forward = tc.fft().fft(dv.load(0, 0, 0), 1);
        sv.store(forward, 0, 0, 0);
        bv.store(tc.mul(tc.fft().ifft(forward, 1), 1.0 / LINE), 0, 0, 0);
    }

    /** A 2-D transform of one SIDE x SIDE complex tile in double precision: along axis 0, then axis 1. */
    public static void twoDimensional(TileContext tc, DoubleArray data, DoubleArray spectrum) {
        PartitionView dv = tc.partition(tc.view(data, SIDE, SIDE, 2), SIDE, SIDE, 2);
        PartitionView sv = tc.partition(tc.view(spectrum, SIDE, SIDE, 2), SIDE, SIDE, 2);
        sv.store(tc.fft().fft(tc.fft().fft(dv.load(0, 0, 0), 0), 1), 0, 0, 0);
    }

    /** The real and imaginary planes of a complex tile, through the rank-3 extract. */
    public static void planes(TileContext tc, FloatArray data, FloatArray real, FloatArray imaginary) {
        PartitionView dv = tc.partition(tc.view(data, LINES, LINE, 2), LINES, LINE, 2);
        PartitionView rv = tc.partition(tc.view(real, LINES, LINE, 1), LINES, LINE, 1);
        PartitionView iv = tc.partition(tc.view(imaginary, LINES, LINE, 1), LINES, LINE, 1);
        Tile spectrum = tc.fft().fft(dv.load(0, 0, 0), 1);
        rv.store(tc.extract(spectrum, LINES, LINE, 1, 0, 0, 0), 0, 0, 0);
        iv.store(tc.extract(spectrum, LINES, LINE, 1, 0, 0, 1), 0, 0, 0);
    }

    private static final int CUBE = 8;
    private static final int CUBE_SIGNAL = 4;
    private static final int CUBE_FILTER = 5;

    /**
     * The fft_convolution_3d sample: an 8 x 8 x 8 complex convolution in one kernel, on one rank-4 tile
     * {@code (8, 8, 8, 2)}. The axis is a compile-time constant (a tile type depends on it), so the three axes
     * are written out.
     */
    public static void convolution3D(TileContext tc, FloatArray signal, FloatArray filter, FloatArray output) {
        PartitionView sv = tc.partition(tc.view(signal, CUBE, CUBE, CUBE, 2), CUBE, CUBE, CUBE, 2);
        PartitionView fv = tc.partition(tc.view(filter, CUBE, CUBE, CUBE, 2), CUBE, CUBE, CUBE, 2);
        PartitionView ov = tc.partition(tc.view(output, CUBE, CUBE, CUBE, 2), CUBE, CUBE, CUBE, 2);
        Tile s = tc.fft().fft(tc.fft().fft(tc.fft().fft(sv.load(0, 0, 0, 0), 0), 1), 2);
        Tile f = tc.fft().fft(tc.fft().fft(tc.fft().fft(fv.load(0, 0, 0, 0), 0), 1), 2);
        Tile result = tc.fft().ifft(tc.fft().ifft(tc.fft().ifft(tc.fft().complexMul(s, f), 0), 1), 2);
        ov.store(tc.mul(result, 1.0 / (CUBE * CUBE * CUBE)), 0, 0, 0, 0);
    }

    /** The fft_convolution_3d_real sample: real 8^3 volumes, rfft along axis 0, then complex FFTs along the others. */
    public static void convolution3DReal(TileContext tc, FloatArray signal, FloatArray filter, FloatArray output) {
        PartitionView sv = tc.partition(tc.view(signal, CUBE, CUBE, CUBE), CUBE, CUBE, CUBE);
        PartitionView fv = tc.partition(tc.view(filter, CUBE, CUBE, CUBE), CUBE, CUBE, CUBE);
        PartitionView ov = tc.partition(tc.view(output, CUBE, CUBE, CUBE), CUBE, CUBE, CUBE);
        Tile s = tc.fft().fft(tc.fft().fft(tc.fft().rfft(sv.load(0, 0, 0), 0, FftLayout.FULL), 1), 2);
        Tile f = tc.fft().fft(tc.fft().fft(tc.fft().rfft(fv.load(0, 0, 0), 0, FftLayout.FULL), 1), 2);
        Tile result = tc.fft().ifft(tc.fft().ifft(tc.fft().complexMul(s, f), 2), 1);
        ov.store(tc.mul(tc.fft().irfft(result, 0, FftLayout.FULL), 1.0 / (CUBE * CUBE * CUBE)), 0, 0, 0);
    }

    private static final int SPLIT = 128;
    private static final int SPLIT_SIGNAL = 64;
    private static final int SPLIT_FILTER = 65;

    /**
     * Stage 1 of fft_convolution_3d_split: plane {@code k} of each 128^3 complex volume, transformed along axes 0
     * and 1. The plane is the {@code (0, 0, k, 0)} block of a rank-4 partition with {@code (N, N, 1, 2)} tiles, so
     * the view does the striding that the C++ sample spells as a {@code layout_strided_mapping}.
     */
    public static void splitForward(TileContext tc, FloatArray signal, FloatArray filter, FloatArray signalStage, FloatArray filterStage) {
        int k = tc.bidX();
        PartitionView sv = tc.partition(tc.view(signal, SPLIT, SPLIT, SPLIT, 2), SPLIT, SPLIT, 1, 2);
        PartitionView fv = tc.partition(tc.view(filter, SPLIT, SPLIT, SPLIT, 2), SPLIT, SPLIT, 1, 2);
        PartitionView ssv = tc.partition(tc.view(signalStage, SPLIT, SPLIT, SPLIT, 2), SPLIT, SPLIT, 1, 2);
        PartitionView fsv = tc.partition(tc.view(filterStage, SPLIT, SPLIT, SPLIT, 2), SPLIT, SPLIT, 1, 2);
        Tile s = tc.fft().fft(tc.fft().fft(tc.reshape(sv.load(0, 0, k, 0), SPLIT, SPLIT, 2), 0), 1);
        Tile f = tc.fft().fft(tc.fft().fft(tc.reshape(fv.load(0, 0, k, 0), SPLIT, SPLIT, 2), 0), 1);
        ssv.store(tc.reshape(s, SPLIT, SPLIT, 1, 2), 0, 0, k, 0);
        fsv.store(tc.reshape(f, SPLIT, SPLIT, 1, 2), 0, 0, k, 0);
    }

    /** Stage 2: each line along axis 2 (contiguous), transformed, multiplied and transformed back. */
    public static void splitConvolveAxis2(TileContext tc, FloatArray signalStage, FloatArray filterStage, FloatArray resultStage) {
        int i = tc.bidX();
        int j = tc.bidY();
        PartitionView sv = tc.partition(tc.view(signalStage, SPLIT, SPLIT, SPLIT, 2), 1, 1, SPLIT, 2);
        PartitionView fv = tc.partition(tc.view(filterStage, SPLIT, SPLIT, SPLIT, 2), 1, 1, SPLIT, 2);
        PartitionView rv = tc.partition(tc.view(resultStage, SPLIT, SPLIT, SPLIT, 2), 1, 1, SPLIT, 2);
        Tile s = tc.fft().fft(tc.reshape(sv.load(i, j, 0, 0), SPLIT, 2), 0);
        Tile f = tc.fft().fft(tc.reshape(fv.load(i, j, 0, 0), SPLIT, 2), 0);
        rv.store(tc.reshape(tc.fft().ifft(tc.fft().complexMul(s, f), 0), 1, 1, SPLIT, 2), i, j, 0, 0);
    }

    /** Stage 3: plane {@code k} transformed back along axes 1 and 0, normalised. */
    public static void splitInverse(TileContext tc, FloatArray resultStage, FloatArray output) {
        int k = tc.bidX();
        PartitionView rv = tc.partition(tc.view(resultStage, SPLIT, SPLIT, SPLIT, 2), SPLIT, SPLIT, 1, 2);
        PartitionView ov = tc.partition(tc.view(output, SPLIT, SPLIT, SPLIT, 2), SPLIT, SPLIT, 1, 2);
        Tile r = tc.fft().ifft(tc.fft().ifft(tc.reshape(rv.load(0, 0, k, 0), SPLIT, SPLIT, 2), 1), 0);
        ov.store(tc.reshape(tc.mul(r, 1.0 / ((double) SPLIT * SPLIT * SPLIT)), SPLIT, SPLIT, 1, 2), 0, 0, k, 0);
    }

    /** The mixed_precision_fft_1d sample: float data in and out, the transform in double. */
    public static void mixedPrecision(TileContext tc, FloatArray input, FloatArray output) {
        PartitionView iv = tc.partition(tc.view(input, LINE, 2), LINE, 2);
        PartitionView ov = tc.partition(tc.view(output, LINE, 2), LINE, 2);
        Tile wide = tc.cast(iv.load(0, 0), DType.F64);
        ov.store(tc.cast(tc.fft().fft(wide, 0), DType.F32), 0, 0);
    }

    /**
     * A 16384-point real FFT. Large transforms need several worker warps: on sm_89 this one fails to
     * compile ("failed to compile Tile IR program") with the compiler's default CTA size or with 4 warps,
     * and compiles with 8.
     */
    public static void large(TileContext tc, FloatArray data, FloatArray spectrum) {
        tc.hintWorkerWarps(8);
        PartitionView dv = tc.partition(tc.view(data, 1, LARGE), 1, LARGE);
        PartitionView sv = tc.partition(tc.view(spectrum, 1, LARGE, 2), 1, LARGE, 2);
        sv.store(tc.fft().rfft(dv.load(0, 0), 1, FftLayout.FULL), 0, 0, 0);
    }

    // -------------------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------------------



    // -------------------------------------------------------------------------------------
    // Tests
    // -------------------------------------------------------------------------------------

    @Test
    public void testConvolution1D() throws TornadoExecutionPlanException {
        final float[] signalValues = { 1, 2, 3, 4, 5, 6, 7, 8 };
        final float[] filterValues = { 0.5f, -1.0f, 0.25f, 2.0f, -0.5f };
        FloatArray signals = new FloatArray(BATCH * N);
        FloatArray filters = new FloatArray(BATCH * N);
        FloatArray outputs = new FloatArray(BATCH * N);
        for (int row = 0; row < BATCH; row++) {
            for (int i = 0; i < SIGNAL; i++) {
                signals.set(row * N + i, (row + 1) * signalValues[i]);
            }
            for (int i = 0; i < FILTER; i++) {
                filters.set(row * N + i, filterValues[i]);
            }
        }
        TaskGraph graph = new TaskGraph("mdxConv") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, signals, filters) //
                .task("k", TestTileMathDxFft::convolution, new TileContext(), signals, filters, outputs) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, outputs);
        try (TornadoExecutionPlan plan = plan(graph, "mdxConv.k", BATCH / ROWS)) {
            plan.execute();
        }
        // The direct linear convolution.
        for (int row = 0; row < BATCH; row++) {
            for (int n = 0; n < N; n++) {
                double expected = 0;
                for (int k = 0; k < FILTER; k++) {
                    int s = n - k;
                    if (s >= 0 && s < SIGNAL) {
                        expected += (row + 1) * signalValues[s] * filterValues[k];
                    }
                }
                assertEquals(expected, outputs.get(row * N + n), 1e-5 * (row + 1) * 40, "row " + row + " y[" + n + "]");
            }
        }
    }

    @Test
    public void testComplexRoundTrip() throws TornadoExecutionPlanException {
        FloatArray data = randomFloats(LINES * LINE * 2, 4401);
        FloatArray spectrum = new FloatArray(LINES * LINE * 2);
        FloatArray back = new FloatArray(LINES * LINE * 2);
        TaskGraph graph = new TaskGraph("mdxFft") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, data) //
                .task("k", TestTileMathDxFft::roundTrip, new TileContext(), data, spectrum, back) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, spectrum, back);
        try (TornadoExecutionPlan plan = plan(graph, "mdxFft.k", 1)) {
            plan.execute();
        }
        FloatArray spectrumJvm = new FloatArray(LINES * LINE * 2);
        roundTrip(new TileContext(), data, spectrumJvm, new FloatArray(LINES * LINE * 2));
        assertEquals(0.0, relativeMaxError(spectrumJvm, spectrum), 1e-5, "fft vs JVM DFT");
        assertEquals(0.0, relativeMaxError(data, back), 1e-5, "ifft(fft(x)) / N vs x");
    }

    @Test
    public void testTwoDimensionalDouble() throws TornadoExecutionPlanException {
        var random = new Random(4402);
        DoubleArray data = new DoubleArray(SIDE * SIDE * 2);
        for (int i = 0; i < data.getSize(); i++) {
            data.set(i, random.nextDouble() - 0.5);
        }
        DoubleArray spectrum = new DoubleArray(SIDE * SIDE * 2);
        TaskGraph graph = new TaskGraph("mdxFft2") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, data) //
                .task("k", TestTileMathDxFft::twoDimensional, new TileContext(), data, spectrum) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, spectrum);
        try (TornadoExecutionPlan plan = plan(graph, "mdxFft2.k", 1)) {
            plan.execute();
        }
        DoubleArray expected = new DoubleArray(SIDE * SIDE * 2);
        twoDimensional(new TileContext(), data, expected);
        for (int i = 0; i < expected.getSize(); i++) {
            assertEquals(expected.get(i), spectrum.get(i), 1e-10, "2-D spectrum [" + i + "]");
        }
    }

    @Test
    public void testRealAndImaginaryPlanes() throws TornadoExecutionPlanException {
        FloatArray data = randomFloats(LINES * LINE * 2, 4403);
        FloatArray real = new FloatArray(LINES * LINE);
        FloatArray imaginary = new FloatArray(LINES * LINE);
        TaskGraph graph = new TaskGraph("mdxPlanes") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, data) //
                .task("k", TestTileMathDxFft::planes, new TileContext(), data, real, imaginary) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, real, imaginary);
        try (TornadoExecutionPlan plan = plan(graph, "mdxPlanes.k", 1)) {
            plan.execute();
        }
        FloatArray realJvm = new FloatArray(LINES * LINE);
        FloatArray imaginaryJvm = new FloatArray(LINES * LINE);
        planes(new TileContext(), data, realJvm, imaginaryJvm);
        assertEquals(0.0, relativeMaxError(realJvm, real), 1e-5, "real plane");
        assertEquals(0.0, relativeMaxError(imaginaryJvm, imaginary), 1e-5, "imaginary plane");
    }

    /** A 3-D signal (4^3) and filter (5^3) zero-padded into 8^3 volumes, real or complex (interleaved, imaginary zero). */
    private record Volumes(double[] signal, double[] filter, FloatArray paddedSignal, FloatArray paddedFilter) {

        static Volumes random(long seed, boolean complex) {
            var random = new Random(seed);
            int width = complex ? 2 : 1;
            var signalValues = new double[CUBE_SIGNAL * CUBE_SIGNAL * CUBE_SIGNAL];
            var filterValues = new double[CUBE_FILTER * CUBE_FILTER * CUBE_FILTER];
            FloatArray s = new FloatArray(CUBE * CUBE * CUBE * width);
            FloatArray f = new FloatArray(CUBE * CUBE * CUBE * width);
            fill(random, signalValues, s, CUBE_SIGNAL, width);
            fill(random, filterValues, f, CUBE_FILTER, width);
            return new Volumes(signalValues, filterValues, s, f);
        }

        private static void fill(Random random, double[] values, FloatArray padded, int extent, int width) {
            for (int i = 0; i < extent; i++) {
                for (int j = 0; j < extent; j++) {
                    for (int k = 0; k < extent; k++) {
                        double v = random.nextDouble() - 0.5;
                        values[(i * extent + j) * extent + k] = v;
                        padded.set(width * ((i * CUBE + j) * CUBE + k), (float) v);
                    }
                }
            }
        }

        /** The direct linear convolution at (i, j, k): 4 + 5 - 1 = 8 per axis, so it fits the cube without wrapping. */
        double convolution(int i, int j, int k) {
            double sum = 0;
            for (int a = 0; a < CUBE_FILTER; a++) {
                for (int b = 0; b < CUBE_FILTER; b++) {
                    for (int c = 0; c < CUBE_FILTER; c++) {
                        int si = i - a;
                        int sj = j - b;
                        int sk = k - c;
                        if (si >= 0 && si < CUBE_SIGNAL && sj >= 0 && sj < CUBE_SIGNAL && sk >= 0 && sk < CUBE_SIGNAL) {
                            sum += signal[(si * CUBE_SIGNAL + sj) * CUBE_SIGNAL + sk] * filter[(a * CUBE_FILTER + b) * CUBE_FILTER + c];
                        }
                    }
                }
            }
            return sum;
        }

        /** Worst |result - convolution| relative to the largest convolution value; a complex result's imaginary part must be zero. */
        double relativeError(FloatArray result, boolean complex) {
            int width = complex ? 2 : 1;
            double worst = 0;
            double scale = 0;
            for (int i = 0; i < CUBE; i++) {
                for (int j = 0; j < CUBE; j++) {
                    for (int k = 0; k < CUBE; k++) {
                        double expected = convolution(i, j, k);
                        int at = width * ((i * CUBE + j) * CUBE + k);
                        scale = Math.max(scale, Math.abs(expected));
                        worst = Math.max(worst, Math.abs(expected - result.get(at)));
                        if (complex) {
                            worst = Math.max(worst, Math.abs(result.get(at + 1)));
                        }
                    }
                }
            }
            return worst / scale;
        }
    }

    private static double convolve3D(boolean complex, long seed) throws TornadoExecutionPlanException {
        var volumes = Volumes.random(seed, complex);
        FloatArray output = new FloatArray(CUBE * CUBE * CUBE * (complex ? 2 : 1));
        String name = complex ? "mdxConv3" : "mdxConv3r";
        var graph = new TaskGraph(name).transferToDevice(DataTransferMode.EVERY_EXECUTION, volumes.paddedSignal(), volumes.paddedFilter());
        graph = complex ? graph.task("k", TestTileMathDxFft::convolution3D, new TileContext(), volumes.paddedSignal(), volumes.paddedFilter(), output)
                : graph.task("k", TestTileMathDxFft::convolution3DReal, new TileContext(), volumes.paddedSignal(), volumes.paddedFilter(), output);
        graph.transferToHost(DataTransferMode.EVERY_EXECUTION, output);
        try (TornadoExecutionPlan plan = plan(graph, name + ".k", 1)) {
            plan.execute();
        }
        return volumes.relativeError(output, complex);
    }

    @Test
    public void testConvolution3D() throws TornadoExecutionPlanException {
        assertEquals(0.0, convolve3D(true, 4406), 1e-5, "complex 3-D convolution vs direct linear convolution");
    }

    @Test
    public void testConvolution3DReal() throws TornadoExecutionPlanException {
        assertEquals(0.0, convolve3D(false, 4407), 1e-5, "real 3-D convolution vs direct linear convolution");
    }

    /** The sample's inputs: smooth signal and filter values in the leading corner of each volume. */
    private static double splitSignal(int i, int j, int k) {
        return 0.03125 * (i + 1) * (j + 2) - 0.015625 * k;
    }

    private static double splitFilter(int i, int j, int k) {
        return 0.0078125 * (i + 1) - 0.00390625 * j + 0.001953125 * k;
    }

    @Test
    public void testConvolution3DSplit() throws TornadoExecutionPlanException {
        int volume = SPLIT * SPLIT * SPLIT;
        FloatArray signal = new FloatArray(2 * volume);
        FloatArray filter = new FloatArray(2 * volume);
        for (int i = 0; i < SPLIT_FILTER; i++) {
            for (int j = 0; j < SPLIT_FILTER; j++) {
                for (int k = 0; k < SPLIT_FILTER; k++) {
                    int at = 2 * ((i * SPLIT + j) * SPLIT + k);
                    if (i < SPLIT_SIGNAL && j < SPLIT_SIGNAL && k < SPLIT_SIGNAL) {
                        signal.set(at, (float) splitSignal(i, j, k));
                    }
                    filter.set(at, (float) splitFilter(i, j, k));
                }
            }
        }
        FloatArray signalStage = new FloatArray(2 * volume);
        FloatArray filterStage = new FloatArray(2 * volume);
        FloatArray resultStage = new FloatArray(2 * volume);
        FloatArray output = new FloatArray(2 * volume);

        var planes = new uk.ac.manchester.tornado.api.WorkerGrid1D(SPLIT);
        planes.setLocalWork(1, 1, 1);
        var lines = new uk.ac.manchester.tornado.api.WorkerGrid2D(SPLIT, SPLIT);
        lines.setLocalWork(1, 1, 1);
        var inverse = new uk.ac.manchester.tornado.api.WorkerGrid1D(SPLIT);
        inverse.setLocalWork(1, 1, 1);
        var grid = new uk.ac.manchester.tornado.api.GridScheduler();
        grid.addWorkerGrid("mdxSplit.forward", planes);
        grid.addWorkerGrid("mdxSplit.axis2", lines);
        grid.addWorkerGrid("mdxSplit.inverse", inverse);
        // Three tile kernels staged through device memory, as in the sample: no host round trip between them.
        TaskGraph graph = new TaskGraph("mdxSplit") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, signal, filter) //
                .task("forward", TestTileMathDxFft::splitForward, new TileContext(), signal, filter, signalStage, filterStage) //
                .task("axis2", TestTileMathDxFft::splitConvolveAxis2, new TileContext(), signalStage, filterStage, resultStage) //
                .task("inverse", TestTileMathDxFft::splitInverse, new TileContext(), resultStage, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid).execute();
        }

        // The full direct convolution is 64^3 x 65^3 operations: check 256 random output points against it.
        var random = new Random(4408);
        double worst = 0;
        double scale = 0;
        for (int sample = 0; sample < 256; sample++) {
            int i = random.nextInt(SPLIT - 1);
            int j = random.nextInt(SPLIT - 1);
            int k = random.nextInt(SPLIT - 1);
            double expected = 0;
            for (int a = Math.max(0, i - SPLIT_SIGNAL + 1); a <= Math.min(i, SPLIT_FILTER - 1); a++) {
                for (int b = Math.max(0, j - SPLIT_SIGNAL + 1); b <= Math.min(j, SPLIT_FILTER - 1); b++) {
                    for (int c = Math.max(0, k - SPLIT_SIGNAL + 1); c <= Math.min(k, SPLIT_FILTER - 1); c++) {
                        expected += splitSignal(i - a, j - b, k - c) * splitFilter(a, b, c);
                    }
                }
            }
            int at = 2 * ((i * SPLIT + j) * SPLIT + k);
            scale = Math.max(scale, Math.abs(expected));
            worst = Math.max(worst, Math.max(Math.abs(expected - output.get(at)), Math.abs(output.get(at + 1))));
        }
        assertEquals(0.0, worst / scale, 1e-4, "128^3 split convolution vs direct convolution at 256 points");
    }

    @Test
    public void testMixedPrecision() throws TornadoExecutionPlanException {
        FloatArray input = randomFloats(LINE * 2, 4405);
        FloatArray output = new FloatArray(LINE * 2);
        TaskGraph graph = new TaskGraph("mdxFftMixed") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("k", TestTileMathDxFft::mixedPrecision, new TileContext(), input, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);
        try (TornadoExecutionPlan plan = plan(graph, "mdxFftMixed.k", 1)) {
            plan.execute();
        }
        FloatArray expected = new FloatArray(LINE * 2);
        mixedPrecision(new TileContext(), input, expected);
        // Computed in double and rounded once: the error is the float rounding of the result.
        assertEquals(0.0, relativeMaxError(expected, output), 1e-6, "mixed-precision fft vs JVM DFT");
    }

    @Test
    public void testLargeRealFftWithWorkerWarpHint() throws TornadoExecutionPlanException {
        FloatArray data = randomFloats(LARGE, 4404);
        FloatArray spectrum = new FloatArray(LARGE * 2);
        TaskGraph graph = new TaskGraph("mdxFftLarge") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, data) //
                .task("k", TestTileMathDxFft::large, new TileContext(), data, spectrum) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, spectrum);
        try (TornadoExecutionPlan plan = plan(graph, "mdxFftLarge.k", 1)) {
            plan.execute();
        }
        FloatArray expected = new FloatArray(LARGE * 2);
        large(new TileContext(), data, expected);
        assertEquals(0.0, relativeMaxError(expected, spectrum), 1e-5, "16384-point rfft vs JVM DFT");
    }
}
