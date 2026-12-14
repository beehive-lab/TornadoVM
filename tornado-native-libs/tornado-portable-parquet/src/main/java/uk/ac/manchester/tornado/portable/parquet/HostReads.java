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
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.portable.parquet.HostColumns.Column;
import uk.ac.manchester.tornado.portable.parquet.HostColumns.Refusal;
import uk.ac.manchester.tornado.portable.parquet.HostColumns.TypeId;

/**
 * The cuDF Parquet reads on the host: each decodes with {@link HostColumns}, applies the checks the
 * cuDF shim applies (same status codes and messages), lays the result out in host memory exactly as
 * the shim lays it out on the device, and copies it to the caller's device buffers on the plan's
 * stream.
 */
final class HostReads {

    private static final int[] WIDTH = { Integer.BYTES, Long.BYTES, Double.BYTES };

    private HostReads() {
    }

    /** {@code array} in host memory of {@code arena} (Arena.allocateFrom is JDK 22+). */
    private static MemorySegment stage(Arena arena, int[] array) {
        MemorySegment segment = arena.allocate(Math.max(1L, (long) array.length * Integer.BYTES), 8);
        MemorySegment.copy(array, 0, segment, ValueLayout.JAVA_INT, 0, array.length);
        return segment;
    }

    private static MemorySegment stage(Arena arena, byte[] array) {
        MemorySegment segment = arena.allocate(Math.max(1L, array.length), 8);
        MemorySegment.copy(array, 0, segment, ValueLayout.JAVA_BYTE, 0, array.length);
        return segment;
    }

    /** {@code tornado_cudf_read_parquet}: one INT32 key and FP64 (or FP32) values, no nulls. */
    static void readParquet(DeviceCopy copy, long stream, String path, int rowGroupStart, int rowGroupCount, int intColumn, int[] doubleColumns, long rows, long outKeys,
            long outValues, int valueWidth) throws IOException {
        int doubleCount = doubleColumns == null ? 0 : doubleColumns.length;
        if (doubleCount > 0 && valueWidth != 4 && valueWidth != 8) {
            throw new Refusal(5, "readParquet: value width must be 4 or 8 bytes, not " + valueWidth);
        }
        if (intColumn < 0 && doubleCount == 0) {
            throw new Refusal(5, "readParquet: no columns requested");
        }
        List<String> schema = HostColumns.schemaNames(path);
        List<String> names = new ArrayList<>();
        if (intColumn >= 0) {
            if (intColumn >= schema.size()) {
                throw new Refusal(6, "readParquet: key column " + intColumn + " is beyond the file's " + schema.size() + " columns");
            }
            names.add(schema.get(intColumn));
        }
        for (int c = 0; c < doubleCount; c++) {
            int index = doubleColumns[c];
            if (index < 0 || index >= schema.size()) {
                throw new Refusal(6, "readParquet: value column " + index + " is beyond the file's " + schema.size() + " columns");
            }
            names.add(schema.get(index));
        }
        Column[] table = HostColumns.read(List.of(path), rowGroupStart, rowGroupCount, names, "readParquet");
        int read = table.length == 0 ? 0 : table[0].rows;
        if (read != rows) {
            throw new Refusal(7, "readParquet: file gave " + read + " rows where the caller sized for " + rows);
        }
        try (Staging staging = new Staging(copy, stream)) {
            Arena arena = staging.arena;
            int column = 0;
            if (intColumn >= 0) {
                Column key = table[column++];
                if (key.type != TypeId.INT32) {
                    throw new Refusal(8, "readParquet: key column is not INT32");
                }
                if (key.nulls != 0) {
                    throw new Refusal(9, "readParquet: key column contains nulls; declare it NOT NULL or use a provider that reads validity masks");
                }
                MemorySegment staged = arena.allocate(rows * Integer.BYTES, 8);
                for (int i = 0; i < rows; i++) {
                    staged.setAtIndex(ValueLayout.JAVA_INT, i, (int) key.longs[i]);
                }
                copy.toDevice(stream, outKeys, staged, rows * Integer.BYTES);
            }
            boolean narrow = valueWidth == 4;
            for (int c = 0; c < doubleCount; c++) {
                Column value = table[column++];
                if (value.type != (narrow ? TypeId.FLOAT32 : TypeId.FLOAT64)) {
                    throw new Refusal(8, "readParquet: value column " + c + " is not " + (narrow ? "FP32" : "FP64")
                            + "; the file's column and the buffer the caller sized must agree, and this reader does not cast between them");
                }
                if (value.nulls != 0) {
                    throw new Refusal(9, "readParquet: value column " + c + " contains nulls; declare it NOT NULL or use a provider that reads validity masks");
                }
                MemorySegment staged = arena.allocate(rows * valueWidth, 8);
                for (int i = 0; i < rows; i++) {
                    if (narrow) {
                        staged.setAtIndex(ValueLayout.JAVA_FLOAT, i, (float) value.doubles[i]);
                    } else {
                        staged.setAtIndex(ValueLayout.JAVA_DOUBLE, i, value.doubles[i]);
                    }
                }
                copy.toDevice(stream, outValues + (long) c * rows * valueWidth, staged, rows * valueWidth);
            }
        }
    }

