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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.cudf.Cudf;
import uk.ac.manchester.tornado.cudf.enums.CudfAggregation;
import uk.ac.manchester.tornado.runtime.library.LibraryRegistry;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;
import uk.ac.manchester.tornado.unittests.tools.Exceptions.UnsupportedConfigurationException;

/**
 * The cuDF compute library tasks served by tier B (PortableCudfProvider), checked against CPU
 * references. A framework's {@code Cudf.*} task graph is unchanged: on a device without the native
 * library (an AMD GPU without hipDF) the registry hands the task to tier B, and on CUDA these tests force it with
 * {@code tornado.lib.tier=portable}. Each plan runs twice at different live sizes, so the rebinding
 * and the size update between executions are exercised too.
 */
public class TestPortableCudfTasks extends TornadoTestBase {

    private static final int N = 50_000;

    private String previousTier;

    @BeforeEach
    public void forcePortable() {
        previousTier = System.getProperty("tornado.lib.tier");
        System.setProperty("tornado.lib.tier", "portable");
    }

    @AfterEach
    public void restoreTier() {
        if (previousTier == null) {
            System.clearProperty("tornado.lib.tier");
        } else {
            System.setProperty("tornado.lib.tier", previousTier);
        }
    }

    private static TornadoDevice device() {
        return getTornadoRuntime().getDefaultDevice();
    }

    private static void requireTierB(String function) {
        if (!LibraryRegistry.isSupported(Cudf.LIBRARY_NAME, function, device())) {
            throw new UnsupportedConfigurationException("no provider of cuDF " + function + " on this device (tier B runs on CUDA and HIP devices)");
        }
    }

