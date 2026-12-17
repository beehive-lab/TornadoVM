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
 * convolution and the mixed-precision transform follow NVIDIA's fft_convolution_1d and mixed_precision_fft_1d
 * samples (CUDALibrarySamples MathDx/Tile); the other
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
