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

import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.portable.kernels.PortableKernels;

/**
 * Portable versions of the {@code tornado.cudf} operations that library tasks expose,
 * built from KernelContext kernels so they run on any TornadoVM device: AMD GPUs without hipDF
 * (RDNA, Windows), OpenCL, SPIR-V and Metal devices, and NVIDIA GPUs without RAPIDS.
 *
 * <p>Each method appends tasks to a {@link PortableGraph}. Results have the layout of the cuDF
 * task of the same name, so a caller switches between the two without changing what it reads.
 * Differences from the cuDF tasks are stated per method.
 *
 * <p>{@code meta} is a small {@link IntArray} the caller keeps: {@code meta[0]} is the live row
 * count, read on the device, so one plan serves any count up to {@code capacity}. The caller
 * updates it on the host before an execution; this class adds it to the graph as an
 * every-execution transfer.
 */
public final class PortableCudf {

    private PortableCudf() {
    }

    /** Adds {@code meta} as an every-execution input. Call once per graph per meta array. */
    public static void bindMeta(PortableGraph pg, IntArray meta) {
        pg.graph().transferToDevice(DataTransferMode.EVERY_EXECUTION, meta);
    }

    /** Stable ascending order of {@code keys}: {@code outOrder[i]} is the row that sorts i-th. */
    public static void sortedOrder(PortableGraph pg, IntArray meta, int capacity, IntArray keys, IntArray outOrder) {
        int length = PortableGraph.padded(capacity);
        IntArray k = pg.scratchInt(length);
        IntArray idx = pg.scratchInt(length);
        pg.graph().task(pg.nextTask(length), PortableKernels::copyInt, pg.context(), keys, k, meta);
        pg.graph().task(pg.nextTask(length), PortableKernels::iotaInt, pg.context(), idx, meta);
        pg.radixSortInt(meta, capacity, k, idx);
        pg.graph().task(pg.nextTask(length), PortableKernels::copyInt, pg.context(), idx, outOrder, meta);
    }

    /** Keys sorted ascending into {@code out}. */
    public static void sortKeys(PortableGraph pg, IntArray meta, int capacity, IntArray keys, IntArray out) {
        int length = PortableGraph.padded(capacity);
        IntArray idx = pg.scratchInt(length);
        IntArray k = pg.scratchInt(length);
        pg.graph().task(pg.nextTask(length), PortableKernels::copyInt, pg.context(), keys, k, meta);
        pg.graph().task(pg.nextTask(length), PortableKernels::iotaInt, pg.context(), idx, meta);
        pg.radixSortInt(meta, capacity, k, idx);
        pg.graph().task(pg.nextTask(length), PortableKernels::copyInt, pg.context(), k, out, meta);
    }

    /** {@link #sortKeys(PortableGraph, IntArray, int, IntArray, IntArray)} over 64-bit keys. */
    public static void sortKeys(PortableGraph pg, IntArray meta, int capacity, LongArray keys, LongArray out) {
        int length = PortableGraph.padded(capacity);
        IntArray idx = pg.scratchInt(length);
        LongArray k = pg.scratchLong(length);
        pg.graph().task(pg.nextTask(length), PortableKernels::copyLong, pg.context(), keys, k, meta);
        pg.graph().task(pg.nextTask(length), PortableKernels::iotaInt, pg.context(), idx, meta);
        pg.radixSortLong(meta, capacity, k, idx);
        pg.graph().task(pg.nextTask(length), PortableKernels::copyLong, pg.context(), k, out, meta);
    }

    /**
     * Stable order over {@code keyColumns} INT32 columns at {@code stride}, column 0 most
     * significant; bit c of {@code descendingMask} makes column c descending. Unlike the cuDF task
     * the column count is fixed when the graph is built.
     */
    public static void sortedOrderMulti(PortableGraph pg, IntArray meta, int capacity, int keyColumns, int descendingMask, IntArray keys, int stride, IntArray outOrder) {
        int length = PortableGraph.padded(capacity);
        IntArray k = pg.scratchInt(length);
        IntArray perm = pg.scratchInt(length);
        pg.graph().task(pg.nextTask(length), PortableKernels::iotaInt, pg.context(), perm, meta);
        for (int c = keyColumns - 1; c >= 0; c--) {
            int descending = (descendingMask >>> c) & 1;
            pg.graph().task(pg.nextTask(length), PortableKernels::gatherIntKey, pg.context(), keys, perm, k, meta, c * stride, descending);
            pg.radixSortInt(meta, capacity, k, perm);
        }
        pg.graph().task(pg.nextTask(length), PortableKernels::copyInt, pg.context(), perm, outOrder, meta);
    }

