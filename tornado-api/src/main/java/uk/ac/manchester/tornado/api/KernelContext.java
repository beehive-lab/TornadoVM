/*
 * Copyright (c) 2013-2023, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.api;

import uk.ac.manchester.tornado.api.enums.DeviceLaunchMode;
import uk.ac.manchester.tornado.api.enums.MMAShape;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FP8Array;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.api.types.arrays.ShortArray;
import uk.ac.manchester.tornado.api.types.matrix.Matrix8x8Float;
import uk.ac.manchester.tornado.api.types.matrix.Matrix8x8Half;
import uk.ac.manchester.tornado.api.types.matrix.MatrixFragmentA;
import uk.ac.manchester.tornado.api.types.matrix.MatrixFragmentAcc;
import uk.ac.manchester.tornado.api.types.matrix.MatrixFragmentB;
import uk.ac.manchester.tornado.api.types.vectors.Float4;
import uk.ac.manchester.tornado.api.types.vectors.Half2;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Context of TornadoVM execution to exploit kernel-parallel applications, in
 * which the parallelism is implicit.
 * <p>
 * The application can access thread-id for 1D, 2D and 3D dimensions.
 * Additionally, the application can access local memory (OpenCL terminology),
 * or shared memory (CUDA terminology) as well as synchronization primitives
 * such as barriers.
 *
 * <p>
 * <ul>
 * <li>{@link KernelContext} is an object exposed by the TornadoVM API in order
 * to leverage low-level programming features provided by heterogeneous
 * frameworks (e.g. OpenCL, CUDA) to the developers, such as thread-id, access
 * to local/shared memory and barriers.</li>
 * <li>{@link KernelContext} provides a Java API that is transparently
 * translated to both OpenCL and CUDA by the TornadoVM JIT compiler. The main
 * difference with the {@link TaskGraph} API is that the tasks within a
 * {@link TaskGraph} that use {@link KernelContext} must be
 * {@link GridScheduler}.</li>
 * </ul>
 * </p>
 */
public class KernelContext implements ExecutionContext {

    /**
     * It returns the thread identifier for the first dimension.
     * <p>
     * OpenCL equivalent: get_global_id(0);
     * <p>
     * CUDA equivalent: blockIdx.x * blockDim.x + threadIdx.x
     */
    public final Integer globalIdx = 0;

    /**
     * It returns the thread identifier for the second dimension.
     * <p>
     * OpenCL equivalent: get_global_id(1);
     * <p>
     * CUDA equivalent: blockIdx.y * blockDim.y + threadIdx.y
     */
    public final Integer globalIdy = 0;

    /**
     * It returns the thread identifier for the third dimension.
     * <p>
     * OpenCL equivalent: get_global_id(2);
     * <p>
     * CUDA equivalent: blockIdx.z * blockDim.z + threadIdx.z
     */
    public final Integer globalIdz = 0;
    public final Integer groupIdx = 0;
    public final Integer groupIdy = 0;
    public final Integer groupIdz = 0;

    public final Integer localIdx = 0;
    public final Integer localIdy = 0;
    public final Integer localIdz = 0;

    /**
     * It returns the global group size of a particular dimension (e.g. X, Y, Z).
     * <p>
     * OpenCL equivalent: get_global_size();
     * <p>
     * CUDA equivalent: gridDim * blockDim
     */
    public final Integer globalGroupSizeX = 0;
    public final Integer globalGroupSizeY = 0;
    public final Integer globalGroupSizeZ = 0;

    /**
     * It returns the global group size of a particular dimension (e.g. X, Y, Z).
     * <p>
     * OpenCL equivalent: get_local_size();
     * <p>
     * CUDA equivalent: blockDim
     */
    public final Integer localGroupSizeX = 0;
    public final Integer localGroupSizeY = 0;
    public final Integer localGroupSizeZ = 0;

    /**
     * Class constructor specifying a particular {@link WorkerGrid} object.
     */
    public KernelContext() {

    }

    /**
     * Method used as a barrier to synchronize the order of memory operations to the
     * local memory (known as shared memory in CUDA).
     * <p>
     * OpenCL equivalent: barrier(CLK_LOCAL_MEM_FENCE);
     * <p>
     * CUDA equivalent: __syncthreads();
     */
    @Override
    public void localBarrier() {
    }

    /**
     * Keeps the device compiler's instruction scheduler from moving instructions across this point
     * in the kernel. It orders nothing at run time and synchronises no threads.
     * <p>
     * A kernel that loads the next tile's operands into registers before multiplying the current
     * one places this after the loads, so that the scheduler cannot sink them back to their uses and
     * leave their latency exposed.
     * <p>
     * HIP equivalent: __builtin_amdgcn_sched_barrier(0). The OpenCL backend emits the same fence when the
     * OpenCL compiler targets an AMD GPU. CUDA, Metal and other OpenCL devices get no device instruction,
     * but TornadoVM's own compiler still keeps memory operations on their side of the call on every
     * backend, so a kernel that calls it may lose some load and store optimisations there.
     */
    public void schedulingBarrier() {
    }

    /**
     * Method used as a barrier to synchronize the order of memory operations to the
     * global memory.
     * <p>
     * The scope is the work-group (a CUDA block), not the whole grid.
     * <p>
     * OpenCL equivalent: barrier(CLK_GLOBAL_MEM_FENCE);
     * <p>
     * CUDA equivalent: __syncthreads(), which already makes the block's prior global and shared
     * accesses visible to the rest of the block.
     */
    @Override
    public void globalBarrier() {
    }

    /**
     * It allocates a single dimensional array in local memory (known as shared
     * memory in CUDA).
     *
     * @param size
     *     the size of the array
     * @return int[]: reference to the int array
     */
    @Override
    public int[] allocateIntLocalArray(int size) {
        return new int[size];
    }

    /**
     * It allocates a single dimensional array in local memory (known as shared
     * memory in CUDA).
     *
     * @param size
     *     the size of the array
     * @return byte[]: reference to the byte array
     */
    @Override
    public byte[] allocateByteLocalArray(int size) {
        return new byte[size];
    }

    /**
     * It allocates a single dimensional array in local memory (known as shared
     * memory in CUDA).
     *
     * @param size
     *     the size of the array
     * @return HalfFloatArray: reference to the byte array
     */
    @Override
    public HalfFloat[] allocateHalfFloatLocalArray(int size) {
        return new HalfFloat[size];
    }

    /**
     * It allocates a single dimensional array of packed {@link Half2} pairs in
     * local memory (known as shared memory in PTX). On backends with packed
     * half2 support each element maps to a single 32-bit {@code __half2}.
     *
     * @param size
     *     the size of the array, in {@link Half2} elements
     * @return Half2[]: reference to the Half2 array
     */
    @Override
    public Half2[] allocateHalf2LocalArray(int size) {
        return new Half2[size];
    }

    /**
     * It allocates a single dimensional array in local memory (known as shared
     * memory in CUDA).
     *
     * @param size
     *     the size of the array
     * @return long[]: reference to the int array
     */
    @Override
    public long[] allocateLongLocalArray(int size) {
        return new long[size];
    }

    /**
     * It allocates a single dimensional array in local memory (known as shared
     * memory in CUDA).
     *
     * @param size
     *     the size of the array
     * @return float[]: reference to the int array
     */
    @Override
    public float[] allocateFloatLocalArray(int size) {
        return new float[size];
    }

    /**
     * It allocates a single dimensional array in local memory (known as shared
     * memory in CUDA).
     *
     * @param size
     *     the size of the array
     * @return double[]: reference to the int array
     */
    @Override
    public double[] allocateDoubleLocalArray(int size) {
        return new double[size];
    }

    /**
     * Returns the sum of {@code val} across all active SIMD lanes.
     * <p>
     * Metal equivalent: {@code simd_sum(val)}<br>
     * CUDA equivalent: butterfly reduction with {@code shfl.sync.down.b32}
     */
    public float simdSum(float val) {
        return val;
    }

    /**
     * Returns the value held by the thread {@code delta} lanes ahead in the SIMD group.
     * <p>
     * Metal equivalent: {@code simd_shuffle_down(val, delta)}<br>
     * CUDA equivalent: {@code shfl.sync.down.b32 dest, val, delta, 31, 0xFFFFFFFF}
     * <p>
     * Note this only has a {@code float} overload (no {@code int}/{@code double}), and it only
     * pulls from a HIGHER lane index -- there is no {@code shfl_up} equivalent. A conventional
     * left-to-right prefix scan therefore isn't directly expressible; what IS directly expressible
     * is a suffix scan (repeated {@code simdShuffleDown} at strides 1,2,4,... folds each lane with
     * higher lanes), see {@code kernelcontext.reductions.TestWarpShuffleScan} for a worked example
     * composing this into a full block-wide scan via one shared-memory cross-warp pass.
     */
    public float simdShuffleDown(float val, int delta) {
        return val;
    }

    /**
     * Returns the value {@code val} holds in lane {@code srcLane} of the SIMD group. Every lane of
     * the group must take part; each lane may read from any lane, lower or higher than its own.
     * Example: {@code simdShuffle(word, (lane & ~3) | ((lane & 3) >> 1))} gives lanes 0 and 1 the
     * word of lane 0, and lanes 2 and 3 the word of lane 1.
     * <p>
     * Metal equivalent: {@code simd_shuffle(val, srcLane)}<br>
     * CUDA equivalent: {@code __shfl_sync(0xffffffff, val, srcLane)} ({@code shfl.sync.idx.b32})
     */
    public int simdShuffle(int val, int srcLane) {
        return val;
    }

    /**
     * {@link #simdShuffle(int, int)} for a {@code float}: the value {@code val} holds in lane
     * {@code srcLane} of the SIMD group.
     */
    public float simdShuffle(float val, int srcLane) {
        return val;
    }

    /**
     * Broadcasts the value from lane 0 to all active SIMD lanes.
     * <p>
     * Metal equivalent: {@code simd_broadcast_first(val)}<br>
     * CUDA equivalent: {@code shfl.sync.idx.b32 dest, val, 0, 31, 0xFFFFFFFF}
     */
    public float simdBroadcastFirst(float val) {
        return val;
    }

    /**
     * Atomic compare-and-swap on {@code array[index]}: if the element equals {@code expected} it is
     * replaced with {@code value}. Returns the element's value before the call, so success is
     * {@code atomicCAS(a, i, expected, v) == expected}.
     * <p>
     * The building block for anything atomics-with-add cannot express: locks, lock-free update loops
     * ({@code do { old = a[i]; } while (atomicCAS(a, i, old, f(old)) != old);}), and claiming a slot exactly
     * once.
     * <p>
     * CUDA equivalent: {@code atomicCAS(&array[index], expected, value)}
     * <p>
     * Unlike {@link #atomicAdd(IntArray, int, int)}, there is currently no overload of this method
     * for a global (off-heap {@code IntArray}) target -- only the local/shared-memory {@code int[]}
     * form exists. If you need a compare-and-swap on a global array, there is no KernelContext
     * primitive for that today.
     *
     * @param array
     *     local (shared) array to update
     * @param index
     *     element index
     * @param expected
     *     value the element must currently hold for the swap to happen
     * @param value
     *     value to store when the comparison succeeds
     * @return the element's previous value
     */
    public int atomicCAS(int[] array, int index, int expected, int value) {
        int previous = array[index];
        if (previous == expected) {
            array[index] = value;
        }
        return previous;
    }

    /**
     * Atomically stores {@code value} into {@code array[index]} and returns the previous value.
     * <p>
     * CUDA equivalent: {@code atomicExch(&array[index], value)}
     * <p>
     * Unlike {@link #atomicAdd(IntArray, int, int)}, there is currently no global-array
     * ({@code IntArray}) overload of this method -- local/shared memory only.
     *
     * @param array
     *     local (shared) array to update
     * @param index
     *     element index
     * @param value
     *     value to store
     * @return the element's previous value
     */
    public int atomicExchange(int[] array, int index, int value) {
        int previous = array[index];
        array[index] = value;
        return previous;
    }

