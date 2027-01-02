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
package uk.ac.manchester.tornado.drivers.webgpu;

import java.util.Arrays;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.drivers.common.LocalWorkLimits;
import uk.ac.manchester.tornado.runtime.tasks.meta.TaskDataContext;

/** The threads of a launch, in three dimensions. WebGPU launches whole work-groups only: {@code local} divides {@code global}. */
record WebGpuGrid(long[] global, long[] local, long[] offset) {

    private static final int DIMENSIONS = 3;

    /** Work-groups are a multiple of this where possible, so that no lanes of a sub-group idle. */
    private static final int SIMD_WIDTH = 32;

    /** The group size of a loop whose bound has no usable divisor. */
    private static final int IRREGULAR_GROUP = 256;

    /** The same for each of the first two dimensions of a 2-D or 3-D loop. */
    private static final int IRREGULAR_TILE = 16;

    private static final String LOCAL_SIZE_WARNING = "[TornadoVM WebGPU] Warning: the local work size does not fit on the device; TornadoVM selects one.";

    /** The user's grid, or one for the kernel's parallel loops; one thread without either. */
    static WebGpuGrid of(TaskDataContext meta, long batchThreads, WebGpuTargetDevice device) {
        if (meta.isWorkerGridAvailable()) {
            var worker = meta.getWorkerGrid(meta.getId());
            if (worker.getLocalWork() != null && !LocalWorkLimits.fitsOnDevice(device, worker.getLocalWork())) {
                System.out.println(LOCAL_SIZE_WARNING);
                worker.setLocalWorkToNull();
                worker.setNumberOfWorkgroupsToNull();
            }
            var global = extend(worker.getGlobalWork(), 1);
            var local = worker.getLocalWork() == null ? divisors(global, worker.dimension(), device) : extend(worker.getLocalWork(), 1);
            return checked(meta, global, local, worker.getGlobalOffset());
        }
        if (meta.isParallel()) {
            if (!meta.isGlobalWorkDefined()) {
                for (int d = 0; d < meta.getDims(); d++) {
                    meta.getGlobalWork()[d] = batchThreads > 0 ? batchThreads : meta.getDomain().get(d).cardinality();
                }
            }
            if (!meta.isLocalWorkDefined()) {
                var local = meta.initLocalWork();
                var chosen = divisors(extend(meta.getGlobalWork(), 1), meta.getDims(), device);
                System.arraycopy(chosen, 0, local, 0, Math.min(local.length, meta.getDims()));
                pad(meta.getGlobalWork(), local, meta.getDims());
            }
            return checked(meta, extend(meta.getGlobalWork(), 1), extend(meta.getLocalWork(), 1), meta.getGlobalOffset());
        }
        var global = extend(meta.getGlobalWork(), 1);
        return checked(meta, global, meta.getLocalWork() == null ? divisors(global, DIMENSIONS, device) : extend(meta.getLocalWork(), 1), null);
    }

    private static WebGpuGrid checked(TaskDataContext meta, long[] global, long[] local, long[] offset) {
        for (int d = 0; d < DIMENSIONS; d++) {
            if (local[d] <= 0 || global[d] % local[d] != 0) {
                throw new TornadoRuntimeException("[ERROR] Task " + meta.getId() + ": the global work size " + Arrays.toString(global) + " is not a multiple of the local work size " + Arrays
                        .toString(local) + ", which WebGPU requires");
            }
        }
        return new WebGpuGrid(global, local, extend(offset, 0));
    }

    private static long[] extend(long[] sizes, long value) {
        var all = new long[DIMENSIONS];
        Arrays.fill(all, value);
        if (sizes != null) {
            System.arraycopy(sizes, 0, all, 0, Math.min(sizes.length, DIMENSIONS));
        }
        return all;
    }

    /** A work-group size that divides {@code global}; 1 in the third dimension. */
    private static long[] divisors(long[] global, int dimensions, WebGpuTargetDevice device) {
        var most = device.getDeviceMaxWorkItemSizes();
        var local = new long[] { 1, 1, 1 };
        boolean line = dimensions == 1 || global[1] == 1 && global[2] == 1;
        for (int d = 0; d < Math.min(dimensions, 2); d++) {
            long limit = Math.min(most[d], device.getMaxThreadsPerBlock());
            local[d] = divisor(line ? limit : (long) Math.sqrt(limit), global[d]);
        }
        return local;
    }

    /**
     * The largest multiple of {@link #SIMD_WIDTH} up to {@code limit} that divides {@code global}, else the
     * largest divisor. Not the whole range as one group when it is as large as the limit: reductions need
     * more than one group.
     */
    private static long divisor(long limit, long global) {
        long cap = Math.min(limit == global ? Math.max(1, limit / 4) : limit, global);
        for (long size = cap / SIMD_WIDTH * SIMD_WIDTH; size > 0; size -= SIMD_WIDTH) {
            if (global % size == 0) {
                return size;
            }
        }
        for (long size = cap; size > 1; size--) {
            if (global % size == 0) {
                return size;
            }
        }
        return 1;
    }

    /** Rounds a bound without a usable divisor up to whole groups of a good size: parallel loops check their bound themselves. */
    private static void pad(long[] global, long[] local, int dimensions) {
        if (dimensions == 1) {
            if (local[0] < SIMD_WIDTH && global[0] > IRREGULAR_GROUP) {
                pad(global, local, 0, IRREGULAR_GROUP);
            }
            return;
        }
        for (int d = 0; d < 2; d++) {
            if (local[d] < IRREGULAR_TILE && global[d] > IRREGULAR_TILE) {
                pad(global, local, d, IRREGULAR_TILE);
            }
        }
    }

    private static void pad(long[] global, long[] local, int d, int size) {
        local[d] = size;
        global[d] = (global[d] + size - 1) / size * size;
    }

    long groups(int d) {
        return global[d] / local[d];
    }
}
