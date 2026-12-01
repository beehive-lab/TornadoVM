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
package uk.ac.manchester.tornado.portable.parquet;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;

/**
 * Device decode of fixed-width Parquet column chunks, one thread per output row. The host has
 * parsed the page headers, decompressed the pages into {@code data} and described them:
 *
 * <ul>
 * <li>{@code pages}, {@link #PAGE_INTS} ints a page: first output row, rows, encoding (0 PLAIN, 1
 * dictionary), byte offset of its PLAIN values, byte offset of its column chunk's dictionary
 * values, bit width of its dictionary indices, first run and run count in {@code runs}, and the
 * offset of its value map in {@code vmap} (-1 when the page has no nulls); then, for pages
 * decompressed on the device, the page's byte offset, its level mode (1: a data page v1 whose
 * definition levels, with their 4-byte length, precede the values) and its run capacity, from
 * which {@link #parsePages} fills the value offset, the bit width and the runs; then the byte
 * offset where the page ends, its dictionary's value count (0 without one) and its value width.
 * Nothing is read past a page's end, and a dictionary index outside the dictionary is reported,
 * never followed.</li>
 * <li>{@code runs}, {@link #RUN_INTS} ints a run of the RLE / bit-packed hybrid dictionary indices:
 * index of its first value, values, kind (0 RLE, 1 bit-packed) and the RLE value or the byte offset
 * of the packed bits.</li>
 * <li>{@code vmap}: for a page with nulls, the value index of each of its rows, -1 for a null.</li>
 * <li>{@code meta}: rows, first page, page count, physical width (4 or 8), source kind (0 INT32, 1
 * INT64, 2 FLOAT, 3 DOUBLE) and whether to write validity.</li>
 * </ul>
 */
public final class GpuParquetKernels {

    public static final int PAGE_INTS = 15;
    public static final int RUN_INTS = 4;
    public static final int META_INTS = 6;

    private GpuParquetKernels() {
    }

    /** {@code width} (4 or 8) little-endian bytes at {@code offset}. */
    static long rawAt(ByteArray d, int offset, int width) {
        long v = 0;
        for (int b = width - 1; b >= 0; b--) {
            v = (v << 8) | (d.get(offset + b) & 0xFFL);
        }
        return v;
    }

    /** The last page of {@code [start, start + count)} whose first row is at most {@code row}. */
    static int findPage(IntArray pages, int start, int count, int row) {
        int lo = 0;
        int hi = count - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (pages.get((start + mid) * PAGE_INTS) <= row) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return start + lo;
    }

    /** Dictionary index of value {@code vi} of a page, from its runs. */
    static int dictIndex(ByteArray d, IntArray runs, int runStart, int runCount, int bitWidth, int vi) {
        int lo = 0;
        int hi = runCount - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (runs.get((runStart + mid) * RUN_INTS) <= vi) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        int r = (runStart + lo) * RUN_INTS;
        // a bit-packed run's slot holds its byte offset; at bit width 0 every index is 0
        int index = runs.get(r + 2) == 1 ? 0 : runs.get(r + 3);
        if (runs.get(r + 2) == 1 && bitWidth > 0) {
            long bit = (long) (vi - runs.get(r)) * bitWidth;
            int byteOffset = runs.get(r + 3) + (int) (bit >>> 3);
            long window = 0;
            for (int b = 4; b >= 0; b--) {
                window = (window << 8) | (d.get(byteOffset + b) & 0xFFL);
            }
            index = (int) ((window >>> (bit & 7)) & ((1L << bitWidth) - 1));
        }
        return index;
    }

    /** Value index of {@code row} within its page {@code page}, -1 for a null. */
    static int valueIndex(IntArray pages, IntArray vmap, int page, int row) {
        int p = page * PAGE_INTS;
        int vi = row - pages.get(p);
        int vmapOffset = pages.get(p + 8);
        if (vmapOffset >= 0) {
            vi = vmap.get(vmapOffset + vi);
        }
        return vi;
    }

    /** The raw bits of value {@code vi} of page {@code page}. */
    static long bitsAt(ByteArray d, IntArray pages, IntArray runs, int width, int page, int vi) {
        int p = page * PAGE_INTS;
        if (pages.get(p + 2) == 0) {
            return rawAt(d, pages.get(p + 3) + vi * width, width);
        }
        int index = dictIndex(d, runs, pages.get(p + 6), pages.get(p + 7), pages.get(p + 5), vi);
        if (index >= pages.get(p + 13)) {
            index = 0; // outside the dictionary: never read past it (decodeColumns reports it)
        }
        return rawAt(d, pages.get(p + 4) + index * width, width);
    }

