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
package uk.ac.manchester.tornado.portable.kernels;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;

/**
 * KernelContext kernels behind the portable library tasks. Every kernel runs on work-groups of
 * {@link #BLOCK} threads, one element per thread, and uses only local memory, local barriers and
 * plain loads and stores: no atomics, no warp shuffles and no assumption about the sub-group width,
 * so the same code is correct on 32-lane (NVIDIA, AMD RDNA) and 64-lane (AMD CDNA) hardware and on
 * OpenCL devices.
 *
 * <p>The live row count is {@code meta[0]}, read on the device, so one plan serves batches of any
 * size up to the capacity its buffers were built for -- the same contract as the cuDF tasks'
 * {@code int[] size} holders.
 */
public final class PortableKernels {

    /** Work-group size and tile size of every kernel. */
    public static final int BLOCK = 256;

    /** Radix digit width in bits; {@code 1 << RADIX_BITS} must equal {@link #BLOCK}. */
    public static final int RADIX_BITS = 8;

    private PortableKernels() {
    }

    // ---------------------------------------------------------------- copies and initialisation

    public static void iotaInt(KernelContext ctx, IntArray out, IntArray meta) {
        int i = ctx.globalIdx;
        if (i < meta.get(0)) {
            out.set(i, i);
        }
    }

    public static void copyInt(KernelContext ctx, IntArray src, IntArray dst, IntArray meta) {
        int i = ctx.globalIdx;
        if (i < meta.get(0)) {
            dst.set(i, src.get(i));
        }
    }

    /** Copies every element, padding included: the grid covers the whole buffer. */
    public static void copyIntAll(KernelContext ctx, IntArray src, IntArray dst) {
        dst.set(ctx.globalIdx, src.get(ctx.globalIdx));
    }

    /** {@code dst[0] = src[0]}: a count read back on its own. */
    public static void copyFirstInt(KernelContext ctx, IntArray src, IntArray dst) {
        if (ctx.globalIdx == 0) {
            dst.set(0, src.get(0));
        }
    }

    public static void copyLong(KernelContext ctx, LongArray src, LongArray dst, IntArray meta) {
        int i = ctx.globalIdx;
        if (i < meta.get(0)) {
            dst.set(i, src.get(i));
        }
    }

    /**
     * Radix key of column {@code column} of {@code keys} for row {@code perm[i]}: the sign bit
     * flipped so signed order becomes unsigned order, and every bit inverted for a descending
     * column.
     */
    public static void gatherIntKey(KernelContext ctx, IntArray keys, IntArray perm, IntArray outKey, IntArray meta, int columnOffset, int descending) {
        int i = ctx.globalIdx;
        if (i < meta.get(0)) {
            int k = keys.get(columnOffset + perm.get(i));
            outKey.set(i, descending == 1 ? ~k : k);
        }
    }

    public static void gatherLongKey(KernelContext ctx, LongArray keys, IntArray perm, LongArray outKey, IntArray meta, int columnOffset) {
        int i = ctx.globalIdx;
        if (i < meta.get(0)) {
            outKey.set(i, keys.get(columnOffset + perm.get(i)));
        }
    }

    // ---------------------------------------------------------------- radix sort, 32-bit keys

    /**
     * Per-block digit histogram, digit-major: {@code hist[d * numBlocks + block]} counts the rows of
     * {@code block} whose digit at {@code shift} is {@code d}. Thread {@code d} counts digit
     * {@code d} over the tile in local memory, so no atomics are needed.
     */
    public static void radixHistInt(KernelContext ctx, IntArray keys, IntArray hist, IntArray meta, int shift, int numBlocks) {
        int[] digits = ctx.allocateIntLocalArray(256);
        int tid = ctx.localIdx;
        int i = ctx.globalIdx;
        int d = 256;
        if (i < meta.get(0)) {
            d = ((keys.get(i) ^ 0x80000000) >>> shift) & 0xFF;
        }
        digits[tid] = d;
        ctx.localBarrier();
        int count = 0;
        for (int j = 0; j < 256; j++) {
            if (digits[j] == tid) {
                count++;
            }
        }
        hist.set(tid * numBlocks + ctx.groupIdx, count);
    }

    /**
     * Stable scatter of one radix pass: a row goes to the scanned offset of its (digit, block) plus
     * the number of rows before it in the tile with the same digit.
     */
    public static void radixScatterInt(KernelContext ctx, IntArray srcKeys, IntArray srcIdx, IntArray dstKeys, IntArray dstIdx, IntArray hist, IntArray meta, int shift, int numBlocks) {
        int[] digits = ctx.allocateIntLocalArray(256);
        int tid = ctx.localIdx;
        int i = ctx.globalIdx;
        int d = 256;
        int key = 0;
        if (i < meta.get(0)) {
            key = srcKeys.get(i);
            d = ((key ^ 0x80000000) >>> shift) & 0xFF;
        }
        digits[tid] = d;
        ctx.localBarrier();
        if (d < 256) {
            int rank = 0;
            for (int j = 0; j < tid; j++) {
                if (digits[j] == d) {
                    rank++;
                }
            }
            int pos = hist.get(d * numBlocks + ctx.groupIdx) + rank;
            dstKeys.set(pos, key);
            dstIdx.set(pos, srcIdx.get(i));
        }
    }

    // ---------------------------------------------------------------- radix sort, 64-bit keys

