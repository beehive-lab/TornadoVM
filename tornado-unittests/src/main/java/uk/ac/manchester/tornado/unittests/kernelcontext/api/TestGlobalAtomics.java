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
package uk.ac.manchester.tornado.unittests.kernelcontext.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * {@code KernelContext.atomicAdd}, {@code atomicMin} and {@code atomicGetAndAdd} on a global
 * (off-heap) array, spanning MULTIPLE thread blocks -- distinct from {@code TestAtomicRmw}/
 * {@code TestAtomicRmw2D}, whose atomics all target one shared-memory slot confined to a SINGLE
 * work-group. {@code atomicCAS}, {@code atomicExchange} and {@code atomicMax} only accept the
 * local-memory {@code int[]} form.
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.kernelcontext.api.TestGlobalAtomics
 * </code>
 */
public class TestGlobalAtomics extends TornadoTestBase {

    private static final int THREADS = 256;
    private static final int BLOCKS = 8;
    private static final int TOTAL = THREADS * BLOCKS;
    private static final int NUM_BUCKETS = 4;

    private static void bucketCountKernel(KernelContext ctx, IntArray buckets) {
        int bucket = ctx.globalIdx % NUM_BUCKETS;
        ctx.atomicAdd(buckets, bucket, 1);
    }

    private static void globalFloatSumKernel(KernelContext ctx, FloatArray accumulator) {
        ctx.atomicAdd(accumulator, 0, 1.5f);
    }

    private static void globalDoubleSumKernel(KernelContext ctx, DoubleArray accumulator) {
        ctx.atomicAdd(accumulator, 0, 1.5);
    }

    private static void bucketMinKernel(KernelContext ctx, IntArray in, IntArray buckets) {
        ctx.atomicMin(buckets, ctx.globalIdx % NUM_BUCKETS, in.get(ctx.globalIdx));
    }

    /** The nearest of a bucket's items: the distance in the high word decides, the item rides along. */
    private static void bucketNearestKernel(KernelContext ctx, IntArray distances, LongArray buckets) {
        int item = ctx.globalIdx;
        ctx.atomicMin(buckets, item % NUM_BUCKETS, ((long) distances.get(item) << 32) | item);
    }

    /** Scatters the items to their buckets' regions, each to a slot it claims from the bucket's counter. */
    private static void bucketScatterKernel(KernelContext ctx, IntArray next, IntArray items) {
        int item = ctx.globalIdx;
        items.set(ctx.atomicGetAndAdd(next, item % NUM_BUCKETS, 1), item);
    }

    private static GridScheduler grid() {
        WorkerGrid worker = new WorkerGrid1D(TOTAL);
        worker.setLocalWork(THREADS, 1, 1);
        return new GridScheduler("s0.t0", worker);
    }

    /** Values of both signs in a scrambled order: 7919 has no factor in common with 2048. */
    private static IntArray scrambled() {
        IntArray values = new IntArray(TOTAL);
        for (int i = 0; i < TOTAL; i++) {
            values.set(i, i * 7919 % TOTAL - TOTAL / 2);
        }
        return values;
    }

