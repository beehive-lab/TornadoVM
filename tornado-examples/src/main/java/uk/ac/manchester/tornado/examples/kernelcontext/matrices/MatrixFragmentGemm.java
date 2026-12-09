/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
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
 */
package uk.ac.manchester.tornado.examples.kernelcontext.matrices;

import java.util.Arrays;
import java.util.Random;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.matrix.MatrixFragmentA;
import uk.ac.manchester.tornado.api.types.matrix.MatrixFragmentAcc;
import uk.ac.manchester.tornado.api.types.matrix.MatrixFragmentB;
import uk.ac.manchester.tornado.api.types.matrix.MatrixFragmentCaps;
import uk.ac.manchester.tornado.cublas.CuBlas;

/**
 * FP16 GEMM {@code C = A * B^T} (A m x k, B n x k, both row-major; FP32 C) with matrix fragments, timed against the
 * vendor BLAS (cuBLAS, or hipBLAS on AMD) through TornadoVM's library tasks. Each fragment group computes a 32 x 32
 * block of C (four accumulators), reading its operands straight from device memory ("direct"; four groups share a
 * work-group), and with operands staged in local memory ("staged": a work-group of 8 groups per 128 x 128 block).
 * Run once as is and once with {@code -Dtornado.fragment.portable=true} to compare the device's native
 * fragments with the portable lowering.
 *
 * <p>How to run:
 *
 * <code>
 * tornado [--jvm="-Ddevice=1:0"] -m tornado.examples/uk.ac.manchester.tornado.examples.kernelcontext.matrices.MatrixFragmentGemm [m n k runs]
 * </code>
 */
public class MatrixFragmentGemm {

    private static final int T = 16;
    private static final int BLOCK = 32;
    private static final int GROUPS_PER_WORKGROUP = 4;

    public static void gemm(KernelContext ctx, HalfFloatArray a, HalfFloatArray b, FloatArray c, int m, int n, int k) {
        int groups = ctx.localGroupSizeX / ctx.fragmentGroupSize();
        int block = ctx.groupIdx * groups + ctx.fragmentGroupId();
        int blocksPerRow = n / BLOCK;
        int row0 = (block / blocksPerRow) * BLOCK;
        int col0 = (block % blocksPerRow) * BLOCK;
        if (row0 < m) {
            MatrixFragmentAcc c00 = ctx.fragmentZero();
            MatrixFragmentAcc c01 = ctx.fragmentZero();
            MatrixFragmentAcc c10 = ctx.fragmentZero();
            MatrixFragmentAcc c11 = ctx.fragmentZero();
            for (int k0 = 0; k0 < k; k0 += T) {
                MatrixFragmentA a0 = ctx.fragmentLoadA(a, row0, k0, k);
                MatrixFragmentA a1 = ctx.fragmentLoadA(a, row0 + T, k0, k);
                MatrixFragmentB b0 = ctx.fragmentLoadBKMajor(b, col0, k0, k);
                MatrixFragmentB b1 = ctx.fragmentLoadBKMajor(b, col0 + T, k0, k);
                c00 = ctx.fragmentMultiplyAccumulate(a0, b0, c00);
                c01 = ctx.fragmentMultiplyAccumulate(a0, b1, c01);
                c10 = ctx.fragmentMultiplyAccumulate(a1, b0, c10);
                c11 = ctx.fragmentMultiplyAccumulate(a1, b1, c11);
            }
            ctx.fragmentStore(c00, c, row0, col0, n);
            ctx.fragmentStore(c01, c, row0, col0 + T, n);
            ctx.fragmentStore(c10, c, row0 + T, col0, n);
            ctx.fragmentStore(c11, c, row0 + T, col0 + T, n);
        }
    }

    /** The staged kernel's block of C per work-group, the K step staged in local memory, and the padded row. */
    private static final int SB = 128;
    private static final int SK = 32;
    private static final int SLD = SK + 8;

