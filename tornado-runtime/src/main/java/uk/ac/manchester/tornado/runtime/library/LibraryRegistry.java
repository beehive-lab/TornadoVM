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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.options.LibraryFlags;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryCallException;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;

/**
 * Discovers {@link TornadoLibraryProvider} implementations via
 * {@link ServiceLoader} and keeps their native {@link LibraryContext}s. Library binding modules
 * register themselves with {@code provides TornadoLibraryProvider with ...} in their module
 * descriptor; the core runtime needs no per-library changes.
 *
 * <p>
 * The contexts of a {@link TornadoLibraryProvider#poolable poolable} provider (a cuBLAS or cuDNN
 * handle with its workspace: tens of MB of device memory each) are shared between execution plans
 * through one {@link ContextPool} per (provider, device): a plan borrows a context for each call
 * ({@link #borrow}, {@link #giveBack}), and the pool grows only while every context is in use.
 * Other providers keep one context per (provider, device, plan), as do all providers with
 * {@code -Dtornado.lib.context.pool=false}.
 * </p>
 *
 * <p>
 * Which provider serves a library (function) on a device is asked once and remembered, per
 * {@link TornadoLibraryProvider#selectionState selection state} of the library's providers.
 * </p>
 */
public final class LibraryRegistry {

    private static volatile List<TornadoLibraryProvider> providers;

    /** One context per provider: a library may have several providers on one device, one per set of functions. */
    private record ContextKey(TornadoLibraryProvider provider, TornadoXPUDevice device, long executionPlanId) {
    }

    /** Contexts of one plan: providers that are not poolable, or every provider when pooling is off. */
    private static final Map<ContextKey, LibraryContext> CONTEXTS = new ConcurrentHashMap<>();

    private record PoolKey(TornadoLibraryProvider provider, TornadoXPUDevice device) {
    }

    /** The pools, in creation order: runs take their contexts in this order, so they never deadlock. */
    private static final Map<PoolKey, ContextPool> POOLS = new LinkedHashMap<>();

    /** A snapshot of {@link #POOLS}' values, read without the lock. */
    private static volatile ContextPool[] poolArray = new ContextPool[0];

    /** Plans replayed as CUDA graphs whose run is between {@link #beginGraphRun} and {@link #endGraphRun}. */
    private static final Set<Long> RUNNING_GRAPH_PLANS = ConcurrentHashMap.newKeySet();

    /** Tests only: overrides {@code tornado.lib.context.pool}; null reads the option. */
    private static volatile Boolean poolingOverride;

    /**
     * A context borrowed for one prepare or dispatch. {@link #pooled()} contexts are bound to the
     * borrower's stream by the caller ({@link TornadoLibraryProvider#bindStream}).
     */
    public static final class Lease {
        private final LibraryContext context;
        private final ContextPool pool;
        private final ContextPool.Entry entry;

        private Lease(LibraryContext context, ContextPool pool, ContextPool.Entry entry) {
            this.context = context;
            this.pool = pool;
            this.entry = entry;
        }

        public LibraryContext context() {
            return context;
        }

        /** Whether the context comes from a pool shared with other plans. */
        public boolean pooled() {
            return pool != null;
        }
    }

    private record SelectionKey(String libraryName, String functionName, TornadoXPUDevice device, List<Object> state) {
    }

    /** The answer for one {@link SelectionKey}; a null provider is remembered too, with why there is none. */
    private record Selection(TornadoLibraryProvider provider, boolean libraryFound, boolean deviceHandled) {
    }

    private static final Map<SelectionKey, Selection> SELECTIONS = new ConcurrentHashMap<>();

    private LibraryRegistry() {
    }

    /**
     * Tests only: replaces the discovered providers (null discovers them again), drops every context
     * and forgets every provider selection.
     */
    static synchronized void useProviders(List<TornadoLibraryProvider> testProviders) {
        CONTEXTS.clear();
        synchronized (POOLS) {
            POOLS.clear();
            poolArray = new ContextPool[0];
        }
        RUNNING_GRAPH_PLANS.clear();
        SELECTIONS.clear();
        providers = testProviders == null ? null : List.copyOf(testProviders);
    }

