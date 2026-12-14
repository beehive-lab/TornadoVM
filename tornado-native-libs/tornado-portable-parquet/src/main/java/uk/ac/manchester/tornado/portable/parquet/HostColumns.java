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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Decodes columns of Parquet files on the host into Java arrays ({@link HostReader}), with the
 * column types libcudf would give them, so that tier C can apply the same checks the cuDF shim applies to cuDF's
 * columns. Several files are one table, their rows concatenated; a column whose type differs
 * between files is widened to the widest of them when they are all integers or all floats, and
 * refused otherwise, as the shim's {@code read_sources} does.
 */
public final class HostColumns {

    /** The cuDF type a column is read as. */
    public enum TypeId {
        BOOL8, INT8, INT16, INT32, INT64, TIMESTAMP_DAYS, TIMESTAMP_MILLISECONDS, TIMESTAMP_MICROSECONDS, TIMESTAMP_NANOSECONDS, FLOAT32, FLOAT64, DECIMAL32, DECIMAL64,
        STRING, UNSUPPORTED;

        public boolean isIntegral() {
            return this == INT8 || this == INT16 || this == INT32 || this == INT64;
        }

        public boolean isFloat() {
            return this == FLOAT32 || this == FLOAT64;
        }

        public int size() {
            return switch (this) {
                case BOOL8, INT8 -> 1;
                case INT16 -> 2;
                case INT32, FLOAT32, DECIMAL32, TIMESTAMP_DAYS -> 4;
                default -> 8;
            };
        }
    }

    /**
     * One column of a read. Integers, timestamps and decimals (unscaled) are in {@link #longs};
     * floats in {@link #doubles}, a FLOAT32 widened exactly; strings in {@link #offsets} and
     * {@link #chars} as cuDF lays them out, a null an empty string. {@link #valid} has one byte a
     * row, 1 for a value, and a null's payload is 0.
     */
    public static final class Column {
        public final String name;
        public TypeId type;
        public int scale;
        public final int rows;
        public long[] longs;
        public double[] doubles;
        public int[] offsets;
        public byte[] chars;
        public final byte[] valid;
        public int nulls;

        public Column(String name, TypeId type, int scale, int rows) {
            this.name = name;
            this.type = type;
            this.scale = scale;
            this.rows = rows;
            this.valid = new byte[rows];
            if (type == TypeId.STRING) {
                offsets = new int[rows + 1];
                chars = new byte[0];
            } else if (type.isFloat()) {
                doubles = new double[rows];
            } else {
                longs = new long[rows];
            }
        }
    }

    /** A refusal, with the status the cuDF shim returns for it. */
    public static final class Refusal extends RuntimeException {
        public final int status;

        public Refusal(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private HostColumns() {
    }

    /** Paths one a line, empty lines skipped, as the shim splits them. */
    static List<String> paths(String all) {
        List<String> paths = new ArrayList<>();
        for (String line : all.split("\n", -1)) {
            if (!line.isEmpty()) {
                paths.add(line);
            }
        }
        return paths;
    }

    /** Total rows, row groups and top-level columns, as {@code Cudf.parquetMetadata}. */
    static long[] metadata(String path) throws IOException {
        return HostReaders.reader().metadata(path);
    }

    /** The rows of each row group, as {@code Cudf.parquetRowGroupRows}. */
    static long[] rowGroupRows(String path, int capacity) throws IOException {
        return HostReaders.reader().rowGroupRows(path, capacity);
    }

    /** The top-level column names of a file's schema, by index. */
    static List<String> schemaNames(String path) throws IOException {
        return HostReaders.reader().schemaNames(path);
    }

    /**
     * The named columns of {@code paths}, as one table. A row-group range ({@code rowGroupCount > 0})
     * applies to a single file; the caller checks that.
     */
    static Column[] read(List<String> paths, int rowGroupStart, int rowGroupCount, List<String> names, String what) throws IOException {
        List<Column[]> parts = new ArrayList<>();
        for (String path : paths) {
            parts.add(HostReaders.reader().readFile(path, rowGroupStart, rowGroupCount, names, what));
        }
        if (parts.size() == 1) {
            return parts.get(0);
        }
        Column[] table = new Column[names.size()];
        for (int c = 0; c < names.size(); c++) {
            table[c] = concatenate(parts, c, what);
        }
        return table;
    }

    /** A growable byte blob for a string column, with its offsets. */
    public static final class StringSink {
        public final int[] offsets;
        public byte[] bytes = new byte[1 << 16];
        public int size;

        public StringSink(int rows) {
            offsets = new int[rows + 1];
        }

        public void add(int row, byte[] value, int offset, int length) {
            if (size + length > bytes.length) {
                long grown = Math.max((long) bytes.length * 2, (long) size + length);
                if (grown > Integer.MAX_VALUE - 8) {
                    throw new Refusal(2, "string column exceeds 2 GB");
                }
                bytes = Arrays.copyOf(bytes, (int) grown);
            }
            System.arraycopy(value, offset, bytes, size, length);
            size += length;
            offsets[row + 1] = size;
        }

        public void addNull(int row) {
            offsets[row + 1] = size;
        }
    }

    /**
     * Column {@code c} of every part, concatenated and widened to the widest of the parts' types
     * when they are all integers or all floats; any other difference is refused.
     */
    private static Column concatenate(List<Column[]> parts, int c, String what) {
        Column first = parts.get(0)[c];
        TypeId type = first.type;
        int scale = first.scale;
        long rows = 0;
        for (Column[] part : parts) {
            Column other = part[c];
            rows += other.rows;
            if (other.type == type && other.scale == scale) {
                continue;
            }
            boolean integers = type.isIntegral() && other.type.isIntegral();
            boolean floats = type.isFloat() && other.type.isFloat();
            if (!integers && !floats) {
                throw new Refusal(2, what + ": column " + first.name + " has types in the files that do not widen to one another");
            }
            if (other.type.size() > type.size()) {
                type = other.type;
            }
        }
        if (rows > Integer.MAX_VALUE) {
            throw new Refusal(2, what + ": " + rows + " rows exceed what one read holds");
        }
        Column out = new Column(first.name, type, scale, (int) rows);
        int row = 0;
        long charBytes = 0;
        for (Column[] part : parts) {
            charBytes += part[c].type == TypeId.STRING ? part[c].chars.length : 0;
        }
        if (type == TypeId.STRING) {
            if (charBytes > Integer.MAX_VALUE - 8) {
                throw new Refusal(2, what + ": column " + first.name + " exceeds 2 GB of strings");
            }
            out.chars = new byte[(int) charBytes];
        }
        int charBase = 0;
        for (Column[] part : parts) {
            Column p = part[c];
            System.arraycopy(p.valid, 0, out.valid, row, p.rows);
            out.nulls += p.nulls;
            if (type == TypeId.STRING) {
                System.arraycopy(p.chars, 0, out.chars, charBase, p.chars.length);
                for (int i = 0; i < p.rows; i++) {
                    out.offsets[row + i + 1] = charBase + p.offsets[i + 1];
                }
                charBase += p.chars.length;
            } else if (type.isFloat()) {
                System.arraycopy(p.doubles, 0, out.doubles, row, p.rows);
            } else {
                System.arraycopy(p.longs, 0, out.longs, row, p.rows);
            }
            row += p.rows;
        }
        return out;
    }
}