    /**
     * Atomically replaces {@code array[index]} with the smaller of it and {@code value}, returning the
     * previous value. One instruction instead of a compare-and-swap loop.
     * <p>
     * CUDA equivalent: {@code atomicMin(&array[index], value)}
     * <p>
     * {@link #atomicMin(IntArray, int, int)} and {@link #atomicMin(LongArray, int, long)} are the
     * forms for global arrays.
     *
     * @param array
     *     local (shared) array to update
     * @param index
     *     element index
     * @param value
     *     candidate minimum
     * @return the element's previous value
     */
    public int atomicMin(int[] array, int index, int value) {
        int previous = array[index];
        if (value < previous) {
            array[index] = value;
        }
        return previous;
    }

    /**
     * As {@link #atomicMin(int[], int, int)}, for a global array.
     * <p>
     * CUDA equivalent: {@code atomicMin(&array[index], value)}
     *
     * @return the element's previous value
     */
    public int atomicMin(IntArray array, int index, int value) {
        int previous = array.get(index);
        if (value < previous) {
            array.set(index, value);
        }
        return previous;
    }

    /**
     * As {@link #atomicMin(int[], int, int)}, for a global array of {@code long}s. A pair packed as
     * {@code (key << 32) | payload} is replaced as a whole when its key is smaller.
     * <p>
     * CUDA equivalent: {@code atomicMin((long long *) &array[index], value)}
     *
     * @return the element's previous value
     */
    public long atomicMin(LongArray array, int index, long value) {
        long previous = array.get(index);
        if (value < previous) {
            array.set(index, value);
        }
        return previous;
    }

    /**
     * Atomically adds {@code value} to {@code array[index]} of a global array and returns the element's
     * value before the call: every caller gets a distinct value, so {@code out.set(ctx.atomicGetAndAdd(next, bucket, 1), x)}
     * claims a slot of {@code out} without a lock.
     * <p>
     * CUDA equivalent: {@code atomicAdd(&array[index], value)}
     *
     * @return the element's previous value
     */
    public int atomicGetAndAdd(IntArray array, int index, int value) {
        int previous = array.get(index);
        array.set(index, previous + value);
        return previous;
    }

    /**
     * Atomically replaces {@code array[index]} with the larger of it and {@code value}, returning the
     * previous value.
     * <p>
     * CUDA equivalent: {@code atomicMax(&array[index], value)}
     * <p>
     * Unlike {@link #atomicAdd(IntArray, int, int)}, there is currently no global-array
     * ({@code IntArray}) overload of this method -- local/shared memory only.
     *
     * @param array
     *     local (shared) array to update
     * @param index
     *     element index
     * @param value
     *     candidate maximum
     * @return the element's previous value
     */
    public int atomicMax(int[] array, int index, int value) {
        int previous = array[index];
        if (value > previous) {
            array[index] = value;
        }
        return previous;
    }

    /**
     * Returns whether {@code predicate} holds for at least one active lane of the SIMD group.
     * <p>
     * Warp/SIMD-group vote. Useful to skip work that no lane in the group needs, without a
     * shared-memory round trip: every lane gets the same answer.
     * <p>
     * CUDA equivalent: {@code __any_sync(0xffffffff, predicate)}
     *
     * @param predicate
     *     per-lane condition
     * @return true when any active lane passes {@code predicate}
     */
    public boolean simdAny(boolean predicate) {
        return predicate;
    }

    /**
     * Returns whether {@code predicate} holds for every active lane of the SIMD group.
     * <p>
     * CUDA equivalent: {@code __all_sync(0xffffffff, predicate)}
     *
     * @param predicate
     *     per-lane condition
     * @return true when all active lanes pass {@code predicate}
     */
    public boolean simdAll(boolean predicate) {
        return predicate;
    }

    /**
     * Returns a bit mask with one bit per lane of the SIMD group, set where {@code predicate} holds.
     * Bit {@code i} corresponds to lane {@code i}, so on a 32-lane warp the result covers bits 0-31.
     * <p>
     * This is the building block for warp-aggregated atomics and stream compaction:
     * {@code Integer.bitCount(simdBallot(p))} counts the lanes that pass without any atomic, and
     * {@code Integer.bitCount(simdBallot(p) & ((1 << laneId) - 1))} gives each lane its rank among
     * them, so one lane can reserve space for the whole group with a single atomic.
     * <p>
     * CUDA equivalent: {@code __ballot_sync(0xffffffff, predicate)}
     *
     * @param predicate
     *     per-lane condition
     * @return lane mask of the lanes that pass {@code predicate}
     */
    public int simdBallot(boolean predicate) {
        return predicate ? 1 : 0;
    }

    /**
     * Cooperative 8x8 single-precision matrix multiply for one SIMD group, using
     * Apple's {@code simdgroup_float8x8} hardware matrix units (MMA).
     * <p>
     * Computes the 8x8 output tile {@code C = A x B}, contracting over {@code k}
     * (a multiple of 8). All three matrices are row-major; {@code aBase}/{@code bBase}/
     * {@code cBase} are element offsets (not bytes) to each tile origin and
     * {@code lda}/{@code ldb}/{@code ldc} are the row strides in elements.
     * <p>
     * Must be called convergently by all 32 lanes of the SIMD group (i.e. local
     * work size 32, mapping one SIMD group per output tile). The accumulator is
     * kept in registers across the whole {@code k} loop.
     * <p>
     * Metal equivalent: {@code simdgroup_load} / {@code simdgroup_multiply_accumulate}
     * / {@code simdgroup_store} on {@code simdgroup_float8x8} fragments.
     */
    public void matrixMultiply8x8(FloatArray a, int aBase, int lda, FloatArray b, int bBase, int ldb, FloatArray c, int cBase, int ldc, int k) {
        // Written over the simdgroup-matrix primitives: on the JVM each call runs its
        // sequential fallback; on a matrix-unit backend each is replaced by a hardware
        // instruction and the loop/index math is compiled normally.
        var acc = simdgroupMatrixZero();
        for (int p = 0; p < k; p += 8) {
            var af = simdgroupMatrixLoad(a, aBase + p, lda);
            var bf = simdgroupMatrixLoad(b, bBase + p * ldb, ldb);
            acc = simdgroupMatrixMultiplyAccumulate(af, bf, acc);
        }
        simdgroupMatrixStore(acc, c, cBase, ldc);
    }

    // ------------------------------------------------------------------------
    // SIMD-group matrix (MMA) primitives.
    //
    // These are the irreducible building blocks of a matrix-unit GEMM: zero a
    // fragment, load an 8x8 fragment from memory, multiply-accumulate two
    // fragments, and store a fragment back. The surrounding tiling/loop/staging
    // is ordinary Java that the backend compiles normally; only these calls are
    // replaced by hardware instructions (Apple Metal simdgroup_float8x8). The
    // bodies below are the sequential semantics used when a kernel runs on the JVM.
    // ------------------------------------------------------------------------

    /**
     * Returns a zeroed 8x8 single-precision matrix fragment.
     * <p>Metal equivalent: {@code make_filled_simdgroup_matrix<float,8,8>(0.0f)}.
     */
    public Matrix8x8Float simdgroupMatrixZero() {
        return new Matrix8x8Float();
    }

