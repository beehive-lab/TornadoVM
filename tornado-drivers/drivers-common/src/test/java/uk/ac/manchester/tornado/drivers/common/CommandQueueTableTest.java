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
package uk.ac.manchester.tornado.drivers.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;

/** Each thread has its own queue, and the queues of all threads are released together. */
public class CommandQueueTableTest {

    private static final String DEVICE = "device";
    private static final String CONTEXT = "context";

    private final AtomicInteger released = new AtomicInteger();

    private final class Queue extends CommandQueue {
        private final boolean failing;

        private Queue(boolean failing) {
            this.failing = failing;
        }

        @Override
        public void cleanup() {
            released.incrementAndGet();
            if (failing) {
                throw new TornadoBailoutRuntimeException("release failed");
            }
        }
    }

    private CommandQueueTable<String, String, Queue> table(boolean failing) {
        return new CommandQueueTable<>() {
            @Override
            protected Queue createQueue(String device, String context) {
                return new Queue(failing);
            }
        };
    }

    private static Queue getOnNewThread(CommandQueueTable<String, String, Queue> table) throws InterruptedException {
        var queue = new AtomicReference<Queue>();
        Thread thread = new Thread(() -> queue.set(table.get(DEVICE, CONTEXT)));
        thread.start();
        thread.join();
        return queue.get();
    }

    @Test
    public void testOneQueuePerThread() throws InterruptedException {
        var table = table(false);
        Queue own = table.get(DEVICE, CONTEXT);
        assertSame(own, table.get(DEVICE, CONTEXT));
        assertNotSame(own, getOnNewThread(table));
        assertEquals(2, table.getNumberOfQueues(DEVICE));
    }

    /** A plan is often closed by a thread that never ran it. */
    @Test
    public void testCleanupReleasesTheQueuesOfOtherThreads() throws InterruptedException {
        var table = table(false);
        getOnNewThread(table);
        getOnNewThread(table);
        table.cleanup(DEVICE);
        assertEquals(2, released.get());
        assertEquals(0, table.size());
        table.cleanup(DEVICE);
        assertEquals(2, released.get());
    }

    @Test
    public void testFailureDoesNotKeepTheOtherQueues() throws InterruptedException {
        var table = table(true);
        getOnNewThread(table);
        getOnNewThread(table);
        var failure = assertThrows(TornadoBailoutRuntimeException.class, () -> table.cleanup(DEVICE));
        assertEquals(1, failure.getSuppressed().length);
        assertEquals(2, released.get());
        assertEquals(0, table.size());
    }
}
