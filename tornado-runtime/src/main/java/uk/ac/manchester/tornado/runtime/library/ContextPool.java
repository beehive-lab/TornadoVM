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

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;

/**
 * The library contexts of one {@link TornadoLibraryProvider#poolable poolable} provider on one
 * device, shared by the execution plans that call the library there.
 *
 * <p>
 * A context is used by one plan at a time on the host (a {@code prepare} or {@code dispatch}
 * holds it) and on the device (a fence marks its last device use). A plan that runs eagerly
 * borrows a context for each call: one that is not held, whose last device use has completed or
 * was on the borrower's own queue, preferably the one this plan or this thread used last; when
 * none qualifies the pool creates another context. It never waits. So the pool settles at the
 * number of calls that are truly in flight at once, host and device.
 * </p>
 *
 * <p>
 * A plan replayed as a CUDA graph keeps the context it captured with (its graph points at the
 * context's workspace): it is <em>bound</em> to that context, which eager borrowers then leave
 * alone. Each run of such a plan holds it from the run's start until its work is enqueued, and
 * its device work starts after the context's last device use (a device-side wait, the host does
 * not block). Bound contexts belong to the thread that captured with them: the plans a thread
 * captures share its context, a plan captured on another live thread gets another context, and a
 * context whose thread has ended goes to the next thread that captures. Plans that threads run at
 * the same time therefore hold different contexts, and never wait for each other, as long as a
 * plan runs on the thread that captured it or on threads that do not run at the same time as that
 * one. Otherwise the later run waits for the earlier run's enqueue (counted as a host wait) and
 * its device work follows the earlier run's: correct, but serialised.
 * </p>
 *
 * <p>
 * A context on which a library call failed is broken. No plan borrows or binds it again, and a
 * plan bound to it fails at its next library call, until that plan is closed. Replays of the
 * graphs already captured keep running: they make no library call and use the context's workspace,
 * not the state of its handle. So the pool destroys neither the handle nor the workspace while a
 * plan is bound to the context.
 * </p>
 *
 * <p>
 * The same holds when the backend shuts down ({@link #drainIdle}): shutdown hooks run while the
 * application's threads may still run their plans, so only contexts no plan is bound to, no call
 * holds and no unfenced work may use are destroyed then; the others are released with the process.
 * </p>
 *
 * <p>
 * Guarded by the pool's monitor. Native calls made under it are short (fence queries and
 * device-side waits, stream detach); contexts are created and destroyed, and the host waits for
 * the device, outside it.
 * </p>
 */
final class ContextPool {

    static final long NONE = Long.MIN_VALUE;

    /** One pooled context and who uses it. */
    static final class Entry {
        final LibraryContext context;
        /** A prepare or dispatch uses the handle on the host. */
        boolean held;
        /** Plans replayed as CUDA graphs that captured with this context. */
        int binders;
        /** The bound plan whose run holds the context, or {@link #NONE}. */
        long runPlan = NONE;
        /** The last device use; {@code null} once complete or when there was none. */
        Object fence;
        long fencePlan = NONE;
        long fenceThread = NONE;
        /** The plan whose stream the handle is bound to. */
        long streamPlan = NONE;
        long lastPlan = NONE;
        long lastThread = NONE;
        /** The thread whose captures bind this context while it has binders; null or cleared: none. */
        WeakReference<Thread> affinity;
        /** See {@link ContextPool#markBroken}. */
        boolean broken;
        /** The holder waits, outside the monitor, for its call to finish: no run may start. */
        boolean finishing;
        /** The plan whose last call's device work is not known to have finished, or {@link #NONE}. */
        long unsyncedPlan = NONE;
        /** The thread on whose stream that work runs; {@link #NONE} when nothing can wait for it any more. */
        long unsyncedThread = NONE;

        Entry(LibraryContext context) {
            this.context = context;
        }
    }

