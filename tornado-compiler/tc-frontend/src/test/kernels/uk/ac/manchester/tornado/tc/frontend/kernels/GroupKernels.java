/*
 * Copyright (c) 2027, APT Group, Department of Computer Science,
 * The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.tc.frontend.kernels;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;

/**
 * Kernels whose threads communicate through barriers, shared arrays and atomic operations. They are correct
 * for work-groups of up to 64 threads and arrays of at least 16 elements. An index is taken modulo 16.
 */
public final class GroupKernels {

    private static final int N = 16;

    private GroupKernels() {
    }

    /** Each thread reads what another one wrote before the barrier. */
    public static void reverse(KernelContext context, IntArray data) {
        int[] tile = context.allocateIntLocalArray(64);
        tile[context.localIdx] = data.get(context.globalIdx % N);
        context.localBarrier();
        data.set(context.globalIdx % N, tile[context.localGroupSizeX - 1 - context.localIdx]);
    }

    /** The length of the shared array is an argument. */
    public static void rotate(KernelContext context, LongArray in, LongArray out, int by) {
        long[] tile = context.allocateLongLocalArray(64 + (by & 7));
        tile[context.localIdx + (by & 7)] = in.get(context.globalIdx % N) * 3;
        context.localBarrier();
        out.set(context.globalIdx % N, tile[(context.localIdx + 1) % context.localGroupSizeX + (by & 7)]);
    }

    /** Two arrays whose lengths are the same value are still two arrays. */
    public static void twoArrays(KernelContext context, IntArray data, int extra) {
        int[] first = context.allocateIntLocalArray(64 + (extra & 7));
        int[] second = context.allocateIntLocalArray(64 + (extra & 7));
        first[context.localIdx] = data.get(context.globalIdx % N);
        second[context.localIdx] = context.localIdx;
        context.localBarrier();
        int next = (context.localIdx + 1) % context.localGroupSizeX;
        data.set(context.globalIdx % N, first[next] * 7 + second[next]);
    }

    /** A prefix sum: a logarithmic number of phases, each of which reads the previous one. */
    public static void scan(KernelContext context, IntArray data) {
        int[] from = context.allocateIntLocalArray(64);
        int[] to = context.allocateIntLocalArray(64);
        int id = context.localIdx;
        from[id] = data.get(context.globalIdx % N);
        context.localBarrier();
        for (int step = 1; step < context.localGroupSizeX; step *= 2) {
            to[id] = id >= step ? from[id] + from[id - step] : from[id];
            context.localBarrier();
            from[id] = to[id];
            context.localBarrier();
        }
        data.set(context.globalIdx % N, from[id]);
    }

    /** A sum in a tree, where only some threads work in each phase, but all of them reach each barrier. */
    public static void reduce(KernelContext context, FloatArray data, FloatArray result) {
        float[] tile = context.allocateFloatLocalArray(64);
        int id = context.localIdx;
        tile[id] = data.get(context.globalIdx % N);
        context.localBarrier();
        for (int stride = context.localGroupSizeX / 2; stride > 0; stride >>= 1) {
            if (id < stride) {
                tile[id] += tile[id + stride];
            }
            context.localBarrier();
        }
        if (id == 0) {
            result.set(0, tile[0]);
        }
    }

    public static void histogram(KernelContext context, IntArray data, IntArray counts) {
        context.atomicAdd(counts, (data.get(context.globalIdx % N) & 0x7fffffff) % N, 1);
    }

    /** The value that the atomic operation returns gives each thread a slot of its own. */
    public static void filter(KernelContext context, IntArray data, IntArray out, IntArray next) {
        if (context.globalIdx == 0) {
            next.set(0, 0);
        }
        context.globalBarrier();
        int value = data.get(context.globalIdx % N);
        if ((value & 1) == 0) {
            out.set(context.atomicGetAndAdd(next, 0, 1), value);
        }
    }

