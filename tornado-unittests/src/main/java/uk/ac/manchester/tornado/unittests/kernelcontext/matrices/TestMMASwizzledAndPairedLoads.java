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
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * {@code mmaLoadBPair} and {@code mmaLoadBPairSwizzled} with
 * {@code mmaPairLow}/{@code mmaPairHigh}, and the
 * XOR-swizzled A loads {@code mmaLoadASwizzled} and {@code mmaLoadATF32Swizzled}, and TF32 B pairs from a transposed
 * B tile with {@code mmaPairLowTF32}/{@code mmaPairHighTF32}, each in a one-warp
 * GEMM checked against the CPU.
 *
 * <p>
 * How to run?
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.kernelcontext.matrices.TestMMASwizzledAndPairedLoads
 * </code>
 * </p>
 */
public class TestMMASwizzledAndPairedLoads extends TornadoTestBase {

    private static final int WARP = 32;

    /** The 128-byte XOR swizzle the swizzled loads expect, on a byte offset from the tile start. */
    static int swizzle(int byteOffset) {
        return byteOffset ^ (((byteOffset >> 7) & 7) << 4);
    }

    /**
     * C (16x16) = A (16x32) x B (32x16), one warp. A is stored swizzled (rows of 64 bytes); B as two
     * k steps of two 16x8 sub-tiles (16 rows of 16 bytes each), read as one pair per k step.
     */
    public static void gemmSwizzledPair(KernelContext ctx, HalfFloatArray a, HalfFloatArray b, FloatArray c) {
        int lane = ctx.localIdx;
        int[] aTile = ctx.allocateIntLocalArray(16 * 32 / 2);
        int[] bTile = ctx.allocateIntLocalArray(32 * 16 / 2);
        if (lane < WARP) {
            for (int i = lane; i < 16 * 32 / 2; i += WARP) {
                int row = i / 16;
                int k = (i % 16) * 2;
                int lo = a.get(row * 32 + k).getHalfFloatValue() & 0xFFFF;
                int hi = a.get(row * 32 + k + 1).getHalfFloatValue() & 0xFFFF;
                aTile[swizzle((row * 32 + k) * 2) / 4] = lo | (hi << 16);
            }
            for (int i = lane; i < 32 * 16 / 2; i += WARP) {
                int step = i / 128;
                int sub = (i / 64) % 2;
                int k = step * 16 + (i % 64) / 4;
                int n = sub * 8 + (i % 4) * 2;
                int lo = b.get(k * 16 + n).getHalfFloatValue() & 0xFFFF;
                int hi = b.get(k * 16 + n + 1).getHalfFloatValue() & 0xFFFF;
                bTile[i] = lo | (hi << 16);
            }
        }
        ctx.localBarrier();
        if (lane < WARP) {
            float[] c0 = ctx.mmaFragment(0.0f);
            float[] c1 = ctx.mmaFragment(0.0f);
            for (int step = 0; step < 2; step++) {
                HalfFloat[] fa = ctx.mmaLoadASwizzled(aTile, 32, step * 32);
                HalfFloat[] pair = ctx.mmaLoadBPair(bTile, 256, step * 512);
                c0 = ctx.mma(fa, ctx.mmaPairLow(pair), c0, MMAShape.M16N8K16);
                c1 = ctx.mma(fa, ctx.mmaPairHigh(pair), c1, MMAShape.M16N8K16);
            }
            ctx.mmaStore(c0, c, 0, 0, 16);
            ctx.mmaStore(c1, c, 0, 8, 16);
        }
    }