    private final TornadoLibraryProvider provider;
    private final TornadoXPUDevice device;
    private final List<Entry> entries = new ArrayList<>();
    /** Plans that borrowed from the pool and are not closed yet. */
    private final Set<Long> users = new HashSet<>();
    /** Plan replayed as a CUDA graph to the context it is bound to. */
    private final Map<Long, Entry> bindings = new HashMap<>();
    /** Contexts being created outside the monitor. */
    private int creating;
    /** Broken contexts in the pool: written under the monitor, read without it. */
    private volatile int brokenEntries;
    private long hostWaits;
    private long deviceWaits;

    ContextPool(TornadoLibraryProvider provider, TornadoXPUDevice device) {
        this.provider = provider;
        this.device = device;
    }

    TornadoLibraryProvider provider() {
        return provider;
    }

    TornadoXPUDevice device() {
        return device;
    }

    /**
     * Borrows a context for one prepare or dispatch of {@code planId}; give it back with
     * {@link #giveBack}. Null when the pool has to grow: the caller creates a context and adds it
     * with {@link #addBorrowed}.
     *
     * @param graph
     *     the plan is replayed as a CUDA graph: it is bound to the context
     * @param inRun
     *     the plan is between {@link #beginRun} and {@link #endRun}
     * @param capturing
     *     a CUDA-graph capture is open on the plan's stream: no device-side wait may be enqueued
     * @throws TornadoRuntimeException
     *     the context the plan is bound to is broken: its graphs point at that context, so it
     *     cannot move to another one
     */
    synchronized Entry borrow(long planId, boolean graph, boolean inRun, boolean capturing) {
        final long thread = Thread.currentThread().threadId();
        users.add(planId);
        if (graph) {
            Entry bound = bindings.get(planId);
            if (bound != null) {
                // only another bound plan's prepare or capture can hold it: short, and rare
                while (bound.held) {
                    hostWaits++;
                    waitUninterruptibly();
                }
                // after the wait: the call that held it may have failed
                if (bound.broken) {
                    throw new TornadoRuntimeException("[ERROR] The " + provider.libraryName() + " context this execution plan captured with failed in an earlier call. " //
                            + "Close the execution plan and create a new one.");
                }
                if (bound.runPlan != planId && !capturing && !isReady(bound, planId, thread, true)) {
                    // outside its run (a warm-up's prepare): order after the last use on the device
                    device.waitFence(planId, bound.fence);
                    deviceWaits++;
                }
                return claim(bound, planId, thread);
            }
        }
        Entry best = null;
        int bestScore = -1;
        for (Entry entry : entries) {
            if (entry.held || entry.broken) {
                continue;
            }
            if (graph ? (entry.runPlan != NONE && entry.runPlan != planId) || !mayBind(entry) : (entry.binders > 0 || entry.runPlan != NONE)) {
                continue;
            }
            // no fence query inside a capture: an unready fence of another queue counts as pending
            boolean ready = isReady(entry, planId, thread, !capturing);
            if (!ready && (!graph || capturing)) {
                // an eager call never waits for another plan's device work; a capture cannot
                continue;
            }
            int score = graph //
                    ? (entry.binders > 0 ? 4 : 0) + (ready ? 1 : 0) // this thread's context first
                    : (entry.lastThread == thread ? 4 : 0) + (entry.lastPlan == planId ? 2 : 0) + (ready ? 1 : 0);
            if (score > bestScore) {
                best = entry;
                bestScore = score;
            }
        }
        if (best == null) {
            creating++;
            return null;
        }
        if (graph) {
            if (!isReady(best, planId, thread, true)) {
                // its last device use belongs to another queue: order after it on the device
                // (never inside a capture: not-ready entries were skipped there)
                device.waitFence(planId, best.fence);
                deviceWaits++;
            }
            bind(best, planId, inRun);
        }
        return claim(best, planId, thread);
    }

    /** Adds a context the caller created after {@link #borrow} returned null, borrowed by {@code planId}. */
    synchronized Entry addBorrowed(LibraryContext context, long planId, boolean graph, boolean inRun) {
        creating--;
        Entry entry = new Entry(context);
        entries.add(entry);
        if (graph) {
            bind(entry, planId, inRun);
        }
        return claim(entry, planId, Thread.currentThread().threadId());
    }

    /** The creation of a context failed after {@link #borrow} returned null. */
    synchronized void creationFailed() {
        creating--;
    }