    /** Tests only: turns pooling on or off (null: as {@code tornado.lib.context.pool} says). */
    static void usePooling(Boolean pooling) {
        poolingOverride = pooling;
    }

    private static boolean pools(TornadoLibraryProvider provider) {
        Boolean override = poolingOverride;
        return provider.poolable() && (override != null ? override : LibraryFlags.CONTEXT_POOL.get());
    }

    private static List<TornadoLibraryProvider> getProviders() {
        if (providers == null) {
            synchronized (LibraryRegistry.class) {
                if (providers == null) {
                    List<TornadoLibraryProvider> discovered = new ArrayList<>();
                    for (var provider : ServiceLoader.load(TornadoLibraryProvider.class, LibraryRegistry.class.getClassLoader())) {
                        discovered.add(provider);
                    }
                    providers = discovered;
                }
            }
        }
        return providers;
    }

    public static TornadoLibraryProvider findProvider(String libraryName, TornadoXPUDevice device) {
        return findProvider(libraryName, null, device);
    }

    /**
     * The provider that runs {@code functionName} of {@code libraryName} on {@code device}: the first,
     * in discovery order, that can handle the device and {@link TornadoLibraryProvider#supports
     * supports} the function. With a null {@code functionName}, the first that can handle the device.
     *
     * <p>When none qualifies, the error says which question failed: no provider of the library can
     * run on the device at all ("is not supported on device"), or some can but none of them serves
     * this function ("has no provider for ... on device").
     */
    public static TornadoLibraryProvider findProvider(String libraryName, String functionName, TornadoXPUDevice device) {
        var selection = select(libraryName, functionName, device);
        if (selection.provider() != null) {
            return selection.provider();
        }
        if (selection.deviceHandled()) {
            throw new TornadoRuntimeException("[ERROR] Library `" + libraryName + "` has no provider for " + functionName + " on device: " + device
                    + ". Select a compatible backend/device for this library task.");
        }
        if (selection.libraryFound()) {
            throw new TornadoRuntimeException("[ERROR] Library `" + libraryName + "` is not supported on device: " + device + ". Select a compatible backend/device for this library task.");
        }
        throw new TornadoRuntimeException(
                "[ERROR] No provider found for library `" + libraryName + "`. Ensure the corresponding TornadoVM library module (e.g., tornado-cublas) is on the module path.");
    }

    /**
     * The remembered {@link #scan} of the providers. Not {@code computeIfAbsent}: a provider's
     * {@code canHandle} may itself ask the registry.
     */
    private static Selection select(String libraryName, String functionName, TornadoXPUDevice device) {
        var key = new SelectionKey(libraryName, functionName, device, selectionState(libraryName));
        var selection = SELECTIONS.get(key);
        if (selection == null) {
            selection = scan(libraryName, functionName, device);
            // Not remembered if the state changed while the providers were being asked
            if (key.state().equals(selectionState(libraryName))) {
                SELECTIONS.put(key, selection);
            }
        }
        return selection;
    }

    private static List<Object> selectionState(String libraryName) {
        List<Object> states = List.of();
        for (var provider : getProviders()) {
            if (provider.libraryName().equals(libraryName)) {
                Object state = provider.selectionState();
                if (state != null) {
                    if (states.isEmpty()) {
                        states = new ArrayList<>(2);
                    }
                    states.add(state);
                }
            }
        }
        return states;
    }

    private static Selection scan(String libraryName, String functionName, TornadoXPUDevice device) {
        boolean libraryFound = false;
        boolean deviceHandled = false;
        for (var provider : getProviders()) {
            if (provider.libraryName().equals(libraryName)) {
                libraryFound = true;
                if (provider.canHandle(device)) {
                    deviceHandled = true;
                    if (functionName == null || provider.supports(functionName)) {
                        return new Selection(provider, true, true);
                    }
                }
            }
        }
        return new Selection(null, libraryFound, deviceHandled);
    }

