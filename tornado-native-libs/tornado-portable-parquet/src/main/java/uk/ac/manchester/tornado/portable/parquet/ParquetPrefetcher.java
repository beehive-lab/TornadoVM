/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester.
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
package uk.ac.manchester.tornado.portable.parquet;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;

/**
 * Reads announced ahead of time: a framework that knows its next reads (a table scan knows every
 * file and row group of a query once it has planned it) hints them through
 * {@code uk.ac.manchester.tornado.cudf.CudfPrefetch}, and the host stage of each -- footers, column
 * chunks mapped, page headers parsed, every page decompressed into pinned memory -- runs on a
 * background thread while the GPU and the other streams work. The read's library task then finds
 * it done and only uploads and decodes.
 *
 * <p>At most {@link #MAX_READY} prepared or running reads are held (their staging is pinned host
 * memory); further hints wait, oldest first. A read requested before its host stage started is
 * done inline as before. {@code -Dtornado.parquet.prefetch=0} turns prefetching off.
 *
 * <p>A prepared read is used only by the device it was prepared for (its pinned staging and device
 * buffer belong to that device's context) and only when its files are unchanged since the hint
 * (size, modification time and file key); otherwise it is released and the read is done inline.
 * Idle pinned staging and device buffers are pooled up to a bound, freed beyond it, and freed
 * entirely when the GPU reader's contexts are destroyed.
 */
final class ParquetPrefetcher {

    /** Prepared or running reads held at once. */
    static final int MAX_READY = Integer.getInteger("tornado.parquet.prefetch", 4);

    /** Hints not yet consumed or dropped are forgotten past this many (a query that stopped early). */
    private static final int MAX_ENTRIES = 256;

    private static final class Entry {
        final String key;
        final Runnable job;
        /** The files' state when the hint came; the read must find them unchanged. */
        final String version;
        CompletableFuture<GpuParquetReader.Prepared> future;
        long doneAt;

        Entry(String key, Runnable job, String version) {
            this.key = key;
            this.job = job;
            this.version = version;
        }
    }

    private static final Map<String, Entry> ENTRIES = new HashMap<>();
    private static final ArrayDeque<Entry> PENDING = new ArrayDeque<>();
    private static int active;
    private static DeviceCopy copy;
    private static TornadoXPUDevice device;

    /**
     * Whether a prepared read is also uploaded ahead, into a device buffer of the prefetcher's, on
     * its own stream ({@code -Dtornado.parquet.prefetchUpload=false}: the read uploads it). Read at
     * every hint.
     */
    static boolean uploadAhead() {
        return !"false".equalsIgnoreCase(System.getProperty("tornado.parquet.prefetchUpload", "true"));
    }

    /** A copy stream for each prefetch thread. */
    private static final ThreadLocal<long[]> STREAM = new ThreadLocal<>();

    /** Free device buffers by capacity (each allocated with {@link GpuParquetReader#WORD_SLACK} bytes more). */
    private static final Map<Long, ArrayDeque<Long>> DEVICE_POOL = new HashMap<>();
    private static int deviceIdle;
    private static final ArrayDeque<MemorySegment> POOL = new ArrayDeque<>();
    /** Each pinned segment by its base address, so a slice handed out finds its whole segment again. */
    private static final Map<Long, MemorySegment> BY_ADDRESS = new HashMap<>();
    /** The arena of each pinned segment, so that one can be freed on its own. */
    private static final Map<Long, Arena> ARENAS = new HashMap<>();

    /** Idle buffers kept for reuse: device buffers, and pinned host segments; more are freed. */
    private static final int IDLE_DEVICE = Math.max(1, MAX_READY);
    private static final int IDLE_HOST = Math.max(2, 2 * MAX_READY);

    /** A prepared read nobody took within this long (a query that changed or stopped) is freed. */
    private static final long STALE_NANOS = 5_000_000_000L;
    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(Math.max(1, MAX_READY), r -> {
        Thread t = new Thread(r, "tornado-parquet-prefetch");
        t.setDaemon(true);
        return t;
    });

    private ParquetPrefetcher() {
    }

    /** The device copy whose host registration pins the staging; set when a GPU reader context is created. */
    static synchronized void install(DeviceCopy deviceCopy, TornadoXPUDevice xpu) {
        if (copy == null && deviceCopy != null && MAX_READY > 0) {
            copy = deviceCopy;
            device = xpu;
            uk.ac.manchester.tornado.cudf.CudfPrefetch.setHandler(ParquetPrefetcher::hint);
        }
    }

    static String key(String path, int rowGroupStart, int rowGroupCount, int[] columns, int[] kinds, long rows, boolean nullable) {
        return path + "|" + rowGroupStart + "|" + rowGroupCount + "|" + Arrays.toString(columns) + "|" + Arrays.toString(Arrays.copyOf(kinds, columns.length)) + "|" + rows + "|"
                + nullable;
    }

