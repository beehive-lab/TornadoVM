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
package uk.ac.manchester.tornado.runtime.ffm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

/** The per-thread native buffers of {@link FFMSupport.Staging}. */
public class StagingTest {

    @Test
    public void testSegmentIsReusedAndZeroed() {
        var staging = new FFMSupport.Staging();
        MemorySegment first = staging.forBytes(64);
        first.fill((byte) 7);
        MemorySegment second = staging.forBytes(32);
        assertEquals(first.address(), second.address());
        assertEquals(0, second.get(ValueLayout.JAVA_LONG, 0));
    }

    /** An allocation that fails must leave the thread with a usable buffer for its next transfer. */
    @Test
    public void testUsableAfterFailedGrowth() {
        var staging = new FFMSupport.Staging();
        staging.forBytes(16);
        assertThrows(Throwable.class, () -> staging.forBytes(Long.MAX_VALUE / 2));
        MemorySegment segment = staging.forBytes(8);
        segment.set(ValueLayout.JAVA_LONG, 0, 42);
        assertEquals(42, segment.get(ValueLayout.JAVA_LONG, 0));
    }

    /** The buffer of a thread is freed after the thread has ended. */
    @Test
    public void testFreedAfterThreadEnds() throws InterruptedException {
        var staging = new FFMSupport.Staging();
        var scope = new AtomicReference<MemorySegment.Scope>();
        Thread thread = new Thread(() -> scope.set(staging.forBytes(1 << 20).scope()));
        thread.start();
        thread.join();
        thread = null;
        final long deadline = System.nanoTime() + 10_000_000_000L;
        while (scope.get().isAlive() && System.nanoTime() < deadline) {
            System.gc();
            Thread.sleep(20);
        }
        assertFalse(scope.get().isAlive(), "the staging memory of a finished thread was not freed");
    }
}
