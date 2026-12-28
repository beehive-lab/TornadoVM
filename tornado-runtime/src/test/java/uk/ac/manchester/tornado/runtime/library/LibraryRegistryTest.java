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
package uk.ac.manchester.tornado.runtime.library;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryInvocation;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryCallException;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;

/**
 * Per-function provider selection: several providers may serve one library on one device, each for
 * some of its functions, and each gets its own context. Context pools of poolable providers: reuse,
 * growth only while every context is in use, plans replayed as CUDA graphs, opt-out providers,
 * closing and shutdown.
 */
public class LibraryRegistryTest {

    private static final String LIBRARY = "test/library";

    private static final TornadoXPUDevice DEVICE = (TornadoXPUDevice) Proxy.newProxyInstance(LibraryRegistryTest.class.getClassLoader(), new Class<?>[] { TornadoXPUDevice.class },
            (proxy, method, args) -> deviceMethod(proxy, method.getName(), args));

    private static final TornadoXPUDevice OTHER_DEVICE = (TornadoXPUDevice) Proxy.newProxyInstance(LibraryRegistryTest.class.getClassLoader(), new Class<?>[] { TornadoXPUDevice.class },
            (proxy, method, args) -> deviceMethod(proxy, method.getName(), args));

    private static Object deviceMethod(Object proxy, String method, Object[] args) {
        return switch (method) {
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "test device";
            default -> null;
        };
    }

    /** A fence of {@link FakeDevice}: complete when the test says so. */
    private static final class FakeFence {
        volatile boolean complete;
        volatile boolean released;
    }

    /** A device whose fences the test completes; counts device-side waits. */
    private static final class FakeDevice {
        final List<FakeFence> fences = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger deviceWaits = new AtomicInteger();
        /** recordFence and sync throw. */
        volatile boolean failing;
        /** When set, sync and awaitFence count {@link #blocked} down and wait for it. */
        volatile CountDownLatch gate;
        final CountDownLatch blocked = new CountDownLatch(1);
        volatile boolean gateTimedOut;
        /** awaitFence throws (after the gate). */
        volatile boolean failingAwait;

        private void block() {
            CountDownLatch latch = gate;
            if (latch != null) {
                blocked.countDown();
                try {
                    gateTimedOut |= !latch.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        final TornadoXPUDevice device = (TornadoXPUDevice) Proxy.newProxyInstance(LibraryRegistryTest.class.getClassLoader(), new Class<?>[] { TornadoXPUDevice.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString", "getDeviceName" -> "fake device";
                    case "getTornadoVMBackend" -> TornadoVMBackendType.CUDA;
                    case "sync" -> {
                        block();
                        if (failing) {
                            throw new TornadoRuntimeException("sync failed");
                        }
                        yield null;
                    }
                    case "recordFence" -> {
                        if (failing) {
                            throw new TornadoRuntimeException("no event");
                        }
                        FakeFence fence = new FakeFence();
                        fences.add(fence);
                        yield fence;
                    }
                    case "isFenceComplete" -> args[0] == null || ((FakeFence) args[0]).complete;
                    case "waitFence" -> {
                        deviceWaits.incrementAndGet();
                        yield null;
                    }
                    case "awaitFence" -> {
                        block();
                        if (failingAwait) {
                            throw new TornadoRuntimeException("await failed");
                        }
                        ((FakeFence) args[0]).complete = true;
                        yield null;
                    }
                    case "releaseFence" -> {
                        ((FakeFence) args[0]).released = true;
                        yield null;
                    }
                    default -> null;
                });

        void completeAll() {
            synchronized (fences) {
                fences.forEach(fence -> fence.complete = true);
            }
        }
    }

    private static class Provider implements TornadoLibraryProvider {
        private final String name;
        private final boolean handles;
        private final Set<String> functions;
        final List<LibraryContext> destroyed = Collections.synchronizedList(new ArrayList<>());
        final List<LibraryContext> unbound = Collections.synchronizedList(new ArrayList<>());
        private final AtomicInteger canHandleCalls = new AtomicInteger();
        private final AtomicInteger supportsCalls = new AtomicInteger();
        private volatile Object state;
        private volatile Runnable whileAsked = () -> {
        };

        /** {@code functions} null: the whole library (the default {@link #supports}). */
        Provider(String name, boolean handles, Set<String> functions) {
            this.name = name;
            this.handles = handles;
            this.functions = functions;
        }

        @Override
        public String libraryName() {
            return LIBRARY;
        }

        @Override
        public boolean canHandle(TornadoXPUDevice device) {
            canHandleCalls.incrementAndGet();
            whileAsked.run();
            return state == null ? handles : (Boolean) state;
        }

        @Override
        public boolean supports(String functionName) {
            supportsCalls.incrementAndGet();
            return functions == null || functions.contains(functionName);
        }

        @Override
        public Object selectionState() {
            return state;
        }

        @Override
        public LibraryContext createContext(TornadoXPUDevice device, long executionPlanId) {
            return new LibraryContext() {
                @Override
                public String toString() {
                    return name;
                }
            };
        }

        @Override
        public void dispatch(String functionName, LibraryInvocation invocation) {
        }

        @Override
        public void destroyContext(LibraryContext context) {
            destroyed.add(context);
        }

        @Override
        public void unbindStream(LibraryContext context) {
            unbound.add(context);
        }
    }

    /** A provider whose contexts may serve several plans. */
    private static final class PooledProvider extends Provider {
        PooledProvider(String name) {
            super(name, true, null);
        }

        @Override
        public boolean poolable() {
            return true;
        }
    }

    @AfterEach
    public void restore() {
        LibraryRegistry.usePooling(null);
        LibraryRegistry.useProviders(null);
    }

    /** An eager call: borrow, then give back after the call (as LibraryTaskLauncher does). */
    private static LibraryContext call(Provider provider, FakeDevice device, long plan) {
        LibraryRegistry.Lease lease = LibraryRegistry.borrow(provider, device.device, plan, false, false);
        LibraryRegistry.giveBack(lease, device.device, plan, false);
        return lease.context();
    }

    @Test
    public void testEachFunctionGoesToTheProviderThatSupportsIt() {
        Provider declines = new Provider("declines", false, null);
        Provider reads = new Provider("reads", true, Set.of("read", "write"));
        Provider computes = new Provider("computes", true, Set.of("sort", "read"));
        LibraryRegistry.useProviders(List.of(declines, reads, computes));

        assertSame(reads, LibraryRegistry.findProvider(LIBRARY, "read", DEVICE), "first in discovery order wins a function both support");
        assertSame(reads, LibraryRegistry.findProvider(LIBRARY, "write", DEVICE));
        assertSame(computes, LibraryRegistry.findProvider(LIBRARY, "sort", DEVICE));
        assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.findProvider(LIBRARY, "join", DEVICE));
        assertSame(reads, LibraryRegistry.findProvider(LIBRARY, DEVICE), "without a function: the first that handles the device, as before");

        assertTrue(LibraryRegistry.isSupported(LIBRARY, "sort", DEVICE));
        assertFalse(LibraryRegistry.isSupported(LIBRARY, "join", DEVICE));
        assertTrue(LibraryRegistry.isSupported(LIBRARY, DEVICE));
        assertFalse(LibraryRegistry.isSupported("other/library", DEVICE));
    }

    @Test
    public void testAWholeLibraryProviderKeepsTheDefault() {
        Provider whole = new Provider("whole", true, null);
        LibraryRegistry.useProviders(List.of(whole));
        assertSame(whole, LibraryRegistry.findProvider(LIBRARY, "anything", DEVICE));
        assertTrue(LibraryRegistry.isSupported(LIBRARY, "anything", DEVICE));
    }

    /**
     * No provider of the library runs on the device (a CUDA library on Metal, say): that is a device
     * the library does not support, whatever the function, and the error must say so rather than
     * suggest that only this function is missing.
     */
    @Test
    public void testNoProviderHandlesTheDevice() {
        LibraryRegistry.useProviders(List.of(new Provider("cuda-only", false, null), new Provider("cuda-reads", false, Set.of("read"))));
        String message = assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.findProvider(LIBRARY, "read", DEVICE)).getMessage();
        assertTrue(message.contains("is not supported on device"), message);
        message = assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.findProvider(LIBRARY, DEVICE)).getMessage();
        assertTrue(message.contains("is not supported on device"), message);
    }

