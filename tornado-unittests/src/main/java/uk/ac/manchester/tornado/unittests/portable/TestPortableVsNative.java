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
import java.util.Random;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.cudf.Cudf;
import uk.ac.manchester.tornado.cudf.enums.CudfAggregation;
import uk.ac.manchester.tornado.cuvs.CuVS;
import uk.ac.manchester.tornado.portable.Capabilities;
import uk.ac.manchester.tornado.portable.Capabilities.Tier;
import uk.ac.manchester.tornado.portable.PortableCuVS;
import uk.ac.manchester.tornado.portable.PortableCudf;
import uk.ac.manchester.tornado.portable.PortableGraph;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;
import uk.ac.manchester.tornado.unittests.common.TornadoVMCUDANotSupported;

/**
 * Tier B against tier A: the portable task and the native library task run on the same input in
 * the same plan and must agree -- bit for bit on integer results, to rounding on sums. Runs only
 * where the device has the native library (RAPIDS on CUDA, ROCm-DS on HIP), and also checks that
 * {@link Capabilities} says so.
 *
 * <pre>
 * tornado-test -V uk.ac.manchester.tornado.unittests.portable.TestPortableVsNative
 * </pre>
 */
public class TestPortableVsNative extends TornadoTestBase {

    private static final int N = 200_000;

    private TornadoDevice device() {
        return getTornadoRuntime().getDefaultDevice();
    }

    private void requireNativeCudf() {
        if (Capabilities.cudf(device()) != Tier.NATIVE) {
            throw new TornadoVMCUDANotSupported("no native cuDF provider for " + device().getDeviceName());
        }
    }

    private static IntArray meta(int n, int second) {
        IntArray m = new IntArray(2);
        m.set(0, n);
        m.set(1, second);
        return m;
    }