    /**
     * Whether a provider of {@code libraryName} can run on {@code device}: the question
     * {@link #findProvider} answers by throwing, asked without the exception, so that a caller can
     * choose between a library task and another implementation before it builds a task graph.
     * Device-neutral: it asks the providers, never the backend.
     *
     * @param libraryName
     *     e.g. {@code "rapids/cudf"}, as {@code LibraryTaskDescriptor#getLibraryName()} returns.
     * @param device
     *     a device from {@code TornadoExecutionPlan.getDevice} or {@code TornadoRuntime}.
     */
    public static boolean isSupported(String libraryName, uk.ac.manchester.tornado.api.common.TornadoDevice device) {
        if (!(device instanceof TornadoXPUDevice xpu)) {
            return false;
        }
        return isSupported(libraryName, null, device);
    }

    /**
     * {@link #isSupported(String, uk.ac.manchester.tornado.api.common.TornadoDevice)} for one function:
     * whether some provider of {@code libraryName} runs {@code functionName} on {@code device}. With a
     * null {@code functionName}, whether some provider can handle the device at all.
     */
    public static boolean isSupported(String libraryName, String functionName, uk.ac.manchester.tornado.api.common.TornadoDevice device) {
        if (!(device instanceof TornadoXPUDevice xpu)) {
            return false;
        }
        return select(libraryName, functionName, xpu).provider() != null;
    }

    /**
     * Returns the context of a library that is the given plan's own, creating it on first use. The
     * device's native context is made current first, so both the creation and the
     * {@code prepare}/{@code dispatch} calls that follow target that device. Contexts that a pool
     * shares between plans are borrowed with {@link #borrow} instead.
     */
    public static LibraryContext getOrCreateContext(TornadoLibraryProvider provider, TornadoXPUDevice device, long executionPlanId) {
        makeCurrent(device);
        return CONTEXTS.computeIfAbsent(new ContextKey(provider, device, executionPlanId), key -> provider.createContext(device, executionPlanId));
    }

    /**
     * Borrows a context of {@code provider} for one {@code prepare} or {@code dispatch} of the plan;
     * give it back with {@link #giveBack} right after the call. A poolable provider's context comes
     * from the (provider, device) pool and is the borrower's alone until given back; others are the
     * plan's own context. Never waits for another plan, except that a plan replayed as a CUDA graph
     * waits for another such plan's prepare or capture on the context both captured with.
     *
     * @param graph
     *     the plan is replayed as a CUDA graph ({@code withCUDAGraph}): it keeps the context
     * @param capturing
     *     a CUDA-graph capture is open on the plan's stream
     */
    public static Lease borrow(TornadoLibraryProvider provider, TornadoXPUDevice device, long executionPlanId, boolean graph, boolean capturing) {
        if (!pools(provider)) {
            return new Lease(getOrCreateContext(provider, device, executionPlanId), null, null);
        }
        makeCurrent(device);
        ContextPool pool = pool(provider, device);
        boolean inRun = RUNNING_GRAPH_PLANS.contains(executionPlanId);
        ContextPool.Entry entry = pool.borrow(executionPlanId, graph, inRun, capturing);
        if (entry == null) {
            LibraryContext created;
            try {
                created = provider.createContext(device, executionPlanId);
            } catch (RuntimeException | Error failure) {
                pool.creationFailed();
                throw failure;
            }
            entry = pool.addBorrowed(created, executionPlanId, graph, inRun);
            if (LibraryFlags.CONTEXT_POOL_LOG.get()) {
                System.err.println(describe(pool, "grew to"));
            }
        }
        return new Lease(entry.context, pool, entry);
    }

    /**
     * Gives back a context from {@link #borrow}, after the call has been enqueued on the plan's
     * stream. A pooled context records a fence of the call, which the next borrower on another
     * stream finds complete or skips (or, for a plan replayed as a CUDA graph, waits for on the
     * device).
     */
    public static void giveBack(Lease lease, TornadoXPUDevice device, long executionPlanId, boolean capturing) {
        giveBack(lease, device, executionPlanId, capturing, null);
    }