    /**
     * Staged: each work-group (8 fragment groups) computes a 128 x 128 block of C. Per 32-wide K step it copies
     * the block's 128 x 32 tiles of A and B into local memory (coalesced, rows padded to 40 halves), then each
     * fragment group computes a 64 x 32 sub-block (4 x 2 accumulators) from local memory.
     */
    public static void gemmStaged(KernelContext ctx, HalfFloatArray a, HalfFloatArray b, FloatArray c, int m, int n, int k) {
        HalfFloat[] ta = ctx.allocateHalfFloatLocalArray(SB * SLD);
        HalfFloat[] tb = ctx.allocateHalfFloatLocalArray(SB * SLD);
        int blocksPerRow = n / SB;
        int bRow = (ctx.groupIdx / blocksPerRow) * SB;
        int bCol = (ctx.groupIdx % blocksPerRow) * SB;
        if (bRow < m && bCol < n) {
            int g = ctx.fragmentGroupId();
            int gr = (g / 4) * 64;
            int gc = (g % 4) * 32;
            MatrixFragmentAcc c00 = ctx.fragmentZero();
            MatrixFragmentAcc c01 = ctx.fragmentZero();
            MatrixFragmentAcc c10 = ctx.fragmentZero();
            MatrixFragmentAcc c11 = ctx.fragmentZero();
            MatrixFragmentAcc c20 = ctx.fragmentZero();
            MatrixFragmentAcc c21 = ctx.fragmentZero();
            MatrixFragmentAcc c30 = ctx.fragmentZero();
            MatrixFragmentAcc c31 = ctx.fragmentZero();
            for (int k0 = 0; k0 < k; k0 += SK) {
                for (int e = ctx.localIdx; e < SB * SK; e += ctx.localGroupSizeX) {
                    int r = e / SK;
                    int kk = e % SK;
                    ta[r * SLD + kk] = a.get((bRow + r) * k + k0 + kk);
                    tb[r * SLD + kk] = b.get((bCol + r) * k + k0 + kk);
                }
                ctx.localBarrier();
                for (int kk = 0; kk < SK; kk += T) {
                    MatrixFragmentA a0 = ctx.fragmentLoadA(ta, gr, kk, SLD);
                    MatrixFragmentA a1 = ctx.fragmentLoadA(ta, gr + T, kk, SLD);
                    MatrixFragmentA a2 = ctx.fragmentLoadA(ta, gr + 2 * T, kk, SLD);
                    MatrixFragmentA a3 = ctx.fragmentLoadA(ta, gr + 3 * T, kk, SLD);
                    MatrixFragmentB b0 = ctx.fragmentLoadBKMajor(tb, gc, kk, SLD);
                    MatrixFragmentB b1 = ctx.fragmentLoadBKMajor(tb, gc + T, kk, SLD);
                    c00 = ctx.fragmentMultiplyAccumulate(a0, b0, c00);
                    c01 = ctx.fragmentMultiplyAccumulate(a0, b1, c01);
                    c10 = ctx.fragmentMultiplyAccumulate(a1, b0, c10);
                    c11 = ctx.fragmentMultiplyAccumulate(a1, b1, c11);
                    c20 = ctx.fragmentMultiplyAccumulate(a2, b0, c20);
                    c21 = ctx.fragmentMultiplyAccumulate(a2, b1, c21);
                    c30 = ctx.fragmentMultiplyAccumulate(a3, b0, c30);
                    c31 = ctx.fragmentMultiplyAccumulate(a3, b1, c31);
                }
                ctx.localBarrier();
            }
            int r0 = bRow + gr;
            int col = bCol + gc;
            ctx.fragmentStore(c00, c, r0, col, n);
            ctx.fragmentStore(c01, c, r0, col + T, n);
            ctx.fragmentStore(c10, c, r0 + T, col, n);
            ctx.fragmentStore(c11, c, r0 + T, col + T, n);
            ctx.fragmentStore(c20, c, r0 + 2 * T, col, n);
            ctx.fragmentStore(c21, c, r0 + 2 * T, col + T, n);
            ctx.fragmentStore(c30, c, r0 + 3 * T, col, n);
            ctx.fragmentStore(c31, c, r0 + 3 * T, col + T, n);
        }
    }

    /** Ints per padded local row of the v2 kernel (40 halves). */
    private static final int SLDW = SLD / 2;

