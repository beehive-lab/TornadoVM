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
package uk.ac.manchester.tornado.unittests.dnn;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.cudnn.CuDnn;
import uk.ac.manchester.tornado.cudnn.provider.CuDnnLibraryProvider;
import uk.ac.manchester.tornado.unittests.common.TornadoVMCUDANotSupported;

/**
 * cuDNN library tasks on the CUDA backend: the tests in {@link DnnLibraryTestBase}, plus the fused
 * channels-last convolution, which only cuDNN implements. Skipped ([UNSUPPORTED]) unless the
 * default device is on the CUDA backend and libtornado-cudnn is loadable. The same tasks on the
 * HIP backend are tested by {@link TestMIOpen}.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.dnn.TestCuDnn
 * </code>
 */
public class TestCuDnn extends DnnLibraryTestBase {

    @BeforeEach
    public void cuDnnMustBeAvailable() {
        TornadoVMBackendType backendType = getTornadoRuntime().getDefaultDevice().getTornadoVMBackend();
        if (backendType != TornadoVMBackendType.CUDA) {
            String message = "cuDNN tests run on the CUDA backend only (default device is " + backendType + "); TestMIOpen covers HIP";
            switch (backendType) {
                case OPENCL, METAL, HIP -> assertNotBackend(backendType, message);
                default -> throw new TornadoVMCUDANotSupported(message);
            }
        }
        if (!CuDnnLibraryProvider.isAvailable()) {
            throw new TornadoVMCUDANotSupported("cuDNN is not available on this host");
        }
    }