    public static void radixHistLong(KernelContext ctx, LongArray keys, IntArray hist, IntArray meta, int shift, int numBlocks) {
        int[] digits = ctx.allocateIntLocalArray(256);
        int tid = ctx.localIdx;
        int i = ctx.globalIdx;
        int d = 256;
        if (i < meta.get(0)) {
            long k = keys.get(i) ^ 0x8000000000000000L;
            d = (int) ((k >>> shift) & 0xFFL);
        }
        digits[tid] = d;
        ctx.localBarrier();
        int count = 0;
        for (int j = 0; j < 256; j++) {
            if (digits[j] == tid) {
                count++;
            }
        }
        hist.set(tid * numBlocks + ctx.groupIdx, count);
    }

    public static void radixScatterLong(KernelContext ctx, LongArray srcKeys, IntArray srcIdx, LongArray dstKeys, IntArray dstIdx, IntArray hist, IntArray meta, int shift,
            int numBlocks) {
        int[] digits = ctx.allocateIntLocalArray(256);
        int tid = ctx.localIdx;
        int i = ctx.globalIdx;
        int d = 256;
        long key = 0L;
        if (i < meta.get(0)) {
            key = srcKeys.get(i);
            long k = key ^ 0x8000000000000000L;
            d = (int) ((k >>> shift) & 0xFFL);
        }
        digits[tid] = d;
        ctx.localBarrier();
        if (d < 256) {
            int rank = 0;
            for (int j = 0; j < tid; j++) {
                if (digits[j] == d) {
                    rank++;
                }
            }
            int pos = hist.get(d * numBlocks + ctx.groupIdx) + rank;
            dstKeys.set(pos, key);
            dstIdx.set(pos, srcIdx.get(i));
        }
    }

    // ---------------------------------------------------------------- exclusive scan (int)

    /**
     * In-place exclusive scan of one tile, writing the tile's total to {@code blockSums[block]}.
     * {@code data} is padded to a multiple of {@link #BLOCK}.
     */
    public static void scanBlockInt(KernelContext ctx, IntArray data, IntArray blockSums) {
        int[] s = ctx.allocateIntLocalArray(256);
        int tid = ctx.localIdx;
        s[tid] = data.get(ctx.globalIdx);
        int offset = 1;
        for (int d = 128; d > 0; d >>= 1) {
            ctx.localBarrier();
            if (tid < d) {
                int ai = offset * (2 * tid + 1) - 1;
                int bi = offset * (2 * tid + 2) - 1;
                s[bi] += s[ai];
            }
            offset *= 2;
        }
        ctx.localBarrier();
        if (tid == 0) {
            blockSums.set(ctx.groupIdx, s[255]);
            s[255] = 0;
        }
        for (int d = 1; d < 256; d *= 2) {
            offset >>= 1;
            ctx.localBarrier();
            if (tid < d) {
                int ai = offset * (2 * tid + 1) - 1;
                int bi = offset * (2 * tid + 2) - 1;
                int t = s[ai];
                s[ai] = s[bi];
                s[bi] += t;
            }
        }
        ctx.localBarrier();
        data.set(ctx.globalIdx, s[tid]);
    }

    public static void scanAddInt(KernelContext ctx, IntArray data, IntArray scannedBlockSums) {
        data.set(ctx.globalIdx, data.get(ctx.globalIdx) + scannedBlockSums.get(ctx.groupIdx));
    }

    // ---------------------------------------------------------------- exclusive scan (double)

    public static void scanBlockDouble(KernelContext ctx, DoubleArray data, DoubleArray blockSums) {
        double[] s = ctx.allocateDoubleLocalArray(256);
        int tid = ctx.localIdx;
        s[tid] = data.get(ctx.globalIdx);
        int offset = 1;
        for (int d = 128; d > 0; d >>= 1) {
            ctx.localBarrier();
            if (tid < d) {
                int ai = offset * (2 * tid + 1) - 1;
                int bi = offset * (2 * tid + 2) - 1;
                s[bi] += s[ai];
            }
            offset *= 2;
        }
        ctx.localBarrier();
        if (tid == 0) {
            blockSums.set(ctx.groupIdx, s[255]);
            s[255] = 0.0;
        }
        for (int d = 1; d < 256; d *= 2) {
            offset >>= 1;
            ctx.localBarrier();
            if (tid < d) {
                int ai = offset * (2 * tid + 1) - 1;
                int bi = offset * (2 * tid + 2) - 1;
                double t = s[ai];
                s[ai] = s[bi];
                s[bi] += t;
            }
        }
        ctx.localBarrier();
        data.set(ctx.globalIdx, s[tid]);
    }

    public static void scanAddDouble(KernelContext ctx, DoubleArray data, DoubleArray scannedBlockSums) {
        data.set(ctx.globalIdx, data.get(ctx.globalIdx) + scannedBlockSums.get(ctx.groupIdx));
    }

    /** {@code work[i] = values[i]} for live rows, 0 for padding. */
    public static void loadPaddedDouble(KernelContext ctx, DoubleArray values, DoubleArray work, IntArray meta) {
        int i = ctx.globalIdx;
        work.set(i, i < meta.get(0) ? values.get(i) : 0.0);
    }

    /** Inclusive result from an exclusive scan: {@code out[i] = scan[i] + values[i]}. */
    public static void inclusiveFromExclusiveDouble(KernelContext ctx, DoubleArray scan, DoubleArray values, DoubleArray out, IntArray meta) {
        int i = ctx.globalIdx;
        if (i < meta.get(0)) {
            out.set(i, scan.get(i) + values.get(i));
        }
    }