    /**
     * One thread a page of a read decompressed on the device: finds where its values start and,
     * for a dictionary page, reads the bit width and parses the RLE / bit-packed run headers into
     * the page's run slots. A page whose runs do not fit, or end before its values do, gets a run
     * count of -1, which the host checks. {@code meta[0]} is the page count.
     */
    public static void parsePages(KernelContext kc, ByteArray d, IntArray pages, IntArray runs, IntArray meta) {
        int pg = kc.globalIdx;
        if (pg < meta.get(0)) {
            int p = pg * PAGE_INTS;
            int pos = pages.get(p + 9);
            int end = pages.get(p + 12);
            int values = pages.get(p + 1);
            int bad = 0;
            if (pages.get(p + 10) == 1) {
                if (pos + 4 > end) {
                    bad = 1;
                } else {
                    int levels = (int) rawAt(d, pos, 4);
                    if (levels < 0 || levels > end - pos - 4) {
                        bad = 1;
                    } else {
                        pos = pos + 4 + levels;
                    }
                }
            }
            if (bad == 1) {
                pages.set(p + 7, -1);
            } else if (pages.get(p + 2) == 0) {
                pages.set(p + 3, pos);
                // the read is null-free here: every row has a value of the page's width
                long need = (long) values * pages.get(p + 14);
                pages.set(p + 7, need > (long) (end - pos) ? -1 : 0);
            } else if (pos >= end) {
                pages.set(p + 7, -1);
            } else {
                int bitWidth = d.get(pos) & 0xFF;
                pos = pos + 1;
                pages.set(p + 3, pos);
                pages.set(p + 5, bitWidth);
                int runStart = pages.get(p + 6);
                int capacity = pages.get(p + 11);
                int dictValues = pages.get(p + 13);
                int valueBytes = (bitWidth + 7) / 8;
                int filled = 0;
                int n = 0;
                bad = bitWidth > 32 ? 1 : 0;
                while (filled < values && n < capacity && bad == 0) {
                    long header = 0;
                    int shift = 0;
                    int more = 1;
                    while (more == 1) {
                        if (pos >= end) {
                            bad = 1;
                            more = 0;
                        } else {
                            int x = d.get(pos) & 0xFF;
                            pos = pos + 1;
                            header = header | ((long) (x & 0x7F) << shift);
                            shift = shift + 7;
                            more = (x & 0x80) != 0 && shift < 35 ? 1 : 0;
                        }
                    }
                    if (bad == 0) {
                        int r = (runStart + n) * RUN_INTS;
                        if ((header & 1L) == 0L) {
                            int count = (int) Math.min(header >>> 1, (long) (values - filled));
                            if (count <= 0 || valueBytes > end - pos) {
                                bad = 1;
                            } else {
                                int value = 0;
                                for (int i = 0; i < valueBytes; i++) {
                                    value = value | ((d.get(pos + i) & 0xFF) << (8 * i));
                                }
                                pos = pos + valueBytes;
                                if (value < 0 || value >= dictValues) {
                                    bad = 1;
                                }
                                runs.set(r, filled);
                                runs.set(r + 1, count);
                                runs.set(r + 2, 0);
                                runs.set(r + 3, value);
                                filled = filled + count;
                            }
                        } else {
                            long groups = header >>> 1;
                            int count = (int) Math.min(groups * 8, (long) (values - filled));
                            if (count <= 0 || groups * bitWidth > (long) (end - pos)) {
                                bad = 1;
                            } else {
                                runs.set(r, filled);
                                runs.set(r + 1, count);
                                runs.set(r + 2, 1);
                                runs.set(r + 3, pos);
                                pos = pos + (int) (groups * bitWidth);
                                filled = filled + count;
                            }
                        }
                        n = n + 1;
                    }
                }
                pages.set(p + 7, filled == values && bad == 0 ? n : -1);
            }
        }
    }

    public static void decodeInt(KernelContext kc, ByteArray data, IntArray pages, IntArray runs, IntArray vmap, IntArray meta, IntArray out, ByteArray valid) {
        int row = kc.globalIdx;
        if (row < meta.get(0)) {
            int page = findPage(pages, meta.get(1), meta.get(2), row);
            int vi = valueIndex(pages, vmap, page, row);
            long bits = vi < 0 ? 0L : bitsAt(data, pages, runs, meta.get(3), page, vi);
            out.set(row, (int) bits);
            if (meta.get(5) == 1) {
                valid.set(row, (byte) (vi < 0 ? 0 : 1));
            }
        }
    }

