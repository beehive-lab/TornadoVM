/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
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
 */
package uk.ac.manchester.tornado.api.types.matrix;

import uk.ac.manchester.tornado.api.options.TcFlags;

/**
 * How a device runs matrix fragments (the {@code KernelContext} fragment methods), for sizing work-groups and
 * choosing between kernels on the host. A work-group holds a whole number of fragment groups.
 *
 * @param groupSize       lanes in a fragment group (what {@code fragmentGroupSize()} returns on the device)
 * @param elementsPerLane accumulator elements each lane holds (what {@code fragmentElements()} returns)
 * @param matrixUnits     whether fragments run on the device's matrix units; false for the portable lowering,
 *                        which is correct everywhere but computes with ordinary arithmetic
 */
public record MatrixFragmentCaps(int groupSize, int elementsPerLane, boolean matrixUnits) {

    /** The portable lowering, on every device: groups of 32 lanes, 8 elements per lane, no matrix units. */
    public static final MatrixFragmentCaps PORTABLE = new MatrixFragmentCaps(32, 8, false);

    /**
     * Whether {@code -Dtornado.fragment.portable=true} forces the portable lowering on every device, for comparing
     * a device's matrix units with it; {@link #matrixUnits()} is then false everywhere.
     */
    public static boolean portableForced() {
        return TcFlags.FRAGMENT_PORTABLE.get();
    }

    /** The work-group size, in threads, that holds {@code groups} fragment groups. */
    public int localSizeFor(int groups) {
        return groups * groupSize;
    }
}