    @Test
    public void testSortKeys() throws TornadoExecutionPlanException {
        requireTierB("sortKeys");
        Random r = new Random(1);
        IntArray keys = new IntArray(N);
        LongArray longKeys = new LongArray(N);
        for (int i = 0; i < N; i++) {
            keys.set(i, r.nextInt() >> 1);
            longKeys.set(i, r.nextLong());
        }
        IntArray out = new IntArray(N);
        LongArray longOut = new LongArray(N);
        int[] size = { N };
        TaskGraph g = new TaskGraph("sk").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys, longKeys) //
                .libraryTask("i", Cudf::sortKeys, size, keys, out) //
                .libraryTask("l", Cudf::sortKeys, size, longKeys, longOut) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out, longOut);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            for (int live : new int[] { N, 12_345 }) {
                size[0] = live;
                plan.execute();
                int[] expected = Arrays.copyOf(keys.toHeapArray(), live);
                Arrays.sort(expected);
                assertArrayEquals(expected, Arrays.copyOf(out.toHeapArray(), live), "INT32, " + live + " rows");
                long[] expectedLong = Arrays.copyOf(longKeys.toHeapArray(), live);
                Arrays.sort(expectedLong);
                assertArrayEquals(expectedLong, Arrays.copyOf(longOut.toHeapArray(), live), "INT64, " + live + " rows");
            }
        }
    }

    @Test
    public void testSortedOrderLongs() throws TornadoExecutionPlanException {
        requireTierB("sortedOrderLongs");
        Random r = new Random(2);
        int columns = 2;
        LongArray keys = new LongArray(columns * N);
        for (int i = 0; i < columns * N; i++) {
            keys.set(i, r.nextInt(50));
        }
        IntArray order = new IntArray(N);
        int[] size = { N, columns };
        TaskGraph g = new TaskGraph("sol").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys) //
                .libraryTask("s", Cudf::sortedOrderLongs, size, keys, N, order) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, order);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            for (int live : new int[] { N, 777 }) {
                size[0] = live;
                plan.execute();
                Integer[] expected = new Integer[live];
                for (int i = 0; i < live; i++) {
                    expected[i] = i;
                }
                // stable lexicographic order, column 0 most significant
                Arrays.sort(expected, (a, b) -> {
                    int c = Long.compare(keys.get(a), keys.get(b));
                    return c != 0 ? c : Long.compare(keys.get(N + a), keys.get(N + b));
                });
                for (int i = 0; i < live; i++) {
                    assertEquals(expected[i].intValue(), order.get(i), "row " + i + " of " + live);
                }
            }
        }
    }

    @Test
    public void testSelectedIndicesAndContainedIn() throws TornadoExecutionPlanException {
        requireTierB("selectedIndices");
        requireTierB("containedIn");
        Random r = new Random(3);
        ByteArray mask = new ByteArray(N);
        IntArray keys = new IntArray(N);
        LongArray longKeys = new LongArray(N);
        int setCapacity = 5_000;
        IntArray set = new IntArray(setCapacity);
        LongArray longSet = new LongArray(setCapacity);
        for (int i = 0; i < N; i++) {
            mask.set(i, (byte) r.nextInt(2));
            keys.set(i, r.nextInt(20_000));
            longKeys.set(i, r.nextInt(20_000) * 3_000_000_000L);
        }
        for (int i = 0; i < setCapacity; i++) {
            set.set(i, r.nextInt(20_000));
            longSet.set(i, r.nextInt(20_000) * 3_000_000_000L);
        }
        IntArray indices = new IntArray(N);
        IntArray count = new IntArray(1);
        ByteArray in = new ByteArray(N);
        ByteArray longIn = new ByteArray(N);
        int[] sizes = { N, setCapacity };
        TaskGraph g = new TaskGraph("sel").transferToDevice(DataTransferMode.EVERY_EXECUTION, mask, keys, set, longKeys, longSet) //
                .libraryTask("s", Cudf::selectedIndices, N, N, mask, indices, count) //
                .libraryTask("i", Cudf::containedIn, sizes, keys, set, in) //
                .libraryTask("l", Cudf::containedIn, sizes, longKeys, longSet, longIn) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, indices, count, in, longIn);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            for (int setSize : new int[] { setCapacity, 1_000 }) {
                sizes[1] = setSize;
                plan.execute();
                int expectedCount = 0;
                for (int i = 0; i < N; i++) {
                    if (mask.get(i) != 0) {
                        assertEquals(i, indices.get(expectedCount), "selected position " + expectedCount);
                        expectedCount++;
                    }
                }
                assertEquals(expectedCount, count.get(0));
                java.util.Set<Integer> s = new java.util.HashSet<>();
                java.util.Set<Long> ls = new java.util.HashSet<>();
                for (int i = 0; i < setSize; i++) {
                    s.add(set.get(i));
                    ls.add(longSet.get(i));
                }
                for (int i = 0; i < N; i++) {
                    assertEquals(s.contains(keys.get(i)) ? 1 : 0, in.get(i), "INT32 key " + i + ", set of " + setSize);
                    assertEquals(ls.contains(longKeys.get(i)) ? 1 : 0, longIn.get(i), "INT64 key " + i + ", set of " + setSize);
                }
            }
        }
    }

    @Test
    public void testGroupAggregate() throws TornadoExecutionPlanException {
        requireTierB("groupAggregate");
        Random r = new Random(4);
        int columns = 2;
        IntArray keys = new IntArray(N);
        DoubleArray values = new DoubleArray(columns * N);
        for (int i = 0; i < N; i++) {
            keys.set(i, r.nextInt(300) - 150);
        }
        for (int i = 0; i < columns * N; i++) {
            values.set(i, r.nextInt(1000) / 8.0);
        }
        for (CudfAggregation aggregation : new CudfAggregation[] { CudfAggregation.SUM, CudfAggregation.MAX, CudfAggregation.COUNT }) {
            IntArray outKeys = new IntArray(N);
            DoubleArray outResults = new DoubleArray(columns * N);
            IntArray outGroups = new IntArray(1);
            TaskGraph g = new TaskGraph("ga").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys, values) //
                    .libraryTask("g", Cudf::groupAggregate, N, columns, aggregation.code(), keys, values, outKeys, outResults, outGroups) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, outKeys, outResults, outGroups);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
                plan.execute();
            }
            for (int c = 0; c < columns; c++) {
                TreeMap<Integer, Double> expected = new TreeMap<>();
                for (int i = 0; i < N; i++) {
                    double v = values.get(c * N + i);
                    expected.merge(keys.get(i), aggregation == CudfAggregation.COUNT ? 1.0 : v,
                            aggregation == CudfAggregation.MAX ? Math::max : Double::sum);
                }
                assertEquals(expected.size(), outGroups.get(0), aggregation + " group count");
                Map<Integer, Double> actual = new TreeMap<>();
                for (int gIndex = 0; gIndex < outGroups.get(0); gIndex++) {
                    actual.put(outKeys.get(gIndex), outResults.get(c * N + gIndex));
                }
                for (Map.Entry<Integer, Double> e : expected.entrySet()) {
                    assertEquals(e.getValue(), actual.get(e.getKey()), 1e-6 * Math.max(1, Math.abs(e.getValue())), aggregation + " column " + c + " key " + e.getKey());
                }
            }
        }
    }

    @Test
    public void testGroupAggregateLongs() throws TornadoExecutionPlanException {
        requireTierB("groupAggregateLongs");
        Random r = new Random(5);
        int keyColumns = 2;
        int valueColumns = 1;
        LongArray keys = new LongArray(keyColumns * N);
        DoubleArray values = new DoubleArray(valueColumns * N);
        for (int i = 0; i < keyColumns * N; i++) {
            keys.set(i, r.nextInt(20) * 1_000_000_007L);
        }
        for (int i = 0; i < N; i++) {
            values.set(i, r.nextInt(100));
        }
        LongArray outKeys = new LongArray(keyColumns * N);
        DoubleArray outResults = new DoubleArray(valueColumns * N);
        IntArray outGroups = new IntArray(1);
        int[] size = { N, keyColumns, valueColumns };
        TaskGraph g = new TaskGraph("gal").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys, values) //
                .libraryTask("g", Cudf::groupAggregateLongs, size, CudfAggregation.SUM.code(), keys, values, N, outKeys, outResults, outGroups) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, outKeys, outResults, outGroups);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            for (int live : new int[] { N, 4_321 }) {
                size[0] = live;
                plan.execute();
                TreeMap<String, Double> expected = new TreeMap<>();
                for (int i = 0; i < live; i++) {
                    expected.merge(keys.get(i) + "," + keys.get(N + i), values.get(i), Double::sum);
                }
                assertEquals(expected.size(), outGroups.get(0), "groups of " + live + " rows");
                for (int gIndex = 0; gIndex < outGroups.get(0); gIndex++) {
                    String key = outKeys.get(gIndex) + "," + outKeys.get(N + gIndex);
                    assertEquals(expected.get(key), outResults.get(gIndex), 1e-9, "group " + key);
                }
            }
        }
    }

    @Test
    public void testSelectedIndicesOverCapacityFails() {
        requireTierB("selectedIndices");
        ByteArray mask = new ByteArray(N);
        mask.init((byte) 1);
        int capacity = N / 2;
        IntArray indices = new IntArray(capacity);
        IntArray count = new IntArray(1);
        TaskGraph g = new TaskGraph("over").transferToDevice(DataTransferMode.EVERY_EXECUTION, mask) //
                .libraryTask("s", Cudf::selectedIndices, N, capacity, mask, indices, count) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, indices, count);
        // the native task's contract: a filter larger than its capacity fails rather than truncating
        Exception failure = assertThrows(Exception.class, () -> {
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
                plan.execute();
            }
        });
        String messages = "";
        for (Throwable t = failure; t != null; t = t.getCause()) {
            messages += t.getMessage() + "\n";
        }
        assertTrue(messages.contains("capacity is " + capacity), messages);
    }

    @Test
    public void testMinAndMaxOfInfinities() throws TornadoExecutionPlanException {
        requireTierB("reduce");
        requireTierB("groupAggregate");
        // the seeds of MIN and MAX are neutral: +inf and -inf, not the largest finite doubles
        DoubleArray plus = new DoubleArray(N);
        DoubleArray minus = new DoubleArray(N);
        plus.init(Double.POSITIVE_INFINITY);
        minus.init(Double.NEGATIVE_INFINITY);
        IntArray keys = new IntArray(N);
        for (int i = 0; i < N; i++) {
            keys.set(i, i % 7);
        }
        DoubleArray min = new DoubleArray(1);
        DoubleArray max = new DoubleArray(1);
        IntArray outKeys = new IntArray(N);
        DoubleArray groupMin = new DoubleArray(N);
        IntArray outGroups = new IntArray(1);
        TaskGraph g = new TaskGraph("inf").transferToDevice(DataTransferMode.EVERY_EXECUTION, plus, minus, keys) //
                .libraryTask("mn", Cudf::reduce, N, CudfAggregation.MIN.code(), plus, min) //
                .libraryTask("mx", Cudf::reduce, N, CudfAggregation.MAX.code(), minus, max) //
                .libraryTask("g", Cudf::groupAggregate, N, 1, CudfAggregation.MIN.code(), keys, plus, outKeys, groupMin, outGroups) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, min, max, groupMin, outGroups);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.execute();
        }
        assertEquals(Double.POSITIVE_INFINITY, min.get(0));
        assertEquals(Double.NEGATIVE_INFINITY, max.get(0));
        assertEquals(7, outGroups.get(0));
        for (int i = 0; i < 7; i++) {
            assertEquals(Double.POSITIVE_INFINITY, groupMin.get(i), "group " + i);
        }
    }

    @Test
    public void testSortedOrderReduceAndRunningSum() throws TornadoExecutionPlanException {
        requireTierB("sortedOrder");
        requireTierB("reduce");
        requireTierB("runningSum");
        Random r = new Random(6);
        IntArray keys = new IntArray(N);
        DoubleArray values = new DoubleArray(N);
        for (int i = 0; i < N; i++) {
            keys.set(i, r.nextInt(1000));
            values.set(i, r.nextInt(64) / 4.0);
        }
        IntArray order = new IntArray(N);
        DoubleArray max = new DoubleArray(1);
        DoubleArray running = new DoubleArray(N);
        TaskGraph g = new TaskGraph("so").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys, values) //
                .libraryTask("o", Cudf::sortedOrder, N, keys, order) //
                .libraryTask("m", Cudf::reduce, N, CudfAggregation.MAX.code(), values, max) //
                .libraryTask("r", Cudf::runningSum, N, values, running) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, order, max, running);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.execute();
        }
        Integer[] expected = new Integer[N];
        for (int i = 0; i < N; i++) {
            expected[i] = i;
        }
        Arrays.sort(expected, (a, b) -> Integer.compare(keys.get(a), keys.get(b)));
        double expectedMax = 0;
        double sum = 0;
        for (int i = 0; i < N; i++) {
            assertEquals(expected[i].intValue(), order.get(i), "stable order, row " + i);
            expectedMax = Math.max(expectedMax, values.get(i));
            sum += values.get(i);
            // quarters: every partial sum is exact in double
            assertEquals(sum, running.get(i), 0.0, "running sum " + i);
        }
        assertEquals(expectedMax, max.get(0), 0.0);
    }

    /** Expected groups of one INT32/INT64 key and {@code columns} value columns at stride {@code stride}, for a cuDF aggregation code. */
    private static TreeMap<Long, double[]> expectedGroups(long[] keys, DoubleArray values, int live, int columns, int stride, CudfAggregation aggregation) {
        TreeMap<Long, double[]> acc = new TreeMap<>();
        TreeMap<Long, Integer> rows = new TreeMap<>();
        for (int i = 0; i < live; i++) {
            double[] a = acc.computeIfAbsent(keys[i], k -> {
                double[] init = new double[columns];
                Arrays.fill(init, aggregation == CudfAggregation.MIN ? Double.MAX_VALUE : aggregation == CudfAggregation.MAX ? -Double.MAX_VALUE : 0.0);
                return init;
            });
            rows.merge(keys[i], 1, Integer::sum);
            for (int c = 0; c < columns; c++) {
                double v = values.get(c * stride + i);
                a[c] = switch (aggregation) {
                    case MIN -> Math.min(a[c], v);
                    case MAX -> Math.max(a[c], v);
                    default -> a[c] + v;
                };
            }
        }
        for (Map.Entry<Long, double[]> e : acc.entrySet()) {
            int n = rows.get(e.getKey());
            for (int c = 0; c < columns; c++) {
                if (aggregation == CudfAggregation.MEAN) {
                    e.getValue()[c] /= n;
                } else if (aggregation == CudfAggregation.COUNT) {
                    e.getValue()[c] = n;
                }
            }
        }
        return acc;
    }

    /**
     * groupAggregate over a small key range (the sort-free path) and a wide one (the sorting path),
     * every aggregation: groups in ascending key order, exact results (values are multiples of 1/8).
     */
    @Test
    public void testGroupAggregateSmallAndWideKeyRange() throws TornadoExecutionPlanException {
        requireTierB("groupAggregate");
        int columns = 5;
        for (int spread : new int[] { 1, 977, 4096, 5000, Integer.MAX_VALUE }) {
            Random r = new Random(spread);
            IntArray keys = new IntArray(N);
            long[] k = new long[N];
            DoubleArray values = new DoubleArray(columns * N);
            for (int i = 0; i < N; i++) {
                int key = spread == Integer.MAX_VALUE ? r.nextInt() : 123_456 + r.nextInt(spread);
                keys.set(i, key);
                k[i] = key;
            }
            for (int i = 0; i < columns * N; i++) {
                values.set(i, (r.nextInt(2000) - 1000) / 8.0);
            }
            for (CudfAggregation aggregation : CudfAggregation.values()) {
                IntArray outKeys = new IntArray(N);
                DoubleArray outResults = new DoubleArray(columns * N);
                IntArray outGroups = new IntArray(1);
                TaskGraph g = new TaskGraph("gr").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys, values) //
                        .libraryTask("g", Cudf::groupAggregate, N, columns, aggregation.code(), keys, values, outKeys, outResults, outGroups) //
                        .transferToHost(DataTransferMode.EVERY_EXECUTION, outKeys, outResults, outGroups);
                try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
                    plan.execute();
                }
                TreeMap<Long, double[]> expected = expectedGroups(k, values, N, columns, N, aggregation);
                String what = aggregation + " spread " + spread;
                assertEquals(expected.size(), outGroups.get(0), what + " group count");
                int gIndex = 0;
                for (Map.Entry<Long, double[]> e : expected.entrySet()) {
                    assertEquals((long) e.getKey(), outKeys.get(gIndex), what + " key order at group " + gIndex);
                    for (int c = 0; c < columns; c++) {
                        double want = e.getValue()[c];
                        assertEquals(want, outResults.get(c * N + gIndex), aggregation == CudfAggregation.MEAN ? 1e-12 * Math.max(1, Math.abs(want)) : 0.0,
                                what + " column " + c + " key " + e.getKey());
                    }
                    gIndex++;
                }
            }
        }
    }

    /**
     * groupAggregateLongs with one INT64 key column: a small range far from zero (sort-free), keys at
     * both ends of the INT64 range (sorting), and live sizes N, a part of N, and 0 (no groups).
     */
    @Test
    public void testGroupAggregateLongsOneKeyColumn() throws TornadoExecutionPlanException {
        requireTierB("groupAggregateLongs");
        int valueColumns = 5;
        for (int wide = 0; wide < 2; wide++) {
            Random r = new Random(11 + wide);
            LongArray keys = new LongArray(N);
            long[] k = new long[N];
            DoubleArray values = new DoubleArray(valueColumns * N);
            for (int i = 0; i < N; i++) {
                long key = wide == 1 ? (r.nextBoolean() ? Long.MIN_VALUE + r.nextInt(50) : Long.MAX_VALUE - r.nextInt(50)) : 4_000_000_000_000L + r.nextInt(1000);
                keys.set(i, key);
                k[i] = key;
            }
            for (int i = 0; i < valueColumns * N; i++) {
                values.set(i, r.nextInt(4000) / 8.0);
            }
            LongArray outKeys = new LongArray(N);
            DoubleArray outResults = new DoubleArray(valueColumns * N);
            IntArray outGroups = new IntArray(1);
            int[] size = { N, 1, valueColumns };
            TaskGraph g = new TaskGraph("gl1").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys, values) //
                    .libraryTask("g", Cudf::groupAggregateLongs, size, CudfAggregation.SUM.code(), keys, values, N, outKeys, outResults, outGroups) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, outKeys, outResults, outGroups);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
                for (int live : new int[] { N, 7_777, 0, N }) {
                    size[0] = live;
                    plan.execute();
                    String what = (wide == 1 ? "wide" : "small") + " range, " + live + " rows";
                    TreeMap<Long, double[]> expected = expectedGroups(k, values, live, valueColumns, N, CudfAggregation.SUM);
                    assertEquals(expected.size(), outGroups.get(0), what + ": group count");
                    int gIndex = 0;
                    for (Map.Entry<Long, double[]> e : expected.entrySet()) {
                        assertEquals((long) e.getKey(), outKeys.get(gIndex), what + ": key order at group " + gIndex);
                        for (int c = 0; c < valueColumns; c++) {
                            assertEquals(e.getValue()[c], outResults.get(c * N + gIndex), 0.0, what + ": column " + c + " key " + e.getKey());
                        }
                        gIndex++;
                    }
                }
            }
        }
    }

    /**
     * Calls over zero rows run no kernels: a sort leaves its output as it was, a membership test of
     * no keys writes no mask byte, and a selection of no rows reports zero.
     */
    @Test
    public void testZeroRowCallsWriteNothingButCounts() throws TornadoExecutionPlanException {
        requireTierB("sortKeys");
        requireTierB("selectedIndices");
        requireTierB("containedIn");
        int n = 1000;
        LongArray keys = new LongArray(n);
        LongArray sorted = new LongArray(n);
        ByteArray inSet = new ByteArray(n);
        for (int i = 0; i < n; i++) {
            keys.set(i, n - i);
        }
        int[] sortSize = { n };
        int[] probe = { n, n };
        TaskGraph g = new TaskGraph("zero").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys) //
                .libraryTask("s", Cudf::sortKeys, sortSize, keys, sorted) //
                .libraryTask("c", Cudf::containedIn, probe, keys, sorted, inSet) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, sorted, inSet);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.execute();
            assertEquals(1L, sorted.get(0), "sorted");
            assertEquals(1, inSet.get(0), "every key is in its own sorted copy");
            sortSize[0] = 0;
            probe[0] = 0;
            plan.execute();
            assertEquals(1L, sorted.get(0), "a sort of no rows leaves the output");
            assertEquals((long) n, sorted.get(n - 1), "a sort of no rows leaves the output");
            assertEquals(1, inSet.get(0), "a probe of no keys writes no mask byte");
        }
        ByteArray mask = new ByteArray(n);
        IntArray indices = new IntArray(n);
        IntArray count = new IntArray(1);
        count.set(0, 7);
        TaskGraph none = new TaskGraph("zeroSel").transferToDevice(DataTransferMode.FIRST_EXECUTION, mask, count) //
                .libraryTask("i", Cudf::selectedIndices, 0, n, mask, indices, count) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, count);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(none.snapshot())) {
            plan.execute();
            assertEquals(0, count.get(0), "a selection of no rows selects none");
        }
    }
}