    /**
     * Gives back a context borrowed by {@code planId}. {@code fence} marks the device work of the
     * call; null when the call ran inside a run of a bound plan ({@link #endRun} records it) or
     * inside a capture.
     *
     * <p>
     * When another plan's run holds the context (a bound plan's prepare outside its own run), that
     * run's fence does not cover the call: the call is waited for on the host, outside the monitor,
     * and the context stays held, with no new run starting on it, until it has finished.
     * </p>
     */
    void giveBack(Entry entry, long planId, Object fence) {
        synchronized (this) {
            if (fence == null || !inForeignRun(entry, planId)) {
                try {
                    if (fence != null) {
                        setFence(entry, fence, planId, Thread.currentThread().threadId());
                    }
                } finally {
                    release(entry);
                }
                return;
            }
            entry.finishing = true;
        }
        try {
            try {
                awaitOwnFence(entry, fence, planId);
            } finally {
                device.releaseFence(fence);
            }
        } finally {
            release(entry);
        }
    }

    private synchronized void release(Entry entry) {
        entry.held = false;
        entry.finishing = false;
        notifyAll();
    }

    /**
     * Waits on the host for {@code fence}, the last call of {@code planId}; when that fails, for the
     * plan's stream, and when that fails too the context's device work is unknown.
     */
    private void awaitOwnFence(Entry entry, Object fence, long planId) {
        try {
            device.awaitFence(fence);
        } catch (RuntimeException | Error failure) {
            try {
                device.sync(planId);
            } catch (RuntimeException | Error syncFailure) {
                markUnsynced(entry, planId);
                failure.addSuppressed(syncFailure);
            }
            throw failure;
        }
    }

    /** Whether another plan's run holds {@code entry}, which {@code planId} borrowed. */
    private static boolean inForeignRun(Entry entry, long planId) {
        return entry.runPlan != NONE && entry.runPlan != planId;
    }

    /**
     * A call on {@code entry} failed with a library or device status error
     * ({@link uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryCallException}), or its
     * device work is unknown ({@link #markUnsynced}): nothing may borrow or bind it from now on, and any new library call of a plan bound to it fails until that plan is closed.
     * Replays of the graphs already captured keep running (they use the workspace, not the handle),
     * so the handle and the workspace are destroyed only once no plan is bound to the context
     * ({@link #removeBroken}).
     */
    synchronized void markBroken(Entry entry) {
        if (!entry.broken) {
            entry.broken = true;
            brokenEntries++;
        }
    }

    /**
     * {@link #markBroken} when, besides, the device work of {@code planId}'s last call on this
     * thread's stream is not known to have finished and no fence marks it: recording a fence, or
     * waiting for it, failed and so did waiting for the plan's stream. The context, whose workspace
     * that work may still write, is destroyed only if waiting for that stream succeeds when
     * {@code planId} is closed on this same thread.
     *
     * <p>
     * Otherwise (closed on another thread, the wait fails again, or two streams have such work) the
     * pool never destroys it: the handle and its workspace stay allocated until the process exits.
     * Only this double failure keeps a context that long, at most one context each time it happens.
     * </p>
     */
    synchronized void markUnsynced(Entry entry, long planId) {
        final long thread = Thread.currentThread().threadId();
        markBroken(entry);
        if (entry.unsyncedPlan == NONE) {
            entry.unsyncedPlan = planId;
            entry.unsyncedThread = thread;
        } else if (entry.unsyncedPlan != planId || entry.unsyncedThread != thread) {
            entry.unsyncedThread = NONE;
        }
    }

    /**
     * Removes the broken contexts nothing uses any more and returns them for the caller to destroy.
     * Called after every call: while no context is broken it neither locks nor allocates.
     */
    List<Entry> removeBroken() {
        if (brokenEntries == 0) {
            return List.of();
        }
        synchronized (this) {
            List<Entry> removed = new ArrayList<>();
            entries.removeIf(entry -> {
                if (!entry.broken || entry.held || entry.binders > 0 || entry.runPlan != NONE || entry.unsyncedPlan != NONE) {
                    return false;
                }
                removed.add(entry);
                return true;
            });
            brokenEntries -= removed.size();
            return removed;
        }
    }

