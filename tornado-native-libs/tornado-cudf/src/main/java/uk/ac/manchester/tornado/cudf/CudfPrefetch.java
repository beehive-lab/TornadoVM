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
package uk.ac.manchester.tornado.cudf;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Hints of reads a framework will make, so the provider serving {@link Cudf#readParquetColumns}
 * can do their host work ahead of time. A hint names a read exactly as the library task will
 * (the same path holder text, row groups, columns, types, rows and validity flag); a read nobody
 * hinted, or one whose provider takes no hints, runs as before. Hinting is advisory: it never
 * changes a result.
 *
 * <p>The native cuDF shim takes no hints; the portable GPU Parquet reader (tornado-portable-parquet) prepares each
 * hinted read's footers, mapped chunks and host-decompressed pages while the device works.
 */
public final class CudfPrefetch {

    /** What a provider does with a hint. */
    @FunctionalInterface
    public interface Handler {
        void parquet(String path, int rowGroupStart, int rowGroupCount, int[] columns, int[] kinds, long rows, boolean nullable);
    }

    private static volatile Handler handler;

    private static final AtomicLong PREPARED_READS = new AtomicLong();

    private CudfPrefetch() {
    }

    /** Installed by a provider that can use hints; null removes it. */
    public static void setHandler(Handler h) {
        handler = h;
    }

    /** Whether some provider takes hints now. */
    public static boolean active() {
        return handler != null;
    }

    /**
     * Hints a {@link Cudf#readParquetColumns} call: {@code path} as the path holder's text,
     * {@code kinds} the {@code CudfType} codes. Returns whether a provider took it.
     */
    public static boolean parquet(String path, int rowGroupStart, int rowGroupCount, int[] columns, int[] kinds, long rows, boolean nullable) {
        Handler h = handler;
        if (h == null) {
            return false;
        }
        h.parquet(path, rowGroupStart, rowGroupCount, columns, kinds, rows, nullable);
        return true;
    }

    /** How many reads found their host stage prepared by a hint, since start-up: for tests and diagnostics. */
    public static long preparedReads() {
        return PREPARED_READS.get();
    }

    /** Called by a provider when a read uses the host stage a hint prepared. */
    public static void countPreparedRead() {
        PREPARED_READS.incrementAndGet();
    }
}
