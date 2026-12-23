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
package uk.ac.manchester.tornado.portable;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.portable.kernels.PortableKernels;

/**
 * Appends portable library operations to a caller's {@link TaskGraph}. Each operation becomes a
 * short sequence of KernelContext tasks; their worker grids go into the caller's
 * {@link GridScheduler}, which the caller passes to {@code withGridScheduler} as usual.
 *
 * <p>Scratch buffers are allocated here, sized to the capacity the operation was built for, and
 * moved to the device once ({@link DataTransferMode#FIRST_EXECUTION}); they stay there across
 * executions of the plan.
 */
public final class PortableGraph {

    static final int B = PortableKernels.BLOCK;

    private final TaskGraph graph;
    private final GridScheduler grid;
    private final String prefix;
    private final KernelContext context = new KernelContext();
    private int counter;

    public PortableGraph(TaskGraph graph, GridScheduler grid, String prefix) {
        this.graph = graph;
        this.grid = grid;
        this.prefix = prefix;
    }

    public TaskGraph graph() {
        return graph;
    }

    public GridScheduler grid() {
        return grid;
    }

    KernelContext context() {
        return context;
    }

    /** Capacity rounded up to a whole number of work-groups. */
    static int padded(int capacity) {
        return Math.max(B, ((capacity + B - 1) / B) * B);
    }

    /** A fresh task name, registered with a 1D grid of {@code globalSize} threads in work-groups of {@link PortableKernels#BLOCK}. */
    String nextTask(int globalSize) {
        String id = prefix + "_" + (counter++);
        WorkerGrid worker = new WorkerGrid1D(globalSize);
        worker.setLocalWork(B, 1, 1);
        grid.addWorkerGrid(graph.getTaskGraphName() + "." + id, worker);
        return id;
    }

    IntArray scratchInt(int size) {
        IntArray a = new IntArray(size);
        graph.transferToDevice(DataTransferMode.FIRST_EXECUTION, a);
        return a;
    }

    LongArray scratchLong(int size) {
        LongArray a = new LongArray(size);
        graph.transferToDevice(DataTransferMode.FIRST_EXECUTION, a);
        return a;
    }

    DoubleArray scratchDouble(int size) {
        DoubleArray a = new DoubleArray(size);
        graph.transferToDevice(DataTransferMode.FIRST_EXECUTION, a);
        return a;
    }

    /** In-place exclusive scan of {@code data}, whose length is a multiple of the block size. */
    void exclusiveScanInt(IntArray data, int length) {
        int blocks = length / B;
        IntArray sums = scratchInt(padded(blocks));
        graph.task(nextTask(length), PortableKernels::scanBlockInt, context, data, sums);
        if (blocks > 1) {
            exclusiveScanInt(sums, padded(blocks));
            graph.task(nextTask(length), PortableKernels::scanAddInt, context, data, sums);
        }
    }

    void exclusiveScanDouble(DoubleArray data, int length) {
        int blocks = length / B;
        DoubleArray sums = scratchDouble(padded(blocks));
        graph.task(nextTask(length), PortableKernels::scanBlockDouble, context, data, sums);
        if (blocks > 1) {
            exclusiveScanDouble(sums, padded(blocks));
            graph.task(nextTask(length), PortableKernels::scanAddDouble, context, data, sums);
        }
    }

    /**
     * Stable LSD radix sort of {@code keysA} carrying {@code idxA}, 8 bits a pass. The result is
     * back in {@code keysA}/{@code idxA} (an even number of passes); B buffers are scratch.
     */
    void radixSortInt(IntArray meta, int capacity, IntArray keysA, IntArray idxA) {
        int length = padded(capacity);
        int blocks = length / B;
        IntArray keysB = scratchInt(length);
        IntArray idxB = scratchInt(length);
        IntArray hist = scratchInt(B * blocks);
        IntArray[] keys = { keysA, keysB };
        IntArray[] idx = { idxA, idxB };
        for (int pass = 0; pass < 4; pass++) {
            int shift = pass * PortableKernels.RADIX_BITS;
            IntArray srcK = keys[pass & 1];
            IntArray srcI = idx[pass & 1];
            IntArray dstK = keys[(pass + 1) & 1];
            IntArray dstI = idx[(pass + 1) & 1];
            graph.task(nextTask(length), PortableKernels::radixHistInt, context, srcK, hist, meta, shift, blocks);
            exclusiveScanInt(hist, B * blocks);
            graph.task(nextTask(length), PortableKernels::radixScatterInt, context, srcK, srcI, dstK, dstI, hist, meta, shift, blocks);
        }
    }

    void radixSortLong(IntArray meta, int capacity, LongArray keysA, IntArray idxA) {
        int length = padded(capacity);
        int blocks = length / B;
        LongArray keysB = scratchLong(length);
        IntArray idxB = scratchInt(length);
        IntArray hist = scratchInt(B * blocks);
        LongArray[] keys = { keysA, keysB };
        IntArray[] idx = { idxA, idxB };
        for (int pass = 0; pass < 8; pass++) {
            int shift = pass * PortableKernels.RADIX_BITS;
            LongArray srcK = keys[pass & 1];
            IntArray srcI = idx[pass & 1];
            LongArray dstK = keys[(pass + 1) & 1];
            IntArray dstI = idx[(pass + 1) & 1];
            graph.task(nextTask(length), PortableKernels::radixHistLong, context, srcK, hist, meta, shift, blocks);
            exclusiveScanInt(hist, B * blocks);
            graph.task(nextTask(length), PortableKernels::radixScatterLong, context, srcK, srcI, dstK, dstI, hist, meta, shift, blocks);
        }
    }
}
