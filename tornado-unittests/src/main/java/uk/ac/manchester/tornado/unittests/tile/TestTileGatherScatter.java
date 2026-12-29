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

import java.util.Random;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.WorkerGrid2D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.tile.DType;
import uk.ac.manchester.tornado.api.tile.PartitionView;
import uk.ac.manchester.tornado.api.tile.TensorView;
import uk.ac.manchester.tornado.api.tile.Tile;
import uk.ac.manchester.tornado.api.tile.TileContext;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Element-indexed tile access ({@code gather}, {@code scatter} and their masked forms), tile-scalar
 * operators, run-time fill values and {@code permute}: CUDA Tile pointer-tile loads and stores, as
 * Triton-style kernels (and Babylon HAT's tile model) use them.
 *
 * <pre>
 * tornado-test -V uk.ac.manchester.tornado.unittests.tile.TestTileGatherScatter
 * </pre>
 */
public class TestTileGatherScatter extends TornadoTestBase {

    private static final int T = 64;
    private static final int TM = 32;
    private static final int TN = 32;

    @BeforeEach
    public void tileMustBeAvailable() {
        TileSupport.requireTileSupport();
    }

    private static void run(TaskGraph graph, WorkerGrid worker) throws TornadoExecutionPlanException {
        worker.setLocalWork(1, 1, 1);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(new GridScheduler("s.t", worker)).execute();
        }
    }

    // ------------------------------------------------------------------ kernels

    /** out[i] = in[n - 1 - i]: gather at computed indices, scatter at the block's own. */
    public static void reverse(TileContext tc, FloatArray in, FloatArray out, int n) {
        TensorView iv = tc.view(in, n);
        TensorView ov = tc.view(out, n);
        Tile i = tc.add(tc.iota(DType.S32, T), tc.bidX() * T);
        Tile source = tc.add(tc.mul(i, -1.0), n - 1);
        tc.scatter(ov, i, tc.gather(iv, source));
    }

    /** A rank-2 transpose through gather (rows x columns) and a scatter with the index tiles swapped. */
    public static void transposeByIndex(TileContext tc, FloatArray in, FloatArray out, int m, int n) {
        TensorView iv = tc.view(in, m, n);
        TensorView ov = tc.view(out, n, m);
        Tile rows = tc.reshape(tc.add(tc.iota(DType.S32, TM), tc.bidX() * TM), TM, 1);
        Tile columns = tc.reshape(tc.add(tc.iota(DType.S32, TN), tc.bidY() * TN), 1, TN);
        tc.scatter(ov, columns, rows, tc.gather(iv, rows, columns));
    }

    /** Ragged length: lanes past n read the padding and are not written. */
    public static void maskedCopyScaled(TileContext tc, FloatArray in, FloatArray out, int n) {
        TensorView iv = tc.view(in, n);
        TensorView ov = tc.view(out, n);
        Tile i = tc.add(tc.iota(DType.S32, T), tc.bidX() * T);
        Tile inside = tc.lessThan(i, n);
        Tile v = tc.gatherMasked(iv, i, inside, -1.0);
        tc.scatterMasked(ov, i, tc.mul(v, 2.0), inside);
    }

    /**
     * Rank-2 masked copy with a row mask: an (TM, 1) mask against (TM, TN) element pointers, so the
     * mask has to broadcast. Rows at or past m read the padding and are not written.
     */
    public static void maskedRowsCopy(TileContext tc, FloatArray in, FloatArray out, int m, int n) {
        TensorView iv = tc.view(in, m + TM, n);
        TensorView ov = tc.view(out, m + TM, n);
        Tile rows = tc.reshape(tc.add(tc.iota(DType.S32, TM), tc.bidX() * TM), TM, 1);
        Tile columns = tc.reshape(tc.add(tc.iota(DType.S32, TN), tc.bidY() * TN), 1, TN);
        Tile inside = tc.lessThan(rows, m);
        Tile v = tc.gatherMasked(iv, rows, columns, inside, -1.0);
        tc.scatterMasked(ov, rows, columns, tc.mul(v, 2.0), inside);
    }

    /** Integer gather: out[i] = table[idx[i]] (an embedding-style lookup). */
    public static void lookup(TileContext tc, IntArray idx, FloatArray table, FloatArray out, int n, int tableSize) {
        PartitionView ip = tc.partition(tc.view(idx, n), T);
        TensorView tv = tc.view(table, tableSize);
        PartitionView op = tc.partition(tc.view(out, n), T);
        int b = tc.bidX();
        op.store(tc.gather(tv, ip.load(b)), b);
    }

    /** A fill value only known at run time (the block index). */
    public static void fillWithBlock(TileContext tc, FloatArray out, int n) {
        PartitionView op = tc.partition(tc.view(out, n), T);
        int b = tc.bidX();
        op.store(tc.full(DType.F32, b * 0.5, T), b);
    }

    /** ReLU and an affine map through tile-scalar operators. */
    public static void reluAffine(TileContext tc, FloatArray in, FloatArray out, int n) {
        PartitionView ip = tc.partition(tc.view(in, n), T);
        PartitionView op = tc.partition(tc.view(out, n), T);
        int b = tc.bidX();
        Tile x = ip.load(b);
        op.store(tc.div(tc.sub(tc.maximum(x, 0.0), 0.25), 2.0), b);
    }

    /** permute(t, 1, 0) equals transpose. */
    public static void permuteTranspose(TileContext tc, FloatArray in, FloatArray out, int m, int n) {
        PartitionView ip = tc.partition(tc.view(in, m, n), TM, TN);
        PartitionView op = tc.partition(tc.view(out, n, m), TN, TM);
        int bx = tc.bidX();
        int by = tc.bidY();
        op.store(tc.permute(ip.load(bx, by), 1, 0), by, bx);
    }

    /** out = a + b, tile by tile; called in place (out is a) by testInPlaceAliasedArguments. */
    public static void addTiles(TileContext tc, FloatArray a, FloatArray b, FloatArray out, int n) {
        PartitionView av = tc.partition(tc.view(a, n), T);
        PartitionView bv = tc.partition(tc.view(b, n), T);
        PartitionView ov = tc.partition(tc.view(out, n), T);
        int i = tc.bidX();
        ov.store(tc.add(av.load(i), bv.load(i)), i);
    }

    // ------------------------------------------------------------------ tests

    private static FloatArray random(int n, long seed) {
        Random r = new Random(seed);
        FloatArray a = new FloatArray(n);
        for (int i = 0; i < n; i++) {
            a.set(i, r.nextFloat() * 2 - 1);
        }
        return a;
    }

    @Test
    public void testGatherScatterReverse() throws TornadoExecutionPlanException {
        int n = 4096;
        FloatArray in = random(n, 1);
        FloatArray out = new FloatArray(n);
        TaskGraph g = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, in) //
                .task("t", TestTileGatherScatter::reverse, new TileContext(), in, out, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        run(g, new WorkerGrid1D(n / T));
        for (int i = 0; i < n; i++) {
            assertEquals(in.get(n - 1 - i), out.get(i), 0.0f, "index " + i);
        }
    }

    @Test
    public void testGatherScatterTranspose2D() throws TornadoExecutionPlanException {
        int m = 128;
        int n = 64;
        FloatArray in = random(m * n, 2);
        FloatArray out = new FloatArray(m * n);
        TaskGraph g = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, in) //
                .task("t", TestTileGatherScatter::transposeByIndex, new TileContext(), in, out, m, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        run(g, new WorkerGrid2D(m / TM, n / TN));
        for (int i = 0; i < m; i++) {
            for (int j = 0; j < n; j++) {
                assertEquals(in.get(i * n + j), out.get(j * m + i), 0.0f, "(" + i + ", " + j + ")");
            }
        }
    }

    @Test
    public void testMaskedGatherScatterRagged() throws TornadoExecutionPlanException {
        int n = 1000;
        FloatArray in = random(n, 3);
        FloatArray out = new FloatArray(n + 24);
        out.init(7.0f);
        TaskGraph g = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, in, out) //
                .task("t", TestTileGatherScatter::maskedCopyScaled, new TileContext(), in, out, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        run(g, new WorkerGrid1D((n + T - 1) / T));
        for (int i = 0; i < n; i++) {
            assertEquals(2 * in.get(i), out.get(i), 0.0f, "index " + i);
        }
        for (int i = n; i < n + 24; i++) {
            assertEquals(7.0f, out.get(i), 0.0f, "masked lane " + i + " was written");
        }
    }

    @Test
    public void testMaskedGatherScatterRowMask2D() throws TornadoExecutionPlanException {
        int m = 80;
        int n = 64;
        int rows = m + TM;
        FloatArray in = random(rows * n, 9);
        FloatArray out = new FloatArray(rows * n);
        out.init(7.0f);
        TaskGraph g = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, in, out) //
                .task("t", TestTileGatherScatter::maskedRowsCopy, new TileContext(), in, out, m, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        run(g, new WorkerGrid2D((m + TM - 1) / TM, n / TN));
        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < n; j++) {
                float expected = i < m ? 2 * in.get(i * n + j) : 7.0f;
                assertEquals(expected, out.get(i * n + j), 0.0f, "(" + i + ", " + j + ")");
            }
        }
    }

    @Test
    public void testIntegerIndexLookup() throws TornadoExecutionPlanException {
        int n = 2048;
        int tableSize = 300;
        FloatArray table = random(tableSize, 4);
        IntArray idx = new IntArray(n);
        Random r = new Random(5);
        for (int i = 0; i < n; i++) {
            idx.set(i, r.nextInt(tableSize));
        }
        FloatArray out = new FloatArray(n);
        TaskGraph g = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, idx, table) //
                .task("t", TestTileGatherScatter::lookup, new TileContext(), idx, table, out, n, tableSize) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        run(g, new WorkerGrid1D(n / T));
        for (int i = 0; i < n; i++) {
            assertEquals(table.get(idx.get(i)), out.get(i), 0.0f, "index " + i);
        }
    }

    @Test
    public void testRuntimeFillValue() throws TornadoExecutionPlanException {
        int n = 1024;
        FloatArray out = new FloatArray(n);
        TaskGraph g = new TaskGraph("s") //
                .task("t", TestTileGatherScatter::fillWithBlock, new TileContext(), out, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        run(g, new WorkerGrid1D(n / T));
        for (int i = 0; i < n; i++) {
            assertEquals((i / T) * 0.5f, out.get(i), 0.0f, "index " + i);
        }
    }

    @Test
    public void testTileScalarOperators() throws TornadoExecutionPlanException {
        int n = 2048;
        FloatArray in = random(n, 6);
        FloatArray out = new FloatArray(n);
        TaskGraph g = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, in) //
                .task("t", TestTileGatherScatter::reluAffine, new TileContext(), in, out, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        run(g, new WorkerGrid1D(n / T));
        for (int i = 0; i < n; i++) {
            assertEquals((Math.max(in.get(i), 0.0f) - 0.25f) / 2.0f, out.get(i), 1e-6f, "index " + i);
        }
    }

    @Test
    public void testPermute() throws TornadoExecutionPlanException {
        int m = 64;
        int n = 128;
        FloatArray in = random(m * n, 7);
        FloatArray out = new FloatArray(m * n);
        TaskGraph g = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, in) //
                .task("t", TestTileGatherScatter::permuteTranspose, new TileContext(), in, out, m, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        run(g, new WorkerGrid2D(m / TM, n / TN));
        for (int i = 0; i < m; i++) {
            for (int j = 0; j < n; j++) {
                assertEquals(in.get(i * n + j), out.get(j * m + i), 0.0f, "(" + i + ", " + j + ")");
            }
        }
    }

    @Test
    public void testInPlaceAliasedArguments() throws TornadoExecutionPlanException {
        // The same array as an input and the output: the kernel must not declare them __restrict__
        // (non-aliasing arrays are, for the tile compiler's pipelining).
        int n = 4096;
        FloatArray x = random(n, 9);
        FloatArray y = random(n, 10);
        float[] expected = new float[n];
        for (int i = 0; i < n; i++) {
            expected[i] = x.get(i) + y.get(i);
        }
        TaskGraph g = new TaskGraph("s").transferToDevice(DataTransferMode.EVERY_EXECUTION, x, y) //
                .task("t", TestTileGatherScatter::addTiles, new TileContext(), x, y, x, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, x);
        run(g, new WorkerGrid1D(n / T));
        for (int i = 0; i < n; i++) {
            assertEquals(expected[i], x.get(i), 0.0f, "index " + i);
        }
    }

    // ------------------------------------------------------------------ JVM fallback

    @Test
    public void testJvmFallbackMatchesDevice() {
        // The same kernels run on the JVM (TileContext's fallback path), block by block.
        int n = 1000;
        FloatArray in = random(n, 8);
        FloatArray out = new FloatArray(n + 24);
        out.init(7.0f);
        TileContext tc = new TileContext();
        for (int b = 0; b < (n + T - 1) / T; b++) {
            tc.setBlockIndex(b, 0, 0);
            maskedCopyScaled(tc, in, out, n);
        }
        for (int i = 0; i < n; i++) {
            assertEquals(2 * in.get(i), out.get(i), 0.0f);
        }
        assertEquals(7.0f, out.get(n + 3), 0.0f);
    }
}