    /**
     * Loads an 8x8 row-major fragment from device memory starting at element
     * {@code base}, with {@code stride} elements between rows.
     * <p>Metal equivalent: {@code simdgroup_load}.
     */
    public Matrix8x8Float simdgroupMatrixLoad(FloatArray a, int base, int stride) {
        var m = new Matrix8x8Float();
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 8; j++) {
                m.values[i * 8 + j] = a.get(base + i * stride + j);
            }
        }
        return m;
    }

    /**
     * Loads an 8x8 row-major fragment from a local (threadgroup) array starting at
     * element {@code base}, with {@code stride} elements between rows.
     * <p>Metal equivalent: {@code simdgroup_load} from {@code threadgroup} memory.
     */
    public Matrix8x8Float simdgroupMatrixLoad(float[] a, int base, int stride) {
        var m = new Matrix8x8Float();
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 8; j++) {
                m.values[i * 8 + j] = a[base + i * stride + j];
            }
        }
        return m;
    }

    /**
     * Returns {@code a * b + c} for 8x8 fragments (one hardware matrix multiply,
     * the accumulator stays in registers).
     * <p>Metal equivalent: {@code simdgroup_multiply_accumulate}.
     */
    public Matrix8x8Float simdgroupMatrixMultiplyAccumulate(Matrix8x8Float a, Matrix8x8Float b, Matrix8x8Float c) {
        var d = new Matrix8x8Float();
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 8; j++) {
                float acc = c.values[i * 8 + j];
                for (int p = 0; p < 8; p++) {
                    acc += a.values[i * 8 + p] * b.values[p * 8 + j];
                }
                d.values[i * 8 + j] = acc;
            }
        }
        return d;
    }

    /**
     * Stores an 8x8 row-major fragment to device memory starting at element
     * {@code base}, with {@code stride} elements between rows.
     * <p>Metal equivalent: {@code simdgroup_store}.
     */
    public void simdgroupMatrixStore(Matrix8x8Float m, FloatArray c, int base, int stride) {
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 8; j++) {
                c.set(base + i * stride + j, m.values[i * 8 + j]);
            }
        }
    }

    /**
     * Stores an 8x8 row-major fragment to a local (threadgroup) array starting at
     * element {@code base}, with {@code stride} elements between rows.
     * <p>Metal equivalent: {@code simdgroup_store} to {@code threadgroup} memory.
     */
    public void simdgroupMatrixStore(Matrix8x8Float m, float[] c, int base, int stride) {
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 8; j++) {
                c[base + i * stride + j] = m.values[i * 8 + j];
            }
        }
    }

    // ------------------------------------------------------------------------
    // Matrix fragments: portable matrix-unit operations.
    //
    // A matrix fragment is a 16 x 16 tile (16 x 16 x 16 for a multiply) that a
    // fragment group - 32 threads of a work-group, a warp or half a wavefront - holds
    // together, in registers whose lane layout the backend chooses. Kernels name
    // the logical layout of the data in memory when they load and store, and reach
    // a fragment's values only through these methods. The bodies below are the
    // sequential semantics used on the JVM, where every lane holds the whole tile.
    // ------------------------------------------------------------------------

    /** Lanes in a fragment group on the JVM; devices report their own through {@link #fragmentGroupSize()}. */
    private static final int FRAGMENT_GROUP = 32;
    private static final int FRAGMENT = MatrixFragmentAcc.SIZE;

    /**
     * Lanes in a fragment group: a compile-time constant of the device, 32 on every current device. A work-group
     * holds a whole number of fragment groups; the CUDA and HIP backends refuse a launch whose work-group size is not
     * a multiple of it.
     */
    public int fragmentGroupSize() {
        return FRAGMENT_GROUP;
    }

    /**
     * The calling thread's fragment group within its work-group: its linear local index (x fastest, as the hardware
     * forms warps) divided by {@link #fragmentGroupSize()}.
     */
    public int fragmentGroupId() {
        return linearLocalId() / FRAGMENT_GROUP;
    }

    /** The calling thread's lane within its fragment group: its linear local index modulo {@link #fragmentGroupSize()}. */
    public int fragmentGroupLane() {
        return linearLocalId() % FRAGMENT_GROUP;
    }

    private int linearLocalId() {
        return localIdx + localGroupSizeX * (localIdy + localGroupSizeY * localIdz);
    }

    /** A 16 x 16 accumulator of zeros. Collective over the fragment group. */
    public MatrixFragmentAcc fragmentZero() {
        return new MatrixFragmentAcc();
    }

    /** A 16 x 16 accumulator with every element {@code v}. Collective over the fragment group. */
    public MatrixFragmentAcc fragmentFill(float v) {
        var c = new MatrixFragmentAcc();
        java.util.Arrays.fill(c.values, v);
        return c;
    }

    /**
     * Loads the A operand: rows {@code row0 .. row0+15}, columns (k) {@code k0 .. k0+15} of a row-major FP16 matrix
     * in device memory with {@code ld} elements per row. Collective over the fragment group.
     */
    public MatrixFragmentA fragmentLoadA(HalfFloatArray a, int row0, int k0, int ld) {
        var f = new MatrixFragmentA();
        for (int i = 0; i < FRAGMENT; i++) {
            for (int k = 0; k < FRAGMENT; k++) {
                f.values[i * FRAGMENT + k] = a.get((row0 + i) * ld + k0 + k).getFloat32();
            }
        }
        return f;
    }

    /** As {@link #fragmentLoadA(HalfFloatArray, int, int, int)}, from a local (work-group) array. */
    public MatrixFragmentA fragmentLoadA(HalfFloat[] a, int row0, int k0, int ld) {
        var f = new MatrixFragmentA();
        for (int i = 0; i < FRAGMENT; i++) {
            for (int k = 0; k < FRAGMENT; k++) {
                f.values[i * FRAGMENT + k] = a[(row0 + i) * ld + k0 + k].getFloat32();
            }
        }
        return f;
    }

    /** A half from a local array of packed pairs: element {@code i} is half {@code i % 2} (low first) of word {@code i / 2}. */
    private static float packedHalf(int[] words, int i) {
        return Float.float16ToFloat((short) (words[i >> 1] >>> ((i & 1) << 4)));
    }

    /**
     * As {@link #fragmentLoadA(HalfFloat[], int, int, int)}, from a local array of FP16 pairs packed in ints
     * (element {@code i} is the low half of word {@code i / 2} for even {@code i}, the high half for odd);
     * {@code k0} and {@code ld} count halves. Lets a kernel stage tiles with 4-byte (or wider) copies.
     */
    public MatrixFragmentA fragmentLoadA(int[] a, int row0, int k0, int ld) {
        var f = new MatrixFragmentA();
        for (int i = 0; i < FRAGMENT; i++) {
            for (int k = 0; k < FRAGMENT; k++) {
                f.values[i * FRAGMENT + k] = packedHalf(a, (row0 + i) * ld + k0 + k);
            }
        }
        return f;
    }

    /**
     * Loads the B operand from a matrix stored with K contiguous: column {@code j} of B ({@code col0 <= j <
     * col0+16}) is row {@code j} of the stored matrix, elements {@code k0 .. k0+15}, with {@code ld} elements per
     * stored row. This is the {@code X * Y^T} case (a Gram matrix, {@code Q * K^T}): {@code Y} is passed as it is
     * stored. The fast path on every device. Collective over the fragment group.
     */
    public MatrixFragmentB fragmentLoadBKMajor(HalfFloatArray b, int col0, int k0, int ld) {
        var f = new MatrixFragmentB();
        for (int k = 0; k < FRAGMENT; k++) {
            for (int j = 0; j < FRAGMENT; j++) {
                f.values[k * FRAGMENT + j] = b.get((col0 + j) * ld + k0 + k).getFloat32();
            }
        }
        return f;
    }

    /** As {@link #fragmentLoadBKMajor(HalfFloatArray, int, int, int)}, from a local (work-group) array. */
    public MatrixFragmentB fragmentLoadBKMajor(HalfFloat[] b, int col0, int k0, int ld) {
        var f = new MatrixFragmentB();
        for (int k = 0; k < FRAGMENT; k++) {
            for (int j = 0; j < FRAGMENT; j++) {
                f.values[k * FRAGMENT + j] = b[(col0 + j) * ld + k0 + k].getFloat32();
            }
        }
        return f;
    }

    /** As {@link #fragmentLoadBKMajor(HalfFloat[], int, int, int)}, from a local array of packed FP16 pairs; {@code k0} and {@code ld} count halves. */
    public MatrixFragmentB fragmentLoadBKMajor(int[] b, int col0, int k0, int ld) {
        var f = new MatrixFragmentB();
        for (int k = 0; k < FRAGMENT; k++) {
            for (int j = 0; j < FRAGMENT; j++) {
                f.values[k * FRAGMENT + j] = packedHalf(b, (col0 + j) * ld + k0 + k);
            }
        }
        return f;
    }

    /**
     * Loads the B operand from an ordinary row-major K x N matrix: rows (k) {@code k0 .. k0+15}, columns
     * {@code col0 .. col0+15}, with {@code ld} elements per row. Collective over the fragment group.
     */
    public MatrixFragmentB fragmentLoadBNMajor(HalfFloatArray b, int k0, int col0, int ld) {
        var f = new MatrixFragmentB();
        for (int k = 0; k < FRAGMENT; k++) {
            for (int j = 0; j < FRAGMENT; j++) {
                f.values[k * FRAGMENT + j] = b.get((k0 + k) * ld + col0 + j).getFloat32();
            }
        }
        return f;
    }

    /** As {@link #fragmentLoadBNMajor(HalfFloatArray, int, int, int)}, from a local (work-group) array. */
    public MatrixFragmentB fragmentLoadBNMajor(HalfFloat[] b, int k0, int col0, int ld) {
        var f = new MatrixFragmentB();
        for (int k = 0; k < FRAGMENT; k++) {
            for (int j = 0; j < FRAGMENT; j++) {
                f.values[k * FRAGMENT + j] = b[(k0 + k) * ld + col0 + j].getFloat32();
            }
        }
        return f;
    }

    /** As {@link #fragmentLoadBNMajor(HalfFloat[], int, int, int)}, from a local array of packed FP16 pairs; {@code col0} and {@code ld} count halves. */
    public MatrixFragmentB fragmentLoadBNMajor(int[] b, int k0, int col0, int ld) {
        var f = new MatrixFragmentB();
        for (int k = 0; k < FRAGMENT; k++) {
            for (int j = 0; j < FRAGMENT; j++) {
                f.values[k * FRAGMENT + j] = packedHalf(b, (k0 + k) * ld + col0 + j);
            }
        }
        return f;
    }

    /**
     * {@code c + a * b} for 16 x 16 x 16 tiles: FP16 inputs, FP32 accumulation. Returns a new accumulator; assign
     * it ({@code c = ctx.fragmentMultiplyAccumulate(a, b, c)}). Collective over the fragment group.
     */
    public MatrixFragmentAcc fragmentMultiplyAccumulate(MatrixFragmentA a, MatrixFragmentB b, MatrixFragmentAcc c) {
        var d = new MatrixFragmentAcc();
        for (int i = 0; i < FRAGMENT; i++) {
            for (int j = 0; j < FRAGMENT; j++) {
                float s = c.values[i * FRAGMENT + j];
                for (int k = 0; k < FRAGMENT; k++) {
                    s += a.values[i * FRAGMENT + k] * b.values[k * FRAGMENT + j];
                }
                d.values[i * FRAGMENT + j] = s;
            }
        }
        return d;
    }

    /**
     * Stores the accumulator to rows {@code row0 .. row0+15}, columns {@code col0 .. col0+15} of a row-major float
     * matrix in device memory with {@code ld} elements per row. Collective over the fragment group.
     */
    public void fragmentStore(MatrixFragmentAcc c, FloatArray out, int row0, int col0, int ld) {
        for (int i = 0; i < FRAGMENT; i++) {
            for (int j = 0; j < FRAGMENT; j++) {
                out.set((row0 + i) * ld + col0 + j, c.values[i * FRAGMENT + j]);
            }
        }
    }

    /** As {@link #fragmentStore(MatrixFragmentAcc, FloatArray, int, int, int)}, to a local (work-group) array. */
    public void fragmentStore(MatrixFragmentAcc c, float[] out, int row0, int col0, int ld) {
        for (int i = 0; i < FRAGMENT; i++) {
            for (int j = 0; j < FRAGMENT; j++) {
                out[(row0 + i) * ld + col0 + j] = c.values[i * FRAGMENT + j];
            }
        }
    }

    /**
     * Accumulator elements held by each lane: a compile-time constant of the device. Element {@code e} of the
     * calling lane is at row {@link #fragmentRowOf(int)}, column {@link #fragmentColOf(int)} of the tile, and the
     * lanes of a fragment group together cover every element exactly once (on the JVM one lane holds all 256).
     * Loop over it to work on an accumulator in registers:
     * <pre>{@code
     * for (int e = 0; e < ctx.fragmentElements(); e++) {
     *     acc = ctx.fragmentSet(acc, e, ctx.fragmentGet(acc, e) * scale[ctx.fragmentColOf(e)]);
     * }
     * }</pre>
     */
    public int fragmentElements() {
        return FRAGMENT * FRAGMENT;
    }

    /** The tile row (0-15) of the calling lane's accumulator element {@code e}. */
    public int fragmentRowOf(int e) {
        return e / FRAGMENT;
    }

    /** The tile column (0-15) of the calling lane's accumulator element {@code e}. */
    public int fragmentColOf(int e) {
        return e % FRAGMENT;
    }

    /** The calling lane's accumulator element {@code e}. */
    public float fragmentGet(MatrixFragmentAcc c, int e) {
        return c.values[e];
    }

    /** The accumulator with the calling lane's element {@code e} replaced by {@code v}; assign the result. */
    public MatrixFragmentAcc fragmentSet(MatrixFragmentAcc c, int e, float v) {
        var d = new MatrixFragmentAcc();
        System.arraycopy(c.values, 0, d.values, 0, d.values.length);
        d.values[e] = v;
        return d;
    }

    /**
     * Loads an 8x8 row-major half-precision fragment from device memory starting at
     * element {@code base}, with {@code stride} elements between rows.
     * <p>Metal equivalent: {@code simdgroup_load} into a {@code simdgroup_half8x8}.
     */
    public Matrix8x8Half simdgroupMatrixLoad(HalfFloatArray a, int base, int stride) {
        var m = new Matrix8x8Half();
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 8; j++) {
                m.values[i * 8 + j] = a.get(base + i * stride + j).getFloat32();
            }
        }
        return m;
    }

    /**
     * Loads an 8x8 row-major half-precision fragment from a local (threadgroup) array
     * starting at element {@code base}, with {@code stride} elements between rows.
     * <p>Metal equivalent: {@code simdgroup_load} from {@code threadgroup half} memory.
     */
    public Matrix8x8Half simdgroupMatrixLoad(HalfFloat[] a, int base, int stride) {
        var m = new Matrix8x8Half();
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 8; j++) {
                m.values[i * 8 + j] = a[base + i * stride + j].getFloat32();
            }
        }
        return m;
    }

    /**
     * Loads the transpose of the 8x8 block at element {@code base} (rows {@code stride}
     * elements apart) from device memory: element {@code (i, j)} of the fragment is
     * {@code a[base + j * stride + i]}. Use it to multiply by a matrix stored with the
     * contraction dimension contiguous, such as weight rows.
     * <p>Metal equivalent: {@code simdgroup_load} with {@code transpose = true}.
     */
    public Matrix8x8Float simdgroupMatrixLoadTransposed(FloatArray a, int base, int stride) {
        var m = new Matrix8x8Float();
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 8; j++) {
                m.values[i * 8 + j] = a.get(base + j * stride + i);
            }
        }
        return m;
    }

    /**
     * Transposed load of an 8x8 block from a local (threadgroup) array; see
     * {@link #simdgroupMatrixLoadTransposed(FloatArray, int, int)}.
     */
    public Matrix8x8Float simdgroupMatrixLoadTransposed(float[] a, int base, int stride) {
        var m = new Matrix8x8Float();
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 8; j++) {
                m.values[i * 8 + j] = a[base + j * stride + i];
            }
        }
        return m;
    }

    /**
     * Transposed load of an 8x8 half-precision block from device memory; see
     * {@link #simdgroupMatrixLoadTransposed(FloatArray, int, int)}.
     */
    public Matrix8x8Half simdgroupMatrixLoadTransposed(HalfFloatArray a, int base, int stride) {
        var m = new Matrix8x8Half();
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 8; j++) {
                m.values[i * 8 + j] = a.get(base + j * stride + i).getFloat32();
            }
        }
        return m;
    }

    /**
     * Transposed load of an 8x8 half-precision block from a local (threadgroup) array;
     * see {@link #simdgroupMatrixLoadTransposed(FloatArray, int, int)}.
     */
    public Matrix8x8Half simdgroupMatrixLoadTransposed(HalfFloat[] a, int base, int stride) {
        var m = new Matrix8x8Half();
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 8; j++) {
                m.values[i * 8 + j] = a[base + j * stride + i].getFloat32();
            }
        }
        return m;
    }

    /**
     * Returns {@code a * b + c} for half-precision {@code a} and {@code b}, accumulating
     * in single precision.
     * <p>Metal equivalent: {@code simdgroup_multiply_accumulate}.
     */
    public Matrix8x8Float simdgroupMatrixMultiplyAccumulate(Matrix8x8Half a, Matrix8x8Half b, Matrix8x8Float c) {
        return multiplyAccumulate8x8(a.values, b.values, c);
    }

    /**
     * Returns {@code a * b + c} for a single-precision {@code a} and a half-precision
     * {@code b}, accumulating in single precision.
     * <p>Metal equivalent: {@code simdgroup_multiply_accumulate}.
     */
    public Matrix8x8Float simdgroupMatrixMultiplyAccumulate(Matrix8x8Float a, Matrix8x8Half b, Matrix8x8Float c) {
        return multiplyAccumulate8x8(a.values, b.values, c);
    }

    /**
     * Returns {@code a * b + c} for a half-precision {@code a} and a single-precision
     * {@code b}, accumulating in single precision.
     * <p>Metal equivalent: {@code simdgroup_multiply_accumulate}.
     */
    public Matrix8x8Float simdgroupMatrixMultiplyAccumulate(Matrix8x8Half a, Matrix8x8Float b, Matrix8x8Float c) {
        return multiplyAccumulate8x8(a.values, b.values, c);
    }

    private static Matrix8x8Float multiplyAccumulate8x8(float[] a, float[] b, Matrix8x8Float c) {
        var d = new Matrix8x8Float();
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 8; j++) {
                float acc = c.values[i * 8 + j];
                for (int p = 0; p < 8; p++) {
                    acc += a[i * 8 + p] * b[p * 8 + j];
                }
                d.values[i * 8 + j] = acc;
            }
        }
        return d;
    }

    /**
     * Method used to read a memory address by using the array and the index,
     * then add the value of val to it, and write the result back to the same address.
     * <p>
     * CUDA equivalent: atomicAdd(int* address, int val);
     */
    @Override
    public void atomicAdd(IntArray array, int index, int val) {
        int arrayValue = array.get(index);
        var atomicInteger = new AtomicInteger(arrayValue);
        array.set(index, atomicInteger.addAndGet(val));
    }

    /**
     * Method used to read a memory address by using the array and the index,
     * then add the value of val to it, and write the result back to the same address.
     * <p>
     * CUDA equivalent: atomicAdd(int* address, int val);
     * <p>
     * <b>Known CUDA-backend issue:</b> when {@code index} is a runtime-computed (non-constant)
     * value -- e.g. a data-dependent bucket for a local-memory histogram -- the generated CUDA C
     * has been observed to silently drop the index and always update {@code array[0]} instead
     * (confirmed via {@code tornado-test --printKernel}: the byte offset for the index is computed
     * but never applied to the {@code atomicAdd} call). Every known-good example in this codebase
     * only ever calls this overload with a literal {@code 0} index. If you need a per-bucket local
     * histogram, accumulate into a <em>global</em> array with {@link #atomicAdd(IntArray, int, int)}
     * instead (confirmed correct with a dynamic index) rather than this local-array overload.
     */
    @Override
    public void atomicAdd(int[] array, int index, int val) {
        int arrayValue = array[index];
        var atomicInteger = new AtomicInteger(arrayValue);
        array[index] = atomicInteger.addAndGet(val);
    }

    /**
     * Method used to read a memory address by using the array and the index,
     * then add the value of val to it, and write the result back to the same address.
     * <p>
     * CUDA equivalent: atomicAdd(long* address, long val);
     */
    @Override
    public void atomicAdd(LongArray array, int index, long val) {
        long arrayValue = array.get(index);
        var atomicLong = new AtomicLong(arrayValue);
        array.set(index, atomicLong.addAndGet(val));
    }

    /**
     * Method used to read a memory address by using the array and the index,
     * then add the value of val to it, and write the result back to the same address.
     * <p>
     * CUDA equivalent: atomicAdd(float* address, float val);
     */
    @Override
    public void atomicAdd(FloatArray array, int index, float val) {
        array.set(index, array.get(index) + val);
    }

    /**
     * Method used to read a memory address by using the array and the index,
     * then add the value of val to it, and write the result back to the same address.
     * <p>
     * CUDA equivalent: atomicAdd(double* address, double val);
     */
    @Override
    public void atomicAdd(DoubleArray array, int index, double val) {
        array.set(index, array.get(index) + val);
    }

    /**
     * Loads a half-float from a swizzled shared-memory tile (stride-32 layout).
     *
     * <p>Applies an XOR permutation to the logical {@code (row, col)} coordinate so that
     * the resulting shared-memory access pattern avoids bank conflicts. On NVIDIA GPUs, shared memory has
     * 32 banks of 4 bytes each; a naive row-major tile layout causes many threads in a warp
     * to hit the same bank, serializing the access. The XOR rotates each row's bank
     * assignment so consecutive rows spread across distinct banks.
     *
     * <p>The swizzle is computed on the <em>byte</em> offset:
     * <pre>{@code
     *   byteOffset = (row * stride + col) * 2          // fp16 = 2 bytes per element
     *   swizzled   = byteOffset ^ (((byteOffset >> 7) & 0b111) << 4)
     * }</pre>
     *
     * <p>The three constants:
     * <ul>
     *   <li><b>7</b> (shift-right / source position): isolates the row-group bits to
     *       permute. The 32-bank * 4-byte layout means the bank pattern repeats every
     *       128 bytes (2<sup>7</sup>); shifting right by 7 yields the row group.</li>
     *   <li><b>0b111</b> (mask): three bits participate, giving 8 distinct row rotations.</li>
     *   <li><b>4</b> (shift-left / target position): the permutation lands at the 16-byte
     *       boundary (2<sup>4</sup>). Bits below 4 pass through untouched, so each 16-byte
     *       chunk stays contiguous.</li>
     * </ul>
     *
     * <p>The XOR is involutive, so {@link #swizzleStoreFp16Stride32} with the same
     * coordinate writes to exactly the position this method reads from.
     *
     * <p>The specific constants (a 16-byte permutation granularity over groups of 8 rows)
     * match the access pattern of NVIDIA Tensor Core matrix loads, so this layout is
     * intended for staging matrix tiles for future MMA support. It is, however, a general
     * bank-conflict-free layout usable by any kernel with the same access shape.
     *
     * <p><b>Note:</b> Currently lowered on the CUDA backend only.
     *
     * @param arr    the shared-memory tile, addressed in logical element coordinates
     * @param row    the row index within the tile
     * @param col    the column index within the row
     * @param stride the number of fp16 elements per row (16 for a 32-byte row)
     * @return the half-float stored at the swizzled position
     */
    public HalfFloat swizzleLoadFp16Stride32(HalfFloat[] arr, int row, int col, int stride) {
        int byteOffset = (row * stride + col) * 2;
        int swizzledByte = byteOffset ^ (((byteOffset >> 7) & 0b111) << 4);
        return arr[swizzledByte / 2];
    }

    /**
     * Stores a half-float into a swizzled shared-memory tile (stride-32 layout).
     *
     * <p>The inverse of {@link #swizzleLoadFp16Stride32}: applies the identical XOR
     * permutation {@code byteOffset ^ (((byteOffset >> 7) & 0b111) << 4)} so a value written
     * at a given {@code (row, col)} is later read back from the same coordinate. See
     * {@link #swizzleLoadFp16Stride32} for the full derivation of the constants
     * (7 = source bits, 0b111 = mask, 4 = 16-byte target boundary).
     *
     * <p><b>Note:</b> Currently lowered on the CUDA backend only.
     *
     * @param arr    the shared-memory tile, addressed in logical element coordinates
     * @param row    the row index within the tile
     * @param col    the column index within the row
     * @param stride the number of fp16 elements per row (16 for a 32-byte row)
     * @param v      the half-float to store at the swizzled position
     */
    public void swizzleStoreFp16Stride32(HalfFloat[] arr, int row, int col, int stride, HalfFloat v) {
        int byteOffset = (row * stride + col) * 2;
        int swizzledByte = byteOffset ^ (((byteOffset >> 7) & 0b111) << 4);
        arr[swizzledByte / 2] = v;
    }

    /**
     * Loads a half-float from a swizzled shared-memory tile (stride-16 layout).
     *
     * <p>Variant of {@link #swizzleLoadFp16Stride32} for a narrower tile (8 fp16 cols =
     * 16 bytes per row). Applies the same kind of bank-conflict-avoiding XOR permutation,
     * but with constants shifted down one bit because the row stride is halved:
     * <pre>{@code
     *   byteOffset = (row * stride + col) * 2          // fp16 = 2 bytes per element
     *   swizzled   = byteOffset ^ (((byteOffset >> 6) & 0b111) << 3)
     * }</pre>
     *
     * <p>The three constants:
     * <ul>
     *   <li><b>6</b> (shift-right / source position): row-group bits for a 16-byte row
     *       stride. The bank pattern spans half as many rows as the 32-byte case, so the
     *       group bits sit one position lower, at 2<sup>6</sup> = 64 bytes.</li>
     *   <li><b>0b111</b> (mask): three bits participate, giving 8 distinct row rotations.</li>
     *   <li><b>3</b> (shift-left / target position): the permutation lands at the 8-byte
     *       boundary (2<sup>3</sup>). Bits below 3 pass through untouched.</li>
     * </ul>
     *
     * <p>The XOR is involutive, so {@link #swizzleStoreFp16Stride16} with the same
     * coordinate writes to exactly the position this method reads from.
     *
     * <p>This narrower layout is intended for transposed matrix tiles in future MMA work.
     * The constants follow the same derivation as the stride-32 case, shifted down one bit
     * for the halved row stride, but have not yet been validated against a live consumer,
     * treat as provisional.
     *
     * <p><b>Note:</b> Currently lowered on the CUDA backend only.
     *
     * @param arr    the shared-memory tile, addressed in logical element coordinates
     * @param row    the row index within the tile
     * @param col    the column index within the row
     * @param stride the number of fp16 elements per row (8 for a 16-byte row)
     * @return the half-float stored at the swizzled position
     */
    public HalfFloat swizzleLoadFp16Stride16(HalfFloat[] arr, int row, int col, int stride) {
        int byteOffset = (row * stride + col) * 2;
        int swizzledByte = byteOffset ^ (((byteOffset >> 6) & 0b111) << 3);
        return arr[swizzledByte / 2];
    }

    /**
     * Stores a half-float into a swizzled shared-memory tile (stride-16 layout).
     *
     * <p>The inverse of {@link #swizzleLoadFp16Stride16}: applies the identical XOR
     * permutation {@code byteOffset ^ (((byteOffset >> 6) & 0b111) << 3)}. See
     * {@link #swizzleLoadFp16Stride16} for the constant derivation (6 = source bits,
     * 0b111 = mask, 3 = 8-byte target boundary) and the validation caveat.
     *
     * <p><b>Note:</b> Currently lowered on the CUDA backend only.
     *
     * @param arr    the shared-memory tile, addressed in logical element coordinates
     * @param row    the row index within the tile
     * @param col    the column index within the row
     * @param stride the number of fp16 elements per row (8 for a 16-byte row)
     * @param v      the half-float to store at the swizzled position
     */
    public void swizzleStoreFp16Stride16(HalfFloat[] arr, int row, int col, int stride, HalfFloat v) {
        int byteOffset = (row * stride + col) * 2;
        int swizzledByte = byteOffset ^ (((byteOffset >> 6) & 0b111) << 3);
        arr[swizzledByte / 2] = v;
    }

    /**
     * Loads an int8 value from a swizzled shared-memory tile.
     *
     * <p>Applies the same bank-conflict-avoiding XOR permutation as
     * {@link #swizzleLoadFp16Stride32}, with identical constants. The permutation operates
     * on a 16-byte granularity, which is independent of the element type, so the int8 and
     * fp16 stride-32 swizzles share the same math.
     *
     * <p>Because int8 elements are one byte, the logical element index <em>is</em> the byte
     * offset; there is no {@code * 2} conversion:
     * <pre>{@code
     *   byteOffset = row * stride + col
     *   swizzled   = byteOffset ^ (((byteOffset >> 7) & 0b111) << 4)
     * }</pre>
     *
     * <p>Constants (see {@link #swizzleLoadFp16Stride32} for the full derivation):
     * <ul>
     *   <li><b>7</b> (source): row-group bits; the 32-bank * 4-byte layout repeats every
     *       128 bytes (2<sup>7</sup>).</li>
     *   <li><b>0b111</b> (mask): 8 distinct row rotations.</li>
     *   <li><b>4</b> (target): permutation at the 16-byte boundary (2<sup>4</sup>).</li>
     * </ul>
     *
     * <p>This single method serves both tile layouts; the caller selects via the
     * {@code stride} argument: 32 (bytes) for a wide tile, 16 (bytes) for a narrow one.
     * The swizzle math is identical for both. The layout is intended for staging matrix
     * tiles for future MMA support, but is a general bank-conflict-free layout usable by
     * any kernel with the same access shape.
     *
     * <p><b>Note:</b> Currently lowered on the CUDA backend only.
     *
     * @param arr    the shared-memory tile, addressed in logical element coordinates
     * @param row    the row index within the tile
     * @param col    the column index within the row
     * @param stride the number of int8 elements (= bytes) per row
     * @return the int8 value stored at the swizzled position
     */
    public byte swizzleLoadInt8(byte[] arr, int row, int col, int stride) {
        int byteOffset = row * stride + col;   // int8: element index == byte offset
        int swizzledByte = byteOffset ^ (((byteOffset >> 7) & 0b111) << 4);
        return arr[swizzledByte];
    }

    /**
     * Stores an int8 value into a swizzled shared-memory tile.
     *
     * <p>The inverse of {@link #swizzleLoadInt8}: applies the identical XOR permutation
     * {@code byteOffset ^ (((byteOffset >> 7) & 0b111) << 4)}, where for int8 the element
     * index is the byte offset directly. See {@link #swizzleLoadInt8} for the constant
     * derivation and the dual-stride (32 / 16) usage.
     *
     * <p><b>Note:</b> Currently lowered on the CUDA backend only.
     *
     * @param arr    the shared-memory tile, addressed in logical element coordinates
     * @param row    the row index within the tile
     * @param col    the column index within the row
     * @param stride the number of int8 elements (= bytes) per row
     * @param v      the int8 value to store at the swizzled position
     */
    public void swizzleStoreInt8(byte[] arr, int row, int col, int stride, byte v) {
        int byteOffset = row * stride + col;
        int swizzledByte = byteOffset ^ (((byteOffset >> 7) & 0b111) << 4);
        arr[swizzledByte] = v;
    }

    /**
     * Declares a C/D accumulator fragment for MMA operations.
     * Lowered by the CUDA backend to register allocation.
     *
     * <p>The returned array is the lane's own four accumulator registers, not an array in
     * memory. Its elements can be read at a compile-time constant index - {@code acc[0]} ..
     * {@code acc[3]} - to post-process the result in registers instead of writing the whole
     * fragment out with {@link #mmaStore(float[], FloatArray, int, int, int)}. Which value of
     * the tile each element holds is fixed by the PTX m16n8 C/D layout: for lane {@code L},
     * element {@code i} is row {@code L / 4 + 8 * (i / 2)}, column {@code (L % 4) * 2 + i % 2}
     * of the tile. Each lane holds four of the tile's 128 elements, so code reading the fragment has to
     * stay warp-uniform, exactly as the {@code mma} that produced it does.
     *
     * <p>A run-time index, and a write through an index, are both rejected at compile time: the
     * fragment is register-resident, so neither can be served without spilling it to local
     * memory. Use {@code mmaStore} and work on the result when either is needed.
     *
     * PTX equivalent: mov.f32 rd0..rd3, v  (register-backed accumulator fragment)
     */
    public float[] mmaFragment(float v) {
        // CPU fallback: return a 4-element accumulator fragment initialised to v.
        // On GPU this is replaced by an MMAFragmentNode by the plugin.
        return new float[]{ v, v, v, v };
    }

    public HalfFloat[] mmaLoadA(int[] aTile, int wmmaK) {
        // CPU fallback: return an 8-element fragment.
        // On GPU this is replaced by an MMALoadANode by the plugin.
        return new HalfFloat[8];
    }

    public HalfFloat[] mmaLoadB(int[] bTile, int wmmaK) {
        // CPU fallback: return a 4-element fragment.
        // On GPU this is replaced by an MMALoadBNode by the plugin.
        return new HalfFloat[4];
    }

    /**
     * Loads the m16n8k16 A fragment straight from a row-major matrix in global memory,
     * without staging the tile through shared memory.
     *
     * <p>The fragment covers the 16x16 sub-matrix whose top-left element is
     * {@code a[row * ld + col]}. Each lane reads its own four pairs of adjacent half
     * values as 32-bit loads, in the fixed PTX m16n8k16 A layout: for lane {@code L},
     * register {@code i} holds row {@code L / 4 + 8 * (i % 2)}, columns
     * {@code (L % 4) * 2 + 8 * (i / 2)} and the next one. No barrier is needed, so a
     * warp can load, multiply and store its own tile without synchronising with the
     * rest of the work-group.
     *
     * <p>The call is warp-collective. {@code col} and {@code ld} must be even, so that each
     * half pair is 4-byte aligned.
     *
     * PTX equivalent: ld.global.b32 ra0..ra3 (one per lane and register)
     *
     * @param a   the row-major source matrix
     * @param row the first row of the 16x16 sub-matrix
     * @param col the first column of the 16x16 sub-matrix (the first k index)
     * @param ld  the number of elements between two consecutive rows of {@code a}
     * @return the lane's A fragment, to pass to {@link #mma(HalfFloat[], HalfFloat[], float[], MMAShape)}
     */
    public HalfFloat[] mmaLoadA(HalfFloatArray a, int row, int col, int ld) {
        // CPU fallback: return an 8-element fragment.
        // On GPU this is replaced by a CUDAMMALoadGlobalNode by the plugin.
        return new HalfFloat[8];
    }

    /**
     * Loads the m16n8k16 B fragment straight from a row-major matrix in global memory,
     * without staging the tile through shared memory.
     *
     * <p>The fragment covers the 16x8 (k x n) sub-matrix whose top-left element is
     * {@code b[row * ld + col]}. mma.sync takes B column-major, so each lane reads a pair
     * of adjacent half values along n with a 32-bit load and the warp transposes the two
     * 8x8 halves in registers ({@code movmatrix}). For lane {@code L}, register {@code i}
     * then holds column {@code L / 4}, rows {@code (L % 4) * 2 + 8 * i} and the next one.
     *
     * <p>The call is warp-collective. {@code col} and {@code ld} must be even, so that each
     * half pair is 4-byte aligned.
     *
     * PTX equivalent: ld.global.b32 + movmatrix.sync.aligned.m8n8.trans.b16 (x2 per lane)
     *
     * @param b   the row-major source matrix
     * @param row the first row of the 16x8 sub-matrix (the first k index)
     * @param col the first column of the 16x8 sub-matrix
     * @param ld  the number of elements between two consecutive rows of {@code b}
     * @return the lane's B fragment, to pass to {@link #mma(HalfFloat[], HalfFloat[], float[], MMAShape)}
     */
    public HalfFloat[] mmaLoadB(HalfFloatArray b, int row, int col, int ld) {
        // CPU fallback: return a 4-element fragment.
        // On GPU this is replaced by a CUDAMMALoadGlobalNode by the plugin.
        return new HalfFloat[4];
    }

    /**
     * Builds the lane's m16n8k16 A fragment from four registers the kernel computed, each a
     * pair of half values: bits 0-15 the lower column, bits 16-31 the next one. No memory is
     * read, so a kernel can decode or convert its operand in registers and skip staging it
     * through shared memory.
     *
     * <p>The layout is the one {@link #mmaLoadA(HalfFloatArray, int, int, int)} produces: for
     * lane {@code L}, register {@code i} holds row {@code L / 4 + 8 * (i % 2)}, columns
     * {@code (L % 4) * 2 + 8 * (i / 2)} and the next one. Example: lane 5's {@code a2} holds
     * row 1, columns 10 and 11.
     *
     * PTX equivalent: none (the four .b32 registers mma.sync reads for A)
     *
     * @return the lane's A fragment, to pass to {@link #mma(HalfFloat[], HalfFloat[], float[], MMAShape)}
     */
    public HalfFloat[] mmaFragmentA(int a0, int a1, int a2, int a3) {
        // CPU fallback: return an 8-element fragment.
        return new HalfFloat[8];
    }

    /**
     * Builds the lane's m16n8k16 B fragment from two registers the kernel computed, each a
     * pair of half values: bits 0-15 the lower k, bits 16-31 the next one. No memory is read,
     * so a kernel can decode quantized weights straight into the operand, without writing them
     * to a shared-memory tile and reading them back with {@link #mmaLoadB(int[], int)}.
     *
     * <p>The layout is the one {@link #mmaLoadB(HalfFloatArray, int, int, int)} produces: for
     * lane {@code L}, register {@code i} holds column {@code L / 4}, rows (k) {@code (L % 4) * 2
     * + 8 * i} and the next one. Example: lane 9's {@code b1} holds column 2, k 10 and 11.
     *
     * PTX equivalent: none (the two .b32 registers mma.sync reads for B)
     *
     * @return the lane's B fragment, to pass to {@link #mma(HalfFloat[], HalfFloat[], float[], MMAShape)}
     */
    public HalfFloat[] mmaFragmentB(int b0, int b1) {
        // CPU fallback: return a 4-element fragment.
        return new HalfFloat[4];
    }

    /**
     * Loads the B fragment for mma.sync from a swizzled shared-memory tile
     * populated using {@link #swizzleStoreFp16Stride32(HalfFloat[], int, int, int, HalfFloat)}.
     *
     * Each lane receives its 4 owned f16 elements as per PTX ISA m16n8k16 layout.
     * The address computation includes the matching swizzle XOR so no bank
     * conflicts occur during the ldmatrix read.
     *
     * PTX equivalent: ldmatrix.sync.aligned.m8n8.x2.trans.shared.b16 with
     * per-lane addresses XOR-permuted by the FP16 stride-32 swizzle.
     */
    public HalfFloat[] mmaLoadBSwizzled(HalfFloat[] bTile, int wmmaK) {
        // CPU fallback: return a 4-element fragment.
        // On GPU this is replaced by an MMALoadBSwizzledNode by the plugin.
        return new HalfFloat[4];
    }

    /**
     * Warp-collective matrix multiply-accumulate: D = A * B + C.
     *
     * <p>The accumulator it returns has the same per-lane element layout as the one
     * {@link #mmaFragment(float)} creates, and its elements can be read at a constant index in
     * the same way.
     *
     * PTX equivalent:
     *   mma.sync.aligned.{shape}.row.col.f32.f16.f16.f32
     *       {rd0..rd3}, {ra0..ra3}, {rb0..rb1}, {rc0..rc3}
     */
    public float[] mma(HalfFloat[] fragA, HalfFloat[] fragB, float[] fragC, MMAShape mmaShape) {
        // CPU fallback: return the accumulator unchanged.
        // On GPU this is replaced by an MMAComputeNode by the plugin.
        return fragC;
    }

    /**
     * Stores the D fragment to a global output matrix.
     *
     * PTX equivalent: st.global.f32 [addr], rd0..rd3  (x4 per lane)
     */
    public void mmaStore(float[] fragD, FloatArray c, int tileRow, int tileCol, int dimN) {
        // CPU fallback: no-op (matches other GPU-only constructs like localBarrier).
        // On GPU this is replaced by an MMAStoreNode by the plugin.
    }

    /**
     * Warp-collective bfloat16 matrix multiply-accumulate: D = A * B + C.
     *
     * <p>BF16 shares fp16's m16n8k16 tile shape and per-lane fragment layout, so the
     * A/B fragments are loaded with the same {@link #mmaLoadA(int[], int)} /
     * {@link #mmaLoadB(int[], int)} calls from int tiles packed with raw bf16 bit
     * pairs ({@code lo | (hi << 16)}); only the mma.sync element type differs. The
     * {@code HalfFloat[]} fragment handles are opaque register tuples - the bits are
     * interpreted as bf16 by this call, never decoded as fp16.
     *
     * PTX equivalent:
     *   mma.sync.aligned.m16n8k16.row.col.f32.bf16.bf16.f32
     *
     * <p><b>Note:</b> CUDA backend only, compute capability 8.0+ (same floor as the
     * fp16/int8 MMA ops).
     */
    public float[] mmaBF16(HalfFloat[] fragA, HalfFloat[] fragB, float[] fragC, MMAShape mmaShape) {
        return fragC; // CPU fallback: accumulator unchanged
    }

    /** 32-bit registers per lane in an m16n8k8 TF32 A fragment (16 x 8 values over 32 lanes). */
    private static final int TF32_A_FRAGMENT_REGISTERS = 4;

    /** 32-bit registers per lane in an m16n8k8 TF32 B fragment (8 x 8 values over 32 lanes). */
    private static final int TF32_B_FRAGMENT_REGISTERS = 2;

    /** The exponent bits of a float: all set for infinities and NaNs. */
    private static final int FLOAT_EXPONENT_MASK = 0x7f800000;

    /** Half a unit in the last place of TF32 (10-bit mantissa), added to round to nearest, ties away from zero. */
    private static final int TF32_HALF_ULP = 0x1000;

    /** The bits of a float that TF32 keeps: sign, exponent and the top 10 mantissa bits. */
    private static final int TF32_KEPT_BITS = 0xffffe000;

    /**
     * Rounds {@code tile[index]} to {@code tile[index + 3]} to TF32 in place (to nearest, ties away from
     * zero; infinities and NaNs unchanged), with one 16-byte load and store. {@code index} must be a
     * multiple of four (the Java form throws {@link IllegalArgumentException} otherwise). A kernel that rounds each value of a staged tile once can then read its TF32
     * fragments with {@link #mmaLoadATF32Unrounded(float[], int, int)} and
     * {@link #mmaFragmentBTF32Unrounded(float, float)} instead of rounding every fragment it loads.
     */
    public void roundLocalTF32(float[] tile, int index) {
        requireMultiple(index, WORDS_PER_16_BYTES, "roundLocalTF32 index");
        for (int i = 0; i < WORDS_PER_16_BYTES; i++) {
            int bits = Float.floatToRawIntBits(tile[index + i]);
            if ((bits & FLOAT_EXPONENT_MASK) != FLOAT_EXPONENT_MASK) {
                tile[index + i] = Float.intBitsToFloat((bits + TF32_HALF_ULP) & TF32_KEPT_BITS);
            }
        }
    }

    /** {@link #mmaLoadATF32(float[], int, int)} for a tile already rounded to TF32: no rounding on the way. */
    public float[] mmaLoadATF32Unrounded(float[] aTile, int tileK, int byteOffset) {
        return new float[TF32_A_FRAGMENT_REGISTERS]; // CPU fallback
    }

    /** {@link #mmaLoadATF32Swizzled(float[], int, int)} for a tile already rounded to TF32: no rounding on the way. */
    public float[] mmaLoadATF32SwizzledUnrounded(float[] aTile, int tileK, int byteOffset) {
        return new float[TF32_A_FRAGMENT_REGISTERS]; // CPU fallback
    }

    /** {@link #mmaFragmentBTF32(float, float)} for values already rounded to TF32: no rounding. */
    public float[] mmaFragmentBTF32Unrounded(float b0, float b1) {
        return new float[] { b0, b1 }; // CPU fallback
    }

    /**
     * Reads four consecutive floats of a local array with one 16-byte load: {@code tile[index]} to
     * {@code tile[index + 3]}. {@code index} must be a multiple of four; the Java form throws
     * {@link IllegalArgumentException} otherwise.
     *
     * <p>CUDA equivalent: {@code *(const float4 *) (tile + index)} ({@code LDS.128}).
     */
    public Float4 loadLocalFloat4(float[] tile, int index) {
        requireMultiple(index, WORDS_PER_16_BYTES, "loadLocalFloat4 index");
        return new Float4(tile[index], tile[index + 1], tile[index + 2], tile[index + 3]);
    }

    /** Halves per lane in an m16n8k16 FP16/BF16 A fragment (four 32-bit registers), as {@link #mmaLoadA(int[], int)} returns. */
    private static final int FP16_A_FRAGMENT_HALVES = 8;

    /** Smallest {@code tileN} of {@link #mmaLoadBPairSwizzled(int[], int, int)}: rows of 128 bytes. */
    private static final int MIN_SWIZZLED_TILE_N = 64;

    /** Halves per lane in an m16n8k16 FP16/BF16 B fragment (two 32-bit registers), as {@link #mmaLoadB(int[], int)} returns. */
    private static final int FP16_B_FRAGMENT_HALVES = 4;

    /**
     * Loads the m16n8k16 B fragments of two 16x8 sub-tiles with one {@code ldmatrix.x4.trans}. Each
     * sub-tile is laid out as {@link #mmaLoadB(int[], int, int)} reads it (16 rows of 16 bytes); the
     * first starts {@code byteOffset} bytes into {@code bTile}, the second {@code secondTileBytes} bytes
     * after the first. Take the two fragments with {@link #mmaPairLow(HalfFloat[])} and
     * {@link #mmaPairHigh(HalfFloat[])}.
     *
     * <p>Unlike the other fragment loads, the middle argument is not a row stride: for two sub-tiles
     * of 256 bytes stored one after the other, {@code mmaLoadBPair(bTile, 256, byteOffset)}.
     *
     * PTX equivalent: ldmatrix.sync.aligned.m8n8.x4.trans.shared.b16
     *
     * @param bTile           the local-memory tile holding both sub-tiles
     * @param secondTileBytes the distance in bytes from the first sub-tile to the second
     * @param byteOffset      the byte offset of the first sub-tile in {@code bTile}
     * @return both B fragments; take them with {@link #mmaPairLow(HalfFloat[])} and {@link #mmaPairHigh(HalfFloat[])}
     */
    public HalfFloat[] mmaLoadBPair(int[] bTile, int secondTileBytes, int byteOffset) {
        return new HalfFloat[2 * FP16_B_FRAGMENT_HALVES]; // CPU fallback
    }

    /**
     * Loads two adjacent m16n8k16 B fragments (16 k by 16 n) from a row-major local tile of B, one row
     * of {@code tileN} halves per k, with one {@code ldmatrix.x4.trans}. The 16-byte chunks of each row
     * are XOR-permuted by the row: chunk {@code c} of row {@code r} is stored at chunk {@code c ^ (r & 7)}
     * (with offsets counted from the start of {@code bTile}), which keeps both the copies that fill the
     * tile and the eight rows each {@code ldmatrix} phase reads in different banks. {@code byteOffset}
     * addresses the first fragment's chunk in row {@code k0}; the second fragment is the next chunk.
     * {@code tileN} must be a power of two of at least 64 (rows of at least 128 bytes, so that the XOR stays
     * within the row; a power of two, so that the row of an offset is a shift): the compiler refuses a
     * constant {@code tileN} that is not (TC-E1017), and the Java form throws. Take the fragments with
     * {@link #mmaPairLow(HalfFloat[])} and {@link #mmaPairHigh(HalfFloat[])}.
     *
     * PTX equivalent: ldmatrix.sync.aligned.m8n8.x4.trans.shared.b16 with XOR-permuted lane addresses
     */
    public HalfFloat[] mmaLoadBPairSwizzled(int[] bTile, int tileN, int byteOffset) {
        if (tileN < MIN_SWIZZLED_TILE_N || Integer.bitCount(tileN) != 1) {
            throw new IllegalArgumentException("mmaLoadBPairSwizzled tileN must be a power of two of at least " + MIN_SWIZZLED_TILE_N + ", got " + tileN);
        }
        return new HalfFloat[2 * FP16_B_FRAGMENT_HALVES]; // CPU fallback
    }

    /** The first B fragment of a {@link #mmaLoadBPair(int[], int, int)} result. */
    public HalfFloat[] mmaPairLow(HalfFloat[] pair) {
        return new HalfFloat[FP16_B_FRAGMENT_HALVES]; // CPU fallback
    }

    /** The second B fragment of a {@link #mmaLoadBPair(int[], int, int)} result. */
    public HalfFloat[] mmaPairHigh(HalfFloat[] pair) {
        return new HalfFloat[FP16_B_FRAGMENT_HALVES]; // CPU fallback
    }

    /**
     * The first of two m16n8k8 TF32 B fragments held in one four-register result: registers 0 and 1.
     * {@link #mmaLoadATF32(float[], int, int)} returns such a pair when it reads a transposed B tile (rows of
     * k, one per n) whose row bit 3 and 16-byte chunk bit 0 are swapped: its four 8x8 matrices are then
     * (n 0-7, k 0-3), (n 0-7, k 4-7), (n 8-15, k 0-3), (n 8-15, k 4-7), so one {@code ldmatrix.x4} loads the
     * B fragments of two adjacent n tiles.
     */
    public float[] mmaPairLowTF32(float[] pair) {
        return new float[TF32_B_FRAGMENT_REGISTERS]; // CPU fallback
    }

    /** The second of two TF32 B fragments held in one four-register result: registers 2 and 3. See {@link #mmaPairLowTF32(float[])}. */
    public float[] mmaPairHighTF32(float[] pair) {
        return new float[TF32_B_FRAGMENT_REGISTERS]; // CPU fallback
    }

    /**
     * {@link #mmaLoadA(int[], int, int)} from a tile stored with a 128-byte XOR swizzle: the 16-byte
     * chunk at byte offset {@code o} (counted from the start of {@code aTile}) is stored at
     * {@code o ^ (((o >> 7) & 7) << 4)}. With rows of 32, 64 or 128 bytes the eight rows an
     * {@code ldmatrix} reads then fall in different banks, without padding the rows. Store the tile
     * with the same permutation, for example by applying it to the destination of
     * {@link #asyncCopyToLocal16(int[], int, HalfFloatArray, int)} (in bytes, then divided by four).
     *
     * PTX equivalent: ldmatrix.sync.aligned.m8n8.x4.shared.b16 with XOR-permuted lane addresses
     */
    public HalfFloat[] mmaLoadASwizzled(int[] aTile, int tileK, int byteOffset) {
        return new HalfFloat[FP16_A_FRAGMENT_HALVES]; // CPU fallback
    }

    /**
     * {@link #mmaLoadATF32(float[], int, int)} from a tile stored with the 128-byte XOR swizzle of
     * {@link #mmaLoadASwizzled(int[], int, int)}.
     */
    public float[] mmaLoadATF32Swizzled(float[] aTile, int tileK, int byteOffset) {
        return new float[TF32_A_FRAGMENT_REGISTERS]; // CPU fallback
    }

    /**
     * Loads the lane's m16n8k8 TF32 A fragment from a row-major {@code float} tile in local memory
     * and rounds it to TF32.
     *
     * <p>The fragment covers the 16x8 sub-matrix at {@code byteOffset} bytes into {@code aTile},
     * whose rows are {@code tileK} floats apart. {@code tileK} only sets the row stride, so a padded
     * tile (for example {@code tileK = 8 * n + 4}) avoids bank conflicts. For lane {@code L},
     * register {@code i} holds row {@code L / 4 + 8 * (i % 2)}, column {@code L % 4 + 4 * (i / 2)}.
     * Each value is rounded to TF32 (10-bit mantissa) to the nearest, ties away from zero, as
     * {@code cvt.rna.tf32.f32} does.
     *
     * <p>The call is warp-collective. The row stride and {@code byteOffset} must be multiples of 16
     * bytes.
     *
     * PTX equivalent: ldmatrix.sync.aligned.m8n8.x4.shared.b16 + cvt.rna.tf32.f32 (x4)
     *
     * @param aTile      the local-memory tile
     * @param tileK      the number of floats between two consecutive rows of the tile
     * @param byteOffset the byte offset of the sub-matrix's first element in the tile
     * @return the lane's A fragment, an opaque register tuple for {@link #mmaTF32(float[], float[], float[], MMAShape)}
     */
    public float[] mmaLoadATF32(float[] aTile, int tileK, int byteOffset) {
        return new float[TF32_A_FRAGMENT_REGISTERS]; // CPU fallback
    }

    /**
     * Loads the lane's m16n8k8 TF32 B fragment from a local-memory tile that holds B column by
     * column ({@code n}-major: row {@code j} of the tile is column {@code j} of B, its {@code k}
     * values {@code tileK} floats apart), and rounds it to TF32.
     *
     * <p>The fragment covers the 8x8 ({@code k x n}) sub-matrix at {@code byteOffset} bytes into
     * {@code bTile}. For lane {@code L}, register {@code i} holds column {@code L / 4}, row
     * {@code L % 4 + 4 * i}. To multiply by a row-major ({@code k}-major) B, build the fragment from
     * registers with {@link #mmaFragmentBTF32(float, float)} instead.
     *
     * <p>The call is warp-collective. The row stride and {@code byteOffset} must be multiples of 16
     * bytes.
     *
     * PTX equivalent: ldmatrix.sync.aligned.m8n8.x2.shared.b16 + cvt.rna.tf32.f32 (x2)
     *
     * @param bTile      the local-memory tile, one row per column of B
     * @param tileK      the number of floats between two consecutive rows of the tile
     * @param byteOffset the byte offset of the sub-matrix's first element in the tile
     * @return the lane's B fragment, an opaque register tuple for {@link #mmaTF32(float[], float[], float[], MMAShape)}
     */
    public float[] mmaLoadBTF32(float[] bTile, int tileK, int byteOffset) {
        return new float[TF32_B_FRAGMENT_REGISTERS]; // CPU fallback
    }

    /**
     * Builds the lane's m16n8k8 TF32 A fragment from four values the kernel holds, rounded to TF32.
     * The layout is the one {@link #mmaLoadATF32(float[], int, int)} produces: for lane {@code L},
     * {@code a}{@code i} is row {@code L / 4 + 8 * (i % 2)}, column {@code L % 4 + 4 * (i / 2)}.
     *
     * PTX equivalent: cvt.rna.tf32.f32 (x4)
     *
     * @return the lane's A fragment, an opaque register tuple for {@link #mmaTF32(float[], float[], float[], MMAShape)}
     */
    public float[] mmaFragmentATF32(float a0, float a1, float a2, float a3) {
        return new float[] { a0, a1, a2, a3 }; // CPU fallback
    }

    /**
     * Builds the lane's m16n8k8 TF32 B fragment from two values the kernel holds, rounded to TF32:
     * for lane {@code L}, {@code b0} is row ({@code k}) {@code L % 4} and {@code b1} row
     * {@code L % 4 + 4}, both of column {@code L / 4}. This is how a kernel multiplies by a
     * row-major B: each lane reads its two values from the local-memory tile itself.
     *
     * PTX equivalent: cvt.rna.tf32.f32 (x2)
     *
     * @return the lane's B fragment, an opaque register tuple for {@link #mmaTF32(float[], float[], float[], MMAShape)}
     */
    public float[] mmaFragmentBTF32(float b0, float b1) {
        return new float[] { b0, b1 }; // CPU fallback
    }

    /**
     * Warp-collective TF32 matrix multiply-accumulate on tensor cores: D = A * B + C, with A 16x8
     * and B 8x8 in TF32 (FP32 range, 10-bit mantissa) and C/D in FP32. Only
     * {@link MMAShape#M16N8K8} is accepted: the compiler refuses another shape (TC-E1016) and the Java
     * form throws {@link IllegalArgumentException}.
     *
     * <p>The accumulator has the layout of {@link #mmaFragment(float)} and is stored with
     * {@link #mmaStore(float[], FloatArray, int, int, int)}. The A and B fragments come from
     * {@link #mmaLoadATF32}, {@link #mmaLoadBTF32}, {@link #mmaFragmentATF32} or
     * {@link #mmaFragmentBTF32}, which round to TF32.
     *
     * PTX equivalent:
     *   mma.sync.aligned.m16n8k8.row.col.f32.tf32.tf32.f32
     *
     * <p><b>Note:</b> compute capability 8.0+ on the CUDA backend. On HIP the product is computed
     * in FP32 from the TF32-rounded operands, without matrix instructions.
     */
    public float[] mmaTF32(float[] fragA, float[] fragB, float[] fragC, MMAShape mmaShape) {
        if (mmaShape != MMAShape.M16N8K8) {
            throw new IllegalArgumentException("mmaTF32 computes MMAShape.M16N8K8, not " + mmaShape);
        }
        return fragC; // CPU fallback: accumulator unchanged
    }

    /**
     * Allocates a 4xs32 accumulator fragment for int8 MMA, initialised to the given value.
     *
     * <p>Its elements follow the same constant-index rules and lane mapping as the f32
     * accumulator; see {@link #mmaFragment(float)}.
     */
    public int[] mmaFragmentInt(int initValue) {
        return new int[4];
    }

    /**
     * Loads an A fragment (16x32 int8 tile) for mma.sync.m16n8k32.
     */
    public byte[] mmaLoadAInt8(int[] aTile, int tileK) {
        return new byte[16];
    }

    /**
     * Loads a B fragment (32x8 int8 tile, col-major) for mma.sync.m16n8k32.
     */
    public byte[] mmaLoadBInt8(int[] bTile, int tileK) {
        return new byte[8];
    }

    /**
     * {@link #mmaLoadAInt8(int[], int)} from the sub-tile at byte offset {@code byteOffset} of the
     * shared tile, the int8 counterpart of {@link #mmaLoadA(int[], int, int)}.
     */
    public byte[] mmaLoadAInt8(int[] aTile, int tileK, int byteOffset) {
        return mmaLoadAInt8(aTile, tileK);
    }

    /**
     * {@link #mmaLoadBInt8(int[], int)} from the sub-tile at byte offset {@code byteOffset} of the
     * shared tile, the int8 counterpart of {@link #mmaLoadB(int[], int, int)}.
     */
    public byte[] mmaLoadBInt8(int[] bTile, int tileK, int byteOffset) {
        return mmaLoadBInt8(bTile, tileK);
    }

    /**
     * Builds the lane's m16n8k32 int8 A fragment from four registers the kernel computed, each four
     * signed bytes, the lowest column in bits 0-7: the int8 counterpart of
     * {@link #mmaFragmentA(int, int, int, int)}. For lane {@code L}, register {@code i} holds row
     * {@code L / 4 + 8 * (i % 2)}, columns {@code (L % 4) * 4 + 16 * (i / 2)} and the next three.
     *
     * @return the lane's A fragment, to pass to {@link #mmaInt8(byte[], byte[], int[], MMAShape)}
     */
    public byte[] mmaFragmentAInt8(int a0, int a1, int a2, int a3) {
        return new byte[16];
    }

    /**
     * Builds the lane's m16n8k32 int8 B fragment from two registers the kernel computed, each four
     * signed bytes, the lowest k in bits 0-7: the int8 counterpart of {@link #mmaFragmentB(int, int)}.
     * For lane {@code L}, register {@code i} holds column {@code L / 4}, rows (k)
     * {@code (L % 4) * 4 + 16 * i} and the next three.
     *
     * @return the lane's B fragment, to pass to {@link #mmaInt8(byte[], byte[], int[], MMAShape)}
     */
    public byte[] mmaFragmentBInt8(int b0, int b1) {
        return new byte[8];
    }

    /**
     * Warp-collective int8 MMA: D = A*B + C.
     */
    public int[] mmaInt8(byte[] fragA, byte[] fragB, int[] fragC, MMAShape shape) {
        return new int[4];
    }

    /**
     * Stores the int32 accumulator fragment to global memory.
     */
    public void mmaStoreInt(int[] fragD, IntArray out, int row, int col, int stride) {
        // no-op placeholder
    }

    /**
     * Loads an A fragment (16x32 FP8 tile) for FP8 tensor-core MMA (m16n8k32).
     *
     * <p>The shared-memory tile holds raw FP8 storage bytes packed four per int,
     * exactly like the int8 tile layout of {@link #mmaLoadAInt8(int[], int)} - the
     * load is format-agnostic; the FP8 interpretation happens in
     * {@link #mmaFP8E4M3}/{@link #mmaFP8E5M2}.
     *
     * <p><b>Note:</b> CUDA backend only; FP8 MMA requires compute capability 8.9+
     * (Ada/Hopper).
     */
    public byte[] mmaLoadAFP8(int[] aTile, int tileK) {
        return new byte[16]; // CPU fallback
    }

    /**
     * Loads a B fragment (32x8 FP8 tile, col-major) for FP8 tensor-core MMA
     * (m16n8k32). See {@link #mmaLoadAFP8(int[], int)} for layout notes.
     */
    public byte[] mmaLoadBFP8(int[] bTile, int tileK) {
        return new byte[8]; // CPU fallback
    }

    /**
     * Warp-collective FP8 (OCP E4M3) MMA: D = A*B + C with an f32 accumulator.
     *
     * PTX equivalent:
     *   mma.sync.aligned.m16n8k32.row.col.f32.e4m3.e4m3.f32
     *
     * <p><b>Note:</b> CUDA backend only, compute capability 8.9+ (Ada/Hopper);
     * on older devices the compiler raises TornadoDeviceMMANotSupported.
     */
    public float[] mmaFP8E4M3(byte[] fragA, byte[] fragB, float[] fragC, MMAShape shape) {
        return fragC; // CPU fallback: accumulator unchanged
    }

    /**
     * Warp-collective FP8 (OCP E5M2) MMA: D = A*B + C with an f32 accumulator.
     * See {@link #mmaFP8E4M3} for shape and gating notes.
     */
    public float[] mmaFP8E5M2(byte[] fragA, byte[] fragB, float[] fragC, MMAShape shape) {
        return fragC; // CPU fallback: accumulator unchanged
    }

    /**
     * MMA A-operand load from a shared-memory tile with a byte-offset base.
     *
     * <p>Variant of {@link #mmaLoadA(int[], int)} that advances the base address
     * by {@code byteOffset} bytes before computing per-lane addresses. Use this
     * when multiple warps share a single A-tile in shared memory and each warp
     * needs to read from a different M-row sub-region.
     *
     * <p>The offset is in bytes (not rows). For the canonical layout with 16 fp16
     * (= 32 bytes) per row, warp m reading from row band (m * 16) passes
     * {@code byteOffset = m * 16 * 32}.
     *
     * @param aTile      shared-memory A-tile (int-packed)
     * @param wmmaK      K dimension of the MMA instruction (16 for fp16 m16n8k16)
     * @param byteOffset base byte offset into aTile
     * @return per-lane A fragment
     */
    public HalfFloat[] mmaLoadA(int[] aTile, int wmmaK, int byteOffset) {
        return new HalfFloat[4]; // CPU fallback
    }

    /**
     * MMA B-operand load from a shared-memory tile with a byte-offset base.
     * See {@link #mmaLoadA(int[], int, int)} for offset semantics.
     */
    public HalfFloat[] mmaLoadB(int[] bTile, int wmmaK, int byteOffset) {
        return new HalfFloat[4]; // CPU fallback
    }

    /**
     * MMA B-operand load from a swizzled shared-memory tile with a byte-offset base.
     * See {@link #mmaLoadA(int[], int, int)} for offset semantics.
     *
     * <p>The byteOffset is added to the swizzled tile base; the per-lane XOR
     * permutation is still applied as in {@link #mmaLoadBSwizzled(HalfFloat[], int)}.
     */
    public HalfFloat[] mmaLoadBSwizzled(HalfFloat[] bTile, int wmmaK, int byteOffset) {
        return new HalfFloat[4]; // CPU fallback
    }

    /**
     * Asynchronous 4-byte global-to-shared copy (CUDA {@code cp.async}, Ampere+/sm_80):
     * copies two adjacent fp16 elements ({@code src[srcIndex]}, {@code src[srcIndex+1]})
     * into {@code dstTile[dstIndex]} as one packed b32, bypassing the register file.
     * {@code srcIndex} must be even: the copy is a 4-byte access.
     *
     * <p>The packed layout matches the cooperative-load idiom
     * {@code lo | (hi << 16)} used by the MMA GEMM kernels (little-endian), so an
     * existing synchronous tile load can be replaced element-for-element.
     *
     * <p>The copy is asynchronous: issue all copies for a tile, then call
     * {@link #asyncCopyCommit()} once and {@link #asyncCopyWaitGroup(int)} (with 0)
     * before the barrier that publishes the tile.
     *
     * <p>On non-CUDA backends the Java fallback performs the copy synchronously.
     */
    public void asyncCopyToLocal(int[] dstTile, int dstIndex, HalfFloatArray src, int srcIndex) {
        requireMultiple(srcIndex, HALVES_PER_WORD, "asyncCopyToLocal srcIndex");
        int lo = src.get(srcIndex).getHalfFloatValue() & 0xFFFF;
        int hi = src.get(srcIndex + 1).getHalfFloatValue() & 0xFFFF;
        dstTile[dstIndex] = lo | (hi << 16);
    }

    /** 32-bit words moved by one 16-byte copy or load. */
    private static final int WORDS_PER_16_BYTES = 4;

    /** 16-bit values packed in one 32-bit local-array word, low half first. */
    private static final int HALVES_PER_WORD = 2;

    /** Width and mask of one packed 16-bit value. */
    private static final int HALF_BITS = 16;
    private static final int HALF_MASK = 0xFFFF;

    /**
     * Rejects an index the device form cannot take: the GPU backends compile these accesses to 16-byte
     * loads, stores and copies, which fault on a misaligned address, so the Java form fails the same call.
     */
    private static void requireMultiple(int index, int multiple, String what) {
        if (index % multiple != 0) {
            throw new IllegalArgumentException(what + " must be a multiple of " + multiple + ", got " + index);
        }
    }

    /**
     * Asynchronous 4-byte global-to-shared copy of two adjacent 16-bit values (for example bf16 bits)
     * into {@code dstTile[dstIndex]} as one packed b32, low half first; {@code srcIndex} must be even.
     * See
     * {@link #asyncCopyToLocal(int[], int, HalfFloatArray, int)} for the synchronization contract.
     */
    public void asyncCopyToLocal(int[] dstTile, int dstIndex, ShortArray src, int srcIndex) {
        requireMultiple(srcIndex, HALVES_PER_WORD, "asyncCopyToLocal srcIndex");
        dstTile[dstIndex] = (src.get(srcIndex) & HALF_MASK) | (src.get(srcIndex + 1) << HALF_BITS);
    }

    /**
     * Asynchronous 16-byte global-to-shared copy of eight adjacent 16-bit values into
     * {@code dstTile[dstIndex .. dstIndex + 3]} (CUDA {@code cp.async.cg}); {@code dstIndex} a multiple of
     * four, {@code srcIndex} of eight. See {@link #asyncCopyToLocal16(int[], int, HalfFloatArray, int)}.
     */
    public void asyncCopyToLocal16(int[] dstTile, int dstIndex, ShortArray src, int srcIndex) {
        requireMultiple(dstIndex, WORDS_PER_16_BYTES, "asyncCopyToLocal16 dstIndex");
        requireMultiple(srcIndex, HALVES_PER_WORD * WORDS_PER_16_BYTES, "asyncCopyToLocal16 srcIndex");
        for (int i = 0; i < WORDS_PER_16_BYTES; i++) {
            asyncCopyToLocal(dstTile, dstIndex + i, src, srcIndex + HALVES_PER_WORD * i);
        }
    }

    /**
     * Asynchronous 4-byte global-to-shared copy of one float ({@code src[srcIndex]}) into
     * {@code dstTile[dstIndex]}. See {@link #asyncCopyToLocal(int[], int, HalfFloatArray, int)}
     * for the synchronization contract.
     */
    public void asyncCopyToLocal(float[] dstTile, int dstIndex, FloatArray src, int srcIndex) {
        dstTile[dstIndex] = src.get(srcIndex);
    }

    /**
     * Asynchronous 16-byte global-to-shared copy of four adjacent floats into
     * {@code dstTile[dstIndex .. dstIndex + 3]} (CUDA {@code cp.async.cg}). {@code dstIndex} and
     * {@code srcIndex} must be multiples of four. See
     * {@link #asyncCopyToLocal(int[], int, HalfFloatArray, int)} for the synchronization contract.
     */
    public void asyncCopyToLocal16(float[] dstTile, int dstIndex, FloatArray src, int srcIndex) {
        requireMultiple(dstIndex, WORDS_PER_16_BYTES, "asyncCopyToLocal16 dstIndex");
        requireMultiple(srcIndex, WORDS_PER_16_BYTES, "asyncCopyToLocal16 srcIndex");
        for (int i = 0; i < WORDS_PER_16_BYTES; i++) {
            dstTile[dstIndex + i] = src.get(srcIndex + i);
        }
    }

    /**
     * Asynchronous 4-byte global-to-shared copy of four adjacent FP8 storage bytes
     * into one packed b32 tile slot. See {@link #asyncCopyToLocal(int[], int, HalfFloatArray, int)}
     * for the synchronization contract.
     */
    public void asyncCopyToLocal(int[] dstTile, int dstIndex, FP8Array src, int srcIndex) {
        int b0 = src.get(srcIndex) & 0xFF;
        int b1 = src.get(srcIndex + 1) & 0xFF;
        int b2 = src.get(srcIndex + 2) & 0xFF;
        int b3 = src.get(srcIndex + 3) & 0xFF;
        dstTile[dstIndex] = b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
    }

    /**
     * Asynchronous 4-byte global-to-shared copy of four adjacent bytes into one packed
     * b32 tile slot. See {@link #asyncCopyToLocal(int[], int, HalfFloatArray, int)}
     * for the synchronization contract.
     */
    public void asyncCopyToLocal(int[] dstTile, int dstIndex, ByteArray src, int srcIndex) {
        int b0 = src.get(srcIndex) & 0xFF;
        int b1 = src.get(srcIndex + 1) & 0xFF;
        int b2 = src.get(srcIndex + 2) & 0xFF;
        int b3 = src.get(srcIndex + 3) & 0xFF;
        dstTile[dstIndex] = b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
    }

    /**
     * Asynchronous 16-byte global-to-shared copy of eight adjacent FP16 elements into the four
     * packed b32 tile slots {@code dstTile[dstIndex .. dstIndex + 3]} (CUDA {@code cp.async.cg}).
     * {@code dstIndex} must be a multiple of four and the source 16-byte aligned: {@code srcIndex}
     * a multiple of eight. Same synchronization contract as
     * {@link #asyncCopyToLocal(int[], int, HalfFloatArray, int)}; one copy instead of four moves
     * the same bytes in a quarter of the instructions and memory requests.
     */
    public void asyncCopyToLocal16(int[] dstTile, int dstIndex, HalfFloatArray src, int srcIndex) {
        for (int i = 0; i < 4; i++) {
            asyncCopyToLocal(dstTile, dstIndex + i, src, srcIndex + 2 * i);
        }
    }

    /**
     * Asynchronous 16-byte global-to-shared copy of sixteen adjacent bytes into the four packed
     * b32 tile slots {@code dstTile[dstIndex .. dstIndex + 3]} (CUDA {@code cp.async.cg}).
     * {@code dstIndex} must be a multiple of four and the source 16-byte aligned: {@code srcIndex}
     * a multiple of sixteen. See {@link #asyncCopyToLocal16(int[], int, HalfFloatArray, int)}.
     */
    public void asyncCopyToLocal16(int[] dstTile, int dstIndex, ByteArray src, int srcIndex) {
        for (int i = 0; i < 4; i++) {
            asyncCopyToLocal(dstTile, dstIndex + i, src, srcIndex + 4 * i);
        }
    }

    /**
     * Asynchronous 16-byte global-to-shared copy of four adjacent ints, for data packed in words by the host
     * (CUDA {@code cp.async.cg}). {@code dstIndex} and {@code srcIndex} must be multiples of four. See
     * {@link #asyncCopyToLocal(int[], int, HalfFloatArray, int)} for the synchronization contract.
     */
    public void asyncCopyToLocal16(int[] dstTile, int dstIndex, IntArray src, int srcIndex) {
        requireMultiple(dstIndex, WORDS_PER_16_BYTES, "asyncCopyToLocal16 dstIndex");
        requireMultiple(srcIndex, WORDS_PER_16_BYTES, "asyncCopyToLocal16 srcIndex");
        for (int i = 0; i < WORDS_PER_16_BYTES; i++) {
            dstTile[dstIndex + i] = src.get(srcIndex + i);
        }
    }

    /**
     * Commits the cp.async copies issued since the last commit as one group
     * (CUDA {@code cp.async.commit_group}). No-op on other backends, where
     * {@link #asyncCopyToLocal(int[], int, HalfFloatArray, int)} copies synchronously.
     */
    public void asyncCopyCommit() {
        // CPU fallback: no-op; the async copies are synchronous off-GPU.
    }

    /**
     * Waits until at most {@code groups} committed cp.async groups are still in flight
     * (CUDA {@code cp.async.wait_group N}; 0 waits for all). Must be a compile-time
     * constant. No-op on other backends.
     */
    public void asyncCopyWaitGroup(int groups) {
        // CPU fallback: no-op.
    }

    /**
     * Swizzled fp16 store (stride-32) into a sub-tile at byte offset {@code byteOffset}.
     * The swizzle permutation is computed on the LOCAL (row, col); the byteOffset
     * places the result into the target sub-tile region. Symmetric with
     * {@link #mmaLoadBSwizzled(HalfFloat[], int, int)}.
     */
    public void mmaStoreBSwizzled(HalfFloat[] arr, int row, int col, int stride,
                                         HalfFloat value, int byteOffset) {
        // CPU fallback: no-op (swizzle layout only matters on GPU).
    }

    /**
     * Launches {@code kernel} from the device, as a 1D grid of {@code globalSizeX} threads in thread
     * blocks of {@code localSizeX} (CUDA Dynamic Parallelism). The launch goes into the launching
     * thread block's default stream; see {@link DeviceLaunchMode#DEFAULT}.
     *
     * <p>
     * Every thread that reaches the call launches its own grid, so guard it (for example with
     * {@code if (context.globalIdx == 0)}) to launch once. {@code args} are the child's parameters
     * after its {@link KernelContext}, in order: arrays of the parent's global memory and primitives.
     * Arrays allocated in local memory cannot be passed. The grid is rounded up to a whole number of
     * blocks, so the child must bounds-check its thread index.
     * </p>
     *
     * <p>
     * The parent cannot wait for the child. Every kernel it launches has completed by the time the
     * host sees the parent complete. {@code kernel} must be a {@code static final} field.
     * </p>
     *
     * <p>
     * Supported on the CUDA backend only (CUDA 12+, CDP2). Other backends reject the kernel at compile
     * time.
     * </p>
     */
    public void launch(DeviceKernel kernel, int globalSizeX, int localSizeX, Object... args) {
        throw new UnsupportedOperationException("KernelContext.launch (device-side kernel launch) is only supported by the CUDA backend.");
    }

    /**
     * Launches {@code kernel} from the device as a 1D grid, into the stream selected by {@code mode}.
     * See {@link #launch(DeviceKernel, int, int, Object...)}. {@code mode} must be a constant.
     */
    public void launch(DeviceKernel kernel, DeviceLaunchMode mode, int globalSizeX, int localSizeX, Object... args) {
        throw new UnsupportedOperationException("KernelContext.launch (device-side kernel launch) is only supported by the CUDA backend.");
    }

    /**
     * Launches {@code kernel} from the device as a 3D grid of
     * {@code globalSizeX * globalSizeY * globalSizeZ} threads in thread blocks of
     * {@code localSizeX * localSizeY * localSizeZ}, into the stream selected by {@code mode}. See
     * {@link #launch(DeviceKernel, int, int, Object...)}. Use 1 for unused dimensions.
     *
     * <p>
     * Named apart from {@code launch} so that a 1D launch whose arguments are themselves integers can
     * never resolve to this overload.
     * </p>
     */
    public void launch3D(DeviceKernel kernel, DeviceLaunchMode mode, int globalSizeX, int globalSizeY, int globalSizeZ, int localSizeX, int localSizeY, int localSizeZ, Object... args) {
        throw new UnsupportedOperationException("KernelContext.launch (device-side kernel launch) is only supported by the CUDA backend.");
    }

}