    // ---------------------------------------------------------------- stream compaction

    /** {@code flags[i] = 1} for a live row whose mask byte is non-zero, else 0 (padding too). */
    public static void maskToFlags(KernelContext ctx, ByteArray mask, IntArray flags, IntArray meta) {
        int i = ctx.globalIdx;
        int f = 0;
        if (i < meta.get(0) && mask.get(i) != 0) {
            f = 1;
        }
        flags.set(i, f);
    }

    /**
     * Writes {@code i} to {@code out[scan[i]]} for every kept row, bounded by {@code capacity}, and
     * the total kept to {@code outCount[0]}. Needs the flags as well as their scan.
     */
    public static void compactIndices(KernelContext ctx, IntArray flags, IntArray scan, IntArray outIndices, IntArray outCount, IntArray meta, int capacity) {
        int i = ctx.globalIdx;
        int n = meta.get(0);
        if (i < n) {
            int pos = scan.get(i);
            if (flags.get(i) == 1 && pos < capacity) {
                outIndices.set(pos, i);
            }
            if (i == n - 1) {
                outCount.set(0, pos + flags.get(i));
            }
        }
        if (i == 0 && n == 0) {
            outCount.set(0, 0);
        }
    }

    // ---------------------------------------------------------------- group-by over sorted keys

    /** {@code flags[i] = 1} where a sorted key starts a new group. */
    public static void groupHeadsInt(KernelContext ctx, IntArray sortedKeys, IntArray flags, IntArray meta) {
        int i = ctx.globalIdx;
        int f = 0;
        if (i < meta.get(0)) {
            f = (i == 0 || sortedKeys.get(i) != sortedKeys.get(i - 1)) ? 1 : 0;
        }
        flags.set(i, f);
    }

    /**
     * Group heads over {@code columns} INT64 key columns at {@code stride}, read through the sort
     * permutation: a row starts a group when any key column differs from the previous sorted row.
     */
    public static void groupHeadsLongs(KernelContext ctx, LongArray keys, IntArray perm, IntArray flags, IntArray meta, int columns, int stride) {
        int i = ctx.globalIdx;
        int f = 0;
        if (i < meta.get(0)) {
            if (i == 0) {
                f = 1;
            } else {
                int a = perm.get(i);
                int b = perm.get(i - 1);
                for (int c = 0; c < columns; c++) {
                    if (keys.get(c * stride + a) != keys.get(c * stride + b)) {
                        f = 1;
                    }
                }
            }
        }
        flags.set(i, f);
    }

    /** Group start positions from the head flags and their exclusive scan; group count to {@code outGroups[0]}. */
    public static void groupStarts(KernelContext ctx, IntArray flags, IntArray scan, IntArray starts, IntArray outGroups, IntArray meta) {
        int i = ctx.globalIdx;
        int n = meta.get(0);
        if (i < n) {
            if (flags.get(i) == 1) {
                starts.set(scan.get(i), i);
            }
            if (i == n - 1) {
                outGroups.set(0, scan.get(i) + flags.get(i));
            }
        }
        if (i == 0 && n == 0) {
            outGroups.set(0, 0);
        }
    }

    /**
     * One thread per group: aggregates every value column over the group's sorted range. The
     * aggregation codes are cuDF's: SUM 0, MIN 1, MAX 2, MEAN 3, COUNT 4.
     */
    public static void groupReduceInt(KernelContext ctx, IntArray sortedKeys, IntArray perm, IntArray starts, IntArray groups, DoubleArray values, IntArray outKeys,
            DoubleArray outResults, IntArray meta, int columns, int aggregation, int stride) {
        int g = ctx.globalIdx;
        int count = groups.get(0);
        if (g < count) {
            int n = meta.get(0);
            int start = starts.get(g);
            int end = (g + 1 < count) ? starts.get(g + 1) : n;
            outKeys.set(g, sortedKeys.get(start));
            for (int c = 0; c < columns; c++) {
                double acc = reduceRange(values, perm, c * stride, start, end, aggregation);
                outResults.set(c * stride + g, acc);
            }
        }
    }

    public static void groupReduceLongs(KernelContext ctx, LongArray keys, IntArray perm, IntArray starts, IntArray groups, DoubleArray values, LongArray outKeys,
            DoubleArray outResults, IntArray meta, int keyColumns, int valueColumns, int aggregation, int stride) {
        int g = ctx.globalIdx;
        int count = groups.get(0);
        if (g < count) {
            int n = meta.get(0);
            int start = starts.get(g);
            int end = (g + 1 < count) ? starts.get(g + 1) : n;
            int row = perm.get(start);
            for (int c = 0; c < keyColumns; c++) {
                outKeys.set(c * stride + g, keys.get(c * stride + row));
            }
            for (int c = 0; c < valueColumns; c++) {
                double acc = reduceRange(values, perm, c * stride, start, end, aggregation);
                outResults.set(c * stride + g, acc);
            }
        }
    }

    /** Workgroups of the block-parallel group reductions: each steps through groups wg, wg + n, ... */
    public static final int GROUP_WORKGROUPS = 2048;

