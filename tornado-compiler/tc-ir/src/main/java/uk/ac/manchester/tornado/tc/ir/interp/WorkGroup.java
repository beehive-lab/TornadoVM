/*
 * Copyright (c) 2027, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.tc.ir.interp;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/**
 * The threads of one work-group, of which one runs at a time. Thread 0 runs until it reaches a barrier or
 * returns, then thread 1, and so on. When all threads wait at a barrier, thread 0 continues. This is one of
 * the orders that a device may choose, it is the same in every run, and it makes each atomic operation
 * atomic. A kernel whose threads only communicate across barriers gives the same result in every order.
 *
 * <p>The class does not depend on what the threads execute, so that the interpreter and a Java kernel on
 * the JVM can run with the same order.</p>
 */
public final class WorkGroup {

    /** What one thread does. */
    @FunctionalInterface
    public interface Body {
        void run(int thread) throws Exception;
    }

    /** Some threads wait at a barrier that the others never reach. */
    public static final class DivergentBarrierException extends RuntimeException {
        DivergentBarrierException(int waiting, int size) {
            super("divergent barrier: reached by " + waiting + " of " + size + " threads", null, false, false);
        }
    }

    /** Ends a thread that waits at a barrier when the group gives up. */
    private static final class AbortedException extends RuntimeException {
        AbortedException() {
            super(null, null, false, false);
        }
    }

    private enum State { READY, WAITING, DONE }

    private final int size;
    private final State[] states;
    private final Semaphore[] turns;
    private final Semaphore scheduler = new Semaphore(0);
    private final Map<Object, Object> shared = new HashMap<>();
    private volatile boolean aborted;
    private volatile Throwable failure;
    private int running;

    public WorkGroup(int size) {
        this.size = size;
        this.states = new State[size];
        this.turns = new Semaphore[size];
        for (int t = 0; t < size; t++) {
            states[t] = State.READY;
            turns[t] = new Semaphore(0);
        }
    }

    /**
     * Runs {@code body} once per thread, and returns when all threads have returned. Throws what the first
     * failing thread threw, or a {@link DivergentBarrierException}. A group runs once.
     */
    public void run(Body body) throws Exception {
        for (int t = 0; t < size; t++) {
            int thread = t;
            Thread.ofVirtual().start(() -> {
                turns[thread].acquireUninterruptibly();
                try {
                    if (!aborted) {
                        body.run(thread);
                    }
                } catch (Throwable e) {
                    if (!aborted) { // else the thread was told to end
                        failure = e;
                    }
                }
                states[thread] = State.DONE;
                scheduler.release();
            });
        }
        int waiting;
        do {
            waiting = 0;
            for (int t = 0; t < size; t++) {
                if (states[t] != State.DONE) {
                    resume(t);
                    if (failure != null) {
                        abort();
                        throwFailure();
                    }
                    if (states[t] == State.WAITING) {
                        waiting++;
                    }
                }
            }
            if (waiting != 0 && waiting != size) {
                abort();
                throw new DivergentBarrierException(waiting, size);
            }
        } while (waiting != 0);
    }

    /** Waits until all threads of the group have called this method. Called by a thread of the group. */
    public void barrier() {
        int thread = running;
        states[thread] = State.WAITING;
        scheduler.release();
        turns[thread].acquireUninterruptibly();
        if (aborted) {
            throw new AbortedException();
        }
    }

    /** The object that the threads of the group share under {@code key}; the first one that asks makes it. */
    @SuppressWarnings("unchecked")
    public <T> T shared(Object key, Supplier<T> make) {
        return (T) shared.computeIfAbsent(key, k -> make.get());
    }

    private void resume(int thread) {
        running = thread;
        turns[thread].release();
        scheduler.acquireUninterruptibly();
    }

    private void abort() {
        aborted = true;
        for (int t = 0; t < size; t++) {
            if (states[t] != State.DONE) {
                resume(t);
            }
        }
    }

    private void throwFailure() throws Exception {
        if (failure instanceof Error e) {
            throw e;
        }
        throw (Exception) failure;
    }
}