    /**
     * {@link #giveBack(Lease, TornadoXPUDevice, long, boolean)} after a call that threw
     * {@code failure} (null: it did not). A pooled context whose call failed in the library or on the
     * device ({@link TornadoLibraryCallException}) is taken out of use (the handle may be left in a
     * state the next call trips over) and destroyed as soon as no plan is bound to it; any other
     * failure leaves it in use. A plan replayed as a CUDA graph that is bound to such a context
     * keeps replaying the graphs it has captured, but any new library call it makes on the context
     * fails until the plan is closed.
     */
    public static void giveBack(Lease lease, TornadoXPUDevice device, long executionPlanId, boolean capturing, Throwable failure) {
        if (lease.pool == null) {
            return;
        }
        if (failure instanceof TornadoLibraryCallException) {
            lease.pool.markBroken(lease.entry);
        }
        Object fence = null;
        try {
            if (lease.pool.needsFence(lease.entry, executionPlanId, capturing)) {
                fence = recordFence(lease.pool, lease.entry, device, executionPlanId);
            }
        } finally {
            try {
                lease.pool.giveBack(lease.entry, executionPlanId, fence);
            } finally {
                destroyBroken(lease.pool, failure);
            }
        }
    }

    /** Destroys the broken contexts nothing uses any more, without hiding the failure that broke one. */
    private static void destroyBroken(ContextPool pool, Throwable failure) {
        try {
            destroy(pool, pool.removeBroken());
        } catch (RuntimeException destroyFailure) {
            if (failure != null) {
                failure.addSuppressed(destroyFailure);
            } else {
                System.err.println("[TornadoVM] destroying a failed " + pool.provider().libraryName() + " context failed: " + destroyFailure.getMessage());
            }
        }
    }

    /**
     * A fence after the plan's work so far. When recording fails, the plan's work is waited for
     * instead; when that fails too, the context is taken out of use (its last device use is unknown).
     */
    private static Object recordFence(ContextPool pool, ContextPool.Entry entry, TornadoXPUDevice device, long executionPlanId) {
        try {
            return device.recordFence(executionPlanId);
        } catch (RuntimeException | Error failure) {
            try {
                device.sync(executionPlanId);
            } catch (RuntimeException | Error syncFailure) {
                pool.markUnsynced(entry, executionPlanId);
                failure.addSuppressed(syncFailure);
            }
            throw failure;
        }
    }

    private static ContextPool pool(TornadoLibraryProvider provider, TornadoXPUDevice device) {
        PoolKey key = new PoolKey(provider, device);
        for (ContextPool pool : poolArray) {
            if (pool.provider() == provider && pool.device() == device) {
                return pool;
            }
        }
        synchronized (POOLS) {
            ContextPool pool = POOLS.get(key);
            if (pool == null) {
                pool = new ContextPool(provider, device);
                POOLS.put(key, pool);
                poolArray = POOLS.values().toArray(new ContextPool[0]);
            }
            return pool;
        }
    }

    /**
     * Starts a run of a plan replayed as a CUDA graph: takes, in pool order, the pooled contexts the
     * plan captured with, and orders the run's device work after their last use. Pair with
     * {@link #endGraphRun} on the same thread, also when the run fails.
     */
    public static void beginGraphRun(long executionPlanId) {
        RUNNING_GRAPH_PLANS.add(executionPlanId);
        try {
            for (ContextPool pool : poolArray) {
                pool.beginRun(executionPlanId);
            }
        } catch (RuntimeException | Error failure) {
            endGraphRun(executionPlanId);
            throw failure;
        }
    }

