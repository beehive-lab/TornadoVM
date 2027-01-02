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
package uk.ac.manchester.tornado.unittests.kernelcontext.matrices;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.WorkerGrid2D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.matrix.MatrixFragmentA;
import uk.ac.manchester.tornado.api.types.matrix.MatrixFragmentAcc;
import uk.ac.manchester.tornado.api.types.matrix.MatrixFragmentB;
import uk.ac.manchester.tornado.api.types.matrix.MatrixFragmentCaps;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Unit tests for the matrix-fragment API ({@code KernelContext.fragment*}): 16 x 16 x 16 tiles held by a fragment
 * group, loaded from row-major A, K-major or N-major B, in device or local memory, multiplied with FP16 inputs and
 * FP32 accumulation, stored, and read and written element by element. Every test checks against a CPU reference.
 * The work-group size is a whole number of fragment groups, as the API requires.
 *
 * <p>How to run:
 *
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.kernelcontext.matrices.TestMatrixFragment
 * </code>
 */
public class TestMatrixFragment extends TornadoTestBase {

    private static final int T = 16;
    /** Threads per work-group in most tests: two 32-thread fragment groups. */
    private static final int GROUP = 64;

    /** {@code C = A * B^T} for row-major A (m x k) and Bt (n x k): one 16 x 16 tile of C per fragment group. */
    private static void gemmKMajor(KernelContext ctx, HalfFloatArray a, HalfFloatArray bt, FloatArray c, int n, int k) {
        int groups = ctx.localGroupSizeX / ctx.fragmentGroupSize();
        int tile = ctx.groupIdx * groups + ctx.fragmentGroupId();
        int tilesPerRow = n / T;
        int row0 = (tile / tilesPerRow) * T;
        int col0 = (tile % tilesPerRow) * T;
        if (row0 < c.getSize() / n) {
            MatrixFragmentAcc acc = ctx.fragmentZero();
            for (int k0 = 0; k0 < k; k0 += T) {
                MatrixFragmentA af = ctx.fragmentLoadA(a, row0, k0, k);
                MatrixFragmentB bf = ctx.fragmentLoadBKMajor(bt, col0, k0, k);
                acc = ctx.fragmentMultiplyAccumulate(af, bf, acc);
            }
            ctx.fragmentStore(acc, c, row0, col0, n);
        }
    }

    /**
     * As {@link #gemmKMajor}, launched on a 2D work-group: fragment groups are numbered by the thread's linear index
     * in the work-group, so a 16 x 4 work-group holds two of them.
     */
    private static void gemmKMajor2D(KernelContext ctx, HalfFloatArray a, HalfFloatArray bt, FloatArray c, int n, int k) {
        int groups = ctx.localGroupSizeX * ctx.localGroupSizeY / ctx.fragmentGroupSize();
        int tile = ctx.groupIdx * groups + ctx.fragmentGroupId();
        int tilesPerRow = n / T;
        int row0 = (tile / tilesPerRow) * T;
        int col0 = (tile % tilesPerRow) * T;
        if (row0 < c.getSize() / n) {
            MatrixFragmentAcc acc = ctx.fragmentZero();
            for (int k0 = 0; k0 < k; k0 += T) {
                acc = ctx.fragmentMultiplyAccumulate(ctx.fragmentLoadA(a, row0, k0, k), ctx.fragmentLoadBKMajor(bt, col0, k0, k), acc);
            }
            ctx.fragmentStore(acc, c, row0, col0, n);
        }
    }

    /** {@code C = A * B} for row-major A (m x k) and B (k x n). */
    private static void gemmNMajor(KernelContext ctx, HalfFloatArray a, HalfFloatArray b, FloatArray c, int n, int k) {
        int groups = ctx.localGroupSizeX / ctx.fragmentGroupSize();
        int tile = ctx.groupIdx * groups + ctx.fragmentGroupId();
        int tilesPerRow = n / T;
        int row0 = (tile / tilesPerRow) * T;
        int col0 = (tile % tilesPerRow) * T;
        if (row0 < c.getSize() / n) {
            MatrixFragmentAcc acc = ctx.fragmentZero();
            for (int k0 = 0; k0 < k; k0 += T) {
                acc = ctx.fragmentMultiplyAccumulate(ctx.fragmentLoadA(a, row0, k0, k), ctx.fragmentLoadBNMajor(b, k0, col0, n), acc);
            }
            ctx.fragmentStore(acc, c, row0, col0, n);
        }
    }

