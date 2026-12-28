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

import java.util.Arrays;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.tasks.meta.TaskDataContext;

/** The work-items of a launch, and of each of its work-groups, per dimension. */
record Grid(long[] global, long[] local) {

    static Grid of(String kernel, TaskDataContext meta, long batchThreads) {
        if (meta == null) {
            return new Grid(new long[] { 1 }, new long[] { 1 });
        }
        long[] global;
        long[] local;
        long[] offset;
        if (meta.isWorkerGridAvailable()) {
            var grid = meta.getWorkerGrid(meta.getId());
            global = Arrays.copyOf(grid.getGlobalWork(), grid.dimension());
            local = grid.getLocalWork();
            offset = grid.getGlobalOffset();
        } else if (meta.isParallel()) {
            global = meta.isGlobalWorkDefined() ? Arrays.copyOf(meta.getGlobalWork(), meta.getDims()) : new long[meta.getDims()];
            for (int i = 0; i < global.length && !meta.isGlobalWorkDefined(); i++) {
                global[i] = batchThreads > 0 ? batchThreads : meta.getDomain().get(i).cardinality();
            }
            local = meta.isLocalWorkDefined() ? meta.getLocalWork() : null;
            offset = null;
        } else {
            return new Grid(new long[] { 1 }, new long[] { 1 });
        }
        if (offset != null && Arrays.stream(offset).anyMatch(o -> o != 0)) {
            throw new TornadoRuntimeException("[ERROR] Kernel " + kernel + " has a grid with a global offset, which the TPU backend does not support");
        }
        return new Grid(global, local != null ? Arrays.copyOf(local, global.length) : localFor(global));
    }

    /** Work-groups for a grid whose user leaves them to the driver: those the runtime sizes partial reductions for. */
    private static long[] localFor(long[] global) {
        var local = new long[global.length];
        Arrays.fill(local, 1);
        long most = TPUDevice.WORK_GROUP_SIZE;
        if (global.length == 1 && global[0] > 0) {
            long size = Math.min(most == global[0] ? most / 4 : most, global[0]);
            while (global[0] % size != 0) {
                size--;
            }
            local[0] = size;
        }
        return local;
    }
}