    /**
     * The last chance to wait for the unfenced work of a closing plan, whose streams are destroyed
     * next. Only the thread whose stream it is can wait for it. Called outside the monitor, which it
     * does not hold while it waits.
     */
    private void settle(long closingPlan) {
        if (brokenEntries == 0) {
            return;
        }
        final long thread = Thread.currentThread().threadId();
        final List<Entry> unsynced;
        synchronized (this) {
            unsynced = entries.stream().filter(entry -> entry.unsyncedPlan == closingPlan && entry.unsyncedThread == thread).toList();
        }
        for (Entry entry : unsynced) {
            try {
                device.sync(closingPlan);
            } catch (RuntimeException | Error stillFailing) {
                // kept: the work may still be running
                continue;
            }
            synchronized (this) {
                // a run on another thread may have added unfinished work meanwhile (markUnsynced)
                if (entry.unsyncedPlan == closingPlan && entry.unsyncedThread == thread) {
                    entry.unsyncedPlan = NONE;
                }
            }
        }
    }

    /** Whether giving {@code entry} back after a call of {@code planId} needs a fence of the call. */
    synchronized boolean needsFence(Entry entry, long planId, boolean capturing) {
        return !capturing && entry.runPlan != planId;
    }

    /**
     * Starts a run of a plan replayed as a CUDA graph: takes the context it is bound to (waiting,
     * on the host, only while another bound plan's run holds it, or while the context's holder
     * waits for its own call) and orders the run's device work after the context's last device use.
     *
     * <p>
     * A broken context is taken like any other: the run replays graphs already captured, which
     * needs no library call. A library call that the run does make fails in {@link #borrow}.
     * </p>
     */
    synchronized void beginRun(long planId) {
        Entry entry = bindings.get(planId);
        if (entry == null) {
            return;
        }
        while (inForeignRun(entry, planId) || entry.finishing) {
            hostWaits++;
            waitUninterruptibly();
        }
        entry.runPlan = planId;
        if (!isReady(entry, planId, Thread.currentThread().threadId(), true)) {
            device.waitFence(planId, entry.fence);
            deviceWaits++;
        }
    }

    /** The context a run of {@code planId} holds, or null. */
    synchronized Entry runEntry(long planId) {
        Entry entry = bindings.get(planId);
        return entry != null && entry.runPlan == planId ? entry : null;
    }

    /** Ends the run of {@code planId} with the fence of its device work. */
    synchronized void endRun(Entry entry, long planId, Object fence) {
        if (entry.runPlan != planId) {
            if (fence != null) {
                device.releaseFence(fence);
            }
            return;
        }
        if (fence != null) {
            setFence(entry, fence, planId, Thread.currentThread().threadId());
        }
        // without a fence (recording failed) the previous one stays: the device is most likely gone
        entry.runPlan = NONE;
        notifyAll();
    }

    /**
     * Forgets a closed plan: drops its binding and detaches the handles bound to its streams, which
     * are destroyed next. When no plan uses the pool any more, empties it and returns its entries
     * for the caller to destroy; otherwise returns an empty list.
     */
    List<Entry> close(long planId) {
        // while the plan's streams still exist, and outside the monitor: it waits for the device
        settle(planId);
        return forget(planId);
    }

    private synchronized List<Entry> forget(long planId) {
        users.remove(planId);
        Entry bound = bindings.remove(planId);
        if (bound != null) {
            unbind(bound);
            if (bound.runPlan == planId) {
                bound.runPlan = NONE;
                notifyAll();
            }
        }
        // broken contexts go now, not with the pool: no detach for them
        List<Entry> removed = new ArrayList<>(removeBroken());
        for (Entry entry : entries) {
            if (entry.unsyncedPlan == planId) {
                // the stream goes away with the plan: a later wait on it would succeed vacuously
                entry.unsyncedThread = NONE;
            }
            if (!entry.held && entry.streamPlan == planId) {
                provider.unbindStream(entry.context);
                entry.streamPlan = NONE;
            }
        }
        if (users.isEmpty() && creating == 0) {
            removed.addAll(drain());
        }
        return removed;
    }

