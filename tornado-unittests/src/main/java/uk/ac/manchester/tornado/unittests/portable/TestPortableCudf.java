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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.Comparator;
import java.util.Random;
import java.util.TreeMap;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.portable.PortableCudf;
import uk.ac.manchester.tornado.portable.PortableGraph;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * The portable (KernelContext) versions of the cuDF tasks, checked against plain Java on whatever
 * device the run selects. Sizes are deliberately not multiples of the work-group size, and the
 * live row count is below the capacity, to exercise the padding paths.
 *
 * <pre>
 * tornado-test -V uk.ac.manchester.tornado.unittests.portable.TestPortableCudf
 * </pre>
 */
public class TestPortableCudf extends TornadoTestBase {

    private static final int CAPACITY = 100_003;
    private static final int N = 99_871;

    private static IntArray meta(int n, int second) {
        IntArray m = new IntArray(2);
        m.set(0, n);
        m.set(1, second);
        return m;
    }

    private static void run(TaskGraph graph, GridScheduler grid) throws TornadoExecutionPlanException {
        ImmutableTaskGraph itg = graph.snapshot();
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(itg)) {
            plan.withGridScheduler(grid).execute();
        }
    }

    private static IntArray randomInts(Random r, int size, int bound, boolean signed) {
        IntArray a = new IntArray(size);
        for (int i = 0; i < size; i++) {
            a.set(i, signed ? r.nextInt(2 * bound) - bound : r.nextInt(bound));
        }
        return a;
    }

    @Test
    public void testSortedOrderStable() throws TornadoExecutionPlanException {
        Random r = new Random(1);
        IntArray keys = randomInts(r, CAPACITY, 1000, true);
        keys.set(3, Integer.MIN_VALUE);
        keys.set(4, Integer.MAX_VALUE);
        IntArray order = new IntArray(CAPACITY);
        IntArray meta = meta(N, 0);

        TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys);
        GridScheduler grid = new GridScheduler();
        PortableGraph pg = new PortableGraph(g, grid, "so");
        PortableCudf.bindMeta(pg, meta);
        PortableCudf.sortedOrder(pg, meta, CAPACITY, keys, order);
        g.transferToHost(DataTransferMode.EVERY_EXECUTION, order);
        run(g, grid);

        Integer[] expected = IntStream.range(0, N).boxed().toArray(Integer[]::new);
        Arrays.sort(expected, Comparator.comparingInt(keys::get)); // stable
        for (int i = 0; i < N; i++) {
            assertEquals(expected[i].intValue(), order.get(i), "order at " + i);
        }
    }

    @Test
    public void testSortKeysLong() throws TornadoExecutionPlanException {
        Random r = new Random(2);
        LongArray keys = new LongArray(CAPACITY);
        for (int i = 0; i < CAPACITY; i++) {
            keys.set(i, r.nextLong());
        }
        keys.set(0, Long.MIN_VALUE);
        keys.set(1, Long.MAX_VALUE);
        LongArray out = new LongArray(CAPACITY);
        IntArray meta = meta(N, 0);

        TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys);
        GridScheduler grid = new GridScheduler();
        PortableGraph pg = new PortableGraph(g, grid, "sk");
        PortableCudf.bindMeta(pg, meta);
        PortableCudf.sortKeys(pg, meta, CAPACITY, keys, out);
        g.transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        run(g, grid);

        long[] expected = Arrays.copyOf(keys.toHeapArray(), N);
        Arrays.sort(expected);
        assertArrayEquals(expected, Arrays.copyOf(out.toHeapArray(), N));
    }

    @Test
    public void testSortedOrderMultiDescending() throws TornadoExecutionPlanException {
        Random r = new Random(3);
        int stride = CAPACITY;
        IntArray keys = new IntArray(2 * stride);
        for (int i = 0; i < 2 * stride; i++) {
            keys.set(i, r.nextInt(20) - 10);
        }
        IntArray order = new IntArray(CAPACITY);
        IntArray meta = meta(N, 0);

        TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys);
        GridScheduler grid = new GridScheduler();
        PortableGraph pg = new PortableGraph(g, grid, "sm");
        PortableCudf.bindMeta(pg, meta);
        PortableCudf.sortedOrderMulti(pg, meta, CAPACITY, 2, 0b10, keys, stride, order); // col0 asc, col1 desc
        g.transferToHost(DataTransferMode.EVERY_EXECUTION, order);
        run(g, grid);

        Integer[] expected = IntStream.range(0, N).boxed().toArray(Integer[]::new);
        Arrays.sort(expected, Comparator.<Integer> comparingInt(i -> keys.get(i)).thenComparing(i -> -keys.get(stride + i)));
        for (int i = 0; i < N; i++) {
            assertEquals(expected[i].intValue(), order.get(i), "order at " + i);
        }
    }

    @Test
    public void testGroupAggregateAllOps() throws TornadoExecutionPlanException {
        Random r = new Random(4);
        int columns = 2;
        IntArray keys = randomInts(r, CAPACITY, 500, true);
        DoubleArray values = new DoubleArray(columns * CAPACITY);
        for (int i = 0; i < values.getSize(); i++) {
            values.set(i, r.nextInt(1000) / 8.0);
        }
        for (int agg = 0; agg <= 4; agg++) {
            IntArray outKeys = new IntArray(CAPACITY);
            DoubleArray outResults = new DoubleArray(columns * CAPACITY);
            IntArray outGroups = new IntArray(1);
            IntArray meta = meta(N, 0);

            TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys, values);
            GridScheduler grid = new GridScheduler();
            PortableGraph pg = new PortableGraph(g, grid, "ga");
            PortableCudf.bindMeta(pg, meta);
            PortableCudf.groupAggregate(pg, meta, CAPACITY, columns, agg, keys, values, CAPACITY, outKeys, outResults, outGroups);
            g.transferToHost(DataTransferMode.EVERY_EXECUTION, outKeys, outResults, outGroups);
            run(g, grid);

            TreeMap<Integer, double[]>[] ref = reference(keys, values, columns, agg);
            assertEquals(ref[0].size(), outGroups.get(0), "groups for agg " + agg);
            int gi = 0;
            for (int key : ref[0].keySet()) {
                assertEquals(key, outKeys.get(gi), "key of group " + gi);
                for (int c = 0; c < columns; c++) {
                    assertEquals(ref[c].get(key)[0], outResults.get(c * CAPACITY + gi), 1e-9, "agg " + agg + " col " + c + " group " + gi);
                }
                gi++;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static TreeMap<Integer, double[]>[] reference(IntArray keys, DoubleArray values, int columns, int agg) {
        TreeMap<Integer, double[]>[] maps = new TreeMap[columns];
        for (int c = 0; c < columns; c++) {
            maps[c] = new TreeMap<>();
            for (int i = 0; i < N; i++) {
                double v = values.get(c * CAPACITY + i);
                double[] acc = maps[c].computeIfAbsent(keys.get(i), k -> new double[] { agg == 1 ? Double.MAX_VALUE : agg == 2 ? -Double.MAX_VALUE : 0.0, 0 });
                switch (agg) {
                    case 1 -> acc[0] = Math.min(acc[0], v);
                    case 2 -> acc[0] = Math.max(acc[0], v);
                    default -> acc[0] += v;
                }
                acc[1]++;
            }
            for (double[] acc : maps[c].values()) {
                if (agg == 3) {
                    acc[0] /= acc[1];
                } else if (agg == 4) {
                    acc[0] = acc[1];
                }
            }
        }
        return maps;
    }

    @Test
    public void testGroupAggregateLongs() throws TornadoExecutionPlanException {
        Random r = new Random(5);
        int stride = CAPACITY;
        LongArray keys = new LongArray(2 * stride);
        for (int i = 0; i < stride; i++) {
            keys.set(i, r.nextInt(30) * 1_000_000_000_000L);
            keys.set(stride + i, r.nextInt(7) - 3);
        }
        DoubleArray values = new DoubleArray(stride);
        for (int i = 0; i < stride; i++) {
            values.set(i, r.nextInt(100));
        }
        LongArray outKeys = new LongArray(2 * stride);
        DoubleArray outResults = new DoubleArray(stride);
        IntArray outGroups = new IntArray(1);
        IntArray meta = meta(N, 0);

        TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys, values);
        GridScheduler grid = new GridScheduler();
        PortableGraph pg = new PortableGraph(g, grid, "gl");
        PortableCudf.bindMeta(pg, meta);
        PortableCudf.groupAggregateLongs(pg, meta, CAPACITY, 2, 1, 0, keys, values, stride, outKeys, outResults, outGroups);
        g.transferToHost(DataTransferMode.EVERY_EXECUTION, outKeys, outResults, outGroups);
        run(g, grid);

        TreeMap<String, Double> ref = new TreeMap<>();
        for (int i = 0; i < N; i++) {
            ref.merge(String.format("%020d|%03d", keys.get(i), keys.get(stride + i) + 100), values.get(i), Double::sum);
        }
        assertEquals(ref.size(), outGroups.get(0));
        int gi = 0;
        for (var e : ref.entrySet()) {
            String k = String.format("%020d|%03d", outKeys.get(gi), outKeys.get(stride + gi) + 100);
            assertEquals(e.getKey(), k, "group " + gi);
            assertEquals(e.getValue(), outResults.get(gi), 1e-9);
            gi++;
        }
    }

    @Test
    public void testRunningSumAndReduce() throws TornadoExecutionPlanException {
        Random r = new Random(6);
        DoubleArray values = new DoubleArray(CAPACITY);
        for (int i = 0; i < CAPACITY; i++) {
            values.set(i, r.nextDouble() - 0.25);
        }
        DoubleArray running = new DoubleArray(CAPACITY);
        DoubleArray sum = new DoubleArray(1);
        DoubleArray min = new DoubleArray(1);
        DoubleArray max = new DoubleArray(1);
        DoubleArray mean = new DoubleArray(1);
        IntArray meta = meta(N, 0);

        TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, values);
        GridScheduler grid = new GridScheduler();
        PortableGraph pg = new PortableGraph(g, grid, "rs");
        PortableCudf.bindMeta(pg, meta);
        PortableCudf.runningSum(pg, meta, CAPACITY, values, running);
        PortableCudf.reduce(pg, meta, CAPACITY, 0, values, sum);
        PortableCudf.reduce(pg, meta, CAPACITY, 1, values, min);
        PortableCudf.reduce(pg, meta, CAPACITY, 2, values, max);
        PortableCudf.reduce(pg, meta, CAPACITY, 3, values, mean);
        g.transferToHost(DataTransferMode.EVERY_EXECUTION, running, sum, min, max, mean);
        run(g, grid);

        double acc = 0;
        double mn = Double.MAX_VALUE;
        double mx = -Double.MAX_VALUE;
        for (int i = 0; i < N; i++) {
            acc += values.get(i);
            mn = Math.min(mn, values.get(i));
            mx = Math.max(mx, values.get(i));
            assertEquals(acc, running.get(i), 1e-8 * Math.max(1, Math.abs(acc)), "running at " + i);
        }
        assertEquals(acc, sum.get(0), 1e-8 * Math.abs(acc));
        assertEquals(mn, min.get(0), 0.0);
        assertEquals(mx, max.get(0), 0.0);
        assertEquals(acc / N, mean.get(0), 1e-12);
    }

    @Test
    public void testSelectedIndices() throws TornadoExecutionPlanException {
        Random r = new Random(7);
        ByteArray mask = new ByteArray(CAPACITY);
        for (int i = 0; i < CAPACITY; i++) {
            mask.set(i, (byte) (r.nextInt(3) == 0 ? 1 : 0));
        }
        IntArray out = new IntArray(CAPACITY);
        IntArray count = new IntArray(1);
        IntArray meta = meta(N, 0);

        TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, mask);
        GridScheduler grid = new GridScheduler();
        PortableGraph pg = new PortableGraph(g, grid, "si");
        PortableCudf.bindMeta(pg, meta);
        PortableCudf.selectedIndices(pg, meta, CAPACITY, CAPACITY, mask, out, count);
        g.transferToHost(DataTransferMode.EVERY_EXECUTION, out, count);
        run(g, grid);

        int[] expected = IntStream.range(0, N).filter(i -> mask.get(i) != 0).toArray();
        assertEquals(expected.length, count.get(0));
        assertArrayEquals(expected, Arrays.copyOf(out.toHeapArray(), expected.length));
    }

    @Test
    public void testContainedInIntAndLong() throws TornadoExecutionPlanException {
        Random r = new Random(8);
        int setCapacity = 5_000;
        int setSize = 4_321;
        IntArray keys = randomInts(r, CAPACITY, 20_000, true);
        IntArray set = randomInts(r, setCapacity, 20_000, true);
        LongArray lkeys = new LongArray(CAPACITY);
        LongArray lset = new LongArray(setCapacity);
        for (int i = 0; i < CAPACITY; i++) {
            lkeys.set(i, keys.get(i) * 4_000_000_000L);
        }
        for (int i = 0; i < setCapacity; i++) {
            lset.set(i, set.get(i) * 4_000_000_000L);
        }
        ByteArray mask = new ByteArray(CAPACITY);
        ByteArray lmask = new ByteArray(CAPACITY);
        IntArray meta = meta(N, setSize);

        TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys, set, lkeys, lset);
        GridScheduler grid = new GridScheduler();
        PortableGraph pg = new PortableGraph(g, grid, "ci");
        PortableCudf.bindMeta(pg, meta);
        PortableCudf.containedIn(pg, meta, CAPACITY, setCapacity, keys, set, mask);
        PortableCudf.containedIn(pg, meta, CAPACITY, setCapacity, lkeys, lset, lmask);
        g.transferToHost(DataTransferMode.EVERY_EXECUTION, mask, lmask);
        run(g, grid);

        java.util.Set<Integer> s = new java.util.HashSet<>();
        for (int i = 0; i < setSize; i++) {
            s.add(set.get(i));
        }
        for (int i = 0; i < N; i++) {
            byte want = (byte) (s.contains(keys.get(i)) ? 1 : 0);
            assertEquals(want, mask.get(i), "int mask at " + i);
            assertEquals(want, lmask.get(i), "long mask at " + i);
        }
    }

    @Test
    public void testRowCountChangesBetweenExecutions() throws TornadoExecutionPlanException {
        Random r = new Random(9);
        IntArray keys = randomInts(r, CAPACITY, 1 << 29, true);
        IntArray out = new IntArray(CAPACITY);
        IntArray meta = meta(N, 0);

        TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys);
        GridScheduler grid = new GridScheduler();
        PortableGraph pg = new PortableGraph(g, grid, "rc");
        PortableCudf.bindMeta(pg, meta);
        PortableCudf.sortKeys(pg, meta, CAPACITY, keys, out);
        g.transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.withGridScheduler(grid);
            for (int n : new int[] { N, 1, 0, 257, CAPACITY }) {
                meta.set(0, n);
                plan.execute();
                int[] expected = Arrays.copyOf(keys.toHeapArray(), n);
                Arrays.sort(expected);
                assertArrayEquals(expected, Arrays.copyOf(out.toHeapArray(), n), "n = " + n);
            }
        }
    }
}
