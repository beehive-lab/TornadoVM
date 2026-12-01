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
package uk.ac.manchester.tornado.unittests.portable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.portable.PortableCuVS;
import uk.ac.manchester.tornado.portable.PortableGraph;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * The portable cuVS tasks against a Java brute force, for every metric. Distances are compared
 * per rank (ties may order ids differently), ids where the distance is unique.
 *
 * <pre>
 * tornado-test -V uk.ac.manchester.tornado.unittests.portable.TestPortableCuVS
 * </pre>
 */
public class TestPortableCuVS extends TornadoTestBase {

    private static final int ROWS = 3_001;
    private static final int QUERIES = 517;
    private static final int DIM = 37;
    private static final int K = 10;

    private static FloatArray random(Random r, int size) {
        FloatArray a = new FloatArray(size);
        for (int i = 0; i < size; i++) {
            a.set(i, r.nextFloat() * 2 - 1);
        }
        return a;
    }

    /** Distance in the metric's output units (cuVS codes). */
    private static float distance(FloatArray a, int ai, FloatArray b, int bi, int metric) {
        double acc = 0;
        double na = 0;
        double nb = 0;
        for (int c = 0; c < DIM; c++) {
            double x = a.get(ai * DIM + c);
            double y = b.get(bi * DIM + c);
            switch (metric) {
                case 3 -> acc += Math.abs(x - y);
                case 2, 6 -> {
                    acc += x * y;
                    na += x * x;
                    nb += y * y;
                }
                default -> acc += (x - y) * (x - y);
            }
        }
        return (float) switch (metric) {
            case 1 -> Math.sqrt(acc);
            case 2 -> 1 - acc / (Math.sqrt(na) * Math.sqrt(nb));
            default -> acc;
        };
    }

    private void check(int metric) throws TornadoExecutionPlanException {
        Random r = new Random(10 + metric);
        FloatArray data = random(r, ROWS * DIM);
        FloatArray queries = random(r, QUERIES * DIM);
        LongArray ids = new LongArray(QUERIES * K);
        FloatArray dists = new FloatArray(QUERIES * K);

        TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, data, queries);
        GridScheduler grid = new GridScheduler();
        PortableCuVS.bruteForceKnn(new PortableGraph(g, grid, "knn"), data, ROWS, DIM, queries, QUERIES, K, metric, ids, dists);
        g.transferToHost(DataTransferMode.EVERY_EXECUTION, ids, dists);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.withGridScheduler(grid).execute();
        }

        boolean larger = metric == 6;
        for (int q = 0; q < QUERIES; q++) {
            float[] all = new float[ROWS];
            for (int i = 0; i < ROWS; i++) {
                all[i] = distance(queries, q, data, i, metric);
            }
            float[] sorted = all.clone();
            Arrays.sort(sorted);
            for (int s = 0; s < K; s++) {
                float want = larger ? sorted[ROWS - 1 - s] : sorted[s];
                float got = dists.get(q * K + s);
                assertEquals(want, got, 1e-4f * Math.max(1f, Math.abs(want)), "metric " + metric + " query " + q + " rank " + s);
                int id = (int) ids.get(q * K + s);
                assertTrue(id >= 0 && id < ROWS);
                assertEquals(all[id], got, 1e-4f * Math.max(1f, Math.abs(got)), "id " + id + " has the distance reported for it");
            }
        }
    }

    @Test
    public void testLargestFiniteDistanceIsANeighbour() throws TornadoExecutionPlanException {
        // an empty top-k slot is +inf, so a distance of Float.MAX_VALUE still enters the result
        FloatArray data = new FloatArray(1);
        data.set(0, Float.MAX_VALUE);
        FloatArray query = new FloatArray(1);
        LongArray ids = new LongArray(1);
        FloatArray dists = new FloatArray(1);
        TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, data, query);
        GridScheduler grid = new GridScheduler();
        PortableCuVS.bruteForceKnn(new PortableGraph(g, grid, "knn"), data, 1, 1, query, 1, 1, 3, ids, dists);
        g.transferToHost(DataTransferMode.EVERY_EXECUTION, ids, dists);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.withGridScheduler(grid).execute();
        }
        assertEquals(0L, ids.get(0));
        assertEquals(Float.MAX_VALUE, dists.get(0));
    }

    @Test
    public void testL2Expanded() throws TornadoExecutionPlanException {
        check(0);
    }

    @Test
    public void testL2Sqrt() throws TornadoExecutionPlanException {
        check(1);
    }

    @Test
    public void testCosine() throws TornadoExecutionPlanException {
        check(2);
    }

    @Test
    public void testL1() throws TornadoExecutionPlanException {
        check(3);
    }

    @Test
    public void testInnerProduct() throws TornadoExecutionPlanException {
        check(6);
    }

    @Test
    public void testAllNeighborsIncludesSelf() throws TornadoExecutionPlanException {
        Random r = new Random(20);
        FloatArray data = random(r, ROWS * DIM);
        LongArray ids = new LongArray(ROWS * K);
        FloatArray dists = new FloatArray(ROWS * K);
        TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, data);
        GridScheduler grid = new GridScheduler();
        PortableCuVS.allNeighbors(new PortableGraph(g, grid, "an"), data, ROWS, DIM, K, 0, ids, dists);
        g.transferToHost(DataTransferMode.EVERY_EXECUTION, ids, dists);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.withGridScheduler(grid).execute();
        }
        for (int i = 0; i < ROWS; i++) {
            assertEquals(i, ids.get(i * K), "row " + i + " is its own nearest neighbour");
            assertEquals(0f, dists.get(i * K), 1e-6f);
        }
    }
}