    /**
     * One 16 x 16 tile of {@code C = A * B^T} per work-group, with the operands staged in local memory (16 x k of
     * each) and the result stored to local memory before it is copied out. Only fragment group 0 computes.
     */
    private static void gemmLocal(KernelContext ctx, HalfFloatArray a, HalfFloatArray bt, FloatArray c, int n, int k) {
        HalfFloat[] la = ctx.allocateHalfFloatLocalArray(T * 64);
        HalfFloat[] lb = ctx.allocateHalfFloatLocalArray(T * 64);
        float[] lc = ctx.allocateFloatLocalArray(T * T);
        int tilesPerRow = n / T;
        int row0 = (ctx.groupIdx / tilesPerRow) * T;
        int col0 = (ctx.groupIdx % tilesPerRow) * T;
        if (row0 < c.getSize() / n) {
            for (int i = ctx.localIdx; i < T * k; i += ctx.localGroupSizeX) {
                la[i] = a.get((row0 + i / k) * k + i % k);
                lb[i] = bt.get((col0 + i / k) * k + i % k);
            }
            ctx.localBarrier();
            if (ctx.fragmentGroupId() == 0) {
                MatrixFragmentAcc acc = ctx.fragmentZero();
                for (int k0 = 0; k0 < k; k0 += T) {
                    acc = ctx.fragmentMultiplyAccumulate(ctx.fragmentLoadA(la, 0, k0, k), ctx.fragmentLoadBKMajor(lb, 0, k0, k), acc);
                }
                ctx.fragmentStore(acc, lc, 0, 0, T);
            }
            ctx.localBarrier();
            for (int i = ctx.localIdx; i < T * T; i += ctx.localGroupSizeX) {
                c.set((row0 + i / T) * n + col0 + i % T, lc[i]);
            }
        }
    }