    /**
     * Reduces column {@code c} of group {@code [start, end)} with the whole workgroup: its threads
     * stride over the rows, then a tree reduction in local memory. Thread 0 gets the result.
     */
    private static double blockReduce(KernelContext ctx, double[] part, DoubleArray values, IntArray perm, int base, int start, int end, int aggregation) {
        double r = blockCombine(ctx, part, values, perm, base, start, end, aggregation, 1);
        return finish(r, aggregation, end - start);
    }

    /** MEAN divides by the row count; COUNT is the row count. */
    private static double finish(double r, int aggregation, int rows) {
        double f = r;
        if (aggregation == 3) {
            f = r / rows;
        } else if (aggregation == 4) {
            f = rows;
        }
        return f;
    }

    /**
     * Combines {@code values[base + idx(k)]} for {@code k} in {@code [start, end)} with the whole
     * workgroup, where {@code idx} is {@code perm} when {@code gather == 1} and the identity
     * otherwise. Every thread gets the result.
     */
    private static double blockCombine(KernelContext ctx, double[] part, DoubleArray values, IntArray perm, int base, int start, int end, int aggregation, int gather) {
        int tid = ctx.localIdx;
        double acc = identity(aggregation);
        for (int k = start + tid; k < end; k += BLOCK) {
            int index = gather == 1 ? perm.get(k) : k;
            acc = combine(acc, values.get(base + index), aggregation);
        }
        part[tid] = acc;
        ctx.localBarrier();
        for (int s = BLOCK / 2; s > 0; s >>= 1) {
            if (tid < s) {
                part[tid] = combine(part[tid], part[tid + s], aggregation);
            }
            ctx.localBarrier();
        }
        double r = part[0];
        ctx.localBarrier();
        return r;
    }

    /** Rows a workgroup takes in the two-level group reduction. */
    public static final int GROUP_TILE = BLOCK * 16;

    /** The group containing {@code row}: the last start at or before it. */
    private static int groupOf(IntArray starts, int count, int row) {
        int lo = 0;
        int hi = count - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (starts.get(mid) <= row) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }

    /**
     * First level of the two-level group reduction, a workgroup a tile of {@link #GROUP_TILE} rows of
     * the sorted rows: each group segment in the tile is reduced by the workgroup. A group wholly in
     * the tile is finished here (its key in {@code outKeys}, or {@code keyColumns} INT64 keys when
     * {@code longKeys == 1}); a group that crosses the tile's edges leaves a partial: in slot 0 when
     * it began before the tile, in slot 1 when it begins in the tile and ends after it. Partials are
     * {@code partials[(c * tiles + tile) * 2 + slot]}. Launch {@code tiles * BLOCK} threads.
     */
    public static void groupPartials(KernelContext ctx, IntArray intKeys, LongArray longKeys, IntArray perm, IntArray starts, IntArray groups, DoubleArray values,
            IntArray outIntKeys, LongArray outLongKeys, DoubleArray outResults, DoubleArray partials, IntArray meta, int keyColumns, int columns, int aggregation, int stride,
            int tiles, int useLongKeys) {
        double[] part = ctx.allocateDoubleLocalArray(BLOCK);
        int count = groups.get(0);
        int n = meta.get(0);
        int tile = ctx.groupIdx;
        int rowStart = tile * GROUP_TILE;
        if (tile < tiles && rowStart < n && count > 0) {
            int rowEnd = Math.min(n, rowStart + GROUP_TILE);
            int g = groupOf(starts, count, rowStart);
            int more = 1;
            while (more == 1) {
                int start = starts.get(g);
                int end = (g + 1 < count) ? starts.get(g + 1) : n;
                int lo = Math.max(start, rowStart);
                int hi = Math.min(end, rowEnd);
                int whole = start >= rowStart && end <= rowEnd ? 1 : 0;
                int slot = start < rowStart ? 0 : 1;
                if (whole == 1 && ctx.localIdx == 0) {
                    if (useLongKeys == 1) {
                        int row = perm.get(start);
                        for (int c = 0; c < keyColumns; c++) {
                            outLongKeys.set(c * stride + g, longKeys.get(c * stride + row));
                        }
                    } else {
                        outIntKeys.set(g, intKeys.get(start));
                    }
                }
                for (int c = 0; c < columns; c++) {
                    double r = blockCombine(ctx, part, values, perm, c * stride, lo, hi, aggregation, 1);
                    if (ctx.localIdx == 0) {
                        if (whole == 1) {
                            outResults.set(c * stride + g, finish(r, aggregation, end - start));
                        } else {
                            partials.set((c * tiles + tile) * 2 + slot, r);
                        }
                    }
                }
                g = g + 1;
                more = g < count && starts.get(g) < rowEnd ? 1 : 0;
            }
        }
    }

