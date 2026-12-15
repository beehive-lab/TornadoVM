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
package uk.ac.manchester.tornado.runtime.interpreter;

import java.util.Arrays;

import uk.ac.manchester.tornado.api.exceptions.TornadoInternalError;

/**
 * The dependency slots of one interpreter. ADD_DEPENDENCY appends the event of the operation
 * just issued to a slot's wait-list; the next operation that names the slot waits on that list.
 * A wait-list is {@code maxEvents} entries long, and its unused entries hold {@link #NO_EVENT},
 * which the drivers skip.
 */
final class EventLists {

    /**
     * "No event": what an operation that issued nothing returns, and what fills the unused
     * entries of a wait-list.
     */
    static final int NO_EVENT = -1;

    /** The slot argument of an operation that waits on nothing. */
    static final int NO_SLOT = -1;

    private final int maxEvents;

    /**
     * One wait-list per slot. Rows are allocated on first use: {@code maxEvents} defaults to
     * 32768, so an eager matrix costs 131KB per slot even when a graph only fills a handful of
     * entries. A row never written stays {@code null}, which the drivers treat exactly like a
     * list of {@link #NO_EVENT}.
     */
    private final int[][] waitLists;

    /** Where the next event of each slot is written. */
    private final int[] next;

    /**
     * The high-water mark of the writes to each row since it was last cleared: everything past
     * it is still {@link #NO_EVENT}, so only this prefix needs clearing.
     */
    private final int[] writtenPrefix;

    EventLists(int slots, int maxEvents) {
        this.maxEvents = maxEvents;
        this.waitLists = new int[slots][];
        this.next = new int[slots];
        this.writtenPrefix = new int[slots];
    }

    int slots() {
        return waitLists.length;
    }

    /**
     * Empties every wait-list, at the start of each execution. Clearing whole rows is not an
     * option: a row is {@code maxEvents} entries and per-token workloads would spend most of
     * their host time here. {@link #next} cannot bound the clear either, because
     * {@link #rewind} moves it back in the middle of an execution while entries live beyond it.
     */
    void clear() {
        for (int slot = 0; slot < waitLists.length; slot++) {
            final int prefix = writtenPrefix[slot];
            if (prefix > 0) {
                Arrays.fill(waitLists[slot], 0, prefix, NO_EVENT);
                writtenPrefix[slot] = 0;
            }
        }
        Arrays.fill(next, 0);
    }

    /** The wait-list of a slot, or {@code null} (nothing to wait on) for {@link #NO_SLOT} and unused slots. */
    int[] waitList(int slot) {
        return (slot >= 0 && slot < waitLists.length) ? waitLists[slot] : null;
    }

    /** Appends an event to a slot's wait-list. */
    void append(int slot, int event) {
        int[] waitList = waitLists[slot];
        if (waitList == null) {
            waitList = new int[maxEvents];
            Arrays.fill(waitList, NO_EVENT);
            waitLists[slot] = waitList;
        }
        final int index = next[slot];
        TornadoInternalError.guarantee(index < waitList.length, "dependency list %d is full (%d events): raise the limit with -Dtornado.max.events=<n>", slot, waitList.length);
        waitList[index] = event;
        next[slot] = index + 1;
        if (index >= writtenPrefix[slot]) {
            writtenPrefix[slot] = index + 1;
        }
    }

    /**
     * Starts a slot's wait-list over, once the operation that waited on it has been issued. The
     * entries stay until {@link #clear}, and are overwritten by the next appends.
     */
    void rewind(int slot) {
        if (slot != NO_SLOT) {
            next[slot] = 0;
        }
    }
}
