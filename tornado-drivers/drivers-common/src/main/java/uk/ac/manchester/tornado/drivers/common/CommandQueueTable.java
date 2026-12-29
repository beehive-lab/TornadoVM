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

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The command queues of one execution plan: one for each device and Java thread that runs the plan.
 *
 * @param <D>
 *     the device type of the backend
 * @param <C>
 *     the context type of the backend
 * @param <Q>
 *     the command queue type of the backend
 */
public abstract class CommandQueueTable<D, C, Q extends CommandQueue> {

    private final Map<D, Map<Long, Q>> queuesOfDevice = new ConcurrentHashMap<>();

    /** Creates a native command queue. */
    protected abstract Q createQueue(D device, C context);

    /** Returns the queue of the calling thread on a device, and creates it on the first use. */
    public Q get(D device, C context) {
        Map<Long, Q> queues = queuesOfDevice.get(device);
        if (queues == null) {
            queues = queuesOfDevice.computeIfAbsent(device, d -> new ConcurrentHashMap<>());
        }
        final long threadId = Thread.currentThread().threadId();
        Q queue = queues.get(threadId);
        if (queue == null) {
            // Only this thread uses this key.
            queue = createQueue(device, context);
            queues.put(threadId, queue);
        }
        return queue;
    }

    /**
     * Releases the queues of every thread that ran the execution plan on a device. The thread that closes a plan need not
     * be a thread that ran it, and nothing else releases the queues of the others.
     */
    public void cleanup(D device) {
        final Map<Long, Q> queues = queuesOfDevice.remove(device);
        if (queues == null) {
            return;
        }
        RuntimeException failure = null;
        for (Q queue : queues.values()) {
            try {
                queue.cleanup();
            } catch (RuntimeException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    /** The number of devices with at least one queue. */
    public int size() {
        return queuesOfDevice.size();
    }

    /** The number of queues on a device. */
    int getNumberOfQueues(D device) {
        final Map<Long, Q> queues = queuesOfDevice.get(device);
        return queues == null ? 0 : queues.size();
    }
}