    /**
     * Second level: a workgroup a group (stepping through groups) combines the partials of each
     * group that crossed a tile edge -- slot 1 of its first tile and slot 0 of each later tile it
     * covers -- and finishes it. Launch {@code workgroups * BLOCK} threads.
     */
    public static void groupFinish(KernelContext ctx, IntArray intKeys, LongArray longKeys, IntArray perm, IntArray starts, IntArray groups, IntArray outIntKeys,
            LongArray outLongKeys, DoubleArray outResults, DoubleArray partials, IntArray meta, int keyColumns, int columns, int aggregation, int stride, int tiles,
            int useLongKeys, int workgroups) {
        double[] part = ctx.allocateDoubleLocalArray(BLOCK);
        int count = groups.get(0);
        int n = meta.get(0);
        for (int g = ctx.groupIdx; g < count; g += workgroups) {
            int start = starts.get(g);
            int end = (g + 1 < count) ? starts.get(g + 1) : n;
            int first = start / GROUP_TILE;
            int last = (end - 1) / GROUP_TILE;
            if (first < last) {
                if (ctx.localIdx == 0) {
                    if (useLongKeys == 1) {
                        int row = perm.get(start);
                        for (int c = 0; c < keyColumns; c++) {
                            outLongKeys.set(c * stride + g, longKeys.get(c * stride + row));
                        }
                    } else {
                        outIntKeys.set(g, intKeys.get(start));
                    }
                }
                for (int c = 0; c < columns; c++) {
                    // slot 0 of tiles first+1..last, read with a stride of 2 from slot 0 of first+1
                    double r = blockCombineStrided(ctx, part, partials, (c * tiles + first + 1) * 2, last - first, aggregation);
                    if (ctx.localIdx == 0) {
                        double head = partials.get((c * tiles + first) * 2 + 1);
                        outResults.set(c * stride + g, finish(combine(head, r, aggregation), aggregation, end - start));
                    }
                }
            }
        }
    }

    /** Combines {@code count} values at {@code values[base + 2 * i]} with the whole workgroup. */
    private static double blockCombineStrided(KernelContext ctx, double[] part, DoubleArray values, int base, int count, int aggregation) {
        int tid = ctx.localIdx;
        double acc = identity(aggregation);
        for (int i = tid; i < count; i += BLOCK) {
            acc = combine(acc, values.get(base + 2 * i), aggregation);
        }
        part[tid] = acc;
        ctx.localBarrier();
        for (int s = BLOCK / 2; s > 0; s >>= 1) {
            if (tid < s) {
                part[tid] = combine(part[tid], part[tid + s], aggregation);
            }
            ctx.localBarrier();
        }
        double r = part[0];
        ctx.localBarrier();
        return r;
    }

    /**
     * {@link #groupReduceInt} with a workgroup per group: a group of many rows is reduced in
     * parallel instead of by one thread. Launch {@code workgroups * BLOCK} threads.
     */
    public static void groupReduceIntBlock(KernelContext ctx, IntArray sortedKeys, IntArray perm, IntArray starts, IntArray groups, DoubleArray values, IntArray outKeys,
            DoubleArray outResults, IntArray meta, int columns, int aggregation, int stride, int workgroups) {
        double[] part = ctx.allocateDoubleLocalArray(BLOCK);
        int count = groups.get(0);
        int n = meta.get(0);
        for (int g = ctx.groupIdx; g < count; g += workgroups) {
            int start = starts.get(g);
            int end = (g + 1 < count) ? starts.get(g + 1) : n;
            if (ctx.localIdx == 0) {
                outKeys.set(g, sortedKeys.get(start));
            }
            for (int c = 0; c < columns; c++) {
                double r = blockReduce(ctx, part, values, perm, c * stride, start, end, aggregation);
                if (ctx.localIdx == 0) {
                    outResults.set(c * stride + g, r);
                }
            }
        }
    }

    /** {@link #groupReduceLongs} with a workgroup per group (see {@link #groupReduceIntBlock}). */
    public static void groupReduceLongsBlock(KernelContext ctx, LongArray keys, IntArray perm, IntArray starts, IntArray groups, DoubleArray values, LongArray outKeys,
            DoubleArray outResults, IntArray meta, int keyColumns, int valueColumns, int aggregation, int stride, int workgroups) {
        double[] part = ctx.allocateDoubleLocalArray(BLOCK);
        int count = groups.get(0);
        int n = meta.get(0);
        for (int g = ctx.groupIdx; g < count; g += workgroups) {
            int start = starts.get(g);
            int end = (g + 1 < count) ? starts.get(g + 1) : n;
            if (ctx.localIdx == 0) {
                int row = perm.get(start);
                for (int c = 0; c < keyColumns; c++) {
                    outKeys.set(c * stride + g, keys.get(c * stride + row));
                }
            }
            for (int c = 0; c < valueColumns; c++) {
                double r = blockReduce(ctx, part, values, perm, c * stride, start, end, aggregation);
                if (ctx.localIdx == 0) {
                    outResults.set(c * stride + g, r);
                }
            }
        }
    }

    private static double reduceRange(DoubleArray values, IntArray perm, int base, int start, int end, int aggregation) {
        double acc = 0.0;
        if (aggregation == 1) {
            acc = Double.POSITIVE_INFINITY;
        } else if (aggregation == 2) {
            acc = Double.NEGATIVE_INFINITY;
        }
        for (int k = start; k < end; k++) {
            double v = values.get(base + perm.get(k));
            if (aggregation == 1) {
                acc = Math.min(acc, v);
            } else if (aggregation == 2) {
                acc = Math.max(acc, v);
            } else {
                acc += v;
            }
        }
        if (aggregation == 3) {
            acc = acc / (end - start);
        } else if (aggregation == 4) {
            acc = end - start;
        }
        return acc;
    }

    // ---------------------------------------------------------------- sort-free group-by of a small key range

    /** Most distinct key values (max - min + 1) the sort-free group-by takes; more go to the radix sort. */
    public static final int DENSE_SLOTS = 4096;

    /** Workgroups of {@link #denseTiles}: each reduces a contiguous run of tiles into its own partials. */
    public static final int DENSE_WORKGROUPS = 256;

