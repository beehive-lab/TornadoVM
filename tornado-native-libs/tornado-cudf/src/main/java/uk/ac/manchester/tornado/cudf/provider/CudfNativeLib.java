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
package uk.ac.manchester.tornado.cudf.provider;

import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_INT;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_LONG;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_POINTER;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;

import uk.ac.manchester.tornado.api.options.LibraryFlags;
import uk.ac.manchester.tornado.api.exceptions.TornadoLibraryTaskNotSupported;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * FFM bindings to {@code libtornado-cudf.so}, the {@code extern "C"} shim over cuDF, or, when
 * TornadoVM runs on AMD GPUs, to {@code libtornado-hipdf.so}: the same shim built against hipDF,
 * AMD's HIP port of libcudf, by {@code tornado-native-libs/cudf-hip}.
 *
 * <p>
 * Every entry point takes the stream to run on, device pointers for its operands, and returns a
 * status: zero for success, non-zero for a cuDF or CUDA error the shim caught. Nothing here
 * allocates or frees device memory -- TornadoVM owns every buffer involved, which is what lets a
 * cuDF task sit in the same task graph as a generated kernel and read what it wrote.
 */
public final class CudfNativeLib {

    /**
     * The shim, not cuDF itself.
     *
     * <p>
     * Built by {@code tornado-native-libs/cudf-jni} when RAPIDS libcudf is installed and skipped when
     * it is not, so it is absent on any machine without libcudf. That is not an error:
     * {@link #isAvailable()} reports it and the provider declines. Loading libcudf directly would
     * not help -- it exports mangled C++ symbols returning {@code std::unique_ptr}, which FFM
     * cannot call.
     *
     * <p>
     * Looked up with {@link FFMSupport#loadBundledLibrary}, not {@code loadLibrary}: this is a
     * library the SDK ships in its own {@code lib/} rather than one the system provides, so it is
     * on {@code java.library.path} and not on the loader's path.
     */
    private static final SymbolLookup LIBTORNADO_CUDF;

    /**
     * Whether the shim is the hipDF build, whose tasks run on HIP devices. Both builds load a
     * {@code libcudf.so}, so a process holds one of them: {@code -Dtornado.cudf.library=hipdf|cudf}
     * picks it, otherwise it is the RAPIDS build when that loads (the SDK has it, and libcudf and the
     * CUDA runtime resolve), else the hipDF build. The provider handles devices of its backend only.
     */
    private static final boolean HIPDF;

    static {
        String library = LibraryFlags.CUDF_LIBRARY.get();
        SymbolLookup rapids = library.equalsIgnoreCase("hipdf") ? null : FFMSupport.loadBundledLibrary("libtornado-cudf.so", "tornado-cudf.dll", "libtornado-cudf.dylib");
        SymbolLookup hipdf = rapids != null || library.equalsIgnoreCase("cudf") ? null : FFMSupport.loadBundledLibrary("libtornado-hipdf.so");
        HIPDF = hipdf != null || library.equalsIgnoreCase("hipdf");
        LIBTORNADO_CUDF = HIPDF ? hipdf : rapids;
    }

    private static final MethodHandle SORTED_ORDER;
    private static final MethodHandle GROUP_SUM;
    private static final MethodHandle RUNNING_SUM;
    private static final MethodHandle INNER_JOIN;
    private static final MethodHandle GROUP_AGGREGATE;
    private static final MethodHandle REDUCE;
    private static final MethodHandle SELECTED_INDICES;
    private static final MethodHandle SORTED_ORDER_MULTI;
    private static final MethodHandle READ_PARQUET;

    private static final MethodHandle READ_PARQUET_STRINGS;

    private static final MethodHandle CONTAINS_RE;

    private static final MethodHandle PARQUET_METADATA;

    private static final MethodHandle PARQUET_ROWGROUP_ROWS;

    private static final MethodHandle READ_PARQUET_COLUMNS;

    private static final MethodHandle CONTAINS;

    private static final MethodHandle WRITE_PARQUET_COLUMNS;
    private static final MethodHandle WRITE_PARQUET_COLUMNS_WITH_STRINGS;