    /** A hint: prepare this read's host stage when there is room. */
    static void hint(String path, int rowGroupStart, int rowGroupCount, int[] columns, int[] kinds, long rows, boolean nullable) {
        if (MAX_READY <= 0 || path == null || columns == null || kinds == null || kinds.length < columns.length) {
            return;
        }
        int[] cols = columns.clone();
        int[] ks = kinds.clone();
        String key = key(path, rowGroupStart, rowGroupCount, cols, ks, rows, nullable);
        synchronized (ParquetPrefetcher.class) {
            if (ENTRIES.containsKey(key)) {
                return;
            }
            sweepStale();
            if (ENTRIES.size() >= MAX_ENTRIES) {
                dropOldestPending();
            }
            Entry[] self = new Entry[1];
            boolean upload = uploadAhead();
            self[0] = new Entry(key, () -> {
                GpuParquetReader.Prepared prepared = null;
                try {
                    if (device instanceof TornadoNativeStreamSupport nativeDevice) {
                        // registering pinned memory and uploading need the device's context (CUDA)
                        nativeDevice.makeNativeContextCurrent();
                    }
                    GpuParquetReader.Prepared host = GpuParquetReader.prefetch(path, rowGroupStart, rowGroupCount, cols, ks, rows, nullable, ParquetPrefetcher::acquire,
                            ParquetPrefetcher::giveBack, () -> {
                            });
                    if (host != null) {
                        if (upload && device instanceof TornadoNativeStreamSupport) {
                            try {
                                prepared = upload(host);
                            } finally {
                                // the pinned staging goes back to the pool either way
                                host.release().run();
                            }
                        } else {
                            Runnable hostRelease = host.release();
                            prepared = host.withRelease(() -> {
                                hostRelease.run();
                                slotFreed();
                            });
                        }
                    }
                    if (host == null && GpuParquetReader.VERBOSE) {
                        System.err.println("[tornado-parquet] prefetch: " + path + " is not a read the host stage prepares; it is done inline");
                    }
                } catch (Throwable t) {
                    // the read does it inline and reports what goes wrong
                    prepared = null;
                    if (GpuParquetReader.VERBOSE) {
                        System.err.println("[tornado-parquet] prefetch of " + path + " failed (" + t + "); the read is done inline");
                    }
                }
                synchronized (ParquetPrefetcher.class) {
                    self[0].doneAt = System.nanoTime();
                }
                self[0].future.complete(prepared);
                if (prepared == null) {
                    slotFreed();
                }
            }, version(path));
            ENTRIES.put(key, self[0]);
            PENDING.add(self[0]);
            schedule();
        }
    }

    /**
     * The read's prepared host stage, waiting for it when it is running; null when it was never
     * hinted, has not started (the caller reads inline), could not be prepared, was prepared for
     * another device, or its files changed since the hint. The caller runs
     * {@link GpuParquetReader.Prepared#release()} when done with it.
     */
    static GpuParquetReader.Prepared take(String key, String path, TornadoXPUDevice consumer) {
        Entry entry;
        synchronized (ParquetPrefetcher.class) {
            entry = ENTRIES.remove(key);
            if (entry == null) {
                return null;
            }
            if (entry.future == null) {
                PENDING.remove(entry);
                return null;
            }
        }
        GpuParquetReader.Prepared prepared = entry.future.join();
        if (prepared == null) {
            return null;
        }
        // the runtime may hand out another object for the same device: CUDA and HIP devices define equals
        boolean sameDevice = device != null && device.equals(consumer);
        if (!sameDevice || !entry.version.equals(version(path))) {
            // another device's buffers, or data a write has replaced: read inline
            if (GpuParquetReader.VERBOSE) {
                System.err.println("[tornado-parquet] prefetch of " + path + " not used: " + (sameDevice ? "the files changed since the hint" : "prepared for another device"));
            }
            prepared.release().run();
            return null;
        }
        uk.ac.manchester.tornado.cudf.CudfPrefetch.countPreparedRead();
        // its slot frees when the staging goes back to the pool
        return prepared;
    }

    /** Size, modification time and file key of each file of a read; a missing file is its own state. */
    static String version(String path) {
        StringBuilder version = new StringBuilder();
        for (String file : HostColumns.paths(path)) {
            try {
                BasicFileAttributes attributes = Files.readAttributes(Path.of(file), BasicFileAttributes.class);
                version.append(attributes.size()).append('@').append(attributes.lastModifiedTime().to(TimeUnit.NANOSECONDS)).append('#').append(attributes.fileKey()).append(';');
            } catch (IOException | RuntimeException e) {
                version.append("missing;");
            }
        }
        return version.toString();
    }

