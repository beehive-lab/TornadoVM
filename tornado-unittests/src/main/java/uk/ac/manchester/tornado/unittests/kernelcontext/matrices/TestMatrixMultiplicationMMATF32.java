/*
 * Copyright (c) 2026 APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.unittests.kernelcontext.matrices;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.MMAShape;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * TF32 tensor-core GEMM ({@code mma.sync} m16n8k8) through KernelContext: one warp per 16x8 output tile.
 *
 * <ul>
 * <li>{@link #gemmLoadA}: A staged with 16-byte float cp.async and read with {@code mmaLoadATF32};
 * B staged k-major and passed by each lane through {@code mmaFragmentBTF32}.</li>
 * <li>{@link #gemmLoadB}: A read from global memory into {@code mmaFragmentATF32}; B staged
 * transposed (n-major) with 4-byte float cp.async and read with {@code mmaLoadBTF32}.</li>
 * </ul>
 *
 * <p>
 * How to run?
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.kernelcontext.matrices.TestMatrixMultiplicationMMATF32
 * </code>
 * </p>
 */
public class TestMatrixMultiplicationMMATF32 extends TornadoTestBase {

    private static final int WARP_SIZE = 32;
    /** Padded A row (floats): a multiple of four, so rows stay 16-byte aligned for ldmatrix. */
    private static final int A_STRIDE = 12;

    public static void gemmLoadA(KernelContext ctx, FloatArray a, FloatArray b, FloatArray c, int dimM, int dimN, int dimK) {
        int warp = ctx.groupIdx;
        int lane = ctx.localIdx;
        int tilesN = dimN / 8;
        int row0 = (warp / tilesN) * 16;
        int col0 = (warp % tilesN) * 8;
        float[] aTile = ctx.allocateFloatLocalArray(16 * A_STRIDE);
        float[] bTile = ctx.allocateFloatLocalArray(64);
        if (row0 < dimM) {
            float[] acc = ctx.mmaFragment(0.0f);
            for (int k0 = 0; k0 < dimK; k0 += 8) {
                int r = lane / 2;
                int q = lane % 2;
                ctx.asyncCopyToLocal16(aTile, r * A_STRIDE + q * 4, a, (row0 + r) * dimK + k0 + q * 4);
                if (lane < 16) {
                    ctx.asyncCopyToLocal16(bTile, r * 8 + q * 4, b, (k0 + r) * dimN + col0 + q * 4);
                }
                ctx.asyncCopyCommit();
                ctx.asyncCopyWaitGroup(0);
                ctx.localBarrier();
                float[] fa = ctx.mmaLoadATF32(aTile, A_STRIDE, 0);
                float[] fb = ctx.mmaFragmentBTF32(bTile[(lane % 4) * 8 + lane / 4], bTile[(lane % 4 + 4) * 8 + lane / 4]);
                acc = ctx.mmaTF32(fa, fb, acc, MMAShape.M16N8K8);
                ctx.localBarrier();
            }
            ctx.mmaStore(acc, c, row0, col0, dimN);
        }
    }

    /** As {@link #gemmLoadA}, rounding each staged value once in local memory and loading the fragments unrounded. */
    public static void gemmRoundOnce(KernelContext ctx, FloatArray a, FloatArray b, FloatArray c, int dimM, int dimN, int dimK) {
        int warp = ctx.groupIdx;
        int lane = ctx.localIdx;
        int tilesN = dimN / 8;
        int row0 = (warp / tilesN) * 16;
        int col0 = (warp % tilesN) * 8;
        float[] aTile = ctx.allocateFloatLocalArray(16 * A_STRIDE);
        float[] bTile = ctx.allocateFloatLocalArray(64);
        if (row0 < dimM) {
            float[] acc = ctx.mmaFragment(0.0f);
            for (int k0 = 0; k0 < dimK; k0 += 8) {
                int r = lane / 2;
                int q = lane % 2;
                ctx.asyncCopyToLocal16(aTile, r * A_STRIDE + q * 4, a, (row0 + r) * dimK + k0 + q * 4);
                if (lane < 16) {
                    ctx.asyncCopyToLocal16(bTile, r * 8 + q * 4, b, (k0 + r) * dimN + col0 + q * 4);
                }
                ctx.asyncCopyCommit();
                ctx.asyncCopyWaitGroup(0);
                ctx.roundLocalTF32(aTile, r * A_STRIDE + q * 4);
                if (lane < 16) {
                    ctx.roundLocalTF32(bTile, r * 8 + q * 4);
                }
                ctx.localBarrier();
                float[] fa = ctx.mmaLoadATF32Unrounded(aTile, A_STRIDE, 0);
                float[] fb = ctx.mmaFragmentBTF32Unrounded(bTile[(lane % 4) * 8 + lane / 4], bTile[(lane % 4 + 4) * 8 + lane / 4]);
                acc = ctx.mmaTF32(fa, fb, acc, MMAShape.M16N8K8);
                ctx.localBarrier();
            }
            ctx.mmaStore(acc, c, row0, col0, dimN);
        }
    }