    /**
     * Staged v2: as {@link #gemmStaged}, with FP16 pairs packed in ints (4-byte copies into local memory) and
     * double buffering: while the fragment groups compute on one local buffer, each thread holds the next K tile
     * in registers and writes it to the other buffer, so each K step has one barrier. The first 256 threads
     * copy (8 words of each matrix each). Rows of A and B are {@code ldw} ints apart ({@code ldw >= k / 2}): a
     * padded row keeps a power-of-two K (8192 halves, 16 KB rows) from sending every row of a tile to the same
     * memory channel.
     */
    public static void gemmStaged2(KernelContext ctx, IntArray a, IntArray b, FloatArray c, int m, int n, int k, int ldw, int swizzle) {
        int[] ta = ctx.allocateIntLocalArray(2 * SB * SLDW);
        int[] tb = ctx.allocateIntLocalArray(2 * SB * SLDW);
        int blocksPerRow = n / SB;
        int id = ctx.groupIdx;
        int bRow = (id / blocksPerRow) * SB;
        int bCol = (id % blocksPerRow) * SB;
        if (swizzle > 1) {
            // work-groups in turn cover a band of `swizzle` block rows column by column, so the ones running
            // together share their A and B tiles in the cache
            int band = swizzle * blocksPerRow;
            int first = (id / band) * swizzle;
            int rows = Math.min(swizzle, m / SB - first);
            int inBand = id % band;
            bRow = (first + inBand % rows) * SB;
            bCol = (inBand / rows) * SB;
        }
        if (bRow < m && bCol < n) {
            int g = ctx.fragmentGroupId();
            int gr = (g / 4) * 64;
            int gc = (g % 4) * 32;
            int words = ldw;
            int lid = ctx.localIdx;
            boolean copier = lid < 256;
            int cr = lid >> 4;
            int cw = lid & 15;
            int[] ra = new int[8];
            int[] rb = new int[8];
            if (copier) {
                for (int i = 0; i < 8; i++) {
                    int r = cr + 16 * i;
                    ta[r * SLDW + cw] = a.get((bRow + r) * words + cw);
                    tb[r * SLDW + cw] = b.get((bCol + r) * words + cw);
                }
            }
            ctx.localBarrier();
            MatrixFragmentAcc c00 = ctx.fragmentZero();
            MatrixFragmentAcc c01 = ctx.fragmentZero();
            MatrixFragmentAcc c10 = ctx.fragmentZero();
            MatrixFragmentAcc c11 = ctx.fragmentZero();
            MatrixFragmentAcc c20 = ctx.fragmentZero();
            MatrixFragmentAcc c21 = ctx.fragmentZero();
            MatrixFragmentAcc c30 = ctx.fragmentZero();
            MatrixFragmentAcc c31 = ctx.fragmentZero();
            int cur = 0;
            for (int k0 = 0; k0 < k; k0 += SK) {
                boolean more = k0 + SK < k;
                if (more && copier) {
                    int w0 = (k0 + SK) / 2 + cw;
                    for (int i = 0; i < 8; i++) {
                        int r = cr + 16 * i;
                        ra[i] = a.get((bRow + r) * words + w0);
                        rb[i] = b.get((bCol + r) * words + w0);
                    }
                }
                int base = cur * SB;
                for (int kk = 0; kk < SK; kk += T) {
                    MatrixFragmentA a0 = ctx.fragmentLoadA(ta, base + gr, kk, SLD);
                    MatrixFragmentA a1 = ctx.fragmentLoadA(ta, base + gr + T, kk, SLD);
                    MatrixFragmentA a2 = ctx.fragmentLoadA(ta, base + gr + 2 * T, kk, SLD);
                    MatrixFragmentA a3 = ctx.fragmentLoadA(ta, base + gr + 3 * T, kk, SLD);
                    MatrixFragmentB b0 = ctx.fragmentLoadBKMajor(tb, base + gc, kk, SLD);
                    MatrixFragmentB b1 = ctx.fragmentLoadBKMajor(tb, base + gc + T, kk, SLD);
                    c00 = ctx.fragmentMultiplyAccumulate(a0, b0, c00);
                    c01 = ctx.fragmentMultiplyAccumulate(a0, b1, c01);
                    c10 = ctx.fragmentMultiplyAccumulate(a1, b0, c10);
                    c11 = ctx.fragmentMultiplyAccumulate(a1, b1, c11);
                    c20 = ctx.fragmentMultiplyAccumulate(a2, b0, c20);
                    c21 = ctx.fragmentMultiplyAccumulate(a2, b1, c21);
                    c30 = ctx.fragmentMultiplyAccumulate(a3, b0, c30);
                    c31 = ctx.fragmentMultiplyAccumulate(a3, b1, c31);
                }
                if (more && copier) {
                    int nb = (1 - cur) * SB;
                    for (int i = 0; i < 8; i++) {
                        int r = nb + cr + 16 * i;
                        ta[r * SLDW + cw] = ra[i];
                        tb[r * SLDW + cw] = rb[i];
                    }
                }
                ctx.localBarrier();
                cur = 1 - cur;
            }
            int r0 = bRow + gr;
            int col = bCol + gc;
            ctx.fragmentStore(c00, c, r0, col, n);
            ctx.fragmentStore(c01, c, r0, col + T, n);
            ctx.fragmentStore(c10, c, r0 + T, col, n);
            ctx.fragmentStore(c11, c, r0 + T, col + T, n);
            ctx.fragmentStore(c20, c, r0 + 2 * T, col, n);
            ctx.fragmentStore(c21, c, r0 + 2 * T, col + T, n);
            ctx.fragmentStore(c30, c, r0 + 3 * T, col, n);
            ctx.fragmentStore(c31, c, r0 + 3 * T, col + T, n);
        }
    }