    /**
     * Stable ascending order over {@code keyColumns} INT64 columns at {@code stride}, compared
     * lexicographically. The column count is fixed when the graph is built.
     */
    public static void sortedOrderLongs(PortableGraph pg, IntArray meta, int capacity, int keyColumns, LongArray keys, int stride, IntArray outOrder) {
        IntArray perm = sortedPermLongs(pg, meta, capacity, keyColumns, keys, stride);
        int length = PortableGraph.padded(capacity);
        pg.graph().task(pg.nextTask(length), PortableKernels::copyInt, pg.context(), perm, outOrder, meta);
    }

    private static IntArray sortedPermLongs(PortableGraph pg, IntArray meta, int capacity, int keyColumns, LongArray keys, int stride) {
        int length = PortableGraph.padded(capacity);
        LongArray k = pg.scratchLong(length);
        IntArray perm = pg.scratchInt(length);
        pg.graph().task(pg.nextTask(length), PortableKernels::iotaInt, pg.context(), perm, meta);
        for (int c = keyColumns - 1; c >= 0; c--) {
            pg.graph().task(pg.nextTask(length), PortableKernels::gatherLongKey, pg.context(), keys, perm, k, meta, c * stride);
            pg.radixSortLong(meta, capacity, k, perm);
        }
        return perm;
    }

    /**
     * One aggregation (cuDF codes: SUM 0, MIN 1, MAX 2, MEAN 3, COUNT 4) over {@code columns} FP64
     * value columns at {@code stride}, grouped by an INT32 key. Groups come out in ascending key
     * order (cuDF's order is unspecified); the count goes to {@code outGroups[0]}.
     */
    public static void groupAggregate(PortableGraph pg, IntArray meta, int capacity, int columns, int aggregation, IntArray keys, DoubleArray values, int stride,
            IntArray outKeys, DoubleArray outResults, IntArray outGroups) {
        int length = PortableGraph.padded(capacity);
        IntArray k = pg.scratchInt(length);
        IntArray perm = pg.scratchInt(length);
        IntArray flags = pg.scratchInt(length);
        IntArray scan = pg.scratchInt(length);
        IntArray starts = pg.scratchInt(length);
        pg.graph().task(pg.nextTask(length), PortableKernels::copyInt, pg.context(), keys, k, meta);
        pg.graph().task(pg.nextTask(length), PortableKernels::iotaInt, pg.context(), perm, meta);
        pg.radixSortInt(meta, capacity, k, perm);
        pg.graph().task(pg.nextTask(length), PortableKernels::groupHeadsInt, pg.context(), k, flags, meta);
        pg.graph().task(pg.nextTask(length), PortableKernels::copyIntAll, pg.context(), flags, scan);
        pg.exclusiveScanInt(scan, length);
        pg.graph().task(pg.nextTask(length), PortableKernels::groupStarts, pg.context(), flags, scan, starts, outGroups, meta);
        twoLevelReduce(pg, meta, length, k, null, perm, starts, outGroups, values, outKeys, null, outResults, 1, columns, aggregation, stride);
    }

    /** {@link #groupAggregate} with one value column and SUM. */
    public static void groupSum(PortableGraph pg, IntArray meta, int capacity, IntArray keys, DoubleArray values, IntArray outKeys, DoubleArray outSums, IntArray outGroups) {
        groupAggregate(pg, meta, capacity, 1, 0, keys, values, capacity, outKeys, outSums, outGroups);
    }

    /**
     * {@link #groupAggregate} over {@code keyColumns} INT64 key columns, all columns at
     * {@code stride}. Groups come out in ascending lexicographic key order.
     */
    public static void groupAggregateLongs(PortableGraph pg, IntArray meta, int capacity, int keyColumns, int valueColumns, int aggregation, LongArray keys, DoubleArray values,
            int stride, LongArray outKeys, DoubleArray outResults, IntArray outGroups) {
        int length = PortableGraph.padded(capacity);
        IntArray perm = sortedPermLongs(pg, meta, capacity, keyColumns, keys, stride);
        IntArray flags = pg.scratchInt(length);
        IntArray scan = pg.scratchInt(length);
        IntArray starts = pg.scratchInt(length);
        pg.graph().task(pg.nextTask(length), PortableKernels::groupHeadsLongs, pg.context(), keys, perm, flags, meta, keyColumns, stride);
        pg.graph().task(pg.nextTask(length), PortableKernels::copyIntAll, pg.context(), flags, scan);
        pg.exclusiveScanInt(scan, length);
        pg.graph().task(pg.nextTask(length), PortableKernels::groupStarts, pg.context(), flags, scan, starts, outGroups, meta);
        twoLevelReduce(pg, meta, length, null, keys, perm, starts, outGroups, values, null, outKeys, outResults, keyColumns, valueColumns, aggregation, stride);
    }

