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
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.common.TornadoFunctions;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.tile.DiagMode;
import uk.ac.manchester.tornado.api.tile.FillMode;
import uk.ac.manchester.tornado.api.tile.PartitionView;
import uk.ac.manchester.tornado.api.tile.SideMode;
import uk.ac.manchester.tornado.api.tile.TileContext;
import uk.ac.manchester.tornado.api.tile.TransposeMode;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * cuBLASDx routines called from tile kernels through MathDx Tile ({@code TileContext.blas()}): the
 * triangular solve in every fill, diagonal, side and transpose combination, checked against the JVM
 * execution of the same kernel, plus the triangle selectors.
 *
 * <pre>
 * tornado-test -V --jvm="-Dtornado.cuda.mathdx.home=/path/to/mathdx-tile" uk.ac.manchester.tornado.unittests.tile.TestTileMathDxBlas
 * </pre>
 */
public class TestTileMathDxBlas extends TornadoTestBase {

    private static final int N = 16;
    private static final int K = 8;

    @BeforeEach
    public void mathDxMustBeAvailable() {
        TileSupport.requireMathDxSupport();
    }

    public static void lowerLeft(TileContext tc, FloatArray a, FloatArray b) {
        PartitionView av = tc.partition(tc.view(a, N, N), N, N);
        PartitionView bv = tc.partition(tc.view(b, N, K), N, K);
        bv.store(tc.blas().triangularSolve(av.load(0, 0), bv.load(0, 0), FillMode.LOWER, DiagMode.NON_UNIT, SideMode.LEFT, TransposeMode.NO_TRANS), 0, 0);
    }

    public static void upperLeftTransposedUnit(TileContext tc, FloatArray a, FloatArray b) {
        PartitionView av = tc.partition(tc.view(a, N, N), N, N);
        PartitionView bv = tc.partition(tc.view(b, N, K), N, K);
        bv.store(tc.blas().triangularSolve(av.load(0, 0), bv.load(0, 0), FillMode.UPPER, DiagMode.UNIT, SideMode.LEFT, TransposeMode.TRANS), 0, 0);
    }

    public static void lowerRightTransposed(TileContext tc, FloatArray a, FloatArray b) {
        PartitionView av = tc.partition(tc.view(a, N, N), N, N);
        PartitionView bv = tc.partition(tc.view(b, K, N), K, N);
        bv.store(tc.blas().triangularSolve(av.load(0, 0), bv.load(0, 0), FillMode.LOWER, DiagMode.NON_UNIT, SideMode.RIGHT, TransposeMode.TRANS), 0, 0);
    }

    public static void upperRight(TileContext tc, FloatArray a, FloatArray b) {
        PartitionView av = tc.partition(tc.view(a, N, N), N, N);
        PartitionView bv = tc.partition(tc.view(b, K, N), K, N);
        bv.store(tc.blas().triangularSolve(av.load(0, 0), bv.load(0, 0), FillMode.UPPER, DiagMode.NON_UNIT, SideMode.RIGHT, TransposeMode.NO_TRANS), 0, 0);
    }

    public static void triangles(TileContext tc, FloatArray a, FloatArray lower, FloatArray upper) {
        PartitionView av = tc.partition(tc.view(a, N, K), N, K);
        PartitionView lv = tc.partition(tc.view(lower, N, K), N, K);
        PartitionView uv = tc.partition(tc.view(upper, N, K), N, K);
        lv.store(tc.blas().tril(av.load(0, 0)), 0, 0);
        uv.store(tc.blas().triu(av.load(0, 0)), 0, 0);
    }

    /** A well-conditioned matrix: random entries with a dominant diagonal (both triangles filled). */
    private static FloatArray triangular(Random random) {
        var a = new FloatArray(N * N);
        for (int i = 0; i < N; i++) {
            for (int j = 0; j < N; j++) {
                a.set(i * N + j, i == j ? 2.0f + random.nextFloat() : (random.nextFloat() - 0.5f) / N);
            }
        }
        return a;
    }

    private static FloatArray random(int count, Random random) {
        var b = new FloatArray(count);
        for (int i = 0; i < count; i++) {
            b.set(i, random.nextFloat() - 0.5f);
        }
        return b;
    }

    /** Runs {@code kernel} on the device and on the JVM and compares the two. */
    private void check(String name, TornadoFunctions.Task3<TileContext, FloatArray, FloatArray> kernel, int rows, int columns, long seed) throws TornadoExecutionPlanException {
        var random = new Random(seed);
        FloatArray a = triangular(random);
        FloatArray b = random(rows * columns, random);
        FloatArray jvm = new FloatArray(rows * columns);
        for (int i = 0; i < rows * columns; i++) {
            jvm.set(i, b.get(i));
        }
        kernel.apply(new TileContext(), a, jvm);

        WorkerGrid1D worker = new WorkerGrid1D(1);
        worker.setLocalWork(1, 1, 1);
        TaskGraph graph = new TaskGraph(name) //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b) //
                .task("k", kernel, new TileContext(), a, b) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, b);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(new GridScheduler(name + ".k", worker)).execute();
        }
        for (int i = 0; i < rows * columns; i++) {
            assertEquals(jvm.get(i), b.get(i), 1e-4f, name + " x[" + i + "]");
        }
    }

    @Test
    public void testLowerLeft() throws TornadoExecutionPlanException {
        check("mdxTrsmLL", TestTileMathDxBlas::lowerLeft, N, K, 4301);
    }

    @Test
    public void testUpperLeftTransposedUnit() throws TornadoExecutionPlanException {
        check("mdxTrsmULTU", TestTileMathDxBlas::upperLeftTransposedUnit, N, K, 4302);
    }

    @Test
    public void testLowerRightTransposed() throws TornadoExecutionPlanException {
        check("mdxTrsmLRT", TestTileMathDxBlas::lowerRightTransposed, K, N, 4303);
    }

    @Test
    public void testUpperRight() throws TornadoExecutionPlanException {
        check("mdxTrsmUR", TestTileMathDxBlas::upperRight, K, N, 4304);
    }

    @Test
    public void testTriangles() throws TornadoExecutionPlanException {
        var random = new Random(4305);
        FloatArray a = random(N * K, random);
        FloatArray lower = new FloatArray(N * K);
        FloatArray upper = new FloatArray(N * K);
        WorkerGrid1D worker = new WorkerGrid1D(1);
        worker.setLocalWork(1, 1, 1);
        TaskGraph graph = new TaskGraph("mdxTri") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a) //
                .task("k", TestTileMathDxBlas::triangles, new TileContext(), a, lower, upper) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, lower, upper);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(new GridScheduler("mdxTri.k", worker)).execute();
        }
        for (int i = 0; i < N; i++) {
            for (int j = 0; j < K; j++) {
                float v = a.get(i * K + j);
                assertEquals(j <= i ? v : 0.0f, lower.get(i * K + j), "tril (" + i + "," + j + ")");
                assertEquals(j >= i ? v : 0.0f, upper.get(i * K + j), "triu (" + i + "," + j + ")");
            }
        }
    }
}