    /** Value columns {@link #denseTiles} scans at once (local memory {@code 2 * BLOCK * DENSE_COLUMNS} doubles). */
    public static final int DENSE_COLUMNS = 4;

    /** Offset of the second half of {@link #denseTiles}' scan buffer. */
    private static final int PING = BLOCK * DENSE_COLUMNS;

    /** Workgroups of {@link #keyRangeBlocks}. */
    public static final int RANGE_WORKGROUPS = 1024;

    /**
     * Per-workgroup minimum and maximum of the live keys (INT32 or, with {@code useLongKeys == 1},
     * INT64), grid-stride: {@code partials[2 * block]} and {@code partials[2 * block + 1]}.
     */
    public static void keyRangeBlocks(KernelContext ctx, IntArray intKeys, LongArray longKeys, LongArray partials, IntArray meta, int useLongKeys, int gridSize) {
        long[] lo = ctx.allocateLongLocalArray(BLOCK);
        long[] hi = ctx.allocateLongLocalArray(BLOCK);
        int tid = ctx.localIdx;
        int n = meta.get(0);
        long mn = Long.MAX_VALUE;
        long mx = Long.MIN_VALUE;
        for (int i = ctx.globalIdx; i < n; i += gridSize) {
            long k;
            if (useLongKeys == 1) {
                k = longKeys.get(i);
            } else {
                k = intKeys.get(i);
            }
            mn = Math.min(mn, k);
            mx = Math.max(mx, k);
        }
        lo[tid] = mn;
        hi[tid] = mx;
        for (int d = BLOCK / 2; d > 0; d >>= 1) {
            ctx.localBarrier();
            if (tid < d) {
                lo[tid] = Math.min(lo[tid], lo[tid + d]);
                hi[tid] = Math.max(hi[tid], hi[tid + d]);
            }
        }
        if (tid == 0) {
            partials.set(2 * ctx.groupIdx, lo[0]);
            partials.set(2 * ctx.groupIdx + 1, hi[0]);
        }
    }

    /**
     * One workgroup combines the {@link #keyRangeBlocks} partials into {@code range}: the smallest
     * key, the largest, and the slot count {@code max - min + 1} when the live rows' keys span at
     * most {@code maxSlots} values, else 0 (the sort-free path then does nothing and the caller
     * sorts).
     */
    public static void keyRangeFinal(KernelContext ctx, LongArray partials, LongArray range, IntArray meta, int numPartials, int maxSlots) {
        long[] lo = ctx.allocateLongLocalArray(BLOCK);
        long[] hi = ctx.allocateLongLocalArray(BLOCK);
        int tid = ctx.localIdx;
        long mn = Long.MAX_VALUE;
        long mx = Long.MIN_VALUE;
        for (int i = tid; i < numPartials; i += BLOCK) {
            mn = Math.min(mn, partials.get(2 * i));
            mx = Math.max(mx, partials.get(2 * i + 1));
        }
        lo[tid] = mn;
        hi[tid] = mx;
        for (int d = BLOCK / 2; d > 0; d >>= 1) {
            ctx.localBarrier();
            if (tid < d) {
                lo[tid] = Math.min(lo[tid], lo[tid + d]);
                hi[tid] = Math.max(hi[tid], hi[tid + d]);
            }
        }
        if (tid == 0) {
            long a = lo[0];
            long b = hi[0];
            // b - a wraps negative only when the true spread is 2^63 or more
            long spread = b - a;
            long slots = 0L;
            if (meta.get(0) > 0 && spread >= 0L && spread < maxSlots) {
                slots = spread + 1L;
            }
            range.set(0, a);
            range.set(1, b);
            range.set(2, slots);
        }
    }