    public static void gemmLoadB(KernelContext ctx, FloatArray a, FloatArray b, FloatArray c, int dimM, int dimN, int dimK) {
        int warp = ctx.groupIdx;
        int lane = ctx.localIdx;
        int tilesN = dimN / 8;
        int row0 = (warp / tilesN) * 16;
        int col0 = (warp % tilesN) * 8;
        int g = lane / 4;
        int t = lane % 4;
        float[] bTile = ctx.allocateFloatLocalArray(64);
        if (row0 < dimM) {
            float[] acc = ctx.mmaFragment(0.0f);
            for (int k0 = 0; k0 < dimK; k0 += 8) {
                for (int i = lane; i < 64; i += WARP_SIZE) {
                    int n = i / 8;
                    int k = i % 8;
                    ctx.asyncCopyToLocal(bTile, n * 8 + k, b, (k0 + k) * dimN + col0 + n);
                }
                ctx.asyncCopyCommit();
                ctx.asyncCopyWaitGroup(0);
                ctx.localBarrier();
                float[] fa = ctx.mmaFragmentATF32(a.get((row0 + g) * dimK + k0 + t), a.get((row0 + g + 8) * dimK + k0 + t), a.get((row0 + g) * dimK + k0 + t + 4),
                        a.get((row0 + g + 8) * dimK + k0 + t + 4));
                float[] fb = ctx.mmaLoadBTF32(bTile, 8, 0);
                acc = ctx.mmaTF32(fa, fb, acc, MMAShape.M16N8K8);
                ctx.localBarrier();
            }
            ctx.mmaStore(acc, c, row0, col0, dimN);
        }
    }

    /** Rounds to TF32 as cvt.rna.tf32.f32 does: to nearest, ties away from zero. */
    static float tf32(float x) {
        int bits = Float.floatToRawIntBits(x);
        if ((bits & 0x7f800000) == 0x7f800000) {
            return x;
        }
        return Float.intBitsToFloat((bits + 0x1000) & 0xffffe000);
    }

    private static FloatArray reference(FloatArray a, FloatArray b, int dimM, int dimN, int dimK) {
        FloatArray c = new FloatArray(dimM * dimN);
        for (int i = 0; i < dimM; i++) {
            for (int j = 0; j < dimN; j++) {
                double sum = 0;
                for (int k = 0; k < dimK; k++) {
                    sum += (double) tf32(a.get(i * dimK + k)) * tf32(b.get(k * dimN + j));
                }
                c.set(i * dimN + j, (float) sum);
            }
        }
        return c;
    }

    private static FloatArray random(int size, long seed) {
        Random r = new Random(seed);
        FloatArray x = new FloatArray(size);
        for (int i = 0; i < size; i++) {
            x.set(i, r.nextFloat() * 2 - 1);
        }
        return x;
    }