    /** A maximum with a loop around a compare-and-exchange. */
    public static void casMaximum(KernelContext context, IntArray data, IntArray result) {
        int[] best = context.allocateIntLocalArray(1);
        if (context.localIdx == 0) {
            best[0] = Integer.MIN_VALUE;
        }
        context.localBarrier();
        int value = data.get(context.globalIdx % N);
        int seen = Integer.MIN_VALUE;
        while (seen < value) {
            int found = context.atomicCAS(best, 0, seen, value);
            if (found == seen) {
                break;
            }
            seen = found;
        }
        context.localBarrier();
        result.set(context.globalIdx % N, best[0]);
    }

    /** Only the first thread of the group that asks for a cell gets it: all other exchanges fail. */
    public static void claim(KernelContext context, IntArray data, IntArray out) {
        int[] owners = context.allocateIntLocalArray(4);
        int cell = data.get(context.globalIdx % N) & 3;
        if (context.localIdx < 4) {
            owners[context.localIdx] = -1;
        }
        context.localBarrier();
        int found = context.atomicCAS(owners, cell, -1, context.localIdx);
        context.localBarrier();
        out.set(context.globalIdx % N, found == -1 ? 100 + owners[cell] : owners[cell]);
    }

    /** What each operation returns, and what it leaves, combined per thread. */
    public static void previousValues(KernelContext context, IntArray data, IntArray out) {
        int[] cells = context.allocateIntLocalArray(4);
        if (context.localIdx == 0) {
            cells[0] = 0;
            cells[1] = Integer.MAX_VALUE;
            cells[2] = Integer.MIN_VALUE;
            cells[3] = -1;
        }
        context.localBarrier();
        int value = data.get(context.globalIdx % N);
        int lowest = context.atomicMin(cells, 1, value);
        int highest = context.atomicMax(cells, 2, value);
        int last = context.atomicExchange(cells, 3, value);
        context.atomicAdd(cells, 0, value);
        context.localBarrier();
        out.set(context.globalIdx % N, lowest + 31 * highest + 961 * last + cells[0] + cells[1] - cells[2]);
    }

    public static void globalMinimum(KernelContext context, LongArray data, LongArray result, IntArray index) {
        long value = data.get(context.globalIdx % N);
        context.atomicMin(result, 0, value);
        context.atomicMin(index, 1, (int) value);
        context.atomicAdd(result, 2, value);
    }

    public static void floatSums(KernelContext context, FloatArray data, DoubleArray sums, FloatArray single) {
        context.atomicAdd(sums, 0, data.get(context.globalIdx % N));
        context.atomicAdd(single, 0, data.get(context.globalIdx % N));
    }

    /** Two phases of copies to shared memory, of four values and of one. */
    public static void asyncCopies(KernelContext context, IntArray data, FloatArray reals, FloatArray out) {
        int[] tile = context.allocateIntLocalArray(64);
        float[] other = context.allocateFloatLocalArray(64);
        int id = context.globalIdx % N;
        if (id % 4 == 0) {
            context.asyncCopyToLocal16(tile, id, data, id);
        }
        context.asyncCopyToLocal(other, id, reals, id);
        context.asyncCopyCommit();
        context.asyncCopyWaitGroup(0);
        context.localBarrier();
        out.set(id, tile[N - 1 - id] + other[(id + 1) % N]);
    }

    /** Both calls of the helper use the array that the kernel allocates. */
    public static void helper(KernelContext context, IntArray data) {
        int[] tile = context.allocateIntLocalArray(64);
        int first = neighbour(context, tile, data.get(context.globalIdx % N));
        int second = neighbour(context, tile, first ^ 5);
        data.set(context.globalIdx % N, first - second);
    }

    private static int neighbour(KernelContext context, int[] tile, int value) {
        context.localBarrier();
        tile[context.localIdx] = value;
        context.localBarrier();
        return tile[(context.localIdx + 1) % context.localGroupSizeX];
    }
}