    /**
     * The sort-free group-by of a small key range ({@code range[2]} slots from key {@code range[0]};
     * nothing when 0). Workgroup {@code w} takes a contiguous run of tiles and keeps its own partial
     * per (slot, column) at {@code partials[((w * DENSE_SLOTS) + slot) * columns + c]} and its row
     * count per slot in {@code counts}. A tile of {@link #BLOCK} rows is sorted by slot in local
     * memory (bitonic, on {@code slot << 8 | lane}, so ties keep row order), every slot's run is
     * reduced by a segmented scan, and the run's last lane folds the result into the partial: no
     * atomics, and the same rows in the same order give the same result on every run. Launch
     * {@code DENSE_WORKGROUPS * BLOCK} threads.
     */
    public static void denseTiles(KernelContext ctx, IntArray intKeys, LongArray longKeys, DoubleArray values, LongArray range, DoubleArray partials, IntArray counts,
            IntArray meta, int columns, int aggregation, int stride, int useLongKeys) {
        int[] sorted = ctx.allocateIntLocalArray(BLOCK);
        double[] acc = ctx.allocateDoubleLocalArray(2 * BLOCK * DENSE_COLUMNS);
        int tid = ctx.localIdx;
        int w = ctx.groupIdx;
        int slots = (int) range.get(2);
        int n = meta.get(0);
        if (slots > 0) {
            long min = range.get(0);
            double id = identity(aggregation);
            int base = w * DENSE_SLOTS;
            for (int s = tid; s < slots; s += BLOCK) {
                counts.set(base + s, 0);
                for (int c = 0; c < columns; c++) {
                    partials.set((base + s) * columns + c, id);
                }
            }
            int tilesTotal = (n + BLOCK - 1) / BLOCK;
            int tilesPer = (tilesTotal + DENSE_WORKGROUPS - 1) / DENSE_WORKGROUPS;
            int t0 = w * tilesPer;
            int t1 = Math.min(tilesTotal, t0 + tilesPer);
            int valueColumns = aggregation == 4 ? 0 : columns;
            for (int tile = t0; tile < t1; tile++) {
                int row = tile * BLOCK + tid;
                int slot = DENSE_SLOTS;
                if (row < n) {
                    long k;
                    if (useLongKeys == 1) {
                        k = longKeys.get(row);
                    } else {
                        k = intKeys.get(row);
                    }
                    slot = (int) (k - min);
                }
                // the slots' partials and counts are global: order their initialisation and the
                // previous tile's updates before this tile reads them (OpenCL's local barrier
                // fences local memory only)
                ctx.globalBarrier();
                ctx.localBarrier();
                sorted[tid] = (slot << 8) | tid;
                for (int size = 2; size <= BLOCK; size <<= 1) {
                    for (int half = size >> 1; half > 0; half >>= 1) {
                        ctx.localBarrier();
                        int partner = tid ^ half;
                        if (partner > tid) {
                            int a = sorted[tid];
                            int b = sorted[partner];
                            int ascending = (tid & size) == 0 ? 1 : 0;
                            if ((ascending == 1 && a > b) || (ascending == 0 && a < b)) {
                                sorted[tid] = b;
                                sorted[partner] = a;
                            }
                        }
                    }
                }
                ctx.localBarrier();
                int mine = sorted[tid];
                int mySlot = mine >> 8;
                int srcRow = tile * BLOCK + (mine & 0xFF);
                // the first lane of this slot's run
                int lo = 0;
                int hi = tid;
                while (lo < hi) {
                    int mid = (lo + hi) >>> 1;
                    if ((sorted[mid] >> 8) < mySlot) {
                        lo = mid + 1;
                    } else {
                        hi = mid;
                    }
                }
                int head = lo;
                int last = 0;
                if (tid == BLOCK - 1) {
                    last = 1;
                } else if ((sorted[tid + 1] >> 8) != mySlot) {
                    last = 1;
                }
                int valid = mySlot < slots ? 1 : 0;
                for (int c0 = 0; c0 < valueColumns; c0 += DENSE_COLUMNS) {
                    int group = Math.min(DENSE_COLUMNS, valueColumns - c0);
                    for (int j = 0; j < group; j++) {
                        double v = id;
                        if (valid == 1) {
                            v = values.get((c0 + j) * stride + srcRow);
                        }
                        acc[j * BLOCK + tid] = v;
                    }
                    // segmented inclusive scan, ping-pong between the two halves of acc
                    int src = 0;
                    for (int off = 1; off < BLOCK; off <<= 1) {
                        ctx.localBarrier();
                        int dst = PING - src;
                        int from = tid - off;
                        for (int j = 0; j < group; j++) {
                            double o = acc[src + j * BLOCK + tid];
                            if (from >= head) {
                                o = combine(o, acc[src + j * BLOCK + from], aggregation);
                            }
                            acc[dst + j * BLOCK + tid] = o;
                        }
                        src = dst;
                    }
                    if (valid == 1 && last == 1) {
                        for (int j = 0; j < group; j++) {
                            int at = (base + mySlot) * columns + c0 + j;
                            partials.set(at, combine(partials.get(at), acc[src + j * BLOCK + tid], aggregation));
                        }
                    }
                    ctx.localBarrier();
                }
                if (valid == 1 && last == 1) {
                    counts.set(base + mySlot, counts.get(base + mySlot) + tid - head + 1);
                }
            }
        }
    }

    /**
     * Combines the {@link #denseTiles} partials of every workgroup, in workgroup order: thread
     * {@code slot * columns + c} writes {@code slotResults[c * DENSE_SLOTS + slot]}; column 0's thread
     * also writes the slot's row count. Launch at least {@code DENSE_SLOTS * columns} threads.
     */
    public static void denseCombine(KernelContext ctx, DoubleArray partials, IntArray counts, LongArray range, DoubleArray slotResults, IntArray slotCounts, int columns,
            int aggregation) {
        int slots = (int) range.get(2);
        int t = ctx.globalIdx;
        if (t < slots * columns) {
            int slot = t / columns;
            int c = t - slot * columns;
            double acc = identity(aggregation);
            int rows = 0;
            for (int w = 0; w < DENSE_WORKGROUPS; w++) {
                int at = w * DENSE_SLOTS + slot;
                acc = combine(acc, partials.get(at * columns + c), aggregation);
                if (c == 0) {
                    rows += counts.get(at);
                }
            }
            slotResults.set(c * DENSE_SLOTS + slot, acc);
            if (c == 0) {
                slotCounts.set(slot, rows);
            }
        }
    }