    /**
     * The sort-free group-by for a small key range, over one INT32 key column ({@code intKeys}) or one
     * INT64 key column ({@code longKeys}; the other is null). The pipeline finds the live keys' range
     * on the device and writes it to {@code range}: smallest key, largest, and the slot count, or 0
     * when the keys span more than {@link PortableKernels#DENSE_SLOTS} values. With a slot count, it
     * groups without sorting (see {@link PortableKernels#denseTiles}) and writes the groups in
     * ascending key order with the layout of {@link #groupAggregate}; with 0 it writes nothing and
     * the caller runs the sorting group-by. The caller copies {@code range} back to read the outcome.
     */
    public static void groupAggregateDense(PortableGraph pg, IntArray meta, int capacity, int columns, int aggregation, IntArray intKeys, LongArray longKeys,
            DoubleArray values, int stride, IntArray outIntKeys, LongArray outLongKeys, DoubleArray outResults, IntArray outGroups, LongArray range) {
        int useLongKeys = longKeys != null ? 1 : 0;
        IntArray ik = intKeys != null ? intKeys : pg.scratchInt(1);
        LongArray lk = longKeys != null ? longKeys : pg.scratchLong(1);
        IntArray oik = outIntKeys != null ? outIntKeys : pg.scratchInt(1);
        LongArray olk = outLongKeys != null ? outLongKeys : pg.scratchLong(1);
        int blockSize = PortableGraph.B;
        int rangeBlocks = Math.max(1, Math.min(PortableKernels.RANGE_WORKGROUPS, PortableGraph.padded(capacity) / blockSize));
        LongArray rangePartials = pg.scratchLong(2 * rangeBlocks);
        int slots = PortableKernels.DENSE_SLOTS;
        DoubleArray partials = pg.scratchDouble(PortableKernels.DENSE_WORKGROUPS * slots * columns);
        IntArray counts = pg.scratchInt(PortableKernels.DENSE_WORKGROUPS * slots);
        DoubleArray slotResults = pg.scratchDouble(columns * slots);
        IntArray slotCounts = pg.scratchInt(slots);
        pg.graph().task(pg.nextTask(rangeBlocks * blockSize), PortableKernels::keyRangeBlocks, pg.context(), ik, lk, rangePartials, meta, useLongKeys, rangeBlocks * blockSize);
        pg.graph().task(pg.nextTask(blockSize), PortableKernels::keyRangeFinal, pg.context(), rangePartials, range, meta, rangeBlocks, slots);
        pg.graph().task(pg.nextTask(PortableKernels.DENSE_WORKGROUPS * blockSize), PortableKernels::denseTiles, pg.context(), ik, lk, values, range, partials, counts, meta, columns,
                aggregation, stride, useLongKeys);
        pg.graph().task(pg.nextTask(PortableGraph.padded(slots * columns)), PortableKernels::denseCombine, pg.context(), partials, counts, range, slotResults, slotCounts,
                columns, aggregation);
        pg.graph().task(pg.nextTask(blockSize), PortableKernels::denseCompact, pg.context(), slotResults, slotCounts, range, oik, olk, outResults, outGroups, columns, aggregation,
                stride, useLongKeys);
    }

    /** Inclusive running total. Summation order differs from cuDF's, so results agree to rounding. */
    public static void runningSum(PortableGraph pg, IntArray meta, int capacity, DoubleArray values, DoubleArray out) {
        int length = PortableGraph.padded(capacity);
        DoubleArray work = pg.scratchDouble(length);
        pg.graph().task(pg.nextTask(length), PortableKernels::loadPaddedDouble, pg.context(), values, work, meta);
        pg.exclusiveScanDouble(work, length);
        pg.graph().task(pg.nextTask(length), PortableKernels::inclusiveFromExclusiveDouble, pg.context(), work, values, out, meta);
    }

    /** Whole-column aggregation into {@code out[0]}: SUM, MIN, MAX or MEAN (cuDF codes). */
    public static void reduce(PortableGraph pg, IntArray meta, int capacity, int operation, DoubleArray values, DoubleArray out) {
        int blocks = Math.min(1024, PortableGraph.padded(capacity) / PortableGraph.B);
        int gridSize = blocks * PortableGraph.B;
        DoubleArray partials = pg.scratchDouble(blocks);
        pg.graph().task(pg.nextTask(gridSize), PortableKernels::reduceBlocksDouble, pg.context(), values, partials, meta, operation, gridSize);
        pg.graph().task(pg.nextTask(PortableGraph.B), PortableKernels::reduceFinalDouble, pg.context(), partials, out, meta, operation, blocks);
    }