    /**
     * Some provider runs on the device but none serves this function: the device is supported, the
     * function is not.
     */
    @Test
    public void testNoProviderServesTheFunctionOnTheDevice() {
        LibraryRegistry.useProviders(List.of(new Provider("elsewhere", false, null), new Provider("reads", true, Set.of("read"))));
        String message = assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.findProvider(LIBRARY, "join", DEVICE)).getMessage();
        assertTrue(message.contains("has no provider for join on device"), message);
    }

    @Test
    public void testNoProviderOfTheLibrary() {
        LibraryRegistry.useProviders(List.of());
        assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
        assertFalse(LibraryRegistry.isSupported(LIBRARY, "read", DEVICE));
    }

    @Test
    public void testEachProviderHasItsOwnContextAndDestroysIt() {
        Provider reads = new Provider("reads", true, Set.of("read"));
        Provider computes = new Provider("computes", true, Set.of("sort"));
        LibraryRegistry.useProviders(List.of(reads, computes));
        long plan = 42;

        LibraryContext readContext = LibraryRegistry.getOrCreateContext(reads, DEVICE, plan);
        LibraryContext sortContext = LibraryRegistry.getOrCreateContext(computes, DEVICE, plan);
        assertNotSame(readContext, sortContext, "two providers of one library on one device and plan");
        assertSame(readContext, LibraryRegistry.getOrCreateContext(reads, DEVICE, plan));

        LibraryRegistry.destroyContexts(plan);
        assertEquals(List.of(readContext), reads.destroyed);
        assertEquals(List.of(sortContext), computes.destroyed);
    }

    @Test
    public void testPlansThatCallOneAfterAnotherShareOneContext() {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();

        LibraryContext first = call(pooled, device, 1);
        device.completeAll();
        for (long plan = 2; plan <= 50; plan++) {
            assertSame(first, call(pooled, device, plan), "plan " + plan + ": the call of the plan before has completed on the device");
            device.completeAll();
        }
        assertEquals(1, LibraryRegistry.poolOf(pooled, device.device).size());
        assertEquals(0, device.deviceWaits.get());
    }

    @Test
    public void testThePoolGrowsInsteadOfWaiting() {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();

        // two calls held on the host at once
        LibraryRegistry.Lease one = LibraryRegistry.borrow(pooled, device.device, 1, false, false);
        LibraryRegistry.Lease two = LibraryRegistry.borrow(pooled, device.device, 2, false, false);
        assertNotSame(one.context(), two.context());
        assertTrue(one.pooled() && two.pooled());
        LibraryRegistry.giveBack(one, device.device, 1, false);
        LibraryRegistry.giveBack(two, device.device, 2, false);

        // both still run on the device: a third plan gets a third context rather than wait
        LibraryContext third = call(pooled, device, 3);
        assertNotSame(one.context(), third);
        assertNotSame(two.context(), third);
        // a plan's own queue is in order: plan 1, on this thread, takes its context back at once
        assertSame(one.context(), call(pooled, device, 1));
        assertEquals(3, LibraryRegistry.poolOf(pooled, device.device).size());

        device.completeAll();
        for (long plan = 4; plan < 20; plan++) {
            call(pooled, device, plan);
            device.completeAll();
        }
        assertEquals(3, LibraryRegistry.poolOf(pooled, device.device).size(), "settled: no growth once calls complete");
        assertEquals(0, device.deviceWaits.get(), "eager calls never wait on the device either");
    }

    @Test
    public void testConcurrentCallsNeverShareAContextAndThePoolStaysAtTheirNumber() throws Exception {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();
        final int threads = 6;
        final int calls = 2000;
        Map<LibraryContext, Thread> inUse = Collections.synchronizedMap(new IdentityHashMap<>());
        AtomicReference<String> failure = new AtomicReference<>();
        CyclicBarrier start = new CyclicBarrier(threads);
        List<Thread> workers = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            final long plan = 100 + t;
            Thread worker = new Thread(() -> {
                try {
                    start.await();
                    for (int i = 0; i < calls; i++) {
                        LibraryRegistry.Lease lease = LibraryRegistry.borrow(pooled, device.device, plan, false, false);
                        Thread previous = inUse.put(lease.context(), Thread.currentThread());
                        if (previous != null) {
                            failure.compareAndSet(null, "context " + lease.context() + " borrowed by two threads at once");
                        }
                        inUse.remove(lease.context());
                        LibraryRegistry.giveBack(lease, device.device, plan, false);
                        // the device finishes the call at once
                        device.completeAll();
                    }
                } catch (Exception e) {
                    failure.compareAndSet(null, e.toString());
                }
            });
            workers.add(worker);
            worker.start();
        }
        for (Thread worker : workers) {
            worker.join();
        }
        assertEquals(null, failure.get());
        int size = LibraryRegistry.poolOf(pooled, device.device).size();
        assertTrue(size >= 1 && size <= threads, "at most one context per thread calling at once: " + size);
        assertEquals(LibraryRegistry.contextPoolSizes().get(LIBRARY + "@fake device"), size);
    }

    @Test
    public void testAProviderThatIsNotPoolableKeepsOneContextPerPlan() {
        Provider own = new Provider("own", true, null);
        LibraryRegistry.useProviders(List.of(own));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();

        LibraryContext one = call(own, device, 1);
        LibraryContext two = call(own, device, 2);
        assertNotSame(one, two);
        assertSame(one, call(own, device, 1));
        assertFalse(LibraryRegistry.borrow(own, device.device, 1, false, false).pooled());
        assertEquals(null, LibraryRegistry.poolOf(own, device.device));
        assertTrue(device.fences.isEmpty(), "no fences for a plan's own context");
        LibraryRegistry.destroyContexts(1);
        assertEquals(List.of(one), own.destroyed);
    }

    @Test
    public void testPoolingOffGivesEveryPlanItsOwnContext() {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(false);
        FakeDevice device = new FakeDevice();
        LibraryContext one = call(pooled, device, 1);
        device.completeAll();
        assertNotSame(one, call(pooled, device, 2));
        assertEquals(null, LibraryRegistry.poolOf(pooled, device.device));
    }

    /**
     * A plan replayed as a CUDA graph keeps the context it captured with; eager calls leave it alone;
     * a second graph plan that captures while the first one's run holds the context gets another
     * one, so the two never wait for each other afterwards.
     */
    @Test
    public void testGraphPlansKeepTheirContextAndConcurrentOnesGetAnother() throws Exception {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();

        LibraryRegistry.beginGraphRun(1);
        LibraryRegistry.Lease captured = LibraryRegistry.borrow(pooled, device.device, 1, true, false);
        LibraryRegistry.giveBack(captured, device.device, 1, false);
        assertTrue(device.fences.isEmpty(), "inside its run, a graph plan's calls are fenced once at the end of the run");

        // plan 2 captures on another thread while plan 1's run holds the context
        AtomicReference<LibraryContext> second = new AtomicReference<>();
        Thread other = new Thread(() -> {
            LibraryRegistry.beginGraphRun(2);
            try {
                LibraryRegistry.Lease lease = LibraryRegistry.borrow(pooled, device.device, 2, true, false);
                LibraryRegistry.giveBack(lease, device.device, 2, false);
                second.set(lease.context());
            } finally {
                LibraryRegistry.endGraphRun(2);
            }
        });
        other.start();
        other.join(TimeUnit.SECONDS.toMillis(10));
        assertFalse(other.isAlive(), "a capture never waits for another plan's run");
        assertNotSame(captured.context(), second.get());
        LibraryRegistry.endGraphRun(1);

        // eager calls take neither bound context while their graphs' work is in flight, nor once it completed
        LibraryContext eager = call(pooled, device, 3);
        device.completeAll();
        assertNotSame(captured.context(), eager);
        assertNotSame(second.get(), eager);
        assertNotSame(captured.context(), call(pooled, device, 4));

        // later runs replay with the bound context
        LibraryRegistry.beginGraphRun(1);
        LibraryRegistry.Lease replay = LibraryRegistry.borrow(pooled, device.device, 1, true, false);
        LibraryRegistry.giveBack(replay, device.device, 1, false);
        assertSame(captured.context(), replay.context());
        LibraryRegistry.endGraphRun(1);
        assertEquals(3, LibraryRegistry.poolOf(pooled, device.device).size());
        assertEquals(0, LibraryRegistry.poolOf(pooled, device.device).hostWaits());
    }

    /** A graph capture on the given plan, as a run of the plan does it, on a new thread that then ends. */
    private static LibraryContext captureOnNewThread(Provider provider, FakeDevice device, long plan) throws InterruptedException {
        AtomicReference<LibraryContext> captured = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            LibraryRegistry.beginGraphRun(plan);
            try {
                LibraryRegistry.Lease lease = LibraryRegistry.borrow(provider, device.device, plan, true, false);
                LibraryRegistry.giveBack(lease, device.device, plan, false);
                captured.set(lease.context());
            } finally {
                LibraryRegistry.endGraphRun(plan);
            }
        });
        thread.start();
        thread.join();
        return captured.get();
    }

    /**
     * Plans captured on another live thread get another context even when the first thread's is
     * idle (the threads may run their plans at the same time later); the context of a thread that
     * has ended goes to the next thread that captures.
     */
    @Test
    public void testGraphContextsFollowTheCapturingThread() throws Exception {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();

        LibraryRegistry.beginGraphRun(1);
        LibraryRegistry.Lease mine = LibraryRegistry.borrow(pooled, device.device, 1, true, false);
        LibraryRegistry.giveBack(mine, device.device, 1, false);
        LibraryRegistry.endGraphRun(1);
        device.completeAll();

        CountDownLatch captured = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<LibraryContext> theirs = new AtomicReference<>();
        Thread live = new Thread(() -> {
            LibraryRegistry.beginGraphRun(2);
            LibraryRegistry.Lease lease = LibraryRegistry.borrow(pooled, device.device, 2, true, false);
            LibraryRegistry.giveBack(lease, device.device, 2, false);
            LibraryRegistry.endGraphRun(2);
            theirs.set(lease.context());
            captured.countDown();
            try {
                done.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        live.start();
        captured.await();
        assertNotSame(mine.context(), theirs.get(), "another live thread captures with a context of its own");
        device.completeAll();

        // a plan this thread captures next shares this thread's context
        LibraryRegistry.beginGraphRun(3);
        LibraryRegistry.Lease again = LibraryRegistry.borrow(pooled, device.device, 3, true, false);
        LibraryRegistry.giveBack(again, device.device, 3, false);
        LibraryRegistry.endGraphRun(3);
        assertSame(mine.context(), again.context());

        done.countDown();
        live.join();
        device.completeAll();
        // the live thread has ended: its context goes to the next capturing thread, no third context
        LibraryContext next = captureOnNewThread(pooled, device, 4);
        assertSame(theirs.get(), next);
        assertEquals(2, LibraryRegistry.poolOf(pooled, device.device).size());
    }

    /**
     * A graph plan that binds a context outside its run (a warm-up's prepare) orders after the
     * context's last device use; inside a capture, where it cannot wait, it takes another context.
     */
    @Test
    public void testAGraphBindingOutsideARunWaitsOnTheDeviceAndACaptureNever() {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();

        LibraryContext eager = call(pooled, device, 1);
        LibraryRegistry.Lease warmUp = LibraryRegistry.borrow(pooled, device.device, 2, true, false);
        LibraryRegistry.giveBack(warmUp, device.device, 2, false);
        assertSame(eager, warmUp.context());
        assertEquals(1, device.deviceWaits.get(), "plan 1's call is still on the device");

        LibraryContext pending = call(pooled, device, 3);
        assertNotSame(eager, pending);
        LibraryRegistry.beginGraphRun(4);
        LibraryRegistry.Lease capture = LibraryRegistry.borrow(pooled, device.device, 4, true, true);
        LibraryRegistry.giveBack(capture, device.device, 4, true);
        LibraryRegistry.endGraphRun(4);
        assertNotSame(pending, capture.context(), "a capture cannot wait for plan 3's call");
        assertEquals(1, device.deviceWaits.get());
    }

    /** Two graph plans bound to one context: the second's device work starts after the first's last use. */
    @Test
    public void testGraphPlansBoundToOneContextAreOrderedOnTheDevice() throws Exception {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();

        // one thread captures two plans one after the other: they bind the same context
        for (long plan = 1; plan <= 2; plan++) {
            LibraryRegistry.beginGraphRun(plan);
            LibraryRegistry.Lease lease = LibraryRegistry.borrow(pooled, device.device, plan, true, false);
            LibraryRegistry.giveBack(lease, device.device, plan, false);
            LibraryRegistry.endGraphRun(plan);
        }
        ContextPool pool = LibraryRegistry.poolOf(pooled, device.device);
        assertEquals(1, pool.size(), "a thread's plans share its context");
        assertEquals(1, device.deviceWaits.get(), "plan 2 bound the context while plan 1's run was still on the device");

        // plan 1 replays while plan 2's run is still on the device: ordered on the device
        LibraryRegistry.beginGraphRun(1);
        LibraryRegistry.endGraphRun(1);
        assertEquals(2, device.deviceWaits.get());
        LibraryRegistry.beginGraphRun(2);
        LibraryRegistry.endGraphRun(2);
        assertEquals(3, device.deviceWaits.get(), "and plan 2 after plan 1's run");
        device.completeAll();
        LibraryRegistry.beginGraphRun(1);
        LibraryRegistry.endGraphRun(1);
        assertEquals(3, device.deviceWaits.get(), "nothing pending: no wait");

        // runs of two plans bound to one context at the same time: the second waits for the first's run
        CountDownLatch inRun = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread first = new Thread(() -> {
            LibraryRegistry.beginGraphRun(1);
            inRun.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            LibraryRegistry.endGraphRun(1);
        });
        first.start();
        inRun.await();
        Thread second = new Thread(() -> {
            LibraryRegistry.beginGraphRun(2);
            LibraryRegistry.endGraphRun(2);
        });
        second.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (pool.hostWaits() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
        assertEquals(1, pool.hostWaits());
        assertTrue(second.isAlive());
        release.countDown();
        first.join();
        second.join();
        assertEquals(1, pool.size());
    }

    @Test
    public void testClosingPlansDetachesTheirStreamsAndTheLastOneEmptiesThePool() {
        PooledProvider pooled = new PooledProvider("pooled");
        Provider own = new Provider("own", true, null);
        LibraryRegistry.useProviders(List.of(pooled, own));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();

        LibraryContext shared = call(pooled, device, 1);
        LibraryContext ownContext = call(own, device, 1);
        device.completeAll();
        assertSame(shared, call(pooled, device, 2));
        LibraryContext pending = call(pooled, device, 3);
        assertNotSame(shared, pending, "plan 2's call is still on the device");

        LibraryRegistry.destroyContexts(2);
        assertEquals(List.of(shared), pooled.unbound, "the handle bound to plan 2's stream is detached before the stream is destroyed");
        assertTrue(pooled.destroyed.isEmpty(), "plans 1 and 3 still use the pool");
        assertTrue(own.destroyed.isEmpty());

        LibraryRegistry.destroyContexts(1);
        assertEquals(List.of(ownContext), own.destroyed, "a plan's own context goes with it");
        assertTrue(pooled.destroyed.isEmpty(), "plan 3 still uses the pool");
        LibraryRegistry.destroyContexts(3);
        assertEquals(Set.of(shared, pending), Set.copyOf(pooled.destroyed), "the last plan empties the pool");
        assertTrue(device.fences.stream().allMatch(fence -> fence.complete && fence.released), "after their last device use");
        assertEquals(0, LibraryRegistry.poolOf(pooled, device.device).size());
    }

    @Test
    public void testAContextWhoseCallFailedIsNotLentAgain() {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();
        LibraryRegistry.Lease failing = LibraryRegistry.borrow(pooled, device.device, 1, false, false);
        LibraryRegistry.giveBack(failing, device.device, 1, false, new TornadoLibraryCallException("status 4"));
        assertEquals(List.of(failing.context()), pooled.destroyed, "destroyed at once, the plan still open");
        assertTrue(device.fences.stream().allMatch(fence -> fence.complete && fence.released), "after the failed call's device work");
        assertEquals(0, LibraryRegistry.poolOf(pooled, device.device).size());
        assertNotSame(failing.context(), call(pooled, device, 2));
        assertNotSame(failing.context(), call(pooled, device, 1));
    }

    @Test
    public void testAJavaSideFailureKeepsTheContext() {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();
        LibraryRegistry.Lease failing = LibraryRegistry.borrow(pooled, device.device, 1, false, false);
        LibraryRegistry.giveBack(failing, device.device, 1, false, new TornadoRuntimeException("function not supported"));
        device.completeAll();
        assertSame(failing.context(), call(pooled, device, 2));
        assertTrue(pooled.destroyed.isEmpty());
    }

    /**
     * A plan bound to a failed context cannot move (its graphs point at it): replays of the graphs
     * it has captured keep running, any new library call on the context fails until it is closed.
     */
    @Test
    public void testAPlanBoundToABrokenContextReplaysButFailsItsNextLibraryCall() {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();
        for (long plan = 1; plan <= 2; plan++) {
            LibraryRegistry.beginGraphRun(plan);
            LibraryRegistry.Lease lease = LibraryRegistry.borrow(pooled, device.device, plan, true, false);
            LibraryRegistry.giveBack(lease, device.device, plan, false,
                    plan == 2 ? new TornadoLibraryCallException("status 4") : null);
            LibraryRegistry.endGraphRun(plan);
        }
        assertTrue(pooled.destroyed.isEmpty(), "graphs of both plans point at its workspace");
        TornadoRuntimeException failure = assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.borrow(pooled, device.device, 1, true, false));
        assertTrue(failure.getMessage().contains("Close the execution plan"), failure.getMessage());
        // a replay of a captured graph makes no library call and keeps running
        LibraryRegistry.beginGraphRun(1);
        LibraryRegistry.endGraphRun(1);
        // a library call inside a run fails too
        LibraryRegistry.beginGraphRun(1);
        assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.borrow(pooled, device.device, 1, true, false));
        LibraryRegistry.endGraphRun(1);
        assertTrue(pooled.destroyed.isEmpty(), "handle and workspace stay while a plan is bound");
        LibraryRegistry.destroyContexts(2);
        assertTrue(pooled.destroyed.isEmpty(), "plan 1 is still bound");
        // a third plan keeps the pool alive: the broken context goes with its last binder, not with the pool
        call(pooled, device, 3);
        LibraryRegistry.destroyContexts(1);
        assertEquals(1, pooled.destroyed.size());
        assertEquals(1, LibraryRegistry.poolOf(pooled, device.device).size());
    }

    /** Recording the fence and waiting for the plan both fail: the call may still be writing the workspace. */
    @Test
    public void testAContextWithUnknownDeviceWorkIsDestroyedOnlyAfterAWaitAtClose() {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();
        device.failing = true;
        LibraryRegistry.Lease lease = LibraryRegistry.borrow(pooled, device.device, 1, false, false);
        assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.giveBack(lease, device.device, 1, false));
        assertTrue(pooled.destroyed.isEmpty(), "the workspace may still be written");
        device.failing = false;
        assertNotSame(lease.context(), call(pooled, device, 2));
        assertTrue(pooled.destroyed.isEmpty(), "no wait on the hot path");
        LibraryRegistry.destroyContexts(1);
        assertEquals(List.of(lease.context()), pooled.destroyed, "closing the plan on the failing thread waits, then destroys");
    }

    /** A bound plan that waits for the context's holder sees the holder's failure. */
    @Test
    public void testAPlanThatWaitedForTheHolderOfABrokenContextFails() throws Exception {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();
        for (long plan = 1; plan <= 2; plan++) {
            LibraryRegistry.Lease lease = LibraryRegistry.borrow(pooled, device.device, plan, true, false);
            LibraryRegistry.giveBack(lease, device.device, plan, false);
        }
        LibraryRegistry.Lease holder = LibraryRegistry.borrow(pooled, device.device, 1, true, false);
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread waiter = new Thread(() -> {
            try {
                LibraryRegistry.borrow(pooled, device.device, 2, true, false);
            } catch (TornadoRuntimeException e) {
                thrown.set(e);
            }
        });
        waiter.start();
        ContextPool pool = LibraryRegistry.poolOf(pooled, device.device);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (pool.hostWaits() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
        LibraryRegistry.giveBack(holder, device.device, 1, false, new TornadoLibraryCallException("status 4"));
        waiter.join(TimeUnit.SECONDS.toMillis(10));
        assertTrue(thrown.get() != null, "the waiter must not call the library on the failed context");
    }

    @Test
    public void testAContextWithUnknownDeviceWorkIsKeptOnceItsPlanIsClosed() {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();
        device.failing = true;
        LibraryRegistry.Lease lease = LibraryRegistry.borrow(pooled, device.device, 1, false, false);
        assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.giveBack(lease, device.device, 1, false));
        LibraryRegistry.destroyContexts(1);
        device.failing = false;
        LibraryRegistry.shutdown(TornadoVMBackendType.CUDA);
        assertTrue(pooled.destroyed.isEmpty(), "its stream is gone: never known to have finished");
        assertEquals(1, LibraryRegistry.poolOf(pooled, device.device).size());
    }

    /**
     * A bound plan's prepare while another plan's run holds the context: the call is waited for
     * outside the pool's monitor, and no run starts on the context until it has finished.
     */
    @Test
    public void testAPrepareDuringAForeignRunIsAwaitedOutsideTheMonitor() throws Exception {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();
        for (long plan = 1; plan <= 2; plan++) {
            LibraryRegistry.Lease lease = LibraryRegistry.borrow(pooled, device.device, plan, true, false);
            LibraryRegistry.giveBack(lease, device.device, plan, false);
        }
        ContextPool pool = LibraryRegistry.poolOf(pooled, device.device);
        LibraryRegistry.beginGraphRun(1);
        LibraryRegistry.Lease prepare = LibraryRegistry.borrow(pooled, device.device, 2, true, false);
        CountDownLatch gate = new CountDownLatch(1);
        device.gate = gate;
        Thread giver = new Thread(() -> LibraryRegistry.giveBack(prepare, device.device, 2, false));
        giver.start();
        assertTrue(device.blocked.await(10, TimeUnit.SECONDS));

        // the monitor is free: the holding run ends
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertEquals(1, pool.size()));
        LibraryRegistry.endGraphRun(1);
        Thread next = new Thread(() -> {
            LibraryRegistry.beginGraphRun(1);
            LibraryRegistry.endGraphRun(1);
        });
        next.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (pool.hostWaits() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
        assertEquals(1, pool.hostWaits(), "no run starts before the prepare has finished");
        assertTrue(next.isAlive());
        gate.countDown();
        giver.join(TimeUnit.SECONDS.toMillis(10));
        next.join(TimeUnit.SECONDS.toMillis(10));
        assertFalse(next.isAlive());
        assertFalse(device.gateTimedOut);
    }

    /** The same wait fails, and so does the wait for the stream: the caller and a waiting plan both learn it. */
    @Test
    public void testAFailedWaitDuringAForeignRunReleasesTheContextAsBroken() throws Exception {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();
        for (long plan = 1; plan <= 2; plan++) {
            LibraryRegistry.Lease lease = LibraryRegistry.borrow(pooled, device.device, plan, true, false);
            LibraryRegistry.giveBack(lease, device.device, plan, false);
        }
        ContextPool pool = LibraryRegistry.poolOf(pooled, device.device);
        LibraryRegistry.beginGraphRun(1);
        LibraryRegistry.Lease prepare = LibraryRegistry.borrow(pooled, device.device, 2, true, false);
        CountDownLatch gate = new CountDownLatch(1);
        device.gate = gate;
        device.failingAwait = true;
        AtomicReference<Throwable> giverFailure = new AtomicReference<>();
        Thread giver = new Thread(() -> {
            try {
                LibraryRegistry.giveBack(prepare, device.device, 2, false);
            } catch (TornadoRuntimeException e) {
                giverFailure.set(e);
            }
        });
        giver.start();
        assertTrue(device.blocked.await(10, TimeUnit.SECONDS));
        LibraryRegistry.endGraphRun(1);
        AtomicReference<Throwable> waiterFailure = new AtomicReference<>();
        Thread waiter = new Thread(() -> {
            try {
                LibraryRegistry.borrow(pooled, device.device, 1, true, false);
            } catch (TornadoRuntimeException e) {
                waiterFailure.set(e);
            }
        });
        waiter.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (pool.hostWaits() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
        // the sync that follows the failed wait fails too
        device.failing = true;
        device.gate = null;
        gate.countDown();
        giver.join(TimeUnit.SECONDS.toMillis(10));
        waiter.join(TimeUnit.SECONDS.toMillis(10));
        assertTrue(giverFailure.get() != null);
        assertTrue(waiterFailure.get() != null, "the waiter must not call the library on the context");
        // nothing is left that would block a run
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            device.failing = false;
            LibraryRegistry.beginGraphRun(1);
            LibraryRegistry.endGraphRun(1);
        });
        assertTrue(pooled.destroyed.isEmpty());
        assertFalse(device.gateTimedOut);
    }

    @Test
    public void testClosingAPlanWaitsForItsUnfencedWorkOutsideTheMonitor() throws Exception {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();
        device.failing = true;
        LibraryRegistry.Lease lease = LibraryRegistry.borrow(pooled, device.device, 1, false, false);
        assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.giveBack(lease, device.device, 1, false));
        device.failing = false;
        ContextPool pool = LibraryRegistry.poolOf(pooled, device.device);
        CountDownLatch gate = new CountDownLatch(1);
        device.gate = gate;
        Thread other = new Thread(() -> {
            try {
                // the pool's monitor is free while close waits
                if (device.blocked.await(10, TimeUnit.SECONDS)) {
                    pool.size();
                    gate.countDown();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        other.start();
        long start = System.nanoTime();
        // on this thread: only the thread whose stream it is waits for the work
        LibraryRegistry.destroyContexts(1);
        other.join();
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5), "close held the monitor while it waited");
        assertEquals(List.of(lease.context()), pooled.destroyed);
        assertFalse(device.gateTimedOut);
    }

    /** After every call the pool looks for broken contexts: without one, no lock and no new list. */
    @Test
    public void testLookingForBrokenContextsIsFreeWhileNoneIs() {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();
        call(pooled, device, 1);
        ContextPool pool = LibraryRegistry.poolOf(pooled, device.device);
        synchronized (pool) {
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertSame(List.of(), pool.removeBroken()));
        }
        // and again once a broken context has been destroyed
        LibraryRegistry.Lease failing = LibraryRegistry.borrow(pooled, device.device, 1, false, false);
        LibraryRegistry.giveBack(failing, device.device, 1, false, new TornadoLibraryCallException("status 4"));
        assertEquals(List.of(failing.context()), pooled.destroyed);
        assertSame(List.of(), pool.removeBroken());
    }

    @Test
    public void testShutdownDestroysThePooledContextsOfItsBackend() {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();
        LibraryContext context = call(pooled, device, 1);

        LibraryRegistry.shutdown(TornadoVMBackendType.METAL);
        assertTrue(pooled.destroyed.isEmpty(), "another backend's pools stay");
        LibraryRegistry.shutdown(TornadoVMBackendType.CUDA);
        assertEquals(List.of(context), pooled.destroyed);
        assertEquals(0, LibraryRegistry.poolOf(pooled, device.device).size());
    }

    /**
     * Shutdown hooks run while the application's threads still run their plans: a context a graph
     * plan is bound to stays (its graphs replay against the workspace), even between runs; it goes
     * with its last plan.
     */
    @Test
    public void testShutdownKeepsTheContextsGraphPlansAreBoundTo() {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();
        LibraryRegistry.beginGraphRun(1);
        LibraryRegistry.Lease captured = LibraryRegistry.borrow(pooled, device.device, 1, true, false);
        LibraryRegistry.giveBack(captured, device.device, 1, false);
        LibraryRegistry.endGraphRun(1);
        LibraryContext eager = call(pooled, device, 2);
        assertNotSame(captured.context(), eager);

        LibraryRegistry.shutdown(TornadoVMBackendType.CUDA);
        assertEquals(List.of(eager), pooled.destroyed, "only the context no plan is bound to");
        // plan 1 keeps replaying on its context
        LibraryRegistry.beginGraphRun(1);
        LibraryRegistry.Lease replay = LibraryRegistry.borrow(pooled, device.device, 1, true, false);
        LibraryRegistry.giveBack(replay, device.device, 1, false);
        LibraryRegistry.endGraphRun(1);
        assertSame(captured.context(), replay.context());
        assertEquals(List.of(eager), pooled.destroyed);

        LibraryRegistry.destroyContexts(2);
        LibraryRegistry.destroyContexts(1);
        assertEquals(List.of(eager, captured.context()), pooled.destroyed, "the bound context goes with its last plan");
    }

    /** Shutdown while a graph plan's run is in flight on another thread and while an eager call holds a context. */
    @Test
    public void testShutdownDuringARunAndACallDestroysNeither() throws Exception {
        PooledProvider pooled = new PooledProvider("pooled");
        LibraryRegistry.useProviders(List.of(pooled));
        LibraryRegistry.usePooling(true);
        FakeDevice device = new FakeDevice();
        LibraryRegistry.beginGraphRun(1);
        LibraryRegistry.Lease captured = LibraryRegistry.borrow(pooled, device.device, 1, true, false);
        LibraryRegistry.giveBack(captured, device.device, 1, false);
        LibraryRegistry.endGraphRun(1);
        // a run of plan 1 is in flight and an eager call of plan 2 holds its context
        LibraryRegistry.beginGraphRun(1);
        LibraryRegistry.Lease held = LibraryRegistry.borrow(pooled, device.device, 2, false, false);

        Thread hook = new Thread(() -> LibraryRegistry.shutdown(TornadoVMBackendType.CUDA));
        hook.start();
        hook.join(TimeUnit.SECONDS.toMillis(10));
        assertFalse(hook.isAlive(), "shutdown never waits for a run or a call");
        assertTrue(pooled.destroyed.isEmpty(), "neither the running plan's context nor the held one");

        LibraryRegistry.giveBack(held, device.device, 2, false);
        FakeFence callFence = device.fences.getLast();
        LibraryRegistry.endGraphRun(1);
        ContextPool pool = LibraryRegistry.poolOf(pooled, device.device);
        assertEquals(2, pool.size());
        // the call's fence is awaited before its context is destroyed
        LibraryRegistry.shutdown(TornadoVMBackendType.CUDA);
        assertEquals(List.of(held.context()), pooled.destroyed);
        assertTrue(callFence.complete && callFence.released, "its fence was awaited, then released");
        assertEquals(1, pool.size());
    }

    @Test
    public void testProvidersAreAskedOncePerFunctionAndDevice() {
        Provider reads = new Provider("reads", true, Set.of("read", "write"));
        LibraryRegistry.useProviders(List.of(reads));

        for (int i = 0; i < 3; i++) {
            assertSame(reads, LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
            assertTrue(LibraryRegistry.isSupported(LIBRARY, "read", DEVICE));
        }
        assertEquals(1, reads.canHandleCalls.get());
        assertEquals(1, reads.supportsCalls.get());

        LibraryRegistry.findProvider(LIBRARY, "write", DEVICE);
        assertEquals(2, reads.canHandleCalls.get(), "another function is another question");
        LibraryRegistry.findProvider(LIBRARY, "read", OTHER_DEVICE);
        assertEquals(3, reads.canHandleCalls.get(), "so is another device");
        LibraryRegistry.findProvider(LIBRARY, DEVICE);
        LibraryRegistry.findProvider(LIBRARY, DEVICE);
        assertEquals(4, reads.canHandleCalls.get(), "and no function at all");
    }

    @Test
    public void testHavingNoProviderIsRememberedToo() {
        Provider declines = new Provider("declines", false, null);
        LibraryRegistry.useProviders(List.of(declines));

        String first = assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.findProvider(LIBRARY, "read", DEVICE)).getMessage();
        assertEquals(first, assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.findProvider(LIBRARY, "read", DEVICE)).getMessage());
        assertFalse(LibraryRegistry.isSupported(LIBRARY, "read", DEVICE));
        assertEquals(1, declines.canHandleCalls.get());
    }

    @Test
    public void testAProviderThatThrowsIsAskedAgain() {
        Provider reads = new Provider("reads", true, null);
        reads.whileAsked = () -> {
            throw new IllegalStateException("not yet");
        };
        LibraryRegistry.useProviders(List.of(reads));
        assertThrows(IllegalStateException.class, () -> LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
        reads.whileAsked = () -> {
        };
        assertSame(reads, LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
    }

    /** A dynamic option (e.g. {@code tornado.lib.tier}) changes which provider answers. */
    @Test
    public void testTheSelectionFollowsTheSelectionState() {
        Provider vendor = new Provider("vendor", true, null);
        Provider portable = new Provider("portable", true, null);
        LibraryRegistry.useProviders(List.of(vendor, portable));

        vendor.state = true;
        assertSame(vendor, LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
        vendor.state = false;
        assertSame(portable, LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
        vendor.state = true;
        assertSame(vendor, LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
        assertEquals(2, vendor.canHandleCalls.get(), "each state is asked about once");
    }

    @Test
    public void testAnAnswerGivenWhileTheStateChangedIsNotRemembered() {
        Provider vendor = new Provider("vendor", true, null);
        vendor.state = true;
        vendor.whileAsked = () -> vendor.state = false;
        LibraryRegistry.useProviders(List.of(vendor));

        assertFalse(LibraryRegistry.isSupported(LIBRARY, "read", DEVICE));
        vendor.whileAsked = () -> {
        };
        vendor.state = true;
        assertTrue(LibraryRegistry.isSupported(LIBRARY, "read", DEVICE));
    }

    /** As the portable cuDF provider does: {@code canHandle} asks the registry about the same library. */
    @Test
    public void testCanHandleMayAskTheRegistry() {
        Provider nativeTier = new Provider("native", false, null);
        Provider portableTier = new Provider("portable", true, null);
        portableTier.whileAsked = () -> assertFalse(LibraryRegistry.isSupported("other/library", DEVICE));
        LibraryRegistry.useProviders(List.of(nativeTier, portableTier));
        assertSame(portableTier, LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
    }
}