    /**
     * A fused channels-last convolution against a direct NHWC reference:
     * {@code relu(conv(x, w) + bias + residual)} with the terms the epilogue flags select.
     */
    private static void checkConv2dNHWCFused(boolean half, int epilogue, int plans, int n, int c, int h, int w, int k, int r, int s, int pad, int stride)
            throws TornadoExecutionPlanException {
        final int outH = (h + 2 * pad - r) / stride + 1;
        final int outW = (w + 2 * pad - s) / stride + 1;
        final int outSize = n * outH * outW * k;
        FloatArray input = half ? toFloat(randomHalfArray(n * h * w * c)) : randomArray(n * h * w * c);
        FloatArray filter = half ? toFloat(randomHalfArray(k * r * s * c)) : randomArray(k * r * s * c);
        FloatArray bias = randomArray(k);
        FloatArray residual = half ? toFloat(randomHalfArray(outSize)) : randomArray(outSize);
        FloatArray output;
        if (half) {
            HalfFloatArray x = toHalf(input);
            HalfFloatArray f = toHalf(filter);
            HalfFloatArray res = toHalf(residual);
            HalfFloatArray y = new HalfFloatArray(outSize);
            TaskGraph taskGraph = new TaskGraph("g") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, f, bias, res) //
                    .libraryTask("conv", CuDnn::cudnnConv2dNHWCFusedFP16, x, f, bias, res, y, n, c, h, w, k, r, s, pad, stride, epilogue, plans) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, y);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                plan.execute();
            }
            output = toFloat(y);
        } else {
            output = new FloatArray(outSize);
            TaskGraph taskGraph = new TaskGraph("g") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, input, filter, bias, residual) //
                    .libraryTask("conv", CuDnn::cudnnConv2dNHWCFused, input, filter, bias, residual, output, n, c, h, w, k, r, s, pad, stride, epilogue, plans) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, output);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                plan.execute();
            }
        }
        // FP16 output keeps about 3 significant digits; FP32 may run as TF32 on Ampere and later
        float tolerance = half ? 1e-2f : 5e-3f;
        for (int in = 0; in < n; in++) {
            for (int oy = 0; oy < outH; oy++) {
                for (int ox = 0; ox < outW; ox++) {
                    for (int ok = 0; ok < k; ok++) {
                        float sum = 0;
                        for (int fr = 0; fr < r; fr++) {
                            for (int fs = 0; fs < s; fs++) {
                                int iy = oy * stride - pad + fr;
                                int ix = ox * stride - pad + fs;
                                if (iy < 0 || iy >= h || ix < 0 || ix >= w) {
                                    continue;
                                }
                                for (int ic = 0; ic < c; ic++) {
                                    sum += input.get(((in * h + iy) * w + ix) * c + ic) * filter.get(((ok * r + fr) * s + fs) * c + ic);
                                }
                            }
                        }
                        int o = ((in * outH + oy) * outW + ox) * k + ok;
                        if ((epilogue & CuDnn.CONV_BIAS) != 0) {
                            sum += bias.get(ok);
                        }
                        if ((epilogue & CuDnn.CONV_RESIDUAL) != 0) {
                            sum += residual.get(o);
                        }
                        if ((epilogue & CuDnn.CONV_RELU) != 0) {
                            sum = Math.max(sum, 0f);
                        }
                        assertEquals(sum, output.get(o), tolerance * Math.max(1.0f, Math.abs(sum)));
                    }
                }
            }
        }
    }

    @Test
    public void testConv2dNHWCFused() throws TornadoExecutionPlanException {
        int all = CuDnn.CONV_BIAS | CuDnn.CONV_RESIDUAL | CuDnn.CONV_RELU;
        // every candidate timed, then only the first three
        checkConv2dNHWCFused(false, all, 0, 2, 16, 14, 14, 32, 3, 3, 1, 1);
        checkConv2dNHWCFused(false, CuDnn.CONV_BIAS | CuDnn.CONV_RELU, 3, 2, 64, 14, 14, 128, 1, 1, 0, 2);
        checkConv2dNHWCFused(false, CuDnn.CONV_BIAS, 3, 2, 32, 8, 8, 64, 1, 1, 0, 1);
        checkConv2dNHWCFused(false, CuDnn.CONV_RELU, 3, 1, 3, 32, 32, 64, 7, 7, 3, 2);
    }

    /**
     * FP32 accuracy for a sum of {@code terms} products of values in [-0.5, 0.5): FP32 rounding in any summation order
     * (or a Winograd/FFT algorithm in FP32) stays well inside it, TF32 inputs (10-bit mantissas) are off by about ten
     * times as much.
     */
    private static double fp32Tolerance(int terms) {
        return 1e-5 * Math.sqrt(terms);
    }

    /**
     * With {@link CuDnn#setStrictFp32} the FP32 convolutions (forward NCHW, NHWC and fused NHWC, backward data and
     * backward filter) agree with a double-precision reference to FP32 accuracy. Run as TF32 (cuDNN's default on
     * Ampere and later GPUs) they would be off by several times {@link #fp32Tolerance}.
     */
    @Test
    public void testConv2dStrictFp32() throws TornadoExecutionPlanException {
        String previous = System.getProperty("tornado.cudnn.fp32.math");
        CuDnn.setStrictFp32(true);
        try {
            final int n = 2, c = 256, h = 14, w = 14, k = 64, r = 3, s = 3, pad = 1, stride = 1;
            final int outH = h, outW = w, outSize = n * k * outH * outW;
            FloatArray input = randomArray(n * c * h * w);
            FloatArray filter = randomArray(k * c * r * s);
            FloatArray bias = randomArray(k);
            for (String layout : new String[] { "nchw", "nhwc", "fused" }) {
                boolean nhwc = !layout.equals("nchw");
                FloatArray output = new FloatArray(outSize);
                TaskGraph taskGraph = new TaskGraph("strict" + layout).transferToDevice(DataTransferMode.EVERY_EXECUTION, input, filter, bias);
                switch (layout) {
                    case "nchw" -> taskGraph.libraryTask("conv", CuDnn::cudnnConv2d, input, filter, output, n, c, h, w, k, r, s, pad, stride);
                    case "nhwc" -> taskGraph.libraryTask("conv", CuDnn::cudnnConv2dNHWC, input, filter, output, n, c, h, w, k, r, s, pad, stride);
                    default -> taskGraph.libraryTask("conv", CuDnn::cudnnConv2dNHWCFused, input, filter, bias, input, output, n, c, h, w, k, r, s, pad, stride, CuDnn.CONV_BIAS, 3);
                }
                taskGraph.transferToHost(DataTransferMode.EVERY_EXECUTION, output);
                try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                    plan.execute();
                }
                double maxError = 0;
                for (int in = 0; in < n; in++) {
                    for (int ok = 0; ok < k; ok++) {
                        for (int oy = 0; oy < outH; oy++) {
                            for (int ox = 0; ox < outW; ox++) {
                                double sum = layout.equals("fused") ? bias.get(ok) : 0;
                                for (int fr = 0; fr < r; fr++) {
                                    for (int fs = 0; fs < s; fs++) {
                                        int iy = oy * stride - pad + fr;
                                        int ix = ox * stride - pad + fs;
                                        if (iy < 0 || iy >= h || ix < 0 || ix >= w) {
                                            continue;
                                        }
                                        for (int ic = 0; ic < c; ic++) {
                                            // the same values, read in each layout's order
                                            float x = nhwc ? input.get(((in * h + iy) * w + ix) * c + ic) : input.get(((in * c + ic) * h + iy) * w + ix);
                                            float f = nhwc ? filter.get(((ok * r + fr) * s + fs) * c + ic) : filter.get(((ok * c + ic) * r + fr) * s + fs);
                                            sum += (double) x * f;
                                        }
                                    }
                                }
                                int o = nhwc ? ((in * outH + oy) * outW + ox) * k + ok : ((in * k + ok) * outH + oy) * outW + ox;
                                maxError = Math.max(maxError, Math.abs(sum - output.get(o)));
                            }
                        }
                    }
                }
                System.out.printf("[cudnn] strict FP32 %s: max error %.2e%n", layout, maxError);
                assertEquals(0.0, maxError, fp32Tolerance(c * r * s), layout + " convolution is not FP32-accurate");
            }

            // backward data and backward filter (NCHW), from a random output gradient
            FloatArray dOutput = randomArray(outSize);
            FloatArray dInput = new FloatArray(n * c * h * w);
            FloatArray dFilter = new FloatArray(k * c * r * s);
            TaskGraph backward = new TaskGraph("strictBackward").transferToDevice(DataTransferMode.EVERY_EXECUTION, input, filter, dOutput) //
                    .libraryTask("data", CuDnn::cudnnConv2dBackwardData, filter, dOutput, dInput, n, c, h, w, k, r, s, pad, stride) //
                    .libraryTask("filter", CuDnn::cudnnConv2dBackwardFilter, input, dOutput, dFilter, n, c, h, w, k, r, s, pad, stride) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, dInput, dFilter);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(backward.snapshot())) {
                plan.execute();
            }
            double[] dInputRef = new double[n * c * h * w];
            double[] dFilterRef = new double[k * c * r * s];
            for (int in = 0; in < n; in++) {
                for (int ok = 0; ok < k; ok++) {
                    for (int oy = 0; oy < outH; oy++) {
                        for (int ox = 0; ox < outW; ox++) {
                            double g = dOutput.get(((in * k + ok) * outH + oy) * outW + ox);
                            for (int fr = 0; fr < r; fr++) {
                                for (int fs = 0; fs < s; fs++) {
                                    int iy = oy * stride - pad + fr;
                                    int ix = ox * stride - pad + fs;
                                    if (iy < 0 || iy >= h || ix < 0 || ix >= w) {
                                        continue;
                                    }
                                    for (int ic = 0; ic < c; ic++) {
                                        int x = ((in * c + ic) * h + iy) * w + ix;
                                        int f = ((ok * c + ic) * r + fr) * s + fs;
                                        dInputRef[x] += filter.get(f) * g;
                                        dFilterRef[f] += input.get(x) * g;
                                    }
                                }
                            }
                        }
                    }
                }
            }
            double dataError = 0;
            for (int i = 0; i < dInputRef.length; i++) {
                dataError = Math.max(dataError, Math.abs(dInputRef[i] - dInput.get(i)));
            }
            double filterError = 0;
            for (int i = 0; i < dFilterRef.length; i++) {
                filterError = Math.max(filterError, Math.abs(dFilterRef[i] - dFilter.get(i)));
            }
            System.out.printf("[cudnn] strict FP32 backward data: max error %.2e, backward filter: max error %.2e%n", dataError, filterError);
            assertEquals(0.0, dataError, fp32Tolerance(k * r * s), "backward-data convolution is not FP32-accurate");
            assertEquals(0.0, filterError, fp32Tolerance(n * outH * outW), "backward-filter convolution is not FP32-accurate");
        } finally {
            if (previous == null) {
                System.clearProperty("tornado.cudnn.fp32.math");
            } else {
                System.setProperty("tornado.cudnn.fp32.math", previous);
            }
        }
    }

    @Test
    public void testConv2dNHWCFusedFP16() throws TornadoExecutionPlanException {
        int all = CuDnn.CONV_BIAS | CuDnn.CONV_RESIDUAL | CuDnn.CONV_RELU;
        checkConv2dNHWCFused(true, all, 0, 2, 16, 14, 14, 32, 3, 3, 1, 1);
        checkConv2dNHWCFused(true, CuDnn.CONV_BIAS | CuDnn.CONV_RELU, 3, 2, 64, 14, 14, 128, 1, 1, 0, 2);
        checkConv2dNHWCFused(true, CuDnn.CONV_BIAS | CuDnn.CONV_RESIDUAL, 3, 2, 32, 8, 8, 64, 1, 1, 0, 1);
        // the 7x7 stem of ResNet, three input channels
        checkConv2dNHWCFused(true, CuDnn.CONV_BIAS | CuDnn.CONV_RELU, 3, 1, 3, 32, 32, 64, 7, 7, 3, 2);
    }

    /**
     * cuDNN handles are pooled across execution plans: a closed plan destroys its streams while the
     * handle it used stays in the pool for the plans still open. The next plan's prepare
     * (fused-convolution plan finalisation, which runs on the handle's stream) must not use the
     * destroyed stream: that crashed the JVM in libcuda before the borrower's stream was bound at
     * every borrow. A plan that stays open keeps the pool alive while plans of new shapes are
     * created, run and closed one after the other; all of them share one handle.
     */
    @Test
    public void testAClosedPlanLeavesNoPooledHandleOnItsStream() throws TornadoExecutionPlanException {
        FloatArray x = randomArray(64);
        FloatArray y = new FloatArray(64);
        TaskGraph keeper = new TaskGraph("keeper").transferToDevice(DataTransferMode.EVERY_EXECUTION, x) //
                .libraryTask("relu", CuDnn::cudnnRelu, x, y, 64) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, y);
        final int before = cudnnHandles();
        try (TornadoExecutionPlan keep = new TornadoExecutionPlan(keeper.snapshot())) {
            keep.execute();
            for (int i = 0; i < 4; i++) {
                checkConv2dNHWCFused(false, CuDnn.CONV_BIAS | CuDnn.CONV_RELU, 3, 1, 16, 8 + 2 * i, 8 + 2 * i, 32, 3, 3, 1, 1);
            }
            keep.execute();
            for (int i = 0; i < 64; i++) {
                assertEquals(Math.max(0.0f, x.get(i)), y.get(i), 0.0f);
            }
            System.out.println("testAClosedPlanLeavesNoPooledHandleOnItsStream: context pools " + uk.ac.manchester.tornado.runtime.library.LibraryRegistry.contextPoolSizes());
            if (Boolean.parseBoolean(System.getProperty("tornado.lib.context.pool", "true"))) {
                // one handle served all five plans, so each new plan prepared on the handle a closed plan used last
                assertEquals(Math.max(before, 1), cudnnHandles());
            }
        }
    }

    private static int cudnnHandles() {
        return uk.ac.manchester.tornado.runtime.library.LibraryRegistry.contextPoolSizes().entrySet().stream().filter(e -> e.getKey().startsWith(CuDnn.LIBRARY_NAME + "@"))
                .mapToInt(java.util.Map.Entry::getValue).sum();
    }
}