    private static final MethodHandle SORT_KEYS;
    private static final MethodHandle SORTED_ORDER_LONGS;
    private static final MethodHandle READ_PARQUET_STRING_COLUMNS;
    private static final MethodHandle GROUP_AGGREGATE_LONGS;

    private static final MethodHandle LAST_ERROR;

    static {
        MethodHandle sortedOrder = null;
        MethodHandle groupSum = null;
        MethodHandle runningSum = null;
        MethodHandle innerJoin = null;
        MethodHandle groupAggregate = null;
        MethodHandle reduce = null;
        MethodHandle selectedIndices = null;
        MethodHandle sortedOrderMulti = null;
        MethodHandle readParquet = null;
        MethodHandle readParquetStrings = null;
        MethodHandle containsRe = null;
        MethodHandle parquetMetadata = null;
        MethodHandle parquetRowGroupRows = null;
        MethodHandle readParquetColumns = null;
        MethodHandle contains = null;
        MethodHandle writeParquetColumns = null;
        MethodHandle writeParquetColumnsWithStrings = null;
        MethodHandle sortKeys = null;
        MethodHandle sortedOrderLongs = null;
        MethodHandle readParquetStringColumns = null;
        MethodHandle groupAggregateLongs = null;
        MethodHandle lastError = null;
        if (LIBTORNADO_CUDF != null) {
            // int (*)(void* stream, const int* keys, int n, int* outOrder)
            sortedOrder = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_INT, C_LONG), "tornado_cudf_sorted_order");
            groupSum = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_LONG, C_INT, C_LONG, C_LONG, C_LONG), "tornado_cudf_group_sum");
            runningSum = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_INT, C_LONG), "tornado_cudf_running_sum");
            innerJoin = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_INT, C_LONG, C_INT, C_INT, C_LONG, C_LONG, C_LONG), "tornado_cudf_inner_join");
            // int (*)(void* stream, const int* keys, const double* values, int n, int columns,
            //         int agg, int* outKeys, double* outResults, int* outGroups)
            groupAggregate = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_LONG, C_INT, C_INT, C_INT, C_LONG, C_LONG, C_LONG),
                    "tornado_cudf_group_aggregate");
            // int (*)(void* stream, const double* values, int n, int op, double* out)
            reduce = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_INT, C_INT, C_LONG), "tornado_cudf_reduce");
            // int (*)(void* stream, const signed char* mask, int n, int capacity, int* outIndices, int* outCount)
            selectedIndices = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_INT, C_INT, C_LONG, C_LONG), "tornado_cudf_selected_indices");
            // int (*)(void* stream, const int* keys, int n, int keyColumns, int descendingMask, int* outOrder)
            sortedOrderMulti = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_INT, C_INT, C_INT, C_LONG), "tornado_cudf_sorted_order_multi");
            // int (*)(void* stream, const char* path, int rgStart, int rgCount, int intColumn,
            //         int doubleCount, const int* doubleColumns, int64_t rows,
            //         void* outKeys, void* outValues)
            readParquet = FFMSupport.downcall(LIBTORNADO_CUDF,
                    FunctionDescriptor.of(C_INT, C_LONG, C_POINTER, C_INT, C_INT, C_INT, C_INT, C_POINTER, C_LONG, C_LONG, C_LONG, C_INT), "tornado_cudf_read_parquet");
            // int (*)(void* stream, const char* path, int rgStart, int rgCount, int column,
            //         int64_t rows, void* outOffsets, void* outChars, int64_t charsCapacity,
            //         int64_t* outCharsBytes)
            readParquetStrings = FFMSupport.downcall(LIBTORNADO_CUDF,
                    FunctionDescriptor.of(C_INT, C_LONG, C_POINTER, C_INT, C_INT, C_INT, C_LONG, C_LONG, C_LONG, C_LONG, C_POINTER), "tornado_cudf_read_parquet_strings");
            // int (*)(void* stream, int64_t rows, const void* offsets, const void* chars,
            //         int64_t charsBytes, const char* pattern, void* outMask)
            containsRe = FFMSupport.downcall(LIBTORNADO_CUDF,
                    FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_POINTER, C_LONG), "tornado_cudf_contains_re");
            // int (*)(const char* path, int64_t* outCounts) -- host pointers, not device ones:
            // sizing has to happen before anything is allocated on the device.
            parquetMetadata = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_POINTER, C_POINTER), "tornado_cudf_parquet_metadata");
            // int (*)(const char* path, int32_t capacity, int64_t* outRows)
            parquetRowGroupRows = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_POINTER, C_INT, C_POINTER), "tornado_cudf_parquet_rowgroup_rows");
            // int (*)(void* stream, const char* path, int rgStart, int rgCount, int columnCount,
            //         const int* columns, const int* kinds, int64_t rows, int64_t stride,
            //         void* outInt32, void* outInt64, void* outFp64, void* outValid, int nullable)
            readParquetColumns = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_POINTER, C_INT, C_INT, C_INT, C_POINTER, C_POINTER, C_LONG,
                    C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_INT), "tornado_cudf_read_parquet_columns");
            // int (*)(void* stream, int kind, const void* set, int m, const void* keys, int n, void* outMask)
            contains = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_INT, C_LONG, C_INT, C_LONG, C_INT, C_LONG), "tornado_cudf_contains");
            // int (*)(void* stream, const char* path, int columnCount, const char* names,
            //         const int* fieldIds, const int* types, const int* optional, int64_t rows,
            //         const void* deviceRows, int64_t stride, const void* inInt32,
            //         const void* inInt64, const void* inFp64, const void* inValid,
            //         int compression, int rowGroupRows)
            writeParquetColumns = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_POINTER, C_INT, C_POINTER, C_POINTER, C_POINTER,
                    C_POINTER, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_INT, C_INT), "tornado_cudf_write_parquet_columns");
            // ... and the same with string inputs: offsets, chars, chars stride, validity, gather map, read rows
            writeParquetColumnsWithStrings = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_POINTER, C_INT, C_POINTER, C_POINTER,
                    C_POINTER, C_POINTER, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_INT, C_INT, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG),
                    "tornado_cudf_write_parquet_columns_with_strings");
            // int (*)(void* stream, int kind, const void* keys, int n, void* out)
            sortKeys = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_INT, C_LONG, C_INT, C_LONG), "tornado_cudf_sort_keys");
            // int (*)(void* stream, const void* keys, int n, int keyColumns, long stride, void* outOrder)
            sortedOrderLongs = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_INT, C_INT, C_LONG, C_LONG), "tornado_cudf_sorted_order_longs");
            // int (*)(void* stream, const char* path, int columnCount, const int* columns, int64 rows, int64 stride,
            //         void* outOffsets, void* outChars, int64 charsStride, void* outValid, int validBase)
            readParquetStringColumns = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_POINTER, C_INT, C_POINTER, C_LONG, C_LONG, C_LONG,
                    C_LONG, C_LONG, C_LONG, C_INT), "tornado_cudf_read_parquet_string_columns");
            // int (*)(void* stream, int n, int keyColumns, int valueColumns, int agg, const void* keys, const void* values,
            //         int64 stride, void* outKeys, void* outResults, void* outGroups)
            groupAggregateLongs = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_INT, C_LONG, C_INT, C_INT, C_INT, C_INT, C_LONG, C_LONG, C_LONG, C_LONG,
                    C_LONG, C_LONG), "tornado_cudf_group_aggregate_longs");
            lastError = FFMSupport.downcall(LIBTORNADO_CUDF, FunctionDescriptor.of(C_POINTER), "tornado_cudf_last_error");
        }
        SORTED_ORDER = sortedOrder;
        GROUP_SUM = groupSum;
        RUNNING_SUM = runningSum;
        INNER_JOIN = innerJoin;
        GROUP_AGGREGATE = groupAggregate;
        REDUCE = reduce;
        SELECTED_INDICES = selectedIndices;
        SORTED_ORDER_MULTI = sortedOrderMulti;
        READ_PARQUET = readParquet;
        READ_PARQUET_STRINGS = readParquetStrings;
        CONTAINS_RE = containsRe;
        PARQUET_METADATA = parquetMetadata;
        PARQUET_ROWGROUP_ROWS = parquetRowGroupRows;
        READ_PARQUET_COLUMNS = readParquetColumns;
        CONTAINS = contains;
        WRITE_PARQUET_COLUMNS = writeParquetColumns;
        WRITE_PARQUET_COLUMNS_WITH_STRINGS = writeParquetColumnsWithStrings;
        SORT_KEYS = sortKeys;
        SORTED_ORDER_LONGS = sortedOrderLongs;
        READ_PARQUET_STRING_COLUMNS = readParquetStringColumns;
        GROUP_AGGREGATE_LONGS = groupAggregateLongs;
        LAST_ERROR = lastError;
    }

    private CudfNativeLib() {
    }

    /** Whether the shim is the hipDF build, whose tasks run on HIP devices. */
    public static boolean isHipdf() {
        return HIPDF;
    }

    /** Whether the shim is present and exports everything this module calls. */
    static boolean isAvailable() {
        return LIBTORNADO_CUDF != null && SORTED_ORDER != null && GROUP_SUM != null && RUNNING_SUM != null && INNER_JOIN != null //
                && GROUP_AGGREGATE != null && REDUCE != null && SELECTED_INDICES != null && SORTED_ORDER_MULTI != null;
    }

    /**
     * Whether this shim also exports the Parquet reader.
     *
     * <p>Asked separately from {@link #isAvailable()}: a shim built before this existed serves the
     * eight relational primitives perfectly well, and folding the reader into the general
     * availability gate would take those away from anyone who has not rebuilt.
     */
    public static boolean isParquetAvailable() {
        return READ_PARQUET != null && PARQUET_METADATA != null && PARQUET_ROWGROUP_ROWS != null;
    }

    /**
     * Whether this shim also exports the string reader and the regex matcher.
     *
     * <p>Asked separately again, and for the reason {@link #isParquetAvailable()} gives: a shim
     * built before these existed serves every numeric path perfectly well.
     */
    public static boolean isStringsAvailable() {
        return READ_PARQUET_STRINGS != null && CONTAINS_RE != null;
    }

    /**
     * Reads a STRING column into a TornadoVM offsets array and byte blob.
     *
     * @return the decoded byte count, which the caller cannot get from the footer
     */
    public static long readParquetStrings(long stream, String path, int rowGroupStart, int rowGroupCount, int column, long rows, long outOffsets, long outChars,
            long charsCapacity) {
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment cPath = FFMSupport.allocateCString(arena, path);
            java.lang.foreign.MemorySegment outBytes = FFMSupport.allocateArray(arena, C_LONG, 1);
            int status = (int) READ_PARQUET_STRINGS.invokeExact(stream, cPath, rowGroupStart, rowGroupCount, column, rows, outOffsets, outChars, charsCapacity,
                    outBytes);
            checkStatus(status, "readParquetStrings");
            return outBytes.getAtIndex(C_LONG, 0);
        } catch (Throwable t) {
            throw asRuntime(t, "readParquetStrings");
        }
    }

    /** One regex over a strings column held in TornadoVM buffers; one byte of answer a row. */
    public static int containsRe(long stream, long rows, long offsets, long chars, long charsBytes, String pattern, long outMask) {
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment cPattern = FFMSupport.allocateCString(arena, pattern);
            return (int) CONTAINS_RE.invokeExact(stream, rows, offsets, chars, charsBytes, cPattern, outMask);
        } catch (Throwable t) {
            throw asRuntime(t, "containsRe");
        }
    }

    /**
     * Reads a row-group range onto the device.
     *
     * <p>The path and the column indices are <em>host</em> arguments, marshalled into a confined
     * arena for the call: the reader has to open a file and resolve names before any device work
     * happens. Only {@code outKeys} and {@code outValues} are device pointers, and they are
     * buffers TornadoVM already owns.
     */
    public static int readParquet(long stream, String path, int rowGroupStart, int rowGroupCount, int intColumn, int[] doubleColumns, long rows, long outKeys,
            long outValues, int valueWidth) {
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment cPath = FFMSupport.allocateCString(arena, path);
            int count = doubleColumns == null ? 0 : doubleColumns.length;
            java.lang.foreign.MemorySegment columns = FFMSupport.allocateArray(arena, C_INT, Math.max(count, 1));
            for (int i = 0; i < count; i++) {
                columns.setAtIndex(C_INT, i, doubleColumns[i]);
            }
            return (int) READ_PARQUET.invokeExact(stream, cPath, rowGroupStart, rowGroupCount, intColumn, count, columns, rows, outKeys, outValues, valueWidth);
        } catch (Throwable t) {
            throw asRuntime(t, "readParquet");
        }
    }

    /** Whether the shim exports the typed, nullable Parquet reader and set membership. */
    public static boolean isColumnsAvailable() {
        return READ_PARQUET_COLUMNS != null && CONTAINS != null;
    }

    /** Typed columns of a Parquet file into three device buffers, with validity if asked. */
    public static int readParquetColumns(long stream, String path, int rowGroupStart, int rowGroupCount, int[] columns, int[] kinds, long rows, long stride, long outInt32,
            long outInt64, long outFp64, long outValid, boolean nullable) {
        if (columns == null || kinds == null || columns.length != kinds.length) {
            throw new TornadoRuntimeException("[ERROR] readParquetColumns: columns and kinds must be the same length");
        }
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment cPath = FFMSupport.allocateCString(arena, path);
            java.lang.foreign.MemorySegment cColumns = FFMSupport.allocateArray(arena, C_INT, Math.max(columns.length, 1));
            java.lang.foreign.MemorySegment cKinds = FFMSupport.allocateArray(arena, C_INT, Math.max(kinds.length, 1));
            for (int i = 0; i < columns.length; i++) {
                cColumns.setAtIndex(C_INT, i, columns[i]);
                cKinds.setAtIndex(C_INT, i, kinds[i]);
            }
            return (int) READ_PARQUET_COLUMNS.invokeExact(stream, cPath, rowGroupStart, rowGroupCount, columns.length, cColumns, cKinds, rows, stride, outInt32, outInt64,
                    outFp64, outValid, nullable ? 1 : 0);
        } catch (Throwable t) {
            throw asRuntime(t, "readParquetColumns");
        }
    }

    /** One byte a key: whether it occurs in the set. */
    public static int contains(long stream, int kind, long set, int m, long keys, int n, long outMask) {
        try {
            return (int) CONTAINS.invokeExact(stream, kind, set, m, keys, n, outMask);
        } catch (Throwable t) {
            throw asRuntime(t, "containedIn");
        }
    }

    /** Whether the shim exports the Parquet writer. */
    public static boolean isWriterAvailable() {
        return WRITE_PARQUET_COLUMNS != null;
    }

    /** Device buffers to a Parquet file; see {@code Cudf.writeParquetColumns}. */
    public static int writeParquetColumns(long stream, String path, String names, int[] fieldIds, int[] types, int[] optional, long rows, long deviceRows, long stride,
            long inInt32, long inInt64, long inFp64, long inValid, int compression, int rowGroupRows) {
        if (fieldIds.length != types.length || types.length != optional.length) {
            throw new TornadoRuntimeException("[ERROR] writeParquetColumns: field ids, types and optional flags must be the same length");
        }
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment cPath = FFMSupport.allocateCString(arena, path);
            java.lang.foreign.MemorySegment cNames = FFMSupport.allocateCString(arena, names);
            int n = types.length;
            java.lang.foreign.MemorySegment cIds = FFMSupport.allocateArray(arena, C_INT, Math.max(n, 1));
            java.lang.foreign.MemorySegment cTypes = FFMSupport.allocateArray(arena, C_INT, Math.max(n, 1));
            java.lang.foreign.MemorySegment cOptional = FFMSupport.allocateArray(arena, C_INT, Math.max(n, 1));
            for (int i = 0; i < n; i++) {
                cIds.setAtIndex(C_INT, i, fieldIds[i]);
                cTypes.setAtIndex(C_INT, i, types[i]);
                cOptional.setAtIndex(C_INT, i, optional[i]);
            }
            return (int) WRITE_PARQUET_COLUMNS.invokeExact(stream, cPath, n, cNames, cIds, cTypes, cOptional, rows, deviceRows, stride, inInt32, inInt64, inFp64, inValid,
                    compression, rowGroupRows);
        } catch (Throwable t) {
            throw asRuntime(t, "writeParquetColumns");
        }
    }

    /** Device buffers, string columns too, to a Parquet file; see {@code Cudf.writeParquetColumnsWithStrings}. */
    public static int writeParquetColumnsWithStrings(long stream, String path, String names, int[] fieldIds, int[] types, int[] optional, long rows, long deviceRows,
            long stride, long inInt32, long inInt64, long inFp64, long inValid, int compression, int rowGroupRows, long inStringOffsets, long inStringChars,
            long charsStride, long inStringValid, long gatherMap, long readRows) {
        if (WRITE_PARQUET_COLUMNS_WITH_STRINGS == null) {
            throw new TornadoRuntimeException("[ERROR] the cuDF shim has no string-column write; rebuild it");
        }
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment cPath = FFMSupport.allocateCString(arena, path);
            java.lang.foreign.MemorySegment cNames = FFMSupport.allocateCString(arena, names);
            int n = types.length;
            java.lang.foreign.MemorySegment cIds = FFMSupport.allocateArray(arena, C_INT, Math.max(n, 1));
            java.lang.foreign.MemorySegment cTypes = FFMSupport.allocateArray(arena, C_INT, Math.max(n, 1));
            java.lang.foreign.MemorySegment cOptional = FFMSupport.allocateArray(arena, C_INT, Math.max(n, 1));
            for (int i = 0; i < n; i++) {
                cIds.setAtIndex(C_INT, i, fieldIds[i]);
                cTypes.setAtIndex(C_INT, i, types[i]);
                cOptional.setAtIndex(C_INT, i, optional[i]);
            }
            return (int) WRITE_PARQUET_COLUMNS_WITH_STRINGS.invokeExact(stream, cPath, n, cNames, cIds, cTypes, cOptional, rows, deviceRows, stride, inInt32, inInt64,
                    inFp64, inValid, compression, rowGroupRows, inStringOffsets, inStringChars, charsStride, inStringValid, gatherMap, readRows);
        } catch (Throwable t) {
            throw asRuntime(t, "writeParquetColumnsWithStrings");
        }
    }

    /** Whether the shim exports the string-column read and the INT64-keyed group-by. */
    public static boolean isStringColumnsAvailable() {
        return READ_PARQUET_STRING_COLUMNS != null && GROUP_AGGREGATE_LONGS != null;
    }

    /** STRING columns of one or more files into offsets and bytes; see {@code Cudf.readParquetStringColumns}. */
    public static int readParquetStringColumns(long stream, String path, int[] columns, long rows, long stride, long outOffsets, long outChars, long charsStride,
            long outValid, int validBase) {
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment cPath = FFMSupport.allocateCString(arena, path);
            java.lang.foreign.MemorySegment cColumns = FFMSupport.allocateArray(arena, C_INT, Math.max(columns.length, 1));
            for (int i = 0; i < columns.length; i++) {
                cColumns.setAtIndex(C_INT, i, columns[i]);
            }
            return (int) READ_PARQUET_STRING_COLUMNS.invokeExact(stream, cPath, columns.length, cColumns, rows, stride, outOffsets, outChars, charsStride, outValid, validBase);
        } catch (Throwable t) {
            throw asRuntime(t, "readParquetStringColumns");
        }
    }

    /** Group-by over INT64 key columns; see {@code Cudf.groupAggregateLongs}. */
    public static int groupAggregateLongs(long stream, int n, int keyColumns, int valueColumns, int aggregation, long keys, long values, int stride, long outKeys,
            long outResults, long outGroups) {
        try {
            return (int) GROUP_AGGREGATE_LONGS.invokeExact(stream, n, keyColumns, valueColumns, aggregation, keys, values, (long) stride, outKeys, outResults, outGroups);
        } catch (Throwable t) {
            throw asRuntime(t, "groupAggregateLongs");
        }
    }

    /** Whether the shim exports the wide-key sort order. */
    public static boolean isSortedOrderLongsAvailable() {
        return SORTED_ORDER_LONGS != null;
    }

    /** The order of n rows by keyColumns INT64 columns at stride; see {@code Cudf.sortedOrderLongs}. */
    public static int sortedOrderLongs(long stream, long keys, int n, int keyColumns, int stride, long outOrder) {
        try {
            return (int) SORTED_ORDER_LONGS.invokeExact(stream, keys, n, keyColumns, (long) stride, outOrder);
        } catch (Throwable t) {
            throw asRuntime(t, "sortedOrderLongs");
        }
    }

    /** Whether the shim exports the key sort. */
    public static boolean isSortKeysAvailable() {
        return SORT_KEYS != null;
    }

    /** n keys sorted ascending into out; see {@code Cudf.sortKeys}. */
    public static int sortKeys(long stream, int kind, long keys, int n, long out) {
        try {
            return (int) SORT_KEYS.invokeExact(stream, kind, keys, n, out);
        } catch (Throwable t) {
            throw asRuntime(t, "sortKeys");
        }
    }

    /** Total rows, row-group count and column count, read from the footer. */
    public static long[] parquetMetadata(String path) {
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment cPath = FFMSupport.allocateCString(arena, path);
            java.lang.foreign.MemorySegment out = FFMSupport.allocateArray(arena, C_LONG, 3);
            int status = (int) PARQUET_METADATA.invokeExact(cPath, out);
            checkStatus(status, "parquetMetadata");
            return new long[] { out.getAtIndex(C_LONG, 0), out.getAtIndex(C_LONG, 1), out.getAtIndex(C_LONG, 2) };
        } catch (Throwable t) {
            throw asRuntime(t, "parquetMetadata");
        }
    }

    /** The rows in each row group, so a split can be turned into a row-group range. */
    public static long[] parquetRowGroupRows(String path, int rowGroups) {
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment cPath = FFMSupport.allocateCString(arena, path);
            java.lang.foreign.MemorySegment out = FFMSupport.allocateArray(arena, C_LONG, rowGroups);
            int status = (int) PARQUET_ROWGROUP_ROWS.invokeExact(cPath, rowGroups, out);
            checkStatus(status, "parquetRowGroupRows");
            long[] rows = new long[rowGroups];
            for (int i = 0; i < rowGroups; i++) {
                rows[i] = out.getAtIndex(C_LONG, i);
            }
            return rows;
        } catch (Throwable t) {
            throw asRuntime(t, "parquetRowGroupRows");
        }
    }

    private static RuntimeException asRuntime(Throwable t, String what) {
        if (t instanceof RuntimeException) {
            return (RuntimeException) t;
        }
        return new TornadoRuntimeException("[ERROR] " + what + " failed: " + t);
    }

    static void load() {
        if (!isAvailable() && HIPDF) {
            throw new TornadoRuntimeException("[ERROR] Unable to load the cuDF shim for HIP devices. Build libtornado-hipdf.so against hipDF "
                    + "-- see tornado-native-libs/tornado-cudf/README.md -- and put hipDF's libraries on the library path.");
        }
        if (!isAvailable()) {
            throw new TornadoRuntimeException("[ERROR] Unable to load the cuDF shim. Build libtornado-cudf.so against RAPIDS libcudf "
                    + "-- see tornado-native-libs/tornado-cudf/README.md -- and put it on the library path.");
        }
    }

    /**
     * Turns a non-zero status into an exception carrying what the shim recorded.
     *
     * <p>
     * cuDF reports failure by throwing, so the shim catches and stores the message rather than
     * letting a C++ exception cross the ABI boundary, where it would abort the JVM.
     */
    static void checkStatus(int status, String what) {
        if (status == 0) {
            return;
        }
        String detail = "";
        if (LAST_ERROR != null) {
            try {
                detail = ": " + FFMSupport.readCString((java.lang.foreign.MemorySegment) LAST_ERROR.invokeExact());
            } catch (Throwable ignored) {
                detail = "";
            }
        }
        if (HIPDF && detail.contains(HIPDF_NO_ZSTD)) {
            // a codec the hipDF build lacks, not a failure of the task's inputs
            throw new TornadoLibraryTaskNotSupported("[UNSUPPORTED] cuDF " + what + " on hipDF" + detail);
        }
        throw new TornadoRuntimeException("[ERROR] cuDF " + what + " failed with status " + status + detail);
    }

    /** What hipDF reports when asked to write Zstandard pages, which its GPU compressor does not provide yet. */
    private static final String HIPDF_NO_ZSTD = "required for Zstandard compression";

    static int sortedOrder(long stream, long keys, int n, long outOrder) {
        try {
            return (int) SORTED_ORDER.invokeExact(stream, keys, n, outOrder);
        } catch (Throwable t) {
            throw new TornadoRuntimeException("[ERROR] cuDF sortedOrder: " + t.getMessage());
        }
    }

    static int groupSum(long stream, long keys, long values, int n, long outKeys, long outSums, long outGroups) {
        try {
            return (int) GROUP_SUM.invokeExact(stream, keys, values, n, outKeys, outSums, outGroups);
        } catch (Throwable t) {
            throw new TornadoRuntimeException("[ERROR] cuDF groupSum: " + t.getMessage());
        }
    }

    static int runningSum(long stream, long values, int n, long out) {
        try {
            return (int) RUNNING_SUM.invokeExact(stream, values, n, out);
        } catch (Throwable t) {
            throw new TornadoRuntimeException("[ERROR] cuDF runningSum: " + t.getMessage());
        }
    }

    static int innerJoin(long stream, long leftKeys, int leftCount, long rightKeys, int rightCount, int capacity, long outLeft, long outRight, long outCount) {
        try {
            return (int) INNER_JOIN.invokeExact(stream, leftKeys, leftCount, rightKeys, rightCount, capacity, outLeft, outRight, outCount);
        } catch (Throwable t) {
            throw new TornadoRuntimeException("[ERROR] cuDF innerJoin: " + t.getMessage());
        }
    }

    static int groupAggregate(long stream, long keys, long values, int n, int columns, int agg, long outKeys, long outResults, long outGroups) {
        try {
            return (int) GROUP_AGGREGATE.invokeExact(stream, keys, values, n, columns, agg, outKeys, outResults, outGroups);
        } catch (Throwable t) {
            throw new TornadoRuntimeException("[ERROR] cuDF groupAggregate: " + t.getMessage());
        }
    }

    static int reduce(long stream, long values, int n, int op, long out) {
        try {
            return (int) REDUCE.invokeExact(stream, values, n, op, out);
        } catch (Throwable t) {
            throw new TornadoRuntimeException("[ERROR] cuDF reduce: " + t.getMessage());
        }
    }

    static int selectedIndices(long stream, long mask, int n, int capacity, long outIndices, long outCount) {
        try {
            return (int) SELECTED_INDICES.invokeExact(stream, mask, n, capacity, outIndices, outCount);
        } catch (Throwable t) {
            throw new TornadoRuntimeException("[ERROR] cuDF selectedIndices: " + t.getMessage());
        }
    }

    static int sortedOrderMulti(long stream, long keys, int n, int keyColumns, int descendingMask, long outOrder) {
        try {
            return (int) SORTED_ORDER_MULTI.invokeExact(stream, keys, n, keyColumns, descendingMask, outOrder);
        } catch (Throwable t) {
            throw new TornadoRuntimeException("[ERROR] cuDF sortedOrderMulti: " + t.getMessage());
        }
    }
}
