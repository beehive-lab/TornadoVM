/*
 * Copyright (c) 2026 APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.unittests.kernelcontext.local.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.ShortArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * 16-byte data movement through KernelContext: {@code asyncCopyToLocal}/{@code asyncCopyToLocal16} from a
 * {@code FloatArray} into a {@code float[]} local array and from a {@code ShortArray} into an {@code int[]} one,
 * {@code loadLocalFloat4}, and {@code FloatArray.setFloat4}. The copies need CUDA ({@code cp.async}); the
 * 16-byte local load and global store run on every backend. One work-group of 64 threads stages 256 elements, then
 * every thread reads its neighbour's.
 *
 * <p>
 * How to run?
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.kernelcontext.local.memory.TestLocalVectorAccess
 * </code>
 * </p>
 */
public class TestLocalVectorAccess extends TornadoTestBase {

    private static final int THREADS = 64;
    private static final int SIZE = 4 * THREADS;

    /** Each thread stores four floats, then reads its neighbour's four with one 16-byte load and writes them with one 16-byte store. */
    public static void float4Rotate(KernelContext ctx, FloatArray in, FloatArray out) {
        int tid = ctx.localIdx;
        float[] tile = ctx.allocateFloatLocalArray(SIZE);
        if (tid < THREADS) {
            for (int i = 0; i < 4; i++) {
                tile[tid * 4 + i] = in.get(tid * 4 + i);
            }
        }
        ctx.localBarrier();
        if (tid < THREADS) {
            out.setFloat4(tid * 4, ctx.loadLocalFloat4(tile, ((tid + 1) % THREADS) * 4));
        }
    }

    /** Each thread copies four floats with one 16-byte cp.async, then writes its neighbour's four. */
    public static void asyncCopyFloat16(KernelContext ctx, FloatArray in, FloatArray out) {
        int tid = ctx.localIdx;
        float[] tile = ctx.allocateFloatLocalArray(SIZE);
        if (tid < THREADS) {
            ctx.asyncCopyToLocal16(tile, tid * 4, in, tid * 4);
        }
        ctx.asyncCopyCommit();
        ctx.asyncCopyWaitGroup(0);
        ctx.localBarrier();
        if (tid < THREADS) {
            int src = ((tid + 1) % THREADS) * 4;
            for (int i = 0; i < 4; i++) {
                out.set(tid * 4 + i, tile[src + i]);
            }
        }
    }

    /** Each thread copies four floats with four 4-byte cp.async, then writes its neighbour's four. */
    public static void asyncCopyFloat4Bytes(KernelContext ctx, FloatArray in, FloatArray out) {
        int tid = ctx.localIdx;
        float[] tile = ctx.allocateFloatLocalArray(SIZE);
        if (tid < THREADS) {
            for (int i = 0; i < 4; i++) {
                ctx.asyncCopyToLocal(tile, tid * 4 + i, in, tid * 4 + i);
            }
        }
        ctx.asyncCopyCommit();
        ctx.asyncCopyWaitGroup(0);
        ctx.localBarrier();
        if (tid < THREADS) {
            int src = ((tid + 1) % THREADS) * 4;
            for (int i = 0; i < 4; i++) {
                out.set(tid * 4 + i, tile[src + i]);
            }
        }
    }

    /** Each thread copies eight 16-bit values with one 16-byte cp.async (four packed ints), then writes its neighbour's four ints. */
    public static void asyncCopyShort16(KernelContext ctx, ShortArray in, IntArray out) {
        int tid = ctx.localIdx;
        int[] tile = ctx.allocateIntLocalArray(SIZE);
        if (tid < THREADS) {
            ctx.asyncCopyToLocal16(tile, tid * 4, in, tid * 8);
        }
        ctx.asyncCopyCommit();
        ctx.asyncCopyWaitGroup(0);
        ctx.localBarrier();
        if (tid < THREADS) {
            int src = ((tid + 1) % THREADS) * 4;
            for (int i = 0; i < 4; i++) {
                out.set(tid * 4 + i, tile[src + i]);
            }
        }
    }