    /** v3: block of C per work-group (rows x columns), K step, padded local row in halves and ints. */
    private static final int V3_ROWS = 128;
    private static final int V3_COLS = 256;
    private static final int V3_K = 16;
    private static final int V3_LD = V3_K + 8;
    private static final int V3_LDW = V3_LD / 2;

    /**
     * Staged v3: each fragment group computes a 64 x 64 sub-block (16 accumulators; each staged A or B fragment
     * feeds four multiplies), 8 groups per work-group cover 128 x 256 of C. K steps of 16, double-buffered as in
     * {@link #gemmStaged2} (36 KB of local memory). The first 256 threads copy: 4 words of A and 8 of B each.
     */
    public static void gemmStaged3(KernelContext ctx, IntArray a, IntArray b, FloatArray c, int m, int n, int k) {
        int[] ta = ctx.allocateIntLocalArray(2 * V3_ROWS * V3_LDW);
        int[] tb = ctx.allocateIntLocalArray(2 * V3_COLS * V3_LDW);
        int blocksPerRow = n / V3_COLS;
        int bRow = (ctx.groupIdx / blocksPerRow) * V3_ROWS;
        int bCol = (ctx.groupIdx % blocksPerRow) * V3_COLS;
        if (bRow < m && bCol < n) {
            int g = ctx.fragmentGroupId();
            int gr = (g / 4) * 64;
            int gc = (g % 4) * 64;
            int words = k / 2;
            int lid = ctx.localIdx;
            boolean copier = lid < 256;
            int cr = lid >> 3;
            int cw = lid & 7;
            int[] ra = new int[4];
            int[] rb = new int[8];
            if (copier) {
                for (int i = 0; i < 4; i++) {
                    int r = cr + 32 * i;
                    ta[r * V3_LDW + cw] = a.get((bRow + r) * words + cw);
                }
                for (int i = 0; i < 8; i++) {
                    int r = cr + 32 * i;
                    tb[r * V3_LDW + cw] = b.get((bCol + r) * words + cw);
                }
            }
            ctx.localBarrier();
            MatrixFragmentAcc c00 = ctx.fragmentZero();
            MatrixFragmentAcc c01 = ctx.fragmentZero();
            MatrixFragmentAcc c02 = ctx.fragmentZero();
            MatrixFragmentAcc c03 = ctx.fragmentZero();
            MatrixFragmentAcc c10 = ctx.fragmentZero();
            MatrixFragmentAcc c11 = ctx.fragmentZero();
            MatrixFragmentAcc c12 = ctx.fragmentZero();
            MatrixFragmentAcc c13 = ctx.fragmentZero();
            MatrixFragmentAcc c20 = ctx.fragmentZero();
            MatrixFragmentAcc c21 = ctx.fragmentZero();
            MatrixFragmentAcc c22 = ctx.fragmentZero();
            MatrixFragmentAcc c23 = ctx.fragmentZero();
            MatrixFragmentAcc c30 = ctx.fragmentZero();
            MatrixFragmentAcc c31 = ctx.fragmentZero();
            MatrixFragmentAcc c32 = ctx.fragmentZero();
            MatrixFragmentAcc c33 = ctx.fragmentZero();
            int cur = 0;
            for (int k0 = 0; k0 < k; k0 += V3_K) {
                boolean more = k0 + V3_K < k;
                if (more && copier) {
                    int w0 = (k0 + V3_K) / 2 + cw;
                    for (int i = 0; i < 4; i++) {
                        ra[i] = a.get((bRow + cr + 32 * i) * words + w0);
                    }
                    for (int i = 0; i < 8; i++) {
                        rb[i] = b.get((bCol + cr + 32 * i) * words + w0);
                    }
                }
                int base = cur * V3_ROWS;
                int base2 = cur * V3_COLS;
                MatrixFragmentA a0 = ctx.fragmentLoadA(ta, base + gr + 0 * T, 0, V3_LD);
                MatrixFragmentA a1 = ctx.fragmentLoadA(ta, base + gr + 1 * T, 0, V3_LD);
                MatrixFragmentA a2 = ctx.fragmentLoadA(ta, base + gr + 2 * T, 0, V3_LD);
                MatrixFragmentA a3 = ctx.fragmentLoadA(ta, base + gr + 3 * T, 0, V3_LD);
                MatrixFragmentB b0 = ctx.fragmentLoadBKMajor(tb, base2 + gc + 0 * T, 0, V3_LD);
                MatrixFragmentB b1 = ctx.fragmentLoadBKMajor(tb, base2 + gc + 1 * T, 0, V3_LD);
                MatrixFragmentB b2 = ctx.fragmentLoadBKMajor(tb, base2 + gc + 2 * T, 0, V3_LD);
                MatrixFragmentB b3 = ctx.fragmentLoadBKMajor(tb, base2 + gc + 3 * T, 0, V3_LD);
                c00 = ctx.fragmentMultiplyAccumulate(a0, b0, c00);
                c01 = ctx.fragmentMultiplyAccumulate(a0, b1, c01);
                c02 = ctx.fragmentMultiplyAccumulate(a0, b2, c02);
                c03 = ctx.fragmentMultiplyAccumulate(a0, b3, c03);
                c10 = ctx.fragmentMultiplyAccumulate(a1, b0, c10);
                c11 = ctx.fragmentMultiplyAccumulate(a1, b1, c11);
                c12 = ctx.fragmentMultiplyAccumulate(a1, b2, c12);
                c13 = ctx.fragmentMultiplyAccumulate(a1, b3, c13);
                c20 = ctx.fragmentMultiplyAccumulate(a2, b0, c20);
                c21 = ctx.fragmentMultiplyAccumulate(a2, b1, c21);
                c22 = ctx.fragmentMultiplyAccumulate(a2, b2, c22);
                c23 = ctx.fragmentMultiplyAccumulate(a2, b3, c23);
                c30 = ctx.fragmentMultiplyAccumulate(a3, b0, c30);
                c31 = ctx.fragmentMultiplyAccumulate(a3, b1, c31);
                c32 = ctx.fragmentMultiplyAccumulate(a3, b2, c32);
                c33 = ctx.fragmentMultiplyAccumulate(a3, b3, c33);
                if (more && copier) {
                    for (int i = 0; i < 4; i++) {
                        ta[((1 - cur) * V3_ROWS + cr + 32 * i) * V3_LDW + cw] = ra[i];
                    }
                    for (int i = 0; i < 8; i++) {
                        tb[((1 - cur) * V3_COLS + cr + 32 * i) * V3_LDW + cw] = rb[i];
                    }
                }
                ctx.localBarrier();
                cur = 1 - cur;
            }
            int r0 = bRow + gr;
            int col = bCol + gc;
            ctx.fragmentStore(c00, c, r0 + 0 * T, col + 0 * T, n);
            ctx.fragmentStore(c01, c, r0 + 0 * T, col + 1 * T, n);
            ctx.fragmentStore(c02, c, r0 + 0 * T, col + 2 * T, n);
            ctx.fragmentStore(c03, c, r0 + 0 * T, col + 3 * T, n);
            ctx.fragmentStore(c10, c, r0 + 1 * T, col + 0 * T, n);
            ctx.fragmentStore(c11, c, r0 + 1 * T, col + 1 * T, n);
            ctx.fragmentStore(c12, c, r0 + 1 * T, col + 2 * T, n);
            ctx.fragmentStore(c13, c, r0 + 1 * T, col + 3 * T, n);
            ctx.fragmentStore(c20, c, r0 + 2 * T, col + 0 * T, n);
            ctx.fragmentStore(c21, c, r0 + 2 * T, col + 1 * T, n);
            ctx.fragmentStore(c22, c, r0 + 2 * T, col + 2 * T, n);
            ctx.fragmentStore(c23, c, r0 + 2 * T, col + 3 * T, n);
            ctx.fragmentStore(c30, c, r0 + 3 * T, col + 0 * T, n);
            ctx.fragmentStore(c31, c, r0 + 3 * T, col + 1 * T, n);
            ctx.fragmentStore(c32, c, r0 + 3 * T, col + 2 * T, n);
            ctx.fragmentStore(c33, c, r0 + 3 * T, col + 3 * T, n);
        }
    }