    /** Frees every idle device buffer and pinned segment: the GPU reader's contexts are being destroyed. */
    static void releaseIdle() {
        DeviceCopy c;
        synchronized (ParquetPrefetcher.class) {
            c = copy;
        }
        if (c == null) {
            return;
        }
        synchronized (DEVICE_POOL) {
            for (ArrayDeque<Long> free : DEVICE_POOL.values()) {
                for (Long buffer : free) {
                    c.free(buffer);
                }
            }
            DEVICE_POOL.clear();
            deviceIdle = 0;
        }
        synchronized (POOL) {
            for (MemorySegment segment : POOL) {
                freeSegment(c, segment);
            }
            POOL.clear();
        }
    }

    /** Unregisters a pinned segment and frees its memory. Holds the pool lock. */
    private static void freeSegment(DeviceCopy c, MemorySegment segment) {
        try {
            c.unregister(segment);
        } finally {
            BY_ADDRESS.remove(segment.address());
            Arena arena = ARENAS.remove(segment.address());
            if (arena != null) {
                arena.close();
            }
        }
    }

    private static void dropOldestPending() {
        Entry oldest = PENDING.pollFirst();
        if (oldest != null) {
            ENTRIES.remove(oldest.key);
        }
    }

    /** Starts pending hints while there is room. Holds the class lock. */
    private static void schedule() {
        while (active < MAX_READY && !PENDING.isEmpty()) {
            Entry next = PENDING.pollFirst();
            next.future = new CompletableFuture<>();
            active++;
            WORKERS.execute(next.job);
        }
    }

    /** Frees prepared reads nobody took in time. Holds the class lock. */
    private static void sweepStale() {
        long now = System.nanoTime();
        for (Iterator<Entry> it = ENTRIES.values().iterator(); it.hasNext();) {
            Entry e = it.next();
            if (e.future != null && e.future.isDone() && e.doneAt != 0 && now - e.doneAt > STALE_NANOS) {
                it.remove();
                GpuParquetReader.Prepared prepared = e.future.getNow(null);
                if (prepared != null) {
                    // runs slotFreed, which takes this lock again (reentrant)
                    prepared.release().run();
                }
            }
        }
    }

    private static synchronized void slotFreed() {
        active--;
        schedule();
    }

    /** Uploads a prepared read's pages into a pooled device buffer, on this thread's copy stream, and waits. */
    private static GpuParquetReader.Prepared upload(GpuParquetReader.Prepared host) {
        ((TornadoNativeStreamSupport) device).makeNativeContextCurrent();
        long[] stream = STREAM.get();
        if (stream == null) {
            stream = new long[] { copy.createStream() };
            STREAM.set(stream);
        }
        long cap = Long.highestOneBit(Math.max(host.dataBytes(), 1L << 20) - 1) << 1;
        long ptr;
        synchronized (DEVICE_POOL) {
            ArrayDeque<Long> free = DEVICE_POOL.get(cap);
            ptr = free == null || free.isEmpty() ? 0 : free.pollFirst();
            if (ptr != 0) {
                deviceIdle--;
            }
        }
        if (ptr == 0) {
            ptr = copy.allocate(cap + GpuParquetReader.WORD_SLACK);
        }
        copy.toDevice(stream[0], ptr, host.data(), host.dataBytes());
        copy.synchronize(stream[0]);
        long buffer = ptr;
        DeviceCopy owner = copy;
        return host.onDevice(buffer, cap, () -> {
            boolean keep;
            synchronized (DEVICE_POOL) {
                keep = deviceIdle < IDLE_DEVICE;
                if (keep) {
                    DEVICE_POOL.computeIfAbsent(cap, k -> new ArrayDeque<>()).add(buffer);
                    deviceIdle++;
                }
            }
            if (!keep) {
                owner.free(buffer);
            }
            slotFreed();
        });
    }

    /** Pinned host memory of at least {@code bytes}, from the pool or newly registered. */
    private static MemorySegment acquire(long bytes) {
        synchronized (POOL) {
            for (Iterator<MemorySegment> it = POOL.iterator(); it.hasNext();) {
                MemorySegment segment = it.next();
                if (segment.byteSize() >= bytes) {
                    it.remove();
                    return segment.asSlice(0, bytes);
                }
            }
        }
        long size = Long.highestOneBit(Math.max(bytes, 1L << 20) - 1) << 1;
        Arena arena = FFMSupport.sharedArena();
        MemorySegment segment = arena.allocate(size, 4096);
        try {
            copy.register(segment);
        } catch (RuntimeException | Error e) {
            arena.close();
            throw e;
        }
        synchronized (POOL) {
            BY_ADDRESS.put(segment.address(), segment);
            ARENAS.put(segment.address(), arena);
        }
        return segment.asSlice(0, bytes);
    }

    /** Returns staging to the pool, or frees it when the pool already holds enough. */
    private static void giveBack(MemorySegment slice) {
        if (slice != null) {
            synchronized (POOL) {
                MemorySegment whole = BY_ADDRESS.get(slice.address());
                if (whole != null) {
                    if (POOL.size() < IDLE_HOST) {
                        POOL.add(whole);
                    } else {
                        freeSegment(copy, whole);
                    }
                }
            }
        }
    }
}
