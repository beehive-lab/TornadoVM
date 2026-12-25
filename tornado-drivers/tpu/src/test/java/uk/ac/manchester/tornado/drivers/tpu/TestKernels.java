/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.drivers.tpu;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.math.TornadoMath;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;

/** The kernels of {@link TPUKernelsTest}, each run on the JVM and on the device. */
public final class TestKernels {

    private TestKernels() {
    }

    public static void vectorAdd(KernelContext ctx, FloatArray a, FloatArray b, FloatArray c, int total) {
        int id = ctx.globalIdx;
        if (id < total) {
            c.set(id, a.get(id) + b.get(id));
        }
    }

    public static void saxpyPositive(KernelContext ctx, FloatArray x, FloatArray y, float alpha, int total) {
        int id = ctx.globalIdx;
        if (id < total && x.get(id) > 0) {
            y.set(id, alpha * x.get(id) + y.get(id));
        }
    }

    public static void matrixMultiply(KernelContext ctx, FloatArray a, FloatArray b, FloatArray c, int n) {
        int row = ctx.globalIdx;
        int column = ctx.globalIdy;
        if (row < n && column < n) {
            float sum = 0;
            for (int k = 0; k < n; k++) {
                sum += a.get(row * n + k) * b.get(k * n + column);
            }
            c.set(row * n + column, sum);
        }
    }

    public static void stencil(KernelContext ctx, FloatArray in, FloatArray out, int n) {
        int i = ctx.globalIdx;
        int j = ctx.globalIdy;
        if (i < n && j < n) {
            if (i > 0 && i < n - 1 && j > 0 && j < n - 1) {
                out.set(i * n + j, 0.25f * (in.get((i - 1) * n + j) + in.get((i + 1) * n + j) + in.get(i * n + j - 1) + in.get(i * n + j + 1)));
            } else {
                out.set(i * n + j, in.get(i * n + j));
            }
        }
    }

    public static void reverseInGroup(KernelContext ctx, IntArray in, IntArray out, int total) {
        int id = ctx.globalIdx;
        int[] tile = ctx.allocateIntLocalArray(16);
        if (id < total) {
            tile[ctx.localIdx] = in.get(id) * 3;
        }
        ctx.localBarrier();
        if (id < total) {
            out.set(id, tile[ctx.localGroupSizeX - 1 - ctx.localIdx] + ctx.groupIdx);
        }
    }

    /** The sum of each work-group by halving, in local memory. */
    public static void groupSums(KernelContext ctx, FloatArray in, FloatArray sums, int total) {
        int id = ctx.globalIdx;
        float[] tile = ctx.allocateFloatLocalArray(32);
        if (id < total) {
            tile[ctx.localIdx] = in.get(id);
        }
        for (int stride = ctx.localGroupSizeX / 2; stride > 0; stride /= 2) {
            ctx.localBarrier();
            if (ctx.localIdx < stride) {
                tile[ctx.localIdx] += tile[ctx.localIdx + stride];
            }
        }
        if (id < total && ctx.localIdx == 0) {
            sums.set(ctx.groupIdx, tile[0]);
        }
    }

    public static void mandelbrot(KernelContext ctx, IntArray out, int n, int iterations) {
        int i = ctx.globalIdx;
        int j = ctx.globalIdy;
        if (i < n && j < n) {
            float cr = 3.0f * i / n - 2.0f;
            float ci = 2.0f * j / n - 1.0f;
            float zr = 0;
            float zi = 0;
            int k = 0;
            while (k < iterations && zr * zr + zi * zi < 4.0f) {
                float next = zr * zr - zi * zi + cr;
                zi = 2.0f * zr * zi + ci;
                zr = next;
                k++;
            }
            out.set(i * n + j, k);
        }
    }

    public static void histogram(KernelContext ctx, IntArray data, IntArray bins, int total) {
        int id = ctx.globalIdx;
        if (id < total) {
            ctx.atomicAdd(bins, data.get(id) & 15, 1);
        }
    }