    /** Each thread copies eight 16-bit values with four 4-byte cp.async (two values each), then writes its neighbour's four ints. */
    public static void asyncCopyShort4Bytes(KernelContext ctx, ShortArray in, IntArray out) {
        int tid = ctx.localIdx;
        int[] tile = ctx.allocateIntLocalArray(SIZE);
        if (tid < THREADS) {
            for (int i = 0; i < 4; i++) {
                ctx.asyncCopyToLocal(tile, tid * 4 + i, in, tid * 8 + 2 * i);
            }
        }
        ctx.asyncCopyCommit();
        ctx.asyncCopyWaitGroup(0);
        ctx.localBarrier();
        if (tid < THREADS) {
            int src = ((tid + 1) % THREADS) * 4;
            for (int i = 0; i < 4; i++) {
                out.set(tid * 4 + i, tile[src + i]);
            }
        }
    }

    private void assumeCuda() {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);
    }

    private static GridScheduler oneGroup(String name) {
        WorkerGrid1D worker = new WorkerGrid1D(THREADS);
        worker.setLocalWork(THREADS, 1, 1);
        return new GridScheduler(name, worker);
    }

    private static FloatArray floats() {
        FloatArray in = new FloatArray(SIZE);
        for (int i = 0; i < SIZE; i++) {
            in.set(i, i * 0.5f - 7.25f);
        }
        return in;
    }

    private static ShortArray shorts() {
        ShortArray in = new ShortArray(2 * SIZE);
        for (int i = 0; i < 2 * SIZE; i++) {
            in.set(i, (short) (i * 251 - 30000));
        }
        return in;
    }

    private void checkFloats(FloatArray in, FloatArray out) {
        for (int i = 0; i < SIZE; i++) {
            assertEquals(in.get((i + 4) % SIZE), out.get(i), 0.0f, "element " + i);
        }
    }

    private void checkShorts(ShortArray in, IntArray out) {
        for (int i = 0; i < SIZE; i++) {
            int j = (i + 4) % SIZE;
            int expected = (in.get(2 * j) & 0xFFFF) | (in.get(2 * j + 1) << 16);
            assertEquals(expected, out.get(i), "int " + i);
        }
    }

    @Test
    public void testLoadLocalFloat4AndSetFloat4() throws TornadoExecutionPlanException {
        FloatArray in = floats();
        FloatArray out = new FloatArray(SIZE);
        TaskGraph graph = new TaskGraph("f4").transferToDevice(DataTransferMode.EVERY_EXECUTION, in)
                .task("t", TestLocalVectorAccess::float4Rotate, new KernelContext(), in, out)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(oneGroup("f4.t")).execute();
        }
        checkFloats(in, out);
    }

    @Test
    public void testAsyncCopyFloat16Bytes() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WGSL has no asynchronous copies");
        assumeCuda();
        FloatArray in = floats();
        FloatArray out = new FloatArray(SIZE);
        TaskGraph graph = new TaskGraph("cpf16").transferToDevice(DataTransferMode.EVERY_EXECUTION, in)
                .task("t", TestLocalVectorAccess::asyncCopyFloat16, new KernelContext(), in, out)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(oneGroup("cpf16.t")).execute();
        }
        checkFloats(in, out);
    }

    @Test
    public void testAsyncCopyFloat4Bytes() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WGSL has no asynchronous copies");
        assumeCuda();
        FloatArray in = floats();
        FloatArray out = new FloatArray(SIZE);
        TaskGraph graph = new TaskGraph("cpf4").transferToDevice(DataTransferMode.EVERY_EXECUTION, in)
                .task("t", TestLocalVectorAccess::asyncCopyFloat4Bytes, new KernelContext(), in, out)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(oneGroup("cpf4.t")).execute();
        }
        checkFloats(in, out);
    }

    @Test
    public void testAsyncCopyShort16Bytes() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WGSL has no asynchronous copies");
        assumeCuda();
        ShortArray in = shorts();
        IntArray out = new IntArray(SIZE);
        TaskGraph graph = new TaskGraph("cps16").transferToDevice(DataTransferMode.EVERY_EXECUTION, in)
                .task("t", TestLocalVectorAccess::asyncCopyShort16, new KernelContext(), in, out)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(oneGroup("cps16.t")).execute();
        }
        checkShorts(in, out);
    }

    @Test
    public void testAsyncCopyShort4Bytes() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WGSL has no asynchronous copies");
        assumeCuda();
        ShortArray in = shorts();
        IntArray out = new IntArray(SIZE);
        TaskGraph graph = new TaskGraph("cps4").transferToDevice(DataTransferMode.EVERY_EXECUTION, in)
                .task("t", TestLocalVectorAccess::asyncCopyShort4Bytes, new KernelContext(), in, out)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(oneGroup("cps4.t")).execute();
        }
        checkShorts(in, out);
    }
}