    /** {@code tornado_cudf_read_parquet_strings}: one STRING column, no nulls; returns the byte count. */
    static long readParquetStrings(DeviceCopy copy, long stream, String path, int rowGroupStart, int rowGroupCount, int column, long rows, long outOffsets, long outChars,
            long charsCapacity) throws IOException {
        List<String> schema = HostColumns.schemaNames(path);
        if (column < 0 || column >= schema.size()) {
            throw new Refusal(6, "readParquetStrings: column " + column + " is beyond the file's " + schema.size() + " columns");
        }
        Column col = HostColumns.read(List.of(path), rowGroupStart, rowGroupCount, List.of(schema.get(column)), "readParquetStrings")[0];
        if (col.rows != rows) {
            throw new Refusal(7, "readParquetStrings: file gave " + col.rows + " rows where the caller sized for " + rows);
        }
        if (col.type != TypeId.STRING) {
            throw new Refusal(8, "readParquetStrings: column " + column + " is not a STRING column");
        }
        if (col.nulls != 0) {
            throw new Refusal(9, "readParquetStrings: the column contains nulls; declare it NOT NULL or use a provider that reads validity masks");
        }
        long bytes = col.chars.length;
        if (bytes > charsCapacity) {
            throw new Refusal(6, "readParquetStrings: the column decodes to " + bytes + " bytes and the caller sized " + charsCapacity);
        }
        try (Staging staging = new Staging(copy, stream)) {
            Arena arena = staging.arena;
            copy.toDevice(stream, outOffsets, stage(arena, col.offsets), (rows + 1) * Integer.BYTES);
            if (bytes > 0) {
                copy.toDevice(stream, outChars, stage(arena, col.chars), bytes);
            }
        }
        return bytes;
    }

    /** {@code tornado_cudf_read_parquet_columns}. */
    static void readParquetColumns(DeviceCopy copy, long stream, String path, int rowGroupStart, int rowGroupCount, int[] columns, int[] kinds, long rows, long stride,
            long outInt32, long outInt64, long outFp64, long outValid, boolean nullable) throws IOException {
        if (rows == 0 && (path == null || path.isEmpty())) {
            return;
        }
        if (path == null || columns == null || kinds == null || columns.length == 0) {
            throw new Refusal(5, "readParquetColumns: null path or empty column list");
        }
        if (rows < 0 || rows > stride) {
            throw new Refusal(5, "readParquetColumns: " + rows + " rows do not fit a stride of " + stride);
        }
        List<String> paths = HostColumns.paths(path);
        if (paths.isEmpty()) {
            throw new Refusal(5, "readParquetColumns: no path");
        }
        if (paths.size() > 1 && rowGroupCount > 0) {
            throw new Refusal(5, "readParquetColumns: a row-group range applies to one file, not to " + paths.size());
        }
        List<String> schema = HostColumns.schemaNames(paths.get(0));
        List<String> names = new ArrayList<>();
        for (int c = 0; c < columns.length; c++) {
            if (columns[c] == -1) {
                if (!nullable) {
                    throw new Refusal(5, "readParquetColumns: an absent column (index -1) reads as nulls, which needs validity requested");
                }
                continue;
            }
            if (columns[c] < 0 || columns[c] >= schema.size()) {
                throw new Refusal(6, "readParquetColumns: column " + columns[c] + " is beyond the file's " + schema.size() + " columns");
            }
            if (kinds[c] < 0 || kinds[c] > 4) {
                throw new Refusal(5, "readParquetColumns: kind " + kinds[c] + " is not 0 (INT32), 1 (INT64), 2 (FP64), 3 (FP32 into FP64) or 4 (DECIMAL into INT64)");
            }
            names.add(schema.get(columns[c]));
        }
        Column[] table = new Column[0];
        if (!names.isEmpty()) {
            table = HostColumns.read(paths, rowGroupStart, rowGroupCount, names, "readParquetColumns");
            if (table[0].rows != rows) {
                throw new Refusal(7, "readParquetColumns: file gave " + table[0].rows + " rows where the caller asked for " + rows);
            }
        }
        long[] base = { outInt32, outInt64, outFp64 };
        int[] slot = { 0, 0, 0 };
        int next = 0;
        int n = (int) rows;
        try (Staging staging = new Staging(copy, stream)) {
            Arena arena = staging.arena;
            for (int c = 0; c < columns.length; c++) {
                if (columns[c] == -1) {
                    int kind = kinds[c] == 3 ? 2 : kinds[c] == 4 ? 1 : kinds[c];
                    if (rows > 0) {
                        copy.toDevice(stream, base[kind] + (long) slot[kind] * stride * WIDTH[kind], arena.allocate(rows * WIDTH[kind], 8), rows * WIDTH[kind]);
                        copy.toDevice(stream, outValid + (long) c * stride, arena.allocate(rows, 8), rows);
                    }
                    slot[kind]++;
                    continue;
                }
                Column col = table[next];
                String name = names.get(next);
                next++;
                boolean widenFloat = kinds[c] == 3;
                boolean decimal = kinds[c] == 4;
                int kind = widenFloat ? 2 : decimal ? 1 : kinds[c];
                TypeId id = col.type;
                boolean narrowInt = !decimal && (id == TypeId.INT8 || id == TypeId.INT16);
                boolean accepted = switch (kind) {
                    case 0 -> id == TypeId.INT32 || id == TypeId.TIMESTAMP_DAYS || narrowInt;
                    case 1 -> decimal ? id == TypeId.DECIMAL32 || id == TypeId.DECIMAL64
                            : id == TypeId.INT64 || id == TypeId.TIMESTAMP_MILLISECONDS || id == TypeId.TIMESTAMP_MICROSECONDS || id == TypeId.TIMESTAMP_NANOSECONDS
                                    || id == TypeId.INT32 || narrowInt;
                    default -> widenFloat ? id == TypeId.FLOAT32 : id == TypeId.FLOAT64 || id == TypeId.FLOAT32;
                };
                if (!accepted) {
                    throw new Refusal(8, "readParquetColumns: column " + columns[c] + " (" + name + ") has cuDF type " + id + ", which is not kind " + kind
                            + "; this reader does not cast");
                }
                if (col.nulls != 0 && !nullable) {
                    throw new Refusal(9, "readParquetColumns: column " + columns[c] + " (" + name + ") contains nulls and validity was not requested");
                }
                if (rows > 0) {
                    MemorySegment staged = arena.allocate(rows * WIDTH[kind], 8);
                    for (int i = 0; i < n; i++) {
                        switch (kind) {
                            case 0 -> staged.setAtIndex(ValueLayout.JAVA_INT, i, (int) col.longs[i]);
                            case 1 -> staged.setAtIndex(ValueLayout.JAVA_LONG, i, col.longs[i]);
                            default -> staged.setAtIndex(ValueLayout.JAVA_DOUBLE, i, col.doubles[i]);
                        }
                    }
                    copy.toDevice(stream, base[kind] + (long) slot[kind] * stride * WIDTH[kind], staged, rows * WIDTH[kind]);
                }
                slot[kind]++;
                if (nullable && rows > 0) {
                    copy.toDevice(stream, outValid + (long) c * stride, stage(arena, col.valid), rows);
                }
            }
        }
    }

