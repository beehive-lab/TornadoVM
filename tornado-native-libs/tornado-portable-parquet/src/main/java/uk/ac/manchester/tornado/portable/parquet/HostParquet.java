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
import java.util.Set;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.cudf.provider.CudfLibraryProvider;

/**
 * Tier C's public face: whether it is forced, which cuDF functions it serves, and the footer
 * queries ({@code Cudf.parquetMetadata}, {@code Cudf.parquetRowGroupRows}) on the host, which
 * {@code Cudf} falls back to when there is no cuDF shim.
 */
public final class HostParquet {

    /** The system property that selects the tier: {@code portable} forces tiers B and C everywhere. */
    public static final String TIER_PROPERTY = "tornado.lib.tier";

    /** The cuDF functions tier C implements. */
    public static final Set<String> FUNCTIONS = Set.of("readParquet", "readParquetStrings", "readParquetColumns", "readParquetStringColumns", "writeParquetColumns",
            "writeParquetColumnsWithStrings");

    private HostParquet() {
    }

    /** Whether {@code -Dtornado.lib.tier=portable} asks for the portable tiers, read on every call. */
    public static boolean forced() {
        return "portable".equalsIgnoreCase(System.getProperty(TIER_PROPERTY, ""));
    }

    /** Whether the native cuDF shim serves devices of {@code backend} (ignoring the tier property). */
    public static boolean nativeServes(TornadoVMBackendType backend) {
        try {
            return CudfLibraryProvider.isAvailable() && (CudfLibraryProvider.isHipdf() ? TornadoVMBackendType.HIP : TornadoVMBackendType.CUDA) == backend;
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /** Total rows, row-group count and column count, from the footer. */
    public static long[] metadata(String path) {
        try {
            return HostColumns.metadata(path);
        } catch (IOException | RuntimeException e) {
            throw new TornadoRuntimeException("[ERROR] parquetMetadata (tier C): " + e.getMessage());
        }
    }

    /** The rows in each row group; {@code rowGroups} is the capacity, as for {@code Cudf.parquetRowGroupRows}. */
    public static long[] rowGroupRows(String path, int rowGroups) {
        try {
            return HostColumns.rowGroupRows(path, rowGroups);
        } catch (IOException | RuntimeException e) {
            throw new TornadoRuntimeException("[ERROR] parquetRowGroupRows (tier C): " + e.getMessage());
        }
    }
}