    /**
     * Empties the pool of every context no call holds and no unfenced work may use, and returns them
     * for the caller to destroy. Bindings do not keep a context here: this is for a pool that no
     * open plan uses.
     */
    synchronized List<Entry> drain() {
        List<Entry> drained = new ArrayList<>();
        entries.removeIf(entry -> {
            if (entry.held || entry.unsyncedPlan != NONE) {
                return false;
            }
            drained.add(entry);
            return true;
        });
        bindings.values().removeIf(drained::contains);
        brokenEntries -= (int) drained.stream().filter(entry -> entry.broken).count();
        return drained;
    }

    /**
     * The backend shuts down: removes and returns, for the caller to destroy, the contexts that no
     * call holds, no plan is bound to and no unfenced work may use. The caller waits for each one's
     * fence before destroying it; nothing can borrow it any more. The application's threads may
     * still run their plans (shutdown hooks run alongside them): a bound context stays, since the
     * plan's graphs replay against its workspace, and so does a held one. What stays is released
     * with the process, or destroyed when its last plan is closed; so is a context a borrower is
     * creating at that moment. Waiting for a fence has no timeout: a device that never completes
     * it delays the exit, as closing the last plan of a pool does.
     */
    synchronized List<Entry> drainIdle() {
        List<Entry> drained = new ArrayList<>();
        entries.removeIf(entry -> {
            if (entry.held || entry.finishing || entry.binders > 0 || entry.runPlan != NONE || entry.unsyncedPlan != NONE) {
                return false;
            }
            drained.add(entry);
            return true;
        });
        brokenEntries -= (int) drained.stream().filter(entry -> entry.broken).count();
        return drained;
    }

    synchronized int size() {
        return entries.size();
    }

    synchronized long hostWaits() {
        return hostWaits;
    }

    synchronized long deviceWaits() {
        return deviceWaits;
    }

    synchronized int users() {
        return users.size();
    }

    private Entry claim(Entry entry, long planId, long thread) {
        entry.held = true;
        entry.streamPlan = planId;
        entry.lastPlan = planId;
        entry.lastThread = thread;
        return entry;
    }

    private void bind(Entry entry, long planId, boolean inRun) {
        bindings.put(planId, entry);
        entry.binders++;
        Thread owner = entry.affinity == null ? null : entry.affinity.get();
        if (owner != Thread.currentThread()) {
            entry.affinity = new WeakReference<>(Thread.currentThread());
        }
        if (inRun) {
            entry.runPlan = planId;
        }
    }

    private static void unbind(Entry entry) {
        if (--entry.binders == 0) {
            entry.affinity = null;
        }
    }

    /** Whether a capture on the calling thread may bind {@code entry}: it is this thread's, or no live thread's. */
    private static boolean mayBind(Entry entry) {
        if (entry.binders == 0 || entry.affinity == null) {
            return true;
        }
        Thread owner = entry.affinity.get();
        return owner == null || owner == Thread.currentThread() || !owner.isAlive();
    }

    /**
     * Whether the context's last device use is complete or ran on the borrower's own queue (in
     * order with what it enqueues next). A completed fence is released. Without {@code mayQuery}
     * (inside a stream capture) the fence is not asked and counts as pending.
     */
    private boolean isReady(Entry entry, long planId, long thread, boolean mayQuery) {
        if (entry.fence == null || (entry.fencePlan == planId && entry.fenceThread == thread)) {
            return true;
        }
        if (mayQuery && device.isFenceComplete(entry.fence)) {
            device.releaseFence(entry.fence);
            entry.fence = null;
            entry.fencePlan = NONE;
            entry.fenceThread = NONE;
            return true;
        }
        return false;
    }

    private void setFence(Entry entry, Object fence, long planId, long thread) {
        if (entry.fence != null) {
            device.releaseFence(entry.fence);
        }
        entry.fence = fence;
        entry.fencePlan = fence == null ? NONE : planId;
        entry.fenceThread = fence == null ? NONE : thread;
    }

    private void waitUninterruptibly() {
        boolean interrupted = false;
        while (true) {
            try {
                wait();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
