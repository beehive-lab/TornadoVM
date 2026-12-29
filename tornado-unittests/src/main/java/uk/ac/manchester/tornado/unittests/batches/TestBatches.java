/*
 * Copyright (c) 2013-2020, 2024, APT Group, Department of Computer Science,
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

package uk.ac.manchester.tornado.unittests.batches;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.DataRange;
import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.api.types.arrays.ShortArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;
import uk.ac.manchester.tornado.unittests.tools.Exceptions.UnsupportedConfigurationException;

/**
 * How to test?
 *
 * <p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.batches.TestBatches
 * </code>
 * </p>
 */
public class TestBatches extends TornadoTestBase {

    @BeforeEach
    @Override
    public void before() {
        super.before();
        System.setProperty("tornado.reuse.device.buffers", "False");
    }

    public static void compute(FloatArray array) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            // This assignment is on purpose for testing the whole array after merging all
            // batches.
            array.set(i, array.get(i));
        }
    }

    public static void compute(FloatArray arrayA, FloatArray arrayB) {
        for (@Parallel int i = 0; i < arrayA.getSize(); i++) {
            arrayB.set(i, arrayA.get(i) + 100);
        }
    }

    public static void compute(FloatArray arrayA, FloatArray arrayB, FloatArray arrayC) {
        for (@Parallel int i = 0; i < arrayA.getSize(); i++) {
            arrayC.set(i, arrayA.get(i) + arrayB.get(i));
        }
    }

    public static void compute(IntArray arrayA, IntArray arrayB, IntArray arrayC) {
        for (@Parallel int i = 0; i < arrayA.getSize(); i++) {
            arrayC.set(i, arrayA.get(i) + arrayB.get(i));
        }
    }

    public static void compute(LongArray arrayA, LongArray arrayB, LongArray arrayC) {
        for (@Parallel int i = 0; i < arrayA.getSize(); i++) {
            arrayC.set(i, arrayA.get(i) + arrayB.get(i));
        }
    }

    public static void compute(DoubleArray arrayA, DoubleArray arrayB, DoubleArray arrayC) {
        for (@Parallel int i = 0; i < arrayA.getSize(); i++) {
            arrayC.set(i, arrayA.get(i) + arrayB.get(i));
        }
    }

    public static void compute(ShortArray arrayA, ShortArray arrayB, ShortArray arrayC) {
        for (@Parallel int i = 0; i < arrayA.getSize(); i++) {
            arrayC.set(i, (short) (arrayA.get(i) + arrayB.get(i)));
        }
    }

    static void compute(IntArray in, IntArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            out.set(i, in.get(i));
        }
    }

    static void compute(IntArray in, LongArray out) {
        for (@Parallel int i = 0; i < out.getSize(); i++) {
            out.set(i, in.get(i));
        }
    }

    static void compute(int[] in, int[] out) {
        for (@Parallel int i = 0; i < in.length; i++) {
            out[i] = in[i];
        }
    }

    static void compute(int[] in, long[] out) {
        for (@Parallel int i = 0; i < out.length; i++) {
            out[i] = in[i];
        }
    }

    static void compute(int[] in, IntArray out) {
        for (@Parallel int i = 0; i < in.length; i++) {
            out.set(i, in[i]);
        }
    }

    static void compute(IntArray in, int[] out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            out[i] = in.get(i);
        }
    }

    static void compute(int[] in, float[] out) {
        for (@Parallel int i = 0; i < in.length; i++) {
            out[i] = in[i];
        }
    }

    static void compute(IntArray in, FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            out.set(i, in.get(i));
        }
    }

    static void compute(int[] in, FloatArray out) {
        for (@Parallel int i = 0; i < in.length; i++) {
            out.set(i, in[i]);
        }
    }

    static void compute(IntArray in, float[] out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            out[i] = in.get(i);
        }
    }

    public static void compute(FloatArray data, float beta) {
        for (@Parallel int i = 0; i < data.getSize(); i++) {
            data.set(i, i * 20 + beta);
        }
    }

    @Test
    public void test100MBSmall() throws TornadoExecutionPlanException {

        long maxAllocMemory = checkMaxHeapAllocationOnDevice(100, MemoryUnit.MB);

        // Fill 120MB of float array
        int size = 30000000;
        // or as much as we can
        if (size * 4 > maxAllocMemory) {
            size = (int) ((maxAllocMemory / 4 / 2) * 0.9);
        }
        FloatArray arrayA = new FloatArray(size);
        FloatArray arrayB = new FloatArray(size);

        IntStream.range(0, arrayA.getSize()).sequential().forEach(idx -> arrayA.set(idx, 0));

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, arrayA) //
                .task("t0", TestBatches::compute, arrayA, arrayB) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, arrayB);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("60MB") // Slots of 100 MB
                    .execute();
        }

        for (int i = 0; i < arrayB.getSize(); i++) {
            assertEquals(arrayA.get(i) + 100, arrayB.get(i), 0.1f);
        }

    }

    @Test
    public void test100MBSmallLazy() throws TornadoExecutionPlanException {

        long maxAllocMemory = checkMaxHeapAllocationOnDevice(100, MemoryUnit.MB);

        // Fill 120MB of float array
        int size = 30000000;
        // or as much as we can
        if (size * 4 > maxAllocMemory) {
            size = (int) ((maxAllocMemory / 4 / 2) * 0.9);
        }
        FloatArray arrayA = new FloatArray(size);
        FloatArray arrayB = new FloatArray(size);

        IntStream.range(0, arrayA.getSize()).sequential().forEach(idx -> arrayA.set(idx, idx));

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, arrayA) //
                .task("t0", TestBatches::compute, arrayA, arrayB) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, arrayB);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            TornadoExecutionResult tornadoExecutionResult = executionPlan.withBatch("60MB") // Slots of 100 MB
                    .execute();

            tornadoExecutionResult.transferToHost(arrayB);
        }

        for (int i = 0; i < arrayB.getSize(); i++) {
            assertEquals(arrayA.get(i) + 100, arrayB.get(i));
        }

    }

    /**
     * Repeated execution of a batched plan.
     * The batch's remainder chunk uses a different thread-count than the full chunks,
     * so re-executing the plan forces the interpreter to invalidate and recompile the kernel.
     * This test executes the batched plan several times AND changes the input each iteration, so it also
     * verifies the <em>recompiled</em> kernel keeps producing correct results across executions.
     */
    @Test
    public void testBatchRepeatedExecution() throws TornadoExecutionPlanException {
        long maxAllocMemory = checkMaxHeapAllocationOnDevice(64, MemoryUnit.MB);
        int size = 64 * 1024 * 1024; // 256 MB float array
        if ((long) size * 4 > maxAllocMemory) {
            size = (int) ((maxAllocMemory / 4 / 2) * 0.9);
        }
        FloatArray arrayA = new FloatArray(size);
        FloatArray arrayB = new FloatArray(size);

        TaskGraph taskGraph = new TaskGraph("batchRepeat") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, arrayA) //
                .task("t0", TestBatches::compute, arrayA, arrayB) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, arrayB);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("40MB"); // 6 full chunks + a smaller remainder
            // Several executions: >=2 exercises the invalidate/recompile path, >=3 the persisted-object
            // bookkeeping. A different input each iteration checks the recompiled kernel stays correct.
            for (int iteration = 0; iteration < 4; iteration++) {
                float value = 3.0f + iteration;
                arrayA.init(value);
                executionPlan.execute();
                for (int i = 0; i < arrayB.getSize(); i++) {
                    assertEquals(value + 100, arrayB.get(i), 0.1f);
                }
            }
        }
    }

    /**
     * Batched execution with buffer reuse enabled ({@code tornado.reuse.device.buffers=true} - the
     * runtime DEFAULT; the rest of this suite disables it in {@link #before()}). With reuse on, the
     * buffers are locked, so the dealloc before the differently-sized remainder chunk is a no-op and
     * the remainder chunk runs on the larger full-chunk buffer with only a sub-region in use. The
     * batch H2D used to copy the full buffer size regardless, overrunning the host segment
     * ({@code cuMemcpyHtoDAsync} returned {@code CUDA_ERROR_INVALID_VALUE}) - so ANY batched plan
     * with a remainder chunk failed under default settings, even on its first execution. Repeats the
     * execution to also cover the locked buffers being reused across executions (a reused buffer must
     * not keep the previous execution's remainder sub-region, and the per-object chunk counters must
     * reset so per-chunk DEALLOCs stay no-ops).
     */
    @Test
    public void testBatchWithRemainderAndBufferReuse() throws TornadoExecutionPlanException {
        String reuseProperty = System.getProperty("tornado.reuse.device.buffers");
        System.setProperty("tornado.reuse.device.buffers", "True");
        try {
            long maxAllocMemory = checkMaxHeapAllocationOnDevice(64, MemoryUnit.MB);
            int size = 64 * 1024 * 1024; // 256 MB float array
            if ((long) size * 4 > maxAllocMemory) {
                size = (int) ((maxAllocMemory / 4 / 2) * 0.9);
            }
            FloatArray arrayA = new FloatArray(size);
            FloatArray arrayB = new FloatArray(size);

            TaskGraph taskGraph = new TaskGraph("batchReuse") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, arrayA) //
                    .task("t0", TestBatches::compute, arrayA, arrayB) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, arrayB);

            ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
            try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
                executionPlan.withBatch("40MB"); // 6 full chunks + a smaller remainder
                // A per-index (not uniform) input catches partial/short transfers, and a different input
                // each iteration catches results left over from the previous execution.
                for (int iteration = 0; iteration < 3; iteration++) {
                    final int base = iteration;
                    IntStream.range(0, arrayA.getSize()).parallel().forEach(idx -> arrayA.set(idx, idx % 7 + base));
                    executionPlan.execute();
                    for (int i = 0; i < arrayB.getSize(); i++) {
                        assertEquals(arrayA.get(i) + 100, arrayB.get(i), 0.1f);
                    }
                }
            }
        } finally {
            if (reuseProperty == null) {
                System.clearProperty("tornado.reuse.device.buffers");
            } else {
                System.setProperty("tornado.reuse.device.buffers", reuseProperty);
            }
        }
    }

    @Test
    public void test100MB() throws TornadoExecutionPlanException {

        long maxAllocMemory = checkMaxHeapAllocationOnDevice(100, MemoryUnit.MB);

        // Fill 800MB of float array
        int size = 200000000;
        // or as much as we can
        if (size * 4 > maxAllocMemory) {
            size = (int) ((maxAllocMemory / 4 / 2) * 0.9);
        }
        FloatArray arrayA = new FloatArray(size);
        FloatArray arrayB = new FloatArray(size);

        IntStream.range(0, arrayA.getSize()).sequential().forEach(idx -> arrayA.set(idx, 0));

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, arrayA) //
                .task("t0", TestBatches::compute, arrayA, arrayB) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, arrayB);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("100MB") // Slots of 100 MB
                    .execute();
        }

        for (int i = 0; i < arrayB.getSize(); i++) {
            assertEquals(arrayA.get(i) + 100, arrayB.get(i), 0.1f);
        }

    }

    @Test
    public void test100MBLazy() throws TornadoExecutionPlanException {

        long maxAllocMemory = checkMaxHeapAllocationOnDevice(100, MemoryUnit.MB);

        // Fill 800MB of float array
        int size = 200000000;
        // or as much as we can
        if (size * 4 > maxAllocMemory) {
            size = (int) ((maxAllocMemory / 4 / 2) * 0.9);
        }
        FloatArray arrayA = new FloatArray(size);
        FloatArray arrayB = new FloatArray(size);

        IntStream.range(0, arrayA.getSize()).sequential().forEach(idx -> arrayA.set(idx, idx));

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, arrayA) //
                .task("t0", TestBatches::compute, arrayA, arrayB) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, arrayB);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            TornadoExecutionResult tornadoExecutionResult = executionPlan.withBatch("100MB") // Slots of 100 MB
                    .execute();
            tornadoExecutionResult.transferToHost(arrayB);
        }

        for (int i = 0; i < arrayB.getSize(); i++) {
            assertEquals(arrayA.get(i) + 100, arrayB.get(i));
        }

    }

    @Test
    public void test300MB() throws TornadoExecutionPlanException {

        long maxAllocMemory = checkMaxHeapAllocationOnDevice(300, MemoryUnit.MB);

        // Fill 1.0GB
        int size = 250_000_000;
        // Or as much as we can
        if (size * 4 > maxAllocMemory) {
            size = (int) ((maxAllocMemory / 4 / 2) * 0.9);
        }
        FloatArray arrayA = new FloatArray(size);
        FloatArray arrayB = new FloatArray(size);

        Random r = new Random();
        IntStream.range(0, arrayA.getSize()).sequential().forEach(idx -> arrayA.set(idx, r.nextFloat()));

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, arrayA) //
                .task("t0", TestBatches::compute, arrayA, arrayB) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, arrayB);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("300MB") // Slots of 300 MB
                    .execute();
        }

        for (int i = 0; i < arrayB.getSize(); i++) {
            assertEquals(arrayA.get(i) + 100, arrayB.get(i), 1.0f);
        }
    }

    @Test
    public void test300MBLazy() throws TornadoExecutionPlanException {

        long maxAllocMemory = checkMaxHeapAllocationOnDevice(300, MemoryUnit.MB);

        // Fill 1.0GB
        int size = 250_000_000;
        // Or as much as we can
        if (size * 4 > maxAllocMemory) {
            size = (int) ((maxAllocMemory / 4 / 2) * 0.9);
        }
        FloatArray arrayA = new FloatArray(size);
        FloatArray arrayB = new FloatArray(size);

        IntStream.range(0, arrayA.getSize()).sequential().forEach(idx -> arrayA.set(idx, idx));

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, arrayA) //
                .task("t0", TestBatches::compute, arrayA, arrayB) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, arrayB);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            TornadoExecutionResult tornadoExecutionResult = executionPlan.withBatch("300MB") // Slots of 300 MB
                    .execute();
            tornadoExecutionResult.transferToHost(arrayB);
        }

        for (int i = 0; i < arrayB.getSize(); i++) {
            assertEquals(arrayA.get(i) + 100, arrayB.get(i));
        }

    }

    @Test
    public void test512MB() throws TornadoExecutionPlanException {

        long maxAllocMemory = checkMaxHeapAllocationOnDevice(512, MemoryUnit.MB);

        // Fill 800MB
        int size = 200000000;
        // or as much as we can
        if (size * 4 > maxAllocMemory) {
            size = (int) ((maxAllocMemory / 4) * 0.9);
        }
        FloatArray arrayA = new FloatArray(size);

        IntStream.range(0, arrayA.getSize()).sequential().forEach(idx -> arrayA.set(idx, idx));

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, arrayA) //
                .task("t0", TestBatches::compute, arrayA) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, arrayA);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("512MB") // Slots of 512 MB
                    .execute();
        }

        for (int i = 0; i < arrayA.getSize(); i++) {
            assertEquals(i, arrayA.get(i), 0.1f);
        }
    }

    @Test
    public void test512MBLazy() throws TornadoExecutionPlanException {

        long maxAllocMemory = checkMaxHeapAllocationOnDevice(512, MemoryUnit.MB);

        // Fill 800MB
        int size = 200000000;
        // or as much as we can
        if (size * 4 > maxAllocMemory) {
            size = (int) ((maxAllocMemory / 4) * 0.9);
        }
        FloatArray arrayA = new FloatArray(size);

        IntStream.range(0, arrayA.getSize()).sequential().forEach(idx -> arrayA.set(idx, idx));

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, arrayA) //
                .task("t0", TestBatches::compute2, arrayA) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, arrayA);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            TornadoExecutionResult tornadoExecutionResult = executionPlan.withBatch("512MB") // Slots of 512 MB
                    .execute();
            tornadoExecutionResult.transferToHost(arrayA);
        }

        for (int i = 0; i < arrayA.getSize(); i++) {
            assertEquals((float) i * 2, arrayA.get(i));
        }
    }

    @Test
    public void test50MB() throws TornadoExecutionPlanException {

        long maxAllocMemory = checkMaxHeapAllocationOnDevice(50, MemoryUnit.MB);

        // Fill 80MB of input Array
        int size = 20000000;
        // or as much as we can
        if (size * 4 > maxAllocMemory) {
            size = (int) ((maxAllocMemory / 4 / 3) * 0.9);
        }
        FloatArray arrayA = new FloatArray(size);
        FloatArray arrayB = new FloatArray(size);
        FloatArray arrayC = new FloatArray(size);

        IntStream.range(0, arrayA.getSize()).sequential().forEach(idx -> {
            arrayA.set(idx, idx);
            arrayB.set(idx, idx);
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, arrayA, arrayB) //
                .task("t0", TestBatches::compute, arrayA, arrayB, arrayC) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, arrayC);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("50MB") // Slots of 50 MB
                    .execute();
        }

        for (int i = 0; i < arrayA.getSize(); i++) {
            assertEquals(arrayA.get(i) + arrayB.get(i), arrayC.get(i), 0.1f);
        }

    }

    @Test
    public void test50MBInteger() throws TornadoExecutionPlanException {

        long maxAllocMemory = checkMaxHeapAllocationOnDevice(50, MemoryUnit.MB);

        // Fill 80MB of input Array
        int size = 20000000;
        // or as much as we can
        if (size * 4 > maxAllocMemory) {
            size = (int) ((maxAllocMemory / 4 / 3) * 0.9);
        }
        IntArray arrayA = new IntArray(size);
        IntArray arrayB = new IntArray(size);
        IntArray arrayC = new IntArray(size);

        IntStream.range(0, arrayA.getSize()).sequential().forEach(idx -> {
            arrayA.set(idx, idx);
            arrayB.set(idx, idx);
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, arrayA, arrayB) //
                .task("t0", TestBatches::compute, arrayA, arrayB, arrayC) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, arrayC);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("50MB") // Slots of 50 MB
                    .execute();
        }

        for (int i = 0; i < arrayA.getSize(); i++) {
            assertEquals((arrayA.get(i) + arrayB.get(i)), arrayC.get(i));
        }
    }

    @Test
    public void test50MBShort() throws TornadoExecutionPlanException {

        long maxAllocMemory = checkMaxHeapAllocationOnDevice(50, MemoryUnit.MB);

        // Fill 160MB of input Array
        int size = 80000000;
        // or as much as we can
        if (size * 2 > maxAllocMemory) {
            size = (int) ((maxAllocMemory / 2 / 3) * 0.9);
        }
        ShortArray arrayA = new ShortArray(size);
        ShortArray arrayB = new ShortArray(size);
        ShortArray arrayC = new ShortArray(size);

        Random r = new Random();
        IntStream.range(0, arrayA.getSize()).sequential().forEach(idx -> {
            arrayA.set(idx, (short) r.nextInt(Short.MAX_VALUE / 2));
            arrayB.set(idx, (short) r.nextInt(Short.MAX_VALUE / 2));
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, arrayA, arrayB) //
                .task("t0", TestBatches::compute, arrayA, arrayB, arrayC) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, arrayC);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("50MB") // Slots of 50 MB
                    .execute();
        }

        for (int i = 0; i < arrayA.getSize(); i++) {
            assertEquals(arrayA.get(i) + arrayB.get(i), arrayC.get(i));
        }
    }

    @Test
    public void test50MBDouble() throws TornadoExecutionPlanException {

        long maxAllocMemory = checkMaxHeapAllocationOnDevice(50, MemoryUnit.MB);

        int size = 20000000;
        // or as much as we can
        if (size * 8 > maxAllocMemory) {
            size = (int) ((maxAllocMemory / 8 / 3) * 0.9);
        }
        DoubleArray arrayA = new DoubleArray(size);
        DoubleArray arrayB = new DoubleArray(size);
        DoubleArray arrayC = new DoubleArray(size);

        IntStream.range(0, arrayA.getSize()).sequential().forEach(idx -> {
            arrayA.set(idx, idx);
            arrayB.set(idx, idx);
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, arrayA, arrayB) //
                .task("t0", TestBatches::compute, arrayA, arrayB, arrayC) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, arrayC);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("50MB") // Slots of 50 MB
                    .execute();
        }

        for (int i = 0; i < arrayA.getSize(); i++) {
            assertEquals(arrayA.get(i) + arrayB.get(i), arrayC.get(i), 0.01);
        }
    }

    @Test
    public void test50MBLong() throws TornadoExecutionPlanException {

        long maxAllocMemory = checkMaxHeapAllocationOnDevice(50, MemoryUnit.MB);

        // Fill 160MB of input Array
        int size = 20000000;
        // or as much as we can
        if (size * 8 > maxAllocMemory) {
            size = (int) ((maxAllocMemory / 8 / 3) * 0.9);
        }
        LongArray arrayA = new LongArray(size);
        LongArray arrayB = new LongArray(size);
        LongArray arrayC = new LongArray(size);

        IntStream.range(0, arrayA.getSize()).sequential().forEach(idx -> {
            arrayA.set(idx, idx);
            arrayB.set(idx, idx);
        });

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, arrayA, arrayB) //
                .task("t0", TestBatches::compute, arrayA, arrayB, arrayC) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, arrayC);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("50MB") // Slots of 50 MB
                    .execute();
        }

        for (int i = 0; i < arrayA.getSize(); i++) {
            assertEquals(arrayA.get(i) + arrayB.get(i), arrayC.get(i));
        }
    }

    @Test
    public void testSameInputSizeAndTypeRestriction() throws TornadoExecutionPlanException {
        // total input size mismatch for IntArray
        checkMaxHeapAllocationOnDevice(5, MemoryUnit.MB);
        IntArray a0 = new IntArray(2 * 1_000_000);
        IntArray a1 = new IntArray(3 * 1_000_000);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a0) //
                .task("t0", TestBatches::compute, a0, a1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a1);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            Assertions.assertThrows(TornadoBailoutRuntimeException.class, () -> executionPlan.withBatch("1MB").execute());
        }
    }

    @Test
    public void testSameInputSizeAndTypeRestrictionJavaArrays() throws TornadoExecutionPlanException {
        // total input size mismatch for int[]
        checkMaxHeapAllocationOnDevice(5, MemoryUnit.MB);
        int[] a0 = new int[2 * 1_000_000];
        int[] a1 = new int[3 * 1_000_000];

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a0) //
                .task("t0", TestBatches::compute, a0, a1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a1);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            Assertions.assertThrows(TornadoBailoutRuntimeException.class, () -> executionPlan.withBatch("1MB").execute());
        }
    }

    @Test
    public void testSameInputTypeRestriction() throws TornadoExecutionPlanException {
        // IntArray is NOT compatible with LongArray even if the total input size is equal
        checkMaxHeapAllocationOnDevice(6, MemoryUnit.MB);
        IntArray a0 = new IntArray(4 * 1_000_000);
        LongArray a1 = new LongArray(2 * 1_000_000);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a0) //
                .task("t0", TestBatches::compute, a0, a1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a1);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            Assertions.assertThrows(TornadoBailoutRuntimeException.class, () -> executionPlan.withBatch("1MB").execute());
        }
    }

    @Test
    public void testSameInputTypeRestrictionJavaArrays() throws TornadoExecutionPlanException {
        // int[] is NOT compatible with long[] even if the total input size is equal
        checkMaxHeapAllocationOnDevice(6, MemoryUnit.MB);
        int[] a0 = new int[4 * 1_000_000];
        long[] a1 = new long[2 * 1_000_000];

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a0) //
                .task("t0", TestBatches::compute, a0, a1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a1);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            Assertions.assertThrows(TornadoBailoutRuntimeException.class, () -> executionPlan.withBatch("1MB").execute());
        }
    }

    @Test
    public void testSameInputSize() throws TornadoExecutionPlanException {
        // IntArray is compatible with FloatArray for the same # of elements
        checkMaxHeapAllocationOnDevice(4, MemoryUnit.MB);
        IntArray a0 = new IntArray(2 * 1_000_000);
        IntStream.range(0, a0.getSize()).forEach(i -> a0.set(i, i));
        FloatArray a1 = new FloatArray(2 * 1_000_000);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a0) //
                .task("t0", TestBatches::compute, a0, a1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a1);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("1MB").execute();
        }

        for (int i = 0; i < a1.getSize(); i++) {
            assertEquals(a0.get(i), a1.get(i), 1e-20);
        }
    }

    @Test
    public void testSameInputSizeJavaArrays() throws TornadoExecutionPlanException {
        // int[] is compatible with float[] for the same # of elements
        checkMaxHeapAllocationOnDevice(4, MemoryUnit.MB);
        int[] a0 = new int[2 * 1_000_000];
        IntStream.range(0, a0.length).forEach(i -> a0[i] = i);
        float[] a1 = new float[2 * 1_000_000];

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a0) //
                .task("t0", TestBatches::compute, a0, a1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a1);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("1MB").execute();
        }

        for (int i = 0; i < a1.length; i++) {
            assertEquals(a0[i], a1[i], 1e-20);
        }
    }

    @Test
    public void testSameInputSizeJavaToTornado() throws TornadoExecutionPlanException {
        // int[] is compatible with FloatArray for the same # of elements
        checkMaxHeapAllocationOnDevice(4, MemoryUnit.MB);
        int[] a0 = new int[2 * 1_000_000];
        IntStream.range(0, a0.length).forEach(i -> a0[i] = i);
        FloatArray a1 = new FloatArray(2 * 1_000_000);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a0) //
                .task("t0", TestBatches::compute, a0, a1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a1);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("1MB").execute();
        }

        for (int i = 0; i < a1.getSize(); i++) {
            assertEquals(a0[i], a1.get(i), 1e-20);
        }
    }

    @Test
    public void testSameInputSizeTornadoToJava() throws TornadoExecutionPlanException {
        // IntArray is compatible with float[] for the same # of elements
        checkMaxHeapAllocationOnDevice(4, MemoryUnit.MB);
        IntArray a0 = new IntArray(2 * 1_000_000);
        IntStream.range(0, a0.getSize()).forEach(i -> a0.set(i, i));
        float[] a1 = new float[2 * 1_000_000];

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a0) //
                .task("t0", TestBatches::compute, a0, a1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a1);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("1MB").execute();
        }

        for (int i = 0; i < a1.length; i++) {
            assertEquals(a0.get(i), a1[i], 1e-20);
        }
    }

    @Test
    public void testSameInputSizeAndTypeJavaToTornado() throws TornadoExecutionPlanException {
        // int[] is compatible with IntArray for the same # of elements
        checkMaxHeapAllocationOnDevice(4, MemoryUnit.MB);
        int[] a0 = new int[2 * 1_000_000];
        IntStream.range(0, a0.length).forEach(i -> a0[i] = i);
        IntArray a1 = new IntArray(2 * 1_000_000);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a0) //
                .task("t0", TestBatches::compute, a0, a1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a1);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("1MB").execute();
        }

        for (int i = 0; i < a1.getSize(); i++) {
            assertEquals(a0[i], a1.get(i));
        }
    }

    @Test
    public void testSameInputSizeAndTypeTornadoToJava() throws TornadoExecutionPlanException {
        // IntArray is compatible with int[] for the same # of elements
        checkMaxHeapAllocationOnDevice(4, MemoryUnit.MB);
        IntArray a0 = new IntArray(2 * 1_000_000);
        IntStream.range(0, a0.getSize()).forEach(i -> a0.set(i, i));
        int[] a1 = new int[2 * 1_000_000];

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a0) //
                .task("t0", TestBatches::compute, a0, a1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a1);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("1MB").execute();
        }

        for (int i = 0; i < a1.length; i++) {
            assertEquals(a0.get(i), a1[i]);
        }
    }

    public static void parallelInitialization(FloatArray data) {
        for (@Parallel int i = 0; i < data.getSize(); i++) {
            data.set(i, i);
        }
    }

    public static void compute2(FloatArray data) {
        for (@Parallel int i = 0; i < data.getSize(); i++) {
            float value = data.get(i);
            data.set(i, value * 2);
        }
    }

    @Test
    public void testBatchNotEven() throws TornadoExecutionPlanException {
        checkMaxHeapAllocationOnDevice(64, MemoryUnit.MB);

        // Allocate ~ 64MB
        FloatArray array = new FloatArray(1024 * 1024 * 16);
        FloatArray arraySeq = new FloatArray(1024 * 1024 * 16);
        for (int i = 0; i < arraySeq.getSize(); i++) {
            arraySeq.set(i, i);
        }

        TaskGraph taskGraph = new TaskGraph("s0") //
                .task("t0", TestBatches::parallelInitialization, array) //
                .task("t1", TestBatches::compute2, array) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, array);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withBatch("10MB") // Batches of 10MB
                    .execute();
        }

        for (int i = 0; i < array.getSize(); i++) {
            assertEquals(arraySeq.get(i) * 2, array.get(i), 0.01f);
        }
    }

    @Test
    public void testBatchNotEven2() throws TornadoExecutionPlanException {
        checkMaxHeapAllocationOnDevice(64, MemoryUnit.MB);

        // Allocate ~ 64MB
        FloatArray array = new FloatArray(1024 * 1024 * 16);
        FloatArray array2 = new FloatArray(1024 * 1024 * 16);
        array.init(1.0f);
        array2.init(1.0f);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, array) //
                .task("t1", TestBatches::compute2, array) //
                .task("t2", TestBatches::compute2, array) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, array);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withBatch("10MB") // Batches of 10MB
                    .execute();
        }

        for (int i = 0; i < array.getSize(); i++) {
            assertEquals(array2.get(i) * 4, array.get(i), 0.01f);
        }
    }

    @Test
    public void testBatchNotEven2Lazy() throws TornadoExecutionPlanException {
        checkMaxHeapAllocationOnDevice(64, MemoryUnit.MB);

        // Allocate ~ 64MB
        FloatArray array = new FloatArray(1024 * 1024 * 16);
        for (int i = 0; i < array.getSize(); i++) {
            array.set(i, i);
        }

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, array) //
                .task("t1", TestBatches::compute2, array) //
                .task("t2", TestBatches::compute2, array) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, array);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            TornadoExecutionResult tornadoExecutionResult = executionPlan.withBatch("10MB") // Batches of 10MB
                    .execute();
            tornadoExecutionResult.transferToHost(array);
        }

        for (int i = 0; i < array.getSize(); i++) {
            assertEquals((float) i * 4, array.get(i));
        }
    }

    @Test
    public void testBatchThreadIndex() throws TornadoExecutionPlanException {
        checkMaxHeapAllocationOnDevice(64, MemoryUnit.MB);

        // Allocate ~ 64MB
        FloatArray array = new FloatArray(1024 * 1024 * 16);
        FloatArray arraySeq = new FloatArray(1024 * 1024 * 16);

        float beta = 2.0f;
        for (int i = 0; i < arraySeq.getSize(); i++) {
            arraySeq.set(i, i * 20 + beta);
        }

        TaskGraph taskGraph = new TaskGraph("s0") //
                .task("t0", TestBatches::compute, array, beta) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, array);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withBatch("10MB") // Batches of 10MB
                    .execute();
        }

        for (int i = 0; i < array.getSize(); i++) {
            assertEquals(arraySeq.get(i), array.get(i), 0.01f);
        }
    }

    /**
     * A batched graph with more than one output. Each chunk has to allocate every output: a buffer
     * already in use by another object of the same access type is not this object's to reuse, and
     * treating it as such used to leave the second output unallocated, so the next LAUNCH found a
     * null device buffer.
     */
    @Test
    public void testBatchWithTwoOutputs() throws TornadoExecutionPlanException {
        long maxAllocMemory = checkMaxHeapAllocationOnDevice(16, MemoryUnit.MB);
        // 8 chunks of 1MB per array: more chunks than this and the per-chunk bytecodes of a
        // two-task graph outgrow the default tornado.tvm.max.bytecode.size, which is a separate limit.
        int size = 2 * 1024 * 1024;
        if ((long) size * 4 > maxAllocMemory) {
            size = (int) ((maxAllocMemory / 4 / 3) * 0.9);
        }
        FloatArray input = new FloatArray(size);
        FloatArray outputA = new FloatArray(size);
        FloatArray outputB = new FloatArray(size);

        TaskGraph taskGraph = new TaskGraph("batchTwoOutputs") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestBatches::compute, input, outputA) //
                .task("t1", TestBatches::compute, input, outputB) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, outputA, outputB);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("1MB");
            // Two executions: the second one exercises the per-chunk reuse path with both outputs
            // already holding buffers.
            for (int iteration = 0; iteration < 2; iteration++) {
                float value = 3.0f + iteration;
                input.init(value);
                executionPlan.execute();
                for (int i = 0; i < size; i++) {
                    assertEquals(value + 100, outputA.get(i), 0.1f);
                    assertEquals(value + 100, outputB.get(i), 0.1f);
                }
            }
        }
    }

    /** Three batches of 750000 floats and a last one of 250000. */
    private static final int LAZY_SIZE = 2_500_000;

    private static FloatArray createIndexArray(int size, int start) {
        FloatArray array = new FloatArray(size);
        IntStream.range(0, size).forEach(i -> array.set(i, start + i));
        return array;
    }

    private static TaskGraph createLazyTaskGraph(FloatArray input, FloatArray output) {
        return new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestBatches::compute, input, output) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, output);
    }

    /** Each batch of an output under demand has its own data, in every execution. */
    @Test
    public void testLazyRepeatedExecution() throws TornadoExecutionPlanException {
        FloatArray input = new FloatArray(LAZY_SIZE);
        FloatArray output = new FloatArray(LAZY_SIZE);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(createLazyTaskGraph(input, output).snapshot())) {
            executionPlan.withBatch("3MB");
            for (int iteration = 0; iteration < 3; iteration++) {
                for (int i = 0; i < LAZY_SIZE; i++) {
                    input.set(i, i + iteration);
                }
                executionPlan.execute().transferToHost(output);
                for (int i = 0; i < LAZY_SIZE; i++) {
                    assertEquals(i + iteration + 100.0f, output.get(i));
                }
            }
        }
    }

    /** The data fits in one batch, exactly or with space left. */
    @Test
    public void testLazySingleBatch() throws TornadoExecutionPlanException {
        for (int size : new int[] { 750_000, 100_000 }) {
            FloatArray input = createIndexArray(size, 0);
            FloatArray output = new FloatArray(size);
            try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(createLazyTaskGraph(input, output).snapshot())) {
                executionPlan.withBatch("3MB").execute().transferToHost(output);
            }
            for (int i = 0; i < size; i++) {
                assertEquals(i + 100.0f, output.get(i));
            }
        }
    }

    /** A range that starts in one batch and ends in another. */
    @Test
    public void testLazyPartialTransfer() throws TornadoExecutionPlanException {
        final int offset = 700_000;
        final int elements = 1_600_000;
        FloatArray input = createIndexArray(LAZY_SIZE, 0);
        FloatArray output = new FloatArray(LAZY_SIZE);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(createLazyTaskGraph(input, output).snapshot())) {
            TornadoExecutionResult executionResult = executionPlan.withBatch("3MB").execute();
            executionResult.transferToHost(new DataRange(output).withOffset(offset).withSize(elements));
        }
        for (int i = offset; i < offset + elements; i++) {
            assertEquals(i + 100.0f, output.get(i));
        }
    }

    /** One output copied in every execution and another one under demand. */
    @Test
    public void testLazyWithEagerOutput() throws TornadoExecutionPlanException {
        FloatArray input = createIndexArray(LAZY_SIZE, 0);
        FloatArray lazyOutput = new FloatArray(LAZY_SIZE);
        FloatArray eagerOutput = new FloatArray(LAZY_SIZE);
        TaskGraph taskGraph = createLazyTaskGraph(input, lazyOutput) //
                .task("t1", TestBatches::compute, lazyOutput, eagerOutput) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, eagerOutput);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withBatch("3MB").execute().transferToHost(lazyOutput);
        }
        for (int i = 0; i < LAZY_SIZE; i++) {
            assertEquals(i + 100.0f, lazyOutput.get(i));
            assertEquals(i + 200.0f, eagerOutput.get(i));
        }
    }

    /** The device only has the last batch of an array that is not an output: copying it is refused. */
    @Test
    public void testLazyTransferOfUndeclaredOutput() throws TornadoExecutionPlanException {
        FloatArray input = createIndexArray(LAZY_SIZE, 0);
        FloatArray intermediate = new FloatArray(LAZY_SIZE);
        FloatArray output = new FloatArray(LAZY_SIZE);
        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestBatches::compute, input, intermediate) //
                .task("t1", TestBatches::compute, intermediate, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            TornadoExecutionResult executionResult = executionPlan.withBatch("3MB").execute();
            Assertions.assertThrows(TornadoRuntimeException.class, () -> executionResult.transferToHost(intermediate));
            // The input was only read, so the host already has its data
            executionResult.transferToHost(input);
        }
        for (int i = 0; i < LAZY_SIZE; i++) {
            assertEquals(i, input.get(i));
            assertEquals(i + 200.0f, output.get(i));
        }
    }

    private long checkMaxHeapAllocationOnDevice(int size, MemoryUnit memoryUnit) throws UnsupportedConfigurationException {
        long maxAllocMemory = getTornadoRuntime().getDefaultDevice().getDeviceContext().getMemoryManager().getHeapSize();

        long memThreshold = switch (memoryUnit) {
            case GB -> (long) size * 1024 * 1024 * 1024;
            case MB -> (long) size * 1024 * 1024;
            case TB -> (long) size * 1024 * 1024 * 1024 * 1024;
        };
        // check if there is enough memory for at least one chunk
        if (maxAllocMemory < memThreshold) {
            throw new UnsupportedConfigurationException("Not enough memory to run the test");
        }
        return maxAllocMemory;
    }

    private enum MemoryUnit {
        MB, GB, TB
    }

}