    public static void histogramOfBlocks(KernelContext ctx, IntArray data, IntArray bins, int blocks, int block) {
        int id = ctx.globalIdx;
        if (id < blocks) {
            for (int k = 0; k < block; k++) {
                int value = data.get(id * block + k);
                if ((value & 1) == 0) {
                    ctx.atomicAdd(bins, value & 15, value);
                }
            }
        }
    }

    public static void nBody(KernelContext ctx, FloatArray position, FloatArray force, int bodies) {
        int id = ctx.globalIdx;
        if (id < bodies) {
            float fx = 0;
            float fy = 0;
            float fz = 0;
            float px = position.get(4 * id);
            float py = position.get(4 * id + 1);
            float pz = position.get(4 * id + 2);
            for (int j = 0; j < bodies; j++) {
                float dx = position.get(4 * j) - px;
                float dy = position.get(4 * j + 1) - py;
                float dz = position.get(4 * j + 2) - pz;
                float inverse = 1.0f / TornadoMath.sqrt(dx * dx + dy * dy + dz * dz + 0.01f);
                float s = position.get(4 * j + 3) * inverse * inverse * inverse;
                fx += s * dx;
                fy += s * dy;
                fz += s * dz;
            }
            force.set(3 * id, fx);
            force.set(3 * id + 1, fy);
            force.set(3 * id + 2, fz);
        }
    }

    public static void convolution(KernelContext ctx, FloatArray in, FloatArray weights, FloatArray out, int total, int radius) {
        int id = ctx.globalIdx;
        if (id < total) {
            float sum = 0;
            for (int k = -radius; k <= radius; k++) {
                int at = id + k;
                if (at >= 0 && at < total) {
                    sum += in.get(at) * weights.get(k + radius);
                }
            }
            out.set(id, sum);
        }
    }

    /** A generator per work-item: more rounds than are unrolled, on longs. */
    public static void xorShift(KernelContext ctx, LongArray state, IntArray high, int total, int rounds) {
        int id = ctx.globalIdx;
        if (id < total) {
            long s = state.get(id);
            int h = 0;
            for (int r = 0; r < rounds; r++) {
                s ^= s << 13;
                s ^= s >>> 7;
                s ^= s << 17;
                h = (h << 1) ^ (int) (s >> 40);
            }
            state.set(id, s);
            high.set(id, h);
        }
    }

    /** Each work-item's loop has another length. */
    public static void prefixSums(KernelContext ctx, IntArray in, IntArray out, int total) {
        int id = ctx.globalIdx;
        if (id < total) {
            int sum = 0;
            for (int j = 0; j <= id; j++) {
                sum += in.get(j);
            }
            out.set(id, sum);
        }
    }

    /** A long loop with barriers that all work-items leave together, over a local array. */
    public static void diffuseInGroup(KernelContext ctx, FloatArray field, int total, int steps) {
        int id = ctx.globalIdx;
        int local = ctx.localIdx;
        int size = ctx.localGroupSizeX;
        float[] tile = ctx.allocateFloatLocalArray(16);
        if (id < total) {
            float value = field.get(id);
            for (int s = 0; s < steps; s++) {
                tile[local] = value;
                ctx.localBarrier();
                float left = local > 0 ? tile[local - 1] : value;
                float right = local < size - 1 ? tile[local + 1] : value;
                ctx.localBarrier();
                value = 0.5f * value + 0.25f * (left + right);
            }
            field.set(id, value);
        }
    }

    /** The first match after each position, found by leaving the loop early. */
    public static void nextMatch(KernelContext ctx, IntArray in, IntArray out, int total, int wanted) {
        int id = ctx.globalIdx;
        if (id < total) {
            int found = -1;
            for (int j = id; j < total; j++) {
                if ((in.get(j) & 31) == wanted) {
                    found = j;
                    break;
                }
            }
            out.set(id, found);
        }
    }