    /** {@code tornado_cudf_read_parquet_string_columns}. */
    static void readParquetStringColumns(DeviceCopy copy, long stream, String path, int[] columns, long rows, long stride, long outOffsets, long outChars, long charsStride,
            long outValid, int validBase) throws IOException {
        if (rows == 0 && (path == null || path.isEmpty())) {
            return;
        }
        if (path == null || columns == null || columns.length == 0) {
            throw new Refusal(5, "readParquetStringColumns: null path, buffer or empty column list");
        }
        if (rows < 0 || rows > stride) {
            throw new Refusal(5, "readParquetStringColumns: " + rows + " rows do not fit a stride of " + stride);
        }
        List<String> paths = HostColumns.paths(path);
        if (paths.isEmpty()) {
            throw new Refusal(5, "readParquetStringColumns: no path");
        }
        List<String> schema = HostColumns.schemaNames(paths.get(0));
        List<String> names = new ArrayList<>();
        for (int column : columns) {
            if (column < 0 || column >= schema.size()) {
                throw new Refusal(6, "readParquetStringColumns: column " + column + " is beyond the file's " + schema.size() + " columns");
            }
            names.add(schema.get(column));
        }
        Column[] table = HostColumns.read(paths, 0, 0, names, "readParquetStringColumns");
        if (table[0].rows != rows) {
            throw new Refusal(7, "readParquetStringColumns: files gave " + table[0].rows + " rows where the caller asked for " + rows);
        }
        try (Staging staging = new Staging(copy, stream)) {
            Arena arena = staging.arena;
            for (int c = 0; c < columns.length; c++) {
                Column col = table[c];
                if (col.type != TypeId.STRING) {
                    throw new Refusal(8, "readParquetStringColumns: column " + names.get(c) + " is not a STRING column");
                }
                long bytes = rows == 0 ? 0 : col.chars.length;
                if (bytes > charsStride) {
                    throw new Refusal(6, "readParquetStringColumns: column " + names.get(c) + " decodes to " + bytes + " bytes, beyond the " + charsStride + " a column was sized for");
                }
                if (rows == 0) {
                    continue;
                }
                copy.toDevice(stream, outOffsets + (long) c * (stride + 1) * Integer.BYTES, stage(arena, col.offsets), (rows + 1) * Integer.BYTES);
                if (bytes > 0) {
                    copy.toDevice(stream, outChars + (long) c * charsStride, stage(arena, col.chars), bytes);
                }
                if (outValid != 0) {
                    copy.toDevice(stream, outValid + (long) (validBase + c) * stride, stage(arena, col.valid), rows);
                } else if (col.nulls != 0) {
                    throw new Refusal(9, "readParquetStringColumns: column " + names.get(c) + " contains nulls and no validity buffer was given");
                }
            }
        }
    }
}