    /**
     * Positions of the rows whose mask byte is non-zero, in order; the count to {@code outCount[0]}.
     * Unlike the cuDF task, which fails, a result larger than {@code outCapacity} writes the first
     * {@code outCapacity} positions and still reports the full count: the caller compares.
     */
    public static void selectedIndices(PortableGraph pg, IntArray meta, int capacity, int outCapacity, ByteArray mask, IntArray outIndices, IntArray outCount) {
        int length = PortableGraph.padded(capacity);
        IntArray flags = pg.scratchInt(length);
        IntArray scan = pg.scratchInt(length);
        pg.graph().task(pg.nextTask(length), PortableKernels::maskToFlags, pg.context(), mask, flags, meta);
        pg.graph().task(pg.nextTask(length), PortableKernels::copyIntAll, pg.context(), flags, scan);
        pg.exclusiveScanInt(scan, length);
        pg.graph().task(pg.nextTask(length), PortableKernels::compactIndices, pg.context(), flags, scan, outIndices, outCount, meta, outCapacity);
    }

    /**
     * {@code outMask[i] = 1} when {@code keys[i]} is in {@code set}. {@code meta[0]} is the key
     * count and {@code meta[1]} the set size, both read on the device. The set is sorted on the
     * device, then probed by binary search.
     */
    public static void containedIn(PortableGraph pg, IntArray meta, int keyCapacity, int setCapacity, IntArray keys, IntArray set, ByteArray outMask) {
        IntArray setMeta = pg.scratchInt(2);
        IntArray sorted = pg.scratchInt(PortableGraph.padded(setCapacity));
        pg.graph().task(pg.nextTask(PortableGraph.B), PortableKernels::setSizeAsRows, pg.context(), meta, setMeta);
        sortKeys(pg, setMeta, setCapacity, set, sorted);
        int length = PortableGraph.padded(keyCapacity);
        pg.graph().task(pg.nextTask(length), PortableKernels::containedInSortedInt, pg.context(), keys, sorted, outMask, meta);
    }

    /** {@link #containedIn(PortableGraph, IntArray, int, int, IntArray, IntArray, ByteArray)} over 64-bit keys. */
    public static void containedIn(PortableGraph pg, IntArray meta, int keyCapacity, int setCapacity, LongArray keys, LongArray set, ByteArray outMask) {
        IntArray setMeta = pg.scratchInt(2);
        LongArray sorted = pg.scratchLong(PortableGraph.padded(setCapacity));
        pg.graph().task(pg.nextTask(PortableGraph.B), PortableKernels::setSizeAsRows, pg.context(), meta, setMeta);
        sortKeys(pg, setMeta, setCapacity, set, sorted);
        int length = PortableGraph.padded(keyCapacity);
        pg.graph().task(pg.nextTask(length), PortableKernels::containedInSortedLong, pg.context(), keys, sorted, outMask, meta);
    }

    /** Workgroups for a block-parallel group reduction over {@code length} rows. */
    private static int groupWorkgroups(int length) {
        return Math.max(1, Math.min(PortableKernels.GROUP_WORKGROUPS, length / PortableKernels.BLOCK));
    }

    /**
     * The group reduction in two levels (tiles of rows, then the groups that cross tile edges), so a
     * single huge group (an aggregate without GROUP BY) is reduced by every workgroup, and millions of
     * small groups still need no more than a pass. INT32 keys or INT64 keys: the other pair is null.
     */
    private static void twoLevelReduce(PortableGraph pg, IntArray meta, int length, IntArray intKeys, LongArray longKeys, IntArray perm, IntArray starts, IntArray groups,
            DoubleArray values, IntArray outIntKeys, LongArray outLongKeys, DoubleArray outResults, int keyColumns, int columns, int aggregation, int stride) {
        int tiles = (length + PortableKernels.GROUP_TILE - 1) / PortableKernels.GROUP_TILE;
        DoubleArray partials = pg.scratchDouble(Math.max(1, columns * tiles * 2));
        int useLongKeys = longKeys != null ? 1 : 0;
        IntArray ik = intKeys != null ? intKeys : pg.scratchInt(1);
        IntArray oik = outIntKeys != null ? outIntKeys : pg.scratchInt(1);
        LongArray lk = longKeys != null ? longKeys : pg.scratchLong(1);
        LongArray olk = outLongKeys != null ? outLongKeys : pg.scratchLong(1);
        pg.graph().task(pg.nextTask(tiles * PortableKernels.BLOCK), PortableKernels::groupPartials, pg.context(), ik, lk, perm, starts, groups, values, oik, olk, outResults,
                partials, meta, keyColumns, columns, aggregation, stride, tiles, useLongKeys);
        int workgroups = groupWorkgroups(length);
        pg.graph().task(pg.nextTask(workgroups * PortableKernels.BLOCK), PortableKernels::groupFinish, pg.context(), ik, lk, perm, starts, groups, oik, olk, outResults,
                partials, meta, keyColumns, columns, aggregation, stride, tiles, useLongKeys, workgroups);
    }
}