    /** Primes in a range by trial division: a loop that depends on data inside another. */
    public static void countPrimes(KernelContext ctx, IntArray counts, int total, int range) {
        int id = ctx.globalIdx;
        if (id < total) {
            int count = 0;
            for (int n = Math.max(2, id * range); n < (id + 1) * range; n++) {
                boolean prime = true;
                for (int d = 2; d * d <= n; d++) {
                    if (n % d == 0) {
                        prime = false;
                        break;
                    }
                }
                if (prime) {
                    count++;
                }
            }
            counts.set(id, count);
        }
    }

    public static void rowMaxima(KernelContext ctx, FloatArray matrix, FloatArray maxima, int rows, int columns) {
        int id = ctx.globalIdx;
        if (id < rows) {
            float best = matrix.get(id * columns);
            for (int j = 1; j < columns; j++) {
                best = Math.max(best, matrix.get(id * columns + j));
            }
            maxima.set(id, best);
        }
    }

    public static void transpose(KernelContext ctx, float[] in, float[] out, int rows, int columns) {
        int i = ctx.globalIdx;
        int j = ctx.globalIdy;
        if (i < rows && j < columns) {
            out[j * rows + i] = in[i * columns + j];
        }
    }

    public static void smallTypes(KernelContext ctx, ByteArray bytes, short[] shorts, char[] chars, DoubleArray doubles, int total) {
        int id = ctx.globalIdx;
        if (id < total) {
            int sum = bytes.get(id) + shorts[id] + chars[id];
            bytes.set(id, (byte) (sum * 7));
            shorts[id] = (short) (sum >> 1);
            chars[id] = (char) (sum >>> 2);
            doubles.set(id, Math.sqrt(doubles.get(id)) / 3.0 + (int) (doubles.get(id) * 1e3));
        }
    }

    /** Integer division, remainder, shifts and saturating conversions at the edges of their ranges. */
    public static void integerEdges(KernelContext ctx, IntArray a, IntArray b, IntArray out, FloatArray floats, int total) {
        int id = ctx.globalIdx;
        if (id < total) {
            int x = a.get(id);
            int y = b.get(id);
            out.set(8 * id, x / (y | 1));
            out.set(8 * id + 1, x % (y | 1));
            out.set(8 * id + 2, x >> y);
            out.set(8 * id + 3, x >>> y);
            out.set(8 * id + 4, x ^ ~y);
            out.set(8 * id + 5, (int) floats.get(id));
            out.set(8 * id + 6, Integer.compareUnsigned(x, y));
            out.set(8 * id + 7, id % 5 == 3 ? (int) ((long) x * y >> 32) : -id);
        }
    }

    /** Work-items gather rows and scatter them back in another order, with a data-dependent index. */
    public static void permute(KernelContext ctx, FloatArray in, IntArray order, FloatArray out, int rows, int columns) {
        int id = ctx.globalIdx;
        if (id < rows) {
            int to = order.get(id);
            for (int j = 0; j < columns; j++) {
                out.set(to * columns + j, in.get(id * columns + j));
            }
        }
    }

    public static void scale(KernelContext ctx, FloatArray in, FloatArray out, float by, int total) {
        int id = ctx.globalIdx;
        if (id < total) {
            out.set(id, in.get(id) * by);
        }
    }

    /** Ints and longs in an array of bytes. */
    static void wordsInBytes(KernelContext context, ByteArray in, ByteArray out, int n) {
        int id = context.globalIdx;
        if (id < n) {
            int at = 8 + 16 * id;
            out.setLong(at, in.getLong(at) ^ in.getInt(at + 8));
            out.setInt(at + 8, in.getInt(at + 4) + id);
        }
    }

    /** Loops with constant bounds, each short, that run half a million times together. */
    static void deepLoops(KernelContext context, IntArray a, int n) {
        int id = context.globalIdx;
        if (id < n) {
            int x = a.get(id);
            for (int i = 0; i < 20; i++) {
                for (int j = 0; j < 30; j++) {
                    for (int k = 0; k < 30; k++) {
                        for (int l = 0; l < 30; l++) {
                            x = (x * 31 + l) ^ (x >>> 7) + k;
                        }
                    }
                }
            }
            a.set(id, x);
        }
    }
}