    /** FP16 values packed in pairs, low half first, as ints. */
    private static IntArray packed(HalfFloatArray x) {
        IntArray p = new IntArray(x.getSize() / 2);
        for (int i = 0; i < p.getSize(); i++) {
            p.set(i, (x.get(2 * i).getHalfFloatValue() & 0xFFFF) | (x.get(2 * i + 1).getHalfFloatValue() << 16));
        }
        return p;
    }

    /** {@code rows} rows of {@code k} FP16 values packed in pairs, each row {@code ldw} ints long (the rest zero). */
    private static IntArray packed(HalfFloatArray x, int rows, int k, int ldw) {
        IntArray p = new IntArray(rows * ldw);
        for (int r = 0; r < rows; r++) {
            for (int w = 0; w < k / 2; w++) {
                int i = r * k + 2 * w;
                p.set(r * ldw + w, (x.get(i).getHalfFloatValue() & 0xFFFF) | (x.get(i + 1).getHalfFloatValue() << 16));
            }
        }
        return p;
    }

    private static double median(double[] v) {
        double[] s = v.clone();
        Arrays.sort(s);
        return s[s.length / 2];
    }

    /** Median milliseconds of {@code runs} executions after one warm-up; the result is copied into {@code out}. */
    private static double time(TornadoExecutionPlan plan, FloatArray out, int runs) {
        var result = plan.execute();
        double[] t = new double[runs];
        for (int i = 0; i < runs; i++) {
            long t0 = System.nanoTime();
            result = plan.execute();
            t[i] = (System.nanoTime() - t0) / 1e6;
        }
        result.transferToHost(out);
        return median(t);
    }

