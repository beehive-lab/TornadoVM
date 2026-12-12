/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2013-2020, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.runtime.common;

import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.runtime.tasks.meta.TaskDataContext;

public interface TornadoInstalledCode {

    int launchWithDependencies(long executionPlanId, KernelStackFrame callWrapper, XPUBuffer atomicSpace, TaskDataContext meta, long batchThreads, int[] waitEvents);

    int launchWithoutDependencies(long executionPlanId, KernelStackFrame callWrapper, XPUBuffer atomicSpace, TaskDataContext meta, long batchThreads);

    boolean isValid();

    void invalidate();

    /**
     * The kernels this code launches from the device, as a tree: one line per launch, indented by
     * nesting depth. Empty for code that launches nothing from the device.
     */
    default java.util.List<String> getDeviceLaunchTree() {
        return java.util.List.of();
    }

    /**
     * Positions (Java parameter order) of the array arguments whose element counts this code takes as
     * hidden {@code long} arguments after its own arguments, in that order: the lengths the compiler
     * could not fold to constants. Empty for code that takes none, which includes every prebuilt kernel.
     * The runtime computes each value with {@link KernelArrayLength#of}.
     */
    default int[] getLengthArguments() {
        return new int[0];
    }

    /** Sets {@link #getLengthArguments()}; done once, by the compiler that produced this code. */
    default void setLengthArguments(int[] positions) {
        if (positions.length != 0) {
            throw new UnsupportedOperationException(getClass().getSimpleName() + " cannot pass hidden length arguments");
        }
    }

    /** The largest work-group this code can launch with on its device, or {@code Integer.MAX_VALUE} when the backend does not say. */
    default int maxThreadsPerBlock() {
        return Integer.MAX_VALUE;
    }
}
