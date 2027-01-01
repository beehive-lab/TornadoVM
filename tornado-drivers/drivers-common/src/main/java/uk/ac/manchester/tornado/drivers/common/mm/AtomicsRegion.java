/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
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
package uk.ac.manchester.tornado.drivers.common.mm;

/**
 * The device memory that holds the atomic integers of the kernels. Each execution plan that uses atomics has a region of
 * its own, because plans may run at the same time on one device. The backend's memory manager owns the regions.
 */
public interface AtomicsRegion {

    /**
     * Returns the region of an execution plan, and allocates it on the first use.
     *
     * @param executionPlanId
     *     the plan that launches the kernel
     * @return the device buffer that holds the region
     */
    long acquireAtomicRegion(long executionPlanId);

    /**
     * Returns the region to pass to a kernel of an execution plan: the plan's own one or, for a plan that has not used
     * atomics, a region of the device that no kernel accesses.
     *
     * @param executionPlanId
     *     the plan that launches the kernel
     * @return the device buffer that holds the region
     */
    long toAtomicAddress(long executionPlanId);

}