    /** Largest |error| over 64 spot checks against the CPU (FP16 inputs, double accumulation). */
    private static double check(HalfFloatArray a, HalfFloatArray b, FloatArray c, int m, int n, int k) {
        double maxErr = 0;
        Random pick = new Random(1);
        for (int s = 0; s < 64; s++) {
            int i = pick.nextInt(m);
            int j = pick.nextInt(n);
            double ref = 0;
            for (int p = 0; p < k; p++) {
                ref += (double) a.get(i * k + p).getFloat32() * b.get(j * k + p).getFloat32();
            }
            maxErr = Math.max(maxErr, Math.abs(ref - c.get(i * n + j)));
        }
        return maxErr;
    }

    public static void main(String[] args) throws Exception {
        int m = args.length > 0 ? Integer.parseInt(args[0]) : 4096;
        int n = args.length > 1 ? Integer.parseInt(args[1]) : 4096;
        int k = args.length > 2 ? Integer.parseInt(args[2]) : 4096;
        int runs = args.length > 3 ? Integer.parseInt(args[3]) : 10;
        HalfFloatArray a = new HalfFloatArray(m * k);
        HalfFloatArray b = new HalfFloatArray(n * k);
        Random r = new Random(42);
        for (int i = 0; i < m * k; i++) {
            a.set(i, new HalfFloat(r.nextFloat() - 0.5f));
        }
        for (int i = 0; i < n * k; i++) {
            b.set(i, new HalfFloat(r.nextFloat() - 0.5f));
        }
        FloatArray cDirect = new FloatArray(m * n);
        FloatArray cStaged = new FloatArray(m * n);
        FloatArray cStaged2 = new FloatArray(m * n);
        FloatArray cStaged3 = new FloatArray(m * n);
        FloatArray cBlas = new FloatArray(m * n);
        IntArray pa = packed(a);
        IntArray pb = packed(b);
        // -Dgemm.pad=<halves> pads the rows of A and B for the v2 kernel (default 64: keeps rows 128-byte aligned and
        // off power-of-two strides, which on RDNA4 GPUs send a tile's rows to few memory channels; 0 for no padding)
        int ldw = (k + Integer.getInteger("gemm.pad", 64)) / 2;
        IntArray pa2 = ldw == k / 2 ? pa : packed(a, m, k, ldw);
        IntArray pb2 = ldw == k / 2 ? pb : packed(b, n, k, ldw);
        double flops = 2.0 * m * n * k;

        KernelContext ctx = new KernelContext();
        TaskGraph direct = new TaskGraph("direct").transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("gemm", MatrixFragmentGemm::gemm, ctx, a, b, cDirect, m, n, k).transferToHost(DataTransferMode.UNDER_DEMAND, cDirect);
        TaskGraph staged = new TaskGraph("staged").transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("gemm", MatrixFragmentGemm::gemmStaged, ctx, a, b, cStaged, m, n, k).transferToHost(DataTransferMode.UNDER_DEMAND, cStaged);
        TaskGraph staged2 = new TaskGraph("staged2").transferToDevice(DataTransferMode.FIRST_EXECUTION, pa2, pb2) //
                .task("gemm", MatrixFragmentGemm::gemmStaged2, ctx, pa2, pb2, cStaged2, m, n, k, ldw, Integer.getInteger("gemm.swizzle", 8)).transferToHost(DataTransferMode.UNDER_DEMAND, cStaged2);
        TaskGraph staged3 = new TaskGraph("staged3").transferToDevice(DataTransferMode.FIRST_EXECUTION, pa, pb) //
                .task("gemm", MatrixFragmentGemm::gemmStaged3, ctx, pa, pb, cStaged3, m, n, k).transferToHost(DataTransferMode.UNDER_DEMAND, cStaged3);
        // C^T (n x m, column-major view) = B * A^T is C row-major: cuBLAS/hipBLAS with A and B as stored
        TaskGraph blas = new TaskGraph("blas").transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .libraryTask("gemm", CuBlas::cublasGemmExFP16FP32, 1, 0, n, m, k, 1.0f, b, k, a, k, 0.0f, cBlas, n) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, cBlas);