    /**
     * C (16x64) = A (16x16) x B (16x64), one warp. B is a row-major local tile (rows of 128 bytes) whose
     * 16-byte chunks are XOR-permuted by the row, read as four pairs of fragments.
     */
    public static void gemmRowSwizzledB(KernelContext ctx, HalfFloatArray a, HalfFloatArray b, FloatArray c) {
        int lane = ctx.localIdx;
        int[] aTile = ctx.allocateIntLocalArray(16 * 16 / 2);
        int[] bTile = ctx.allocateIntLocalArray(16 * 64 / 2);
        if (lane < WARP) {
            for (int i = lane; i < 16 * 16 / 2; i += WARP) {
                int lo = a.get(2 * i).getHalfFloatValue() & 0xFFFF;
                int hi = a.get(2 * i + 1).getHalfFloatValue() & 0xFFFF;
                aTile[i] = lo | (hi << 16);
            }
            for (int i = lane; i < 16 * 64 / 2; i += WARP) {
                int k = i / 32;
                int lo = b.get(2 * i).getHalfFloatValue() & 0xFFFF;
                int hi = b.get(2 * i + 1).getHalfFloatValue() & 0xFFFF;
                int o = i * 4;
                bTile[(o ^ ((k & 7) << 4)) / 4] = lo | (hi << 16);
            }
        }
        ctx.localBarrier();
        if (lane < WARP) {
            HalfFloat[] fa = ctx.mmaLoadA(aTile, 16, 0);
            for (int j = 0; j < 4; j++) {
                HalfFloat[] pair = ctx.mmaLoadBPairSwizzled(bTile, 64, j * 32);
                float[] lo = ctx.mma(fa, ctx.mmaPairLow(pair), ctx.mmaFragment(0.0f), MMAShape.M16N8K16);
                float[] hi = ctx.mma(fa, ctx.mmaPairHigh(pair), ctx.mmaFragment(0.0f), MMAShape.M16N8K16);
                ctx.mmaStore(lo, c, 0, j * 16, 64);
                ctx.mmaStore(hi, c, 0, j * 16 + 8, 64);
            }
        }
    }

    /** C (16x8) = A (16x16) x B (16x8) in TF32, one warp; A stored swizzled (rows of 64 bytes). */
    public static void gemmTF32Swizzled(KernelContext ctx, FloatArray a, FloatArray b, FloatArray c) {
        int lane = ctx.localIdx;
        float[] aTile = ctx.allocateFloatLocalArray(16 * 16);
        if (lane < WARP) {
            for (int i = lane; i < 16 * 16; i += WARP) {
                aTile[swizzle(i * 4) / 4] = a.get(i);
            }
        }
        ctx.localBarrier();
        if (lane < WARP) {
            float[] acc = ctx.mmaFragment(0.0f);
            int g = lane / 4;
            int t = lane % 4;
            for (int step = 0; step < 2; step++) {
                float[] fa = ctx.mmaLoadATF32Swizzled(aTile, 16, step * 32);
                float[] fb = ctx.mmaFragmentBTF32(b.get((step * 8 + t) * 8 + g), b.get((step * 8 + t + 4) * 8 + g));
                acc = ctx.mmaTF32(fa, fb, acc, MMAShape.M16N8K8);
            }
            ctx.mmaStore(acc, c, 0, 0, 8);
        }
    }

    /** As {@link #gemmTF32Swizzled}, rounding the staged A tile once in place and loading it with {@code mmaLoadATF32SwizzledUnrounded}. */
    public static void gemmTF32SwizzledRoundOnce(KernelContext ctx, FloatArray a, FloatArray b, FloatArray c) {
        int lane = ctx.localIdx;
        float[] aTile = ctx.allocateFloatLocalArray(16 * 16);
        if (lane < WARP) {
            for (int i = lane; i < 16 * 16; i += WARP) {
                aTile[swizzle(i * 4) / 4] = a.get(i);
            }
        }
        ctx.localBarrier();
        if (lane < WARP) {
            // The swizzle moves whole 16-byte chunks, so each chunk of four floats is still contiguous.
            for (int chunk = lane; chunk < 16 * 16 / 4; chunk += WARP) {
                ctx.roundLocalTF32(aTile, chunk * 4);
            }
        }
        ctx.localBarrier();
        if (lane < WARP) {
            float[] acc = ctx.mmaFragment(0.0f);
            int g = lane / 4;
            int t = lane % 4;
            for (int step = 0; step < 2; step++) {
                float[] fa = ctx.mmaLoadATF32SwizzledUnrounded(aTile, 16, step * 32);
                float[] fb = ctx.mmaFragmentBTF32(b.get((step * 8 + t) * 8 + g), b.get((step * 8 + t + 4) * 8 + g));
                acc = ctx.mmaTF32(fa, fb, acc, MMAShape.M16N8K8);
            }
            ctx.mmaStore(acc, c, 0, 0, 8);
        }
    }

