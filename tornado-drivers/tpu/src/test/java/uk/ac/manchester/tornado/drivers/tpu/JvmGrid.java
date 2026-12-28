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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/**
 * Runs a kernel on the JVM as a device would: one thread for each work-item of a work-group, with
 * barriers, local arrays the group shares, and atomics. The reference the device's results are
 * compared with.
 */
final class JvmGrid {

    private JvmGrid() {
    }

    /** What the work-items of one group share. */
    private static final class Group {
        final CyclicBarrier barrier;
        final List<Object> arrays = new ArrayList<>();

        Group(int size) {
            barrier = new CyclicBarrier(size);
        }
    }

    private static final class WorkItem extends KernelContext {
        private final Group group;
        private int allocations;

        WorkItem(Group group) {
            this.group = group;
        }

        void set(String field, long value) {
            try {
                var f = KernelContext.class.getDeclaredField(field);
                f.setAccessible(true);
                f.set(this, (int) value);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }

        @Override
        public void localBarrier() {
            try {
                group.barrier.await();
            } catch (InterruptedException | BrokenBarrierException e) {
                throw new IllegalStateException(e);
            }
        }

        /** The n-th array a work-item allocates is the n-th of its group. */
        @SuppressWarnings("unchecked")
        private <T> T shared(java.util.function.Supplier<T> make) {
            synchronized (group.arrays) {
                if (group.arrays.size() == allocations) {
                    group.arrays.add(make.get());
                }
                return (T) group.arrays.get(allocations++);
            }
        }

        @Override
        public int[] allocateIntLocalArray(int size) {
            return shared(() -> new int[size]);
        }

        @Override
        public float[] allocateFloatLocalArray(int size) {
            return shared(() -> new float[size]);
        }

        @Override
        public void atomicAdd(IntArray array, int index, int value) {
            synchronized (JvmGrid.class) {
                array.set(index, array.get(index) + value);
            }
        }
    }

    static void run(long[] global, long[] local, Consumer<KernelContext> kernel) {
        var failure = new AtomicReference<Throwable>();
        long[] g = { global[0], global.length > 1 ? global[1] : 1, global.length > 2 ? global[2] : 1 };
        long[] l = { local[0], local.length > 1 ? local[1] : 1, local.length > 2 ? local[2] : 1 };
        for (long group = 0; group < g[0] / l[0] * (g[1] / l[1]) * (g[2] / l[2]); group++) {
            long[] at = { group % (g[0] / l[0]), group / (g[0] / l[0]) % (g[1] / l[1]), group / (g[0] / l[0]) / (g[1] / l[1]) };
            int size = (int) (l[0] * l[1] * l[2]);
            var shared = new Group(size);
            var threads = new ArrayList<Thread>();
            for (int item = 0; item < size; item++) {
                long[] in = { item % l[0], item / l[0] % l[1], item / l[0] / l[1] };
                var context = new WorkItem(shared);
                for (int d = 0; d < 3; d++) {
                    var axis = "xyz".substring(d, d + 1);
                    context.set("globalId" + axis, at[d] * l[d] + in[d]);
                    context.set("localId" + axis, in[d]);
                    context.set("groupId" + axis, at[d]);
                    context.set("globalGroupSize" + axis.toUpperCase(), g[d]);
                    context.set("localGroupSize" + axis.toUpperCase(), l[d]);
                }
                threads.add(Thread.ofVirtual().start(() -> {
                    try {
                        kernel.accept(context);
                    } catch (Throwable e) {
                        failure.compareAndSet(null, e);
                        shared.barrier.reset();
                    }
                }));
            }
            for (var thread : threads) {
                try {
                    thread.join();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        if (failure.get() != null) {
            throw new AssertionError("the kernel failed on the JVM", failure.get());
        }
    }
}