    @Test
    public void testGlobalAtomicMinInt() throws TornadoExecutionPlanException {
        IntArray in = scrambled();
        IntArray buckets = new IntArray(NUM_BUCKETS);
        buckets.init(Integer.MAX_VALUE);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, in, buckets) //
                .task("t0", TestGlobalAtomics::bucketMinKernel, new KernelContext(), in, buckets) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, buckets);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withGridScheduler(grid()).execute();
        }

        for (int b = 0; b < NUM_BUCKETS; b++) {
            int expected = Integer.MAX_VALUE;
            for (int i = b; i < TOTAL; i += NUM_BUCKETS) {
                expected = Math.min(expected, in.get(i));
            }
            assertEquals(expected, buckets.get(b), "bucket " + b);
        }
    }

    @Test
    public void testGlobalAtomicMinLongKeepsPairsWhole() throws TornadoExecutionPlanException {
        // OpenCL needs an optional extension for it (cl_khr_int64_extended_atomics), and MSL's returns no value
        assertNotBackend(TornadoVMBackendType.OPENCL, "no 64-bit atomicMin");
        assertNotBackend(TornadoVMBackendType.METAL, "no 64-bit atomicMin");

        IntArray distances = scrambled();
        LongArray buckets = new LongArray(NUM_BUCKETS);
        buckets.init(Long.MAX_VALUE);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, distances, buckets) //
                .task("t0", TestGlobalAtomics::bucketNearestKernel, new KernelContext(), distances, buckets) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, buckets);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withGridScheduler(grid()).execute();
        }

        for (int b = 0; b < NUM_BUCKETS; b++) {
            int nearest = b;
            for (int i = b; i < TOTAL; i += NUM_BUCKETS) {
                nearest = distances.get(i) < distances.get(nearest) ? i : nearest;
            }
            assertEquals(nearest, (int) buckets.get(b), "item of bucket " + b);
            assertEquals(distances.get(nearest), (int) (buckets.get(b) >> 32), "distance of bucket " + b);
        }
    }

    @Test
    public void testGlobalAtomicGetAndAddClaimsEverySlotOnce() throws TornadoExecutionPlanException {
        int perBucket = TOTAL / NUM_BUCKETS;
        IntArray next = new IntArray(NUM_BUCKETS);
        for (int b = 0; b < NUM_BUCKETS; b++) {
            next.set(b, b * perBucket);
        }
        IntArray items = new IntArray(TOTAL);
        items.init(-1);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, next, items) //
                .task("t0", TestGlobalAtomics::bucketScatterKernel, new KernelContext(), next, items) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, next, items);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withGridScheduler(grid()).execute();
        }

        boolean[] seen = new boolean[TOTAL];
        for (int slot = 0; slot < TOTAL; slot++) {
            int item = items.get(slot);
            assertTrue(item >= 0 && !seen[item], "slot " + slot + " holds " + item);
            seen[item] = true;
            assertEquals(slot / perBucket, item % NUM_BUCKETS, "bucket of slot " + slot);
        }
        for (int b = 0; b < NUM_BUCKETS; b++) {
            assertEquals((b + 1) * perBucket, next.get(b), "counter " + b);
        }
    }

    @Test
    public void testGlobalAtomicAddBucketCounts() throws TornadoExecutionPlanException {
        IntArray buckets = new IntArray(NUM_BUCKETS);
        buckets.init(0);
        KernelContext context = new KernelContext();

        WorkerGrid worker = new WorkerGrid1D(TOTAL);
        worker.setLocalWork(THREADS, 1, 1);
        GridScheduler grid = new GridScheduler("s0.t0", worker);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, buckets) //
                .task("t0", TestGlobalAtomics::bucketCountKernel, context, buckets) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, buckets);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withGridScheduler(grid).execute();
        }

        int expectedPerBucket = TOTAL / NUM_BUCKETS;
        for (int b = 0; b < NUM_BUCKETS; b++) {
            assertEquals(expectedPerBucket, buckets.get(b), "bucket " + b);
        }
    }

    @Test
    public void testGlobalAtomicAddFloatAcrossGrid() throws TornadoExecutionPlanException {
        // CUDA has a native atomicAdd(float*, float). OpenCL and Metal use a compare-and-swap loop.
        FloatArray accumulator = new FloatArray(1);
        accumulator.init(0.0f);
        KernelContext context = new KernelContext();

        WorkerGrid worker = new WorkerGrid1D(TOTAL);
        worker.setLocalWork(THREADS, 1, 1);
        GridScheduler grid = new GridScheduler("s0.t0", worker);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, accumulator) //
                .task("t0", TestGlobalAtomics::globalFloatSumKernel, context, accumulator) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, accumulator);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withGridScheduler(grid).execute();
        }

        assertEquals(TOTAL * 1.5f, accumulator.get(0), 1.0f);
    }

    @Test
    public void testGlobalAtomicAddDoubleAcrossGrid() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.METAL, "no double precision");
        DoubleArray accumulator = new DoubleArray(1);
        accumulator.init(0.0);
        KernelContext context = new KernelContext();

        WorkerGrid worker = new WorkerGrid1D(TOTAL);
        worker.setLocalWork(THREADS, 1, 1);
        GridScheduler grid = new GridScheduler("s0.t0", worker);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, accumulator) //
                .task("t0", TestGlobalAtomics::globalDoubleSumKernel, context, accumulator) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, accumulator);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withGridScheduler(grid).execute();
        }

        assertEquals(TOTAL * 1.5, accumulator.get(0), 0.0);
    }

}