    /**
     * C (16x16) = A (16x8) x B^T in TF32, one warp, with B stored transposed (16 n by 8 k). The B tile swaps
     * bit 3 of the row with bit 0 of the 16-byte chunk, so one mmaLoadATF32 yields the B fragments of both n tiles.
     */
    public static void gemmTF32TransposedPair(KernelContext ctx, FloatArray a, FloatArray b, FloatArray c) {
        int lane = ctx.localIdx;
        float[] aTile = ctx.allocateFloatLocalArray(16 * 8);
        float[] bTile = ctx.allocateFloatLocalArray(16 * 8);
        if (lane < WARP) {
            for (int i = lane; i < 16 * 8; i += WARP) {
                aTile[i] = a.get(i);
                int n = i / 8;
                int chunk = (i % 8) / 4;
                int row = (n & ~8) | ((chunk & 1) << 3);
                int col = (chunk & ~1) | ((n >> 3) & 1);
                bTile[row * 8 + col * 4 + i % 4] = b.get(i);
            }
        }
        ctx.localBarrier();
        if (lane < WARP) {
            float[] fa = ctx.mmaLoadATF32(aTile, 8, 0);
            float[] pair = ctx.mmaLoadATF32(bTile, 8, 0);
            float[] c0 = ctx.mmaTF32(fa, ctx.mmaPairLowTF32(pair), ctx.mmaFragment(0.0f), MMAShape.M16N8K8);
            float[] c1 = ctx.mmaTF32(fa, ctx.mmaPairHighTF32(pair), ctx.mmaFragment(0.0f), MMAShape.M16N8K8);
            ctx.mmaStore(c0, c, 0, 0, 16);
            ctx.mmaStore(c1, c, 0, 8, 16);
        }
    }