    /**
     * One workgroup writes the slots that hold rows as groups, in ascending key order: the key
     * ({@code range[0] + slot}, INT32 or INT64), each column's result finished for MEAN and COUNT,
     * and the group count to {@code outGroups[0]}. Nothing when the sort-free path was not taken.
     */
    public static void denseCompact(KernelContext ctx, DoubleArray slotResults, IntArray slotCounts, LongArray range, IntArray outIntKeys, LongArray outLongKeys,
            DoubleArray outResults, IntArray outGroups, int columns, int aggregation, int stride, int useLongKeys) {
        int[] scan = ctx.allocateIntLocalArray(BLOCK);
        int tid = ctx.localIdx;
        int slots = (int) range.get(2);
        if (slots > 0) {
            long min = range.get(0);
            int running = 0;
            for (int s0 = 0; s0 < slots; s0 += BLOCK) {
                int s = s0 + tid;
                int rows = 0;
                if (s < slots) {
                    rows = slotCounts.get(s);
                }
                int flag = rows > 0 ? 1 : 0;
                ctx.localBarrier();
                scan[tid] = flag;
                for (int off = 1; off < BLOCK; off <<= 1) {
                    ctx.localBarrier();
                    int add = 0;
                    if (tid >= off) {
                        add = scan[tid - off];
                    }
                    ctx.localBarrier();
                    scan[tid] = scan[tid] + add;
                }
                ctx.localBarrier();
                if (flag == 1) {
                    int g = running + scan[tid] - 1;
                    if (useLongKeys == 1) {
                        outLongKeys.set(g, min + s);
                    } else {
                        outIntKeys.set(g, (int) (min + s));
                    }
                    for (int c = 0; c < columns; c++) {
                        outResults.set(c * stride + g, finish(slotResults.get(c * DENSE_SLOTS + s), aggregation, rows));
                    }
                }
                running = running + scan[BLOCK - 1];
            }
            if (tid == 0) {
                outGroups.set(0, running);
            }
        }
    }

    // ---------------------------------------------------------------- reductions

    /**
     * Tree reduction of a strided slice: block {@code b} reduces rows {@code b*BLOCK + tid},
     * {@code + gridSize}, ... into {@code partials[b]}. Codes as in {@link #groupReduceInt};
     * MEAN reduces as SUM and is divided at the end.
     */
    public static void reduceBlocksDouble(KernelContext ctx, DoubleArray values, DoubleArray partials, IntArray meta, int operation, int gridSize) {
        double[] s = ctx.allocateDoubleLocalArray(256);
        int tid = ctx.localIdx;
        int n = meta.get(0);
        double acc = identity(operation);
        for (int i = ctx.globalIdx; i < n; i += gridSize) {
            acc = combine(acc, values.get(i), operation);
        }
        s[tid] = acc;
        for (int d = 128; d > 0; d >>= 1) {
            ctx.localBarrier();
            if (tid < d) {
                s[tid] = combine(s[tid], s[tid + d], operation);
            }
        }
        if (tid == 0) {
            partials.set(ctx.groupIdx, s[0]);
        }
    }

    /** Final reduction of {@code numPartials} partials by one work-group; MEAN divides by n. */
    public static void reduceFinalDouble(KernelContext ctx, DoubleArray partials, DoubleArray out, IntArray meta, int operation, int numPartials) {
        double[] s = ctx.allocateDoubleLocalArray(256);
        int tid = ctx.localIdx;
        double acc = identity(operation);
        for (int i = tid; i < numPartials; i += 256) {
            acc = combine(acc, partials.get(i), operation);
        }
        s[tid] = acc;
        for (int d = 128; d > 0; d >>= 1) {
            ctx.localBarrier();
            if (tid < d) {
                s[tid] = combine(s[tid], s[tid + d], operation);
            }
        }
        if (tid == 0) {
            double r = s[0];
            if (operation == 3) {
                r = r / meta.get(0);
            }
            out.set(0, r);
        }
    }

    private static double identity(int operation) {
        double r = 0.0;
        if (operation == 1) {
            r = Double.POSITIVE_INFINITY;
        } else if (operation == 2) {
            r = Double.NEGATIVE_INFINITY;
        }
        return r;
    }

    private static double combine(double a, double b, int operation) {
        double r;
        if (operation == 1) {
            r = Math.min(a, b);
        } else if (operation == 2) {
            r = Math.max(a, b);
        } else {
            r = a + b;
        }
        return r;
    }

    // ---------------------------------------------------------------- membership

    /** {@code outMask[i] = 1} when {@code keys[i]} occurs in the sorted {@code set}; binary search. */
    public static void containedInSortedInt(KernelContext ctx, IntArray keys, IntArray sortedSet, ByteArray outMask, IntArray meta) {
        int i = ctx.globalIdx;
        if (i < meta.get(0)) {
            int key = keys.get(i);
            int lo = 0;
            int hi = meta.get(1) - 1;
            byte found = 0;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                int v = sortedSet.get(mid);
                if (v == key) {
                    found = 1;
                    lo = hi + 1;
                } else if (v < key) {
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            outMask.set(i, found);
        }
    }

    public static void containedInSortedLong(KernelContext ctx, LongArray keys, LongArray sortedSet, ByteArray outMask, IntArray meta) {
        int i = ctx.globalIdx;
        if (i < meta.get(0)) {
            long key = keys.get(i);
            int lo = 0;
            int hi = meta.get(1) - 1;
            byte found = 0;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                long v = sortedSet.get(mid);
                if (v == key) {
                    found = 1;
                    lo = hi + 1;
                } else if (v < key) {
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            outMask.set(i, found);
        }
    }

    /** Copies {@code meta[1]} (the set size) into {@code meta2[0]} so the set sort can reuse the row-count kernels. */
    public static void setSizeAsRows(KernelContext ctx, IntArray meta, IntArray setMeta) {
        if (ctx.globalIdx == 0) {
            setMeta.set(0, meta.get(1));
        }
    }
}
