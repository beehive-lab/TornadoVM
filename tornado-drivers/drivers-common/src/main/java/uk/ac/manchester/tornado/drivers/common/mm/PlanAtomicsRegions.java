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

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/**
 * Keeps one atomics region per execution plan. Safe for use by several threads.
 */
public final class PlanAtomicsRegions implements AtomicsRegion {

    private final Map<Long, Long> regions = new ConcurrentHashMap<>();
    private final LongSupplier allocator;
    private final LongConsumer deallocator;
    private volatile long unusedRegion;

    /**
     * @param allocator
     *     allocates a region on the device and returns its buffer
     * @param deallocator
     *     frees the buffer of a region
     */
    public PlanAtomicsRegions(LongSupplier allocator, LongConsumer deallocator) {
        this.allocator = allocator;
        this.deallocator = deallocator;
    }

    /** Allocates the region that is passed to the kernels of plans without atomics. */
    public void allocateUnusedRegion() {
        unusedRegion = allocator.getAsLong();
    }

    @Override
    public long acquireAtomicRegion(long executionPlanId) {
        return regions.computeIfAbsent(executionPlanId, plan -> allocator.getAsLong());
    }

    @Override
    public long toAtomicAddress(long executionPlanId) {
        final Long region = regions.get(executionPlanId);
        return region != null ? region : unusedRegion;
    }

    /** Frees the region of an execution plan, if it has one. */
    public void release(long executionPlanId) {
        final Long region = regions.remove(executionPlanId);
        if (region != null) {
            deallocator.accept(region);
        }
    }
}