    /** As {@link #gemmLocal}, staging FP16 pairs packed in ints (4-byte copies) and loading fragments from them. */
    private static void gemmLocalPacked(KernelContext ctx, IntArray a, IntArray bt, FloatArray c, int n, int k) {
        int[] la = ctx.allocateIntLocalArray(T * 32);
        int[] lb = ctx.allocateIntLocalArray(T * 32);
        int tilesPerRow = n / T;
        int row0 = (ctx.groupIdx / tilesPerRow) * T;
        int col0 = (ctx.groupIdx % tilesPerRow) * T;
        if (row0 < c.getSize() / n) {
            int words = k / 2;
            for (int i = ctx.localIdx; i < T * words; i += ctx.localGroupSizeX) {
                la[i] = a.get((row0 + i / words) * words + i % words);
                lb[i] = bt.get((col0 + i / words) * words + i % words);
            }
            ctx.localBarrier();
            if (ctx.fragmentGroupId() == 0) {
                MatrixFragmentAcc acc = ctx.fragmentZero();
                for (int k0 = 0; k0 < k; k0 += T) {
                    acc = ctx.fragmentMultiplyAccumulate(ctx.fragmentLoadA(la, 0, k0, k), ctx.fragmentLoadBKMajor(lb, 0, k0, k), acc);
                }
                ctx.fragmentStore(acc, c, row0, col0, n);
            }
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

    /** Element access: every element of a filled accumulator gets {@code row * 100 + col} added in registers. */
    private static void elements(KernelContext ctx, FloatArray c) {
        if (ctx.fragmentGroupId() == 0) {
            MatrixFragmentAcc acc = ctx.fragmentFill(1.0f);
            for (int e = 0; e < ctx.fragmentElements(); e++) {
                acc = ctx.fragmentSet(acc, e, ctx.fragmentGet(acc, e) + ctx.fragmentRowOf(e) * 100.0f + ctx.fragmentColOf(e));
            }
            ctx.fragmentStore(acc, c, 0, 0, T);
        }
    }

    /** The fragment group size and elements per lane, as the device reports them. */
    private static void shape(KernelContext ctx, IntArray out) {
        if (ctx.globalIdx == 0) {
            out.set(0, ctx.fragmentGroupSize());
            out.set(1, ctx.fragmentElements());
        }
    }

    private static HalfFloatArray random(int size, long seed) {
        Random r = new Random(seed);
        HalfFloatArray x = new HalfFloatArray(size);
        for (int i = 0; i < size; i++) {
            x.set(i, new HalfFloat(r.nextFloat() - 0.5f));
        }
        return x;
    }

    /** {@code A * B^T} on the CPU over the FP16 values in FP32, B given transposed (n x k) or not (k x n). */
    private static float[] reference(HalfFloatArray a, HalfFloatArray b, int m, int n, int k, boolean bTransposed) {
        float[] c = new float[m * n];
        for (int i = 0; i < m; i++) {
            for (int j = 0; j < n; j++) {
                float s = 0;
                for (int p = 0; p < k; p++) {
                    float bv = bTransposed ? b.get(j * k + p).getFloat32() : b.get(p * n + j).getFloat32();
                    s += a.get(i * k + p).getFloat32() * bv;
                }
                c[i * n + j] = s;
            }
        }
        return c;
    }

    private static void check(float[] expected, FloatArray actual, int k) {
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], actual.get(i), 1e-4f * k, "element " + i);
        }
    }

    private static GridScheduler grid(String name, int groups, int local) {
        WorkerGrid1D w = new WorkerGrid1D(groups * local);
        w.setLocalWork(local, 1, 1);
        return new GridScheduler(name, w);
    }

    @Test
    public void testShape() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WGSL has no SIMD-group matrices");
        IntArray out = new IntArray(2);
        KernelContext ctx = new KernelContext();
        TaskGraph tg = new TaskGraph("s0").task("t0", TestMatrixFragment::shape, ctx, out).transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(tg.snapshot())) {
            plan.withGridScheduler(grid("s0.t0", 1, GROUP)).execute();
        }
        int size = out.get(0);
        int elements = out.get(1);
        assertEquals(256, size * elements, "a fragment group's lanes hold the 256 elements of a tile (group " + size + ", elements " + elements + ")");
        // the host's view of the device agrees with what the kernel saw
        var index = getDriverAndDeviceIndex();
        MatrixFragmentCaps caps = TornadoRuntimeProvider.getTornadoRuntime().getBackend(index.f0()).getDevice(index.f1()).getMatrixFragmentCaps();
        assertEquals(size, caps.groupSize(), "fragment group size");
        assertEquals(elements, caps.elementsPerLane(), "elements per lane");
        assertEquals(GROUP, caps.localSizeFor(GROUP / caps.groupSize()), "work-group size of whole fragment groups");
    }

    @Test
    public void testGemmKMajor() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WGSL has no SIMD-group matrices");
        int m = 64, n = 48, k = 80;
        HalfFloatArray a = random(m * k, 1);
        HalfFloatArray bt = random(n * k, 2);
        FloatArray c = new FloatArray(m * n);
        KernelContext ctx = new KernelContext();
        TaskGraph tg = new TaskGraph("s0").transferToDevice(DataTransferMode.FIRST_EXECUTION, a, bt) //
                .task("t0", TestMatrixFragment::gemmKMajor, ctx, a, bt, c, n, k).transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        int tiles = (m / T) * (n / T);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(tg.snapshot())) {
            // one fragment group (or more) per work-group of 64: every group computes its own tile
            plan.withGridScheduler(grid("s0.t0", tiles, GROUP)).execute();
        }
        check(reference(a, bt, m, n, k, true), c, k);
    }

    @Test
    public void testGemmKMajor2DWorkGroup() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WGSL has no SIMD-group matrices");
        int m = 64, n = 48, k = 48;
        HalfFloatArray a = random(m * k, 5);
        HalfFloatArray bt = random(n * k, 6);
        FloatArray c = new FloatArray(m * n);
        KernelContext ctx = new KernelContext();
        TaskGraph tg = new TaskGraph("s0").transferToDevice(DataTransferMode.FIRST_EXECUTION, a, bt) //
                .task("t0", TestMatrixFragment::gemmKMajor2D, ctx, a, bt, c, n, k).transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        int tiles = (m / T) * (n / T);
        // work-groups of 16 x 4 threads, two fragment groups each
        WorkerGrid2D w = new WorkerGrid2D(16 * (tiles / 2), 4);
        w.setLocalWork(16, 4, 1);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(tg.snapshot())) {
            plan.withGridScheduler(new GridScheduler("s0.t0", w)).execute();
        }
        check(reference(a, bt, m, n, k, true), c, k);
    }

    @Test
    public void testGemmKMajorDeep() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WGSL has no SIMD-group matrices");
        int m = 32, n = 32, k = 512;
        HalfFloatArray a = random(m * k, 7);
        HalfFloatArray bt = random(n * k, 8);
        FloatArray c = new FloatArray(m * n);
        KernelContext ctx = new KernelContext();
        TaskGraph tg = new TaskGraph("s0").transferToDevice(DataTransferMode.FIRST_EXECUTION, a, bt) //
                .task("t0", TestMatrixFragment::gemmKMajor, ctx, a, bt, c, n, k).transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(tg.snapshot())) {
            plan.withGridScheduler(grid("s0.t0", (m / T) * (n / T), GROUP)).execute();
        }
        check(reference(a, bt, m, n, k, true), c, k);
    }

    @Test
    public void testGemmNMajor() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WGSL has no SIMD-group matrices");
        int m = 32, n = 64, k = 48;
        HalfFloatArray a = random(m * k, 3);
        HalfFloatArray b = random(k * n, 4);
        FloatArray c = new FloatArray(m * n);
        KernelContext ctx = new KernelContext();
        TaskGraph tg = new TaskGraph("s0").transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("t0", TestMatrixFragment::gemmNMajor, ctx, a, b, c, n, k).transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        int tiles = (m / T) * (n / T);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(tg.snapshot())) {
            plan.withGridScheduler(grid("s0.t0", tiles, GROUP)).execute();
        }
        check(reference(a, b, m, n, k, false), c, k);
    }

    @Test
    public void testGemmLocal() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WGSL has no SIMD-group matrices");
        int m = 32, n = 32, k = 64;
        HalfFloatArray a = random(m * k, 5);
        HalfFloatArray bt = random(n * k, 6);
        FloatArray c = new FloatArray(m * n);
        KernelContext ctx = new KernelContext();
        TaskGraph tg = new TaskGraph("s0").transferToDevice(DataTransferMode.FIRST_EXECUTION, a, bt) //
                .task("t0", TestMatrixFragment::gemmLocal, ctx, a, bt, c, n, k).transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(tg.snapshot())) {
            plan.withGridScheduler(grid("s0.t0", (m / T) * (n / T), GROUP)).execute();
        }
        check(reference(a, bt, m, n, k, true), c, k);
    }

    @Test
    public void testGemmLocalPacked() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WGSL has no SIMD-group matrices");
        int m = 32, n = 32, k = 64;
        HalfFloatArray a = random(m * k, 9);
        HalfFloatArray bt = random(n * k, 10);
        IntArray pa = packed(a);
        IntArray pb = packed(bt);
        FloatArray c = new FloatArray(m * n);
        KernelContext ctx = new KernelContext();
        TaskGraph tg = new TaskGraph("s0").transferToDevice(DataTransferMode.FIRST_EXECUTION, pa, pb) //
                .task("t0", TestMatrixFragment::gemmLocalPacked, ctx, pa, pb, c, n, k).transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(tg.snapshot())) {
            plan.withGridScheduler(grid("s0.t0", (m / T) * (n / T), GROUP)).execute();
        }
        check(reference(a, bt, m, n, k, true), c, k);
    }

    @Test
    public void testElementAccess() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WGSL has no SIMD-group matrices");
        FloatArray c = new FloatArray(T * T);
        KernelContext ctx = new KernelContext();
        TaskGraph tg = new TaskGraph("s0").task("t0", TestMatrixFragment::elements, ctx, c).transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(tg.snapshot())) {
            plan.withGridScheduler(grid("s0.t0", 1, GROUP)).execute();
        }
        for (int i = 0; i < T; i++) {
            for (int j = 0; j < T; j++) {
                assertEquals(1.0f + i * 100 + j, c.get(i * T + j), 0.0f, "row " + i + " column " + j);
            }
        }
    }
}