    @Test
    public void testSortedOrderMatchesCudf() throws TornadoExecutionPlanException {
        requireNativeCudf();
        Random r = new Random(30);
        IntArray keys = new IntArray(N);
        for (int i = 0; i < N; i++) {
            keys.set(i, r.nextInt(5000) - 2500);
        }
        IntArray nativeOrder = new IntArray(N);
        IntArray portableOrder = new IntArray(N);
        IntArray meta = meta(N, 0);

        TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys) //
                .libraryTask("cudf", Cudf::sortedOrder, N, keys, nativeOrder);
        GridScheduler grid = new GridScheduler();
        PortableGraph pg = new PortableGraph(g, grid, "so");
        PortableCudf.bindMeta(pg, meta);
        PortableCudf.sortedOrder(pg, meta, N, keys, portableOrder);
        g.transferToHost(DataTransferMode.EVERY_EXECUTION, nativeOrder, portableOrder);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.withGridScheduler(grid).execute();
        }
        // both stable, so the permutations are identical
        assertArrayEquals(nativeOrder.toHeapArray(), portableOrder.toHeapArray());
    }

    @Test
    public void testGroupAggregateMatchesCudf() throws TornadoExecutionPlanException {
        requireNativeCudf();
        Random r = new Random(31);
        IntArray keys = new IntArray(N);
        DoubleArray values = new DoubleArray(N);
        for (int i = 0; i < N; i++) {
            keys.set(i, r.nextInt(1000));
            values.set(i, r.nextInt(64) / 4.0);
        }
        for (CudfAggregation agg : CudfAggregation.values()) {
            IntArray nk = new IntArray(N);
            DoubleArray nr = new DoubleArray(N);
            IntArray ng = new IntArray(1);
            IntArray pk = new IntArray(N);
            DoubleArray pr = new DoubleArray(N);
            IntArray pgc = new IntArray(1);
            IntArray meta = meta(N, 0);
            TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, keys, values) //
                    .libraryTask("cudf", Cudf::groupAggregate, N, 1, agg.code(), keys, values, nk, nr, ng);
            GridScheduler grid = new GridScheduler();
            PortableGraph pg = new PortableGraph(g, grid, "ga");
            PortableCudf.bindMeta(pg, meta);
            PortableCudf.groupAggregate(pg, meta, N, 1, agg.code(), keys, values, N, pk, pr, pgc);
            g.transferToHost(DataTransferMode.EVERY_EXECUTION, nk, nr, ng, pk, pr, pgc);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
                plan.withGridScheduler(grid).execute();
            }
            int groups = ng.get(0);
            assertEquals(groups, pgc.get(0), agg + " group count");
            // cuDF's group order is unspecified: index its result by key
            double[] byKey = new double[1000];
            for (int i = 0; i < groups; i++) {
                byKey[nk.get(i)] = nr.get(i);
            }
            for (int i = 0; i < groups; i++) {
                assertEquals(byKey[pk.get(i)], pr.get(i), 1e-9, agg + " key " + pk.get(i));
            }
        }
    }

    @Test
    public void testSelectedIndicesAndContainedInMatchCudf() throws TornadoExecutionPlanException {
        requireNativeCudf();
        Random r = new Random(32);
        ByteArray mask = new ByteArray(N);
        LongArray keys = new LongArray(N);
        int setSize = 7_777;
        LongArray set = new LongArray(setSize);
        for (int i = 0; i < N; i++) {
            mask.set(i, (byte) r.nextInt(2));
            keys.set(i, r.nextInt(100_000) * 3_000_000_000L);
        }
        for (int i = 0; i < setSize; i++) {
            set.set(i, r.nextInt(100_000) * 3_000_000_000L);
        }
        IntArray ni = new IntArray(N);
        IntArray nc = new IntArray(1);
        IntArray pi = new IntArray(N);
        IntArray pc = new IntArray(1);
        ByteArray nm = new ByteArray(N);
        ByteArray pm = new ByteArray(N);
        int[] sizes = { N, setSize };
        IntArray meta = meta(N, setSize);

        TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, mask, keys, set) //
                .libraryTask("sel", Cudf::selectedIndices, N, N, mask, ni, nc) //
                .libraryTask("in", Cudf::containedIn, sizes, keys, set, nm);
        GridScheduler grid = new GridScheduler();
        PortableGraph pg = new PortableGraph(g, grid, "si");
        PortableCudf.bindMeta(pg, meta);
        PortableCudf.selectedIndices(pg, meta, N, N, mask, pi, pc);
        PortableCudf.containedIn(pg, meta, N, setSize, keys, set, pm);
        g.transferToHost(DataTransferMode.EVERY_EXECUTION, ni, nc, pi, pc, nm, pm);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.withGridScheduler(grid).execute();
        }
        assertEquals(nc.get(0), pc.get(0));
        assertArrayEquals(Arrays.copyOf(ni.toHeapArray(), nc.get(0)), Arrays.copyOf(pi.toHeapArray(), pc.get(0)));
        assertArrayEquals(nm.toHeapArray(), pm.toHeapArray());
    }

    @Test
    public void testBruteForceKnnMatchesCuVS() throws TornadoExecutionPlanException {
        if (Capabilities.cuvs(device()) != Tier.NATIVE) {
            throw new TornadoVMCUDANotSupported("no native cuVS provider for " + device().getDeviceName());
        }
        int rows = 20_000;
        int queries = 1_000;
        int dim = 64;
        int k = 16;
        Random r = new Random(33);
        FloatArray data = new FloatArray(rows * dim);
        FloatArray q = new FloatArray(queries * dim);
        for (int i = 0; i < data.getSize(); i++) {
            data.set(i, r.nextFloat());
        }
        for (int i = 0; i < q.getSize(); i++) {
            q.set(i, r.nextFloat());
        }
        LongArray nId = new LongArray(queries * k);
        FloatArray nD = new FloatArray(queries * k);
        LongArray pId = new LongArray(queries * k);
        FloatArray pD = new FloatArray(queries * k);
        TaskGraph g = new TaskGraph("p").transferToDevice(DataTransferMode.EVERY_EXECUTION, data, q) //
                .libraryTask("knn", CuVS::bruteForceKnn, data, rows, dim, q, queries, k, 0, nId, nD);
        GridScheduler grid = new GridScheduler();
        PortableCuVS.bruteForceKnn(new PortableGraph(g, grid, "pk"), data, rows, dim, q, queries, k, 0, pId, pD);
        g.transferToHost(DataTransferMode.EVERY_EXECUTION, nId, nD, pId, pD);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.withGridScheduler(grid).execute();
        }
        int sameIds = 0;
        for (int i = 0; i < queries * k; i++) {
            assertEquals(nD.get(i), pD.get(i), 1e-3f * Math.max(1f, nD.get(i)), "distance at " + i);
            if (nId.get(i) == pId.get(i)) {
                sameIds++;
            }
        }
        // ids agree except where float distances tie or differ in the last bits
        assertEquals(1.0, sameIds / (double) (queries * k), 0.01);
    }

    @Test
    public void testCapabilitiesReport() {
        TornadoDevice d = device();
        String line = Capabilities.describe(d);
        if (getTornadoRuntime().getDefaultDevice().getTornadoVMBackend().name().equals("OPENCL")) {
            assertEquals(Tier.PORTABLE, Capabilities.cudf(d), line);
            assertEquals(Tier.PORTABLE, Capabilities.cuvs(d), line);
        }
        assertEquals(true, Capabilities.subgroupWidth(d) == 32 || Capabilities.subgroupWidth(d) == 64, line);
        System.out.println("    " + line);
    }
}