        try (TornadoExecutionPlan directPlan = new TornadoExecutionPlan(direct.snapshot());
             TornadoExecutionPlan stagedPlan = new TornadoExecutionPlan(staged.snapshot());
             TornadoExecutionPlan staged2Plan = new TornadoExecutionPlan(staged2.snapshot());
             TornadoExecutionPlan staged3Plan = new TornadoExecutionPlan(staged3.snapshot());
             TornadoExecutionPlan blasPlan = new TornadoExecutionPlan(blas.snapshot())) {
            // -Ddevice=<backend>:<device> picks the device (default 0:0)
            String[] sel = System.getProperty("device", "0:0").split(":");
            var device = TornadoExecutionPlan.getDevice(Integer.parseInt(sel[0]), Integer.parseInt(sel[1]));
            directPlan.withDevice(device);
            stagedPlan.withDevice(device);
            staged2Plan.withDevice(device);
            staged3Plan.withDevice(device);
            blasPlan.withDevice(device);
            MatrixFragmentCaps caps = device.getMatrixFragmentCaps();

            int local = caps.localSizeFor(GROUPS_PER_WORKGROUP);
            int blocks = (m / BLOCK) * (n / BLOCK);
            WorkerGrid1D grid = new WorkerGrid1D((blocks + GROUPS_PER_WORKGROUP - 1) / GROUPS_PER_WORKGROUP * local);
            grid.setLocalWork(local, 1, 1);
            directPlan.withGridScheduler(new GridScheduler("direct.gemm", grid));
            int stagedLocal = caps.localSizeFor(8);
            WorkerGrid1D stagedGrid = new WorkerGrid1D((m / SB) * (n / SB) * stagedLocal);
            stagedGrid.setLocalWork(stagedLocal, 1, 1);
            stagedPlan.withGridScheduler(new GridScheduler("staged.gemm", stagedGrid));
            staged2Plan.withGridScheduler(new GridScheduler("staged2.gemm", stagedGrid));
            WorkerGrid1D v3Grid = new WorkerGrid1D((m / V3_ROWS) * (n / V3_COLS) * stagedLocal);
            v3Grid.setLocalWork(stagedLocal, 1, 1);
            staged3Plan.withGridScheduler(new GridScheduler("staged3.gemm", v3Grid));

            String mode = MatrixFragmentCaps.portableForced() ? "portable (forced)" : caps.matrixUnits() ? "native" : "portable";
            System.out.printf("device: %s (%s), fragments %s%n", device.getDeviceName(), device.getTornadoVMBackend(), mode);
            System.out.printf("GEMM %d x %d x %d FP16 -> FP32, %d runs (median after one warm-up), 64 spot checks against the CPU%n", m, n, k, runs);
            double tDirect = time(directPlan, cDirect, runs);
            System.out.printf("  fragments, direct (32 x 32 per group)  %8.2f ms  %7.2f TFLOP/s  max |error| %.2e%n", tDirect, flops / tDirect / 1e9, check(a, b, cDirect, m, n, k));
            if (m % SB == 0 && n % SB == 0 && k % SK == 0) {
                double tStaged = time(stagedPlan, cStaged, runs);
                System.out.printf("  fragments, staged (128 x 128 per WG)   %8.2f ms  %7.2f TFLOP/s  max |error| %.2e%n", tStaged, flops / tStaged / 1e9, check(a, b, cStaged, m, n, k));
                try {
                    double tStaged2 = time(staged2Plan, cStaged2, runs);
                    System.out.printf("  fragments, staged v2 (packed, 2 buf)   %8.2f ms  %7.2f TFLOP/s  max |error| %.2e%n", tStaged2, flops / tStaged2 / 1e9, check(a, b, cStaged2, m, n, k));
                } catch (RuntimeException e) {
                    // two buffers of each 128 x 32 tile need 40 KB of local memory (more than Apple GPUs allow)
                    System.out.println("  fragments, staged v2: not run on this device (needs more local memory than it has: " + e.getClass().getSimpleName() + ")");
                }
                if (m % V3_ROWS == 0 && n % V3_COLS == 0 && k % V3_K == 0) {
                    try {
                        double tStaged3 = time(staged3Plan, cStaged3, runs);
                        System.out.printf("  fragments, staged v3 (64 x 64 / group)  %8.2f ms  %7.2f TFLOP/s  max |error| %.2e%n", tStaged3, flops / tStaged3 / 1e9, check(a, b, cStaged3, m, n, k));
                    } catch (RuntimeException e) {
                        System.out.println("  fragments, staged v3: not run on this device (needs more local memory than it has: " + e.getClass().getSimpleName() + ")");
                    }
                }
            }
            try {
                double tBlas = time(blasPlan, cBlas, runs);
                System.out.printf("  vendor BLAS (GemmEx)                   %8.2f ms  %7.2f TFLOP/s%n", tBlas, flops / tBlas / 1e9);
            } catch (Exception e) {
                System.out.println("  vendor BLAS not available here: " + e.getMessage());
            }
        }
    }
}