    /**
     * Ends a run begun with {@link #beginGraphRun}: records a fence after the run's work on the
     * contexts it held and gives them back to the other plans bound to them.
     */
    public static void endGraphRun(long executionPlanId) {
        RuntimeException failure = null;
        try {
            for (ContextPool pool : poolArray) {
                ContextPool.Entry entry = pool.runEntry(executionPlanId);
                if (entry != null) {
                    Object fence = null;
                    try {
                        fence = recordFence(pool, entry, pool.device(), executionPlanId);
                    } catch (RuntimeException e) {
                        failure = addFailure(failure, e);
                    } finally {
                        pool.endRun(entry, executionPlanId, fence);
                    }
                }
            }
        } finally {
            RUNNING_GRAPH_PLANS.remove(executionPlanId);
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static RuntimeException addFailure(RuntimeException first, RuntimeException next) {
        if (first == null) {
            return next;
        }
        first.addSuppressed(next);
        return first;
    }

    /**
     * Destroys the native library contexts of a plan that is being closed, before its streams are
     * destroyed. Pooled contexts stay with the other plans, detached from the plan's streams; a
     * pool that no plan uses any more is emptied and its contexts destroyed.
     */
    public static void destroyContexts(long executionPlanId) {
        // every context and every pool is handled (the pools detach the plan's streams), even when one fails
        RuntimeException failure = null;
        var iterator = CONTEXTS.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (entry.getKey().executionPlanId() == executionPlanId) {
                iterator.remove();
                try {
                    // The provider that created the context
                    makeCurrent(entry.getKey().device());
                    entry.getKey().provider().destroyContext(entry.getValue());
                } catch (RuntimeException e) {
                    failure = addFailure(failure, e);
                }
            }
        }
        RUNNING_GRAPH_PLANS.remove(executionPlanId);
        for (ContextPool pool : poolArray) {
            try {
                makeCurrent(pool.device());
                destroy(pool, pool.close(executionPlanId));
            } catch (RuntimeException e) {
                failure = addFailure(failure, e);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    /**
     * Destroys the pooled contexts on devices of {@code backend} that no call holds and no plan is
     * bound to; the backend's driver calls it when it shuts down, before it releases its devices.
     * The application's threads may still run their plans then (the JVM runs shutdown hooks
     * alongside them), so a context a plan may still use stays and is released with the process.
     */
    public static void shutdown(TornadoVMBackendType backend) {
        for (ContextPool pool : poolArray) {
            try {
                if (pool.device().getTornadoVMBackend() != backend) {
                    continue;
                }
                if (LibraryFlags.CONTEXT_POOL_LOG.get()) {
                    System.err.println(describe(pool, "at shutdown"));
                }
                makeCurrent(pool.device());
                destroy(pool, pool.drainIdle());
            } catch (RuntimeException | Error ignored) {
                // the process is exiting: what is left is released with it
            }
        }
    }

    /** The size of each context pool, as {@code library@device}; for tests and diagnostics. */
    public static Map<String, Integer> contextPoolSizes() {
        Map<String, Integer> sizes = new LinkedHashMap<>();
        for (ContextPool pool : poolArray) {
            sizes.merge(pool.provider().libraryName() + "@" + pool.device().getDeviceName(), pool.size(), Integer::sum);
        }
        return sizes;
    }

    private static String describe(ContextPool pool, String when) {
        return String.format("[TornadoVM] library context pool %s on %s %s %d contexts (%d plans using it, %d host waits, %d device waits)", pool.provider().libraryName(),
                pool.device().getDeviceName(), when, pool.size(), pool.users(), pool.hostWaits(), pool.deviceWaits());
    }

    /** Tests only: the pool of {@code provider} on {@code device}, or null. */
    static ContextPool poolOf(TornadoLibraryProvider provider, TornadoXPUDevice device) {
        synchronized (POOLS) {
            return POOLS.get(new PoolKey(provider, device));
        }
    }

    private static void destroy(ContextPool pool, List<ContextPool.Entry> drained) {
        RuntimeException failure = null;
        for (ContextPool.Entry entry : drained) {
            try {
                if (entry.fence != null) {
                    // a call of a closed plan may still use the workspace on the device
                    try {
                        pool.device().awaitFence(entry.fence);
                    } finally {
                        pool.device().releaseFence(entry.fence);
                        entry.fence = null;
                    }
                }
                pool.provider().destroyContext(entry.context);
            } catch (RuntimeException e) {
                failure = addFailure(failure, e);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static void makeCurrent(TornadoXPUDevice device) {
        if (device instanceof TornadoNativeStreamSupport nativeDevice) {
            nativeDevice.makeNativeContextCurrent();
        }
    }
}