    private void assumeTF32Supported() {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);
    }

    private boolean roundOnce;

    private void run(boolean loadA, FloatArray a, FloatArray b, FloatArray expected, int dimM, int dimN, int dimK, float tolerance) throws TornadoExecutionPlanException {
        FloatArray c = new FloatArray(dimM * dimN);
        WorkerGrid1D worker = new WorkerGrid1D((dimM / 16) * (dimN / 8) * WARP_SIZE);
        worker.setLocalWork(WARP_SIZE, 1, 1);
        GridScheduler scheduler = new GridScheduler("tf32.gemm", worker);
        TaskGraph graph = new TaskGraph("tf32").transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b);
        if (roundOnce) {
            graph.task("gemm", TestMatrixMultiplicationMMATF32::gemmRoundOnce, new KernelContext(), a, b, c, dimM, dimN, dimK);
        } else if (loadA) {
            graph.task("gemm", TestMatrixMultiplicationMMATF32::gemmLoadA, new KernelContext(), a, b, c, dimM, dimN, dimK);
        } else {
            graph.task("gemm", TestMatrixMultiplicationMMATF32::gemmLoadB, new KernelContext(), a, b, c, dimM, dimN, dimK);
        }
        graph.transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(scheduler).execute();
        }
        for (int i = 0; i < dimM * dimN; i++) {
            assertEquals(expected.get(i), c.get(i), tolerance, String.format("C[%d][%d]", i / dimN, i % dimN));
        }
    }

    private void runRandom(boolean loadA, int dimM, int dimN, int dimK) throws TornadoExecutionPlanException {
        assumeTF32Supported();
        FloatArray a = random(dimM * dimK, 1);
        FloatArray b = random(dimK * dimN, 2);
        run(loadA, a, b, reference(a, b, dimM, dimN, dimK), dimM, dimN, dimK, 1e-4f * dimK);
    }

    @Test
    public void testLoadAMinimal() throws TornadoExecutionPlanException {
        runRandom(true, 16, 8, 8);
    }

    @Test
    public void testLoadAMultiTile() throws TornadoExecutionPlanException {
        runRandom(true, 64, 64, 128);
    }

    @Test
    public void testLoadADeepK() throws TornadoExecutionPlanException {
        runRandom(true, 32, 16, 512);
    }

    @Test
    public void testLoadBMinimal() throws TornadoExecutionPlanException {
        runRandom(false, 16, 8, 8);
    }

    @Test
    public void testLoadBMultiTile() throws TornadoExecutionPlanException {
        runRandom(false, 64, 64, 128);
    }

    /**
     * A is filled with {@code value} and B is {@code value} times the identity, so every element of A x B is
     * {@code tf32(value)^2}, exact in FP32.
     */
    private void runRounding(boolean loadA, float value) throws TornadoExecutionPlanException {
        assumeTF32Supported();
        int m = 16, n = 8, k = 8;
        FloatArray a = new FloatArray(m * k);
        FloatArray b = new FloatArray(k * n);
        a.init(value);
        for (int i = 0; i < k; i++) {
            b.set(i * n + i, value);
        }
        float rounded = tf32(value);
        FloatArray expected = new FloatArray(m * n);
        expected.init(rounded * rounded);
        run(loadA, a, b, expected, m, n, k, 0.0f);
    }

    /**
     * 1 + 2^-12 is below half a TF32 unit in the last place above 1 and rounds down to 1, so A x I gives
     * exactly 1 (FP32 arithmetic would give 1.000244). 1 + 3 * 2^-12 is above it and rounds up to 1 + 2^-10:
     * truncating to TF32, as the tensor cores do with unrounded operands, would give 1 instead.
     */
    private void runRounding(boolean loadA) throws TornadoExecutionPlanException {
        runRounding(loadA, 1.0f + 0x1.0p-12f);
        runRounding(loadA, 1.0f + 0x1.8p-11f);
    }

    @Test
    public void testRoundOnceInLocalMemory() throws TornadoExecutionPlanException {
        roundOnce = true;
        try {
            runRandom(true, 64, 64, 128);
            runRounding(true);
        } finally {
            roundOnce = false;
        }
    }

    @Test
    public void testOperandsRoundedToTF32LoadA() throws TornadoExecutionPlanException {
        runRounding(true);
    }

    @Test
    public void testOperandsRoundedToTF32LoadB() throws TornadoExecutionPlanException {
        runRounding(false);
    }
}