    private void assumeCuda() {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);
    }

    private static GridScheduler oneGroup(String name, int threads) {
        WorkerGrid1D worker = new WorkerGrid1D(threads);
        worker.setLocalWork(threads, 1, 1);
        return new GridScheduler(name, worker);
    }

    @Test
    public void testSwizzledAAndPairedB() throws TornadoExecutionPlanException {
        assumeCuda();
        Random r = new Random(3);
        HalfFloatArray a = new HalfFloatArray(16 * 32);
        HalfFloatArray b = new HalfFloatArray(32 * 16);
        for (int i = 0; i < a.getSize(); i++) {
            a.set(i, new HalfFloat(r.nextFloat() * 2 - 1));
        }
        for (int i = 0; i < b.getSize(); i++) {
            b.set(i, new HalfFloat(r.nextFloat() * 2 - 1));
        }
        FloatArray c = new FloatArray(16 * 16);
        TaskGraph graph = new TaskGraph("sp").transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b)
                .task("t", TestMMASwizzledAndPairedLoads::gemmSwizzledPair, new KernelContext(), a, b, c)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(oneGroup("sp.t", WARP)).execute();
        }
        for (int i = 0; i < 16; i++) {
            for (int j = 0; j < 16; j++) {
                float sum = 0;
                for (int k = 0; k < 32; k++) {
                    sum += a.get(i * 32 + k).getFloat32() * b.get(k * 16 + j).getFloat32();
                }
                assertEquals(sum, c.get(i * 16 + j), 1e-3f, "C[" + i + "][" + j + "]");
            }
        }
    }

    @Test
    public void testRowSwizzledBPairs() throws TornadoExecutionPlanException {
        assumeCuda();
        Random r = new Random(11);
        HalfFloatArray a = new HalfFloatArray(16 * 16);
        HalfFloatArray b = new HalfFloatArray(16 * 64);
        for (int i = 0; i < a.getSize(); i++) {
            a.set(i, new HalfFloat(r.nextFloat() * 2 - 1));
        }
        for (int i = 0; i < b.getSize(); i++) {
            b.set(i, new HalfFloat(r.nextFloat() * 2 - 1));
        }
        FloatArray c = new FloatArray(16 * 64);
        TaskGraph graph = new TaskGraph("rb").transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b)
                .task("t", TestMMASwizzledAndPairedLoads::gemmRowSwizzledB, new KernelContext(), a, b, c)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(oneGroup("rb.t", WARP)).execute();
        }
        for (int i = 0; i < 16; i++) {
            for (int j = 0; j < 64; j++) {
                float sum = 0;
                for (int k = 0; k < 16; k++) {
                    sum += a.get(i * 16 + k).getFloat32() * b.get(k * 64 + j).getFloat32();
                }
                assertEquals(sum, c.get(i * 64 + j), 1e-3f, "C[" + i + "][" + j + "]");
            }
        }
    }

    @Test
    public void testTF32SwizzledA() throws TornadoExecutionPlanException {
        runTF32Swizzled(false);
    }

    @Test
    public void testTF32SwizzledAUnrounded() throws TornadoExecutionPlanException {
        runTF32Swizzled(true);
    }

    private void runTF32Swizzled(boolean roundOnce) throws TornadoExecutionPlanException {
        assumeCuda();
        Random r = new Random(5);
        FloatArray a = new FloatArray(16 * 16);
        FloatArray b = new FloatArray(16 * 8);
        for (int i = 0; i < a.getSize(); i++) {
            a.set(i, r.nextFloat() * 2 - 1);
        }
        for (int i = 0; i < b.getSize(); i++) {
            b.set(i, r.nextFloat() * 2 - 1);
        }
        FloatArray c = new FloatArray(16 * 8);
        TaskGraph graph = new TaskGraph("ts").transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b);
        if (roundOnce) {
            graph.task("t", TestMMASwizzledAndPairedLoads::gemmTF32SwizzledRoundOnce, new KernelContext(), a, b, c);
        } else {
            graph.task("t", TestMMASwizzledAndPairedLoads::gemmTF32Swizzled, new KernelContext(), a, b, c);
        }
        graph.transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(oneGroup("ts.t", WARP)).execute();
        }
        for (int i = 0; i < 16; i++) {
            for (int j = 0; j < 8; j++) {
                double sum = 0;
                for (int k = 0; k < 16; k++) {
                    sum += (double) TestMatrixMultiplicationMMATF32.tf32(a.get(i * 16 + k)) * TestMatrixMultiplicationMMATF32.tf32(b.get(k * 8 + j));
                }
                assertEquals((float) sum, c.get(i * 8 + j), 1e-4f, "C[" + i + "][" + j + "]");
            }
        }
    }

    @Test
    public void testTF32TransposedBPairs() throws TornadoExecutionPlanException {
        assumeCuda();
        Random r = new Random(6);
        FloatArray a = new FloatArray(16 * 8);
        FloatArray b = new FloatArray(16 * 8);
        for (int i = 0; i < a.getSize(); i++) {
            a.set(i, r.nextFloat() * 2 - 1);
            b.set(i, r.nextFloat() * 2 - 1);
        }
        FloatArray c = new FloatArray(16 * 16);
        TaskGraph graph = new TaskGraph("tt").transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b)
                .task("t", TestMMASwizzledAndPairedLoads::gemmTF32TransposedPair, new KernelContext(), a, b, c)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(oneGroup("tt.t", WARP)).execute();
        }
        for (int i = 0; i < 16; i++) {
            for (int j = 0; j < 16; j++) {
                double sum = 0;
                for (int k = 0; k < 8; k++) {
                    sum += (double) TestMatrixMultiplicationMMATF32.tf32(a.get(i * 8 + k)) * TestMatrixMultiplicationMMATF32.tf32(b.get(j * 8 + k));
                }
                assertEquals((float) sum, c.get(i * 16 + j), 1e-4f, "C[" + i + "][" + j + "]");
            }
        }
    }
}