    public static void decodeLong(KernelContext kc, ByteArray data, IntArray pages, IntArray runs, IntArray vmap, IntArray meta, LongArray out, ByteArray valid) {
        int row = kc.globalIdx;
        if (row < meta.get(0)) {
            int page = findPage(pages, meta.get(1), meta.get(2), row);
            int vi = valueIndex(pages, vmap, page, row);
            long bits = vi < 0 ? 0L : bitsAt(data, pages, runs, meta.get(3), page, vi);
            // an INT32 source (DECIMAL32, INT8/16, INT32 into INT64) is sign-extended
            long v = meta.get(4) == 0 ? (long) (int) bits : bits;
            out.set(row, v);
            if (meta.get(5) == 1) {
                valid.set(row, (byte) (vi < 0 ? 0 : 1));
            }
        }
    }

    public static void decodeDouble(KernelContext kc, ByteArray data, IntArray pages, IntArray runs, IntArray vmap, IntArray meta, DoubleArray out, ByteArray valid) {
        int row = kc.globalIdx;
        if (row < meta.get(0)) {
            int page = findPage(pages, meta.get(1), meta.get(2), row);
            int vi = valueIndex(pages, vmap, page, row);
            long bits = vi < 0 ? 0L : bitsAt(data, pages, runs, meta.get(3), page, vi);
            double v = meta.get(4) == 2 ? (double) Float.intBitsToFloat((int) bits) : Double.longBitsToDouble(bits);
            if (vi < 0) {
                v = 0.0;
            }
            out.set(row, v);
            if (meta.get(5) == 1) {
                valid.set(row, (byte) (vi < 0 ? 0 : 1));
            }
        }
    }

    /** Ints a column takes in {@link #decodeColumns}' table, after its {@link #TABLE_HEADER} ints. */
    public static final int COL_INTS = 7;

    /** Ints before the columns in {@link #decodeColumns}' table: rows, column count. */
    public static final int TABLE_HEADER = 2;

    /** Rows a thread of {@link #decodeColumns} decodes, {@link #DECODE_BLOCK} apart. */
    public static final int ROWS_PER_THREAD = 16;

    /** Work-group size of {@link #decodeColumns}. */
    public static final int DECODE_BLOCK = 256;

    /** Most runs {@link #decodeColumns} steps through linearly before it binary-searches. */
    private static final int RUN_STEPS = 8;

    /** The run of {@code [runStart, runStart + runCount)} holding value {@code vi}. */
    static int searchRun(IntArray runs, int runStart, int runCount, int vi) {
        int lo = 0;
        int hi = runCount - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (runs.get((runStart + mid) * RUN_INTS) <= vi) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return runStart + lo;
    }

    /**
     * {@code width} (4 or 8) little-endian bytes at byte {@code offset}, read as 32-bit words: two
     * or three aligned loads instead of a load a byte. The buffer has 8 bytes of slack past its
     * last value.
     */
    static long wordsAt(IntArray w, int offset, int width) {
        int i = offset >>> 2;
        int s = (offset & 3) * 8;
        long v = (w.get(i) & 0xFFFFFFFFL) | ((w.get(i + 1) & 0xFFFFFFFFL) << 32);
        if (s != 0) {
            long hi = w.get(i + 2) & 0xFFFFFFFFL;
            v = (v >>> s) | (hi << (64 - s));
        }
        if (width == 4) {
            v = v & 0xFFFFFFFFL;
        }
        return v;
    }

    /** {@link #runIndex} over the staging buffer read as words. */
    static int runIndexWords(IntArray w, IntArray runs, int run, int bitWidth, int vi) {
        int r = run * RUN_INTS;
        // a bit-packed run's slot holds its byte offset; at bit width 0 every index is 0
        int index = runs.get(r + 2) == 1 ? 0 : runs.get(r + 3);
        if (runs.get(r + 2) == 1 && bitWidth > 0) {
            long bit = (long) (vi - runs.get(r)) * bitWidth;
            int byteOffset = runs.get(r + 3) + (int) (bit >>> 3);
            long window = wordsAt(w, byteOffset, 8);
            index = (int) ((window >>> (bit & 7)) & ((1L << bitWidth) - 1));
        }
        return index;
    }

    /** Dictionary index of value {@code vi} in run {@code run}. */
    static int runIndex(ByteArray d, IntArray runs, int run, int bitWidth, int vi) {
        int r = run * RUN_INTS;
        // a bit-packed run's slot holds its byte offset; at bit width 0 every index is 0
        int index = runs.get(r + 2) == 1 ? 0 : runs.get(r + 3);
        if (runs.get(r + 2) == 1 && bitWidth > 0) {
            long bit = (long) (vi - runs.get(r)) * bitWidth;
            int byteOffset = runs.get(r + 3) + (int) (bit >>> 3);
            long window = 0;
            for (int b = 4; b >= 0; b--) {
                window = (window << 8) | (d.get(byteOffset + b) & 0xFFL);
            }
            index = (int) ((window >>> (bit & 7)) & ((1L << bitWidth) - 1));
        }
        return index;
    }

