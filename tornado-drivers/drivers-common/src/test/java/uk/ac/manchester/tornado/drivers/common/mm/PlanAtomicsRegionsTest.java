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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

/** Each execution plan has a region of its own, which is freed once and with the plan. */
public class PlanAtomicsRegionsTest {

    private final AtomicLong nextBuffer = new AtomicLong(100);
    private final List<Long> freed = new ArrayList<>();
    private final PlanAtomicsRegions regions = new PlanAtomicsRegions(nextBuffer::getAndIncrement, freed::add);

    @Test
    public void testPlansDoNotShareARegion() {
        final long first = regions.acquireAtomicRegion(1);
        final long second = regions.acquireAtomicRegion(2);
        assertNotEquals(first, second);
        assertEquals(first, regions.acquireAtomicRegion(1));
        assertEquals(first, regions.toAtomicAddress(1));
        assertEquals(second, regions.toAtomicAddress(2));
    }

    @Test
    public void testPlanWithoutAtomicsGetsTheUnusedRegion() {
        regions.allocateUnusedRegion();
        assertEquals(100, regions.toAtomicAddress(1));
        assertNotEquals(100, regions.acquireAtomicRegion(2));
        assertEquals(100, regions.toAtomicAddress(1));
    }

    @Test
    public void testReleaseFreesOnce() {
        final long region = regions.acquireAtomicRegion(1);
        regions.release(1);
        regions.release(1);
        regions.release(2);
        assertEquals(List.of(region), freed);
    }
}