    /**
     * Every column of a read in one launch: {@code y} is the column, and a thread decodes
     * {@link #ROWS_PER_THREAD} rows {@link #DECODE_BLOCK} apart (writes stay coalesced), following
     * its page and dictionary run from one row to the next instead of searching for each row.
     * {@code table}: rows and column count, then per column its first page, page count, physical
     * width, source kind, output kind (0 INT32 into {@code ints}, 1 INT64 into {@code longs}, 2 FP64
     * into {@code doubles}), output offset in elements and validity offset (-1: none). {@code data} is
     * the staging buffer read as 32-bit words. {@code status[0]} becomes 1 when a dictionary index
     * lies outside its dictionary. Launch
     * {@code ceil(rows / (DECODE_BLOCK * ROWS_PER_THREAD)) * DECODE_BLOCK} by columns threads.
     */
    public static void decodeColumns(KernelContext kc, IntArray data, IntArray pages, IntArray runs, IntArray vmap, IntArray table, IntArray ints, LongArray longs,
            DoubleArray doubles, ByteArray valid, IntArray status) {
        int c = kc.globalIdy;
        int rows = table.get(0);
        if (c < table.get(1)) {
            int cb = TABLE_HEADER + c * COL_INTS;
            int firstPage = table.get(cb);
            int pageCount = table.get(cb + 1);
            int width = table.get(cb + 2);
            int srcKind = table.get(cb + 3);
            int kind = table.get(cb + 4);
            int outOff = table.get(cb + 5);
            int validOff = table.get(cb + 6);
            int lastPage = firstPage + pageCount;
            int base = kc.groupIdx * (DECODE_BLOCK * ROWS_PER_THREAD) + kc.localIdx;
            int page = -1;
            int run = -1;
            for (int j = 0; j < ROWS_PER_THREAD; j++) {
                int row = base + j * DECODE_BLOCK;
                if (row < rows) {
                    if (page < 0) {
                        page = findPage(pages, firstPage, pageCount, row);
                    } else {
                        while (page + 1 < lastPage && pages.get((page + 1) * PAGE_INTS) <= row) {
                            page = page + 1;
                            run = -1;
                        }
                    }
                    int p = page * PAGE_INTS;
                    int vi = row - pages.get(p);
                    int vmapOffset = pages.get(p + 8);
                    if (vmapOffset >= 0) {
                        vi = vmap.get(vmapOffset + vi);
                    }
                    long bits = 0L;
                    if (vi >= 0) {
                        if (pages.get(p + 2) == 0) {
                            bits = wordsAt(data, pages.get(p + 3) + vi * width, width);
                        } else {
                            int runStart = pages.get(p + 6);
                            int runEnd = runStart + pages.get(p + 7);
                            if (run < 0 || runs.get(run * RUN_INTS) > vi) {
                                run = searchRun(runs, runStart, runEnd - runStart, vi);
                            } else {
                                int steps = 0;
                                while (steps < RUN_STEPS && run + 1 < runEnd && runs.get((run + 1) * RUN_INTS) <= vi) {
                                    run = run + 1;
                                    steps = steps + 1;
                                }
                                if (run + 1 < runEnd && runs.get((run + 1) * RUN_INTS) <= vi) {
                                    run = searchRun(runs, runStart, runEnd - runStart, vi);
                                }
                            }
                            int index = runIndexWords(data, runs, run, pages.get(p + 5), vi);
                            if (index >= pages.get(p + 13)) {
                                // outside the dictionary: reported, and the read goes to the host
                                status.set(0, 1);
                                index = 0;
                            }
                            bits = wordsAt(data, pages.get(p + 4) + index * width, width);
                        }
                    }
                    if (kind == 0) {
                        ints.set(outOff + row, (int) bits);
                    } else if (kind == 1) {
                        // an INT32 source (DECIMAL32, INT8/16, INT32 into INT64) is sign-extended
                        long v = srcKind == 0 ? (long) (int) bits : bits;
                        longs.set(outOff + row, v);
                    } else {
                        double v = srcKind == 2 ? (double) Float.intBitsToFloat((int) bits) : Double.longBitsToDouble(bits);
                        if (vi < 0) {
                            v = 0.0;
                        }
                        doubles.set(outOff + row, v);
                    }
                    if (validOff >= 0) {
                        valid.set(validOff + row, (byte) (vi < 0 ? 0 : 1));
                    }
                }
            }
        }
    }
}
