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
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import dev.hardwood.HardwoodContext;
import dev.hardwood.InputFile;
import dev.hardwood.Validity;
import dev.hardwood.metadata.ColumnChunk;
import dev.hardwood.metadata.FileMetaData;
import dev.hardwood.metadata.LogicalType;
import dev.hardwood.metadata.RepetitionType;
import dev.hardwood.metadata.RowGroup;
import dev.hardwood.reader.BinaryValues;
import dev.hardwood.reader.ColumnReader;
import dev.hardwood.reader.ColumnReaders;
import dev.hardwood.reader.ParquetFileReader;
import dev.hardwood.reader.RowGroupPredicate;
import dev.hardwood.schema.ColumnProjection;
import dev.hardwood.schema.ColumnSchema;
import dev.hardwood.schema.FileSchema;
import dev.hardwood.schema.SchemaNode;

/**
 * Decodes columns of Parquet files on the host into Java arrays, through Hardwood, with the column
 * types libcudf would give them, so that tier C can apply the same checks the cuDF shim applies to cuDF's
 * columns. Several files are one table, their rows concatenated; a column whose type differs
 * between files is widened to the widest of them when they are all integers or all floats, and
 * refused otherwise, as the shim's {@code read_sources} does.
 */
final class HostColumns {

    /** The cuDF type a column is read as. */
    enum TypeId {
        BOOL8, INT8, INT16, INT32, INT64, TIMESTAMP_DAYS, TIMESTAMP_MILLISECONDS, TIMESTAMP_MICROSECONDS, TIMESTAMP_NANOSECONDS, FLOAT32, FLOAT64, DECIMAL32, DECIMAL64,
        STRING, UNSUPPORTED;

        boolean isIntegral() {
            return this == INT8 || this == INT16 || this == INT32 || this == INT64;
        }

        boolean isFloat() {
            return this == FLOAT32 || this == FLOAT64;
        }

        int size() {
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
    static final class Column {
        final String name;
        TypeId type;
        int scale;
        final int rows;
        long[] longs;
        double[] doubles;
        int[] offsets;
        byte[] chars;
        final byte[] valid;
        int nulls;

        Column(String name, TypeId type, int scale, int rows) {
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
    static final class Refusal extends RuntimeException {
        final int status;

        Refusal(int status, String message) {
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
        try (ParquetFileReader reader = hardwood(path)) {
            FileMetaData meta = reader.getFileMetaData();
            return new long[] { meta.numRows(), meta.rowGroups().size(), reader.getFileSchema().getRootNode().children().size() };
        }
    }

    /** The rows of each row group, as {@code Cudf.parquetRowGroupRows}. */
    static long[] rowGroupRows(String path, int capacity) throws IOException {
        try (ParquetFileReader reader = hardwood(path)) {
            List<RowGroup> groups = reader.getFileMetaData().rowGroups();
            if (capacity < groups.size()) {
                throw new Refusal(6, "parquetRowGroupRows: capacity " + capacity + " is smaller than the row-group count " + groups.size());
            }
            long[] rows = new long[capacity];
            for (int i = 0; i < groups.size(); i++) {
                rows[i] = groups.get(i).numRows();
            }
            return rows;
        }
    }

    /** The top-level column names of a file's schema, by index. */
    static List<String> schemaNames(String path) throws IOException {
        try (ParquetFileReader reader = hardwood(path)) {
            List<String> names = new ArrayList<>();
            for (SchemaNode field : reader.getFileSchema().getRootNode().children()) {
                names.add(field.name());
            }
            return names;
        }
    }

    /**
     * The context every host read shares: its pool decodes the pages of a read in parallel, and
     * its threads are daemons, so it lives as long as the JVM.
     */
    private static final class Shared {
        static final HardwoodContext CONTEXT = HardwoodContext.create();
    }

    /** A Hardwood reader of the file at {@code path}, on the shared context. */
    static ParquetFileReader hardwood(String path) throws IOException {
        return ParquetFileReader.open(InputFile.of(Path.of(path)), Shared.CONTEXT);
    }

    /**
     * The cuDF type libcudf reads a top-level field as, with a decimal's scale in {@code scale[0]}:
     * {@link ParquetJava#classify} over Hardwood's schema.
     */
    static TypeId classify(FileSchema schema, String name, int[] scale) {
        SchemaNode node = schema.getField(name);
        if (!(node instanceof SchemaNode.PrimitiveNode)) {
            return TypeId.UNSUPPORTED;
        }
        ColumnSchema column = schema.getColumn(name);
        if (column.repetitionType() == RepetitionType.REPEATED) {
            return TypeId.UNSUPPORTED;
        }
        LogicalType logical = column.logicalType();
        if (logical instanceof LogicalType.DecimalType decimal) {
            scale[0] = decimal.scale();
            return switch (column.type()) {
                case INT32 -> TypeId.DECIMAL32;
                case INT64 -> TypeId.DECIMAL64;
                default -> TypeId.UNSUPPORTED; // FIXED_LEN_BYTE_ARRAY and BINARY decimals are refused
            };
        }
        return switch (column.type()) {
            case BOOLEAN -> TypeId.BOOL8;
            case INT32 -> {
                if (logical == null) {
                    yield TypeId.INT32;
                }
                if (logical instanceof LogicalType.DateType) {
                    yield TypeId.TIMESTAMP_DAYS;
                }
                if (logical instanceof LogicalType.IntType i && i.isSigned()) {
                    yield i.bitWidth() == 8 ? TypeId.INT8 : i.bitWidth() == 16 ? TypeId.INT16 : TypeId.INT32;
                }
                yield TypeId.UNSUPPORTED;
            }
            case INT64 -> {
                if (logical == null || logical instanceof LogicalType.IntType i && i.isSigned()) {
                    yield TypeId.INT64;
                }
                if (logical instanceof LogicalType.TimestampType ts) {
                    yield switch (ts.unit()) {
                        case MILLIS -> TypeId.TIMESTAMP_MILLISECONDS;
                        case MICROS -> TypeId.TIMESTAMP_MICROSECONDS;
                        case NANOS -> TypeId.TIMESTAMP_NANOSECONDS;
                    };
                }
                yield TypeId.UNSUPPORTED;
            }
            case INT96 -> TypeId.TIMESTAMP_NANOSECONDS;
            case FLOAT -> TypeId.FLOAT32;
            case DOUBLE -> TypeId.FLOAT64;
            case BYTE_ARRAY -> logical == null || logical instanceof LogicalType.StringType || logical instanceof LogicalType.EnumType
                    || logical instanceof LogicalType.JsonType ? TypeId.STRING : TypeId.UNSUPPORTED;
            default -> TypeId.UNSUPPORTED;
        };
    }

    /**
     * The named columns of {@code paths}, as one table. A row-group range ({@code rowGroupCount > 0})
     * applies to a single file; the caller checks that.
     */
    static Column[] read(List<String> paths, int rowGroupStart, int rowGroupCount, List<String> names, String what) throws IOException {
        List<Column[]> parts = new ArrayList<>();
        for (String path : paths) {
            parts.add(readFile(path, rowGroupStart, rowGroupCount, names, what));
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

    private static Column[] readFile(String path, int rowGroupStart, int rowGroupCount, List<String> names, String what) throws IOException {
        try (ParquetFileReader reader = hardwood(path)) {
            FileSchema schema = reader.getFileSchema();
            List<RowGroup> groups = reader.getFileMetaData().rowGroups();
            int first = rowGroupCount > 0 ? rowGroupStart : 0;
            int count = rowGroupCount > 0 ? rowGroupCount : groups.size();
            if (first < 0 || first + count > groups.size()) {
                throw new Refusal(2, what + ": row groups " + first + ".." + (first + count - 1) + " are beyond the file's " + groups.size());
            }
            long total = 0;
            for (int g = first; g < first + count; g++) {
                total += groups.get(g).numRows();
            }
            if (total > Integer.MAX_VALUE) {
                throw new Refusal(2, what + ": " + total + " rows exceed what one read holds");
            }
            int rows = (int) total;

            Column[] columns = new Column[names.size()];
            List<String> projected = new ArrayList<>();
            for (int c = 0; c < names.size(); c++) {
                String name = names.get(c);
                if (!schemaNamesOf(schema).contains(name)) {
                    throw new Refusal(2, what + ": " + path + " has no column " + name);
                }
                int[] scale = new int[1];
                TypeId type = classify(schema, name, scale);
                columns[c] = new Column(name, type, scale[0], rows);
                if (type != TypeId.UNSUPPORTED && !projected.contains(name)) {
                    projected.add(name);
                }
            }
            if (projected.isEmpty() || rows == 0) {
                return columns;
            }
            StringSink[] strings = new StringSink[names.size()];
            for (int c = 0; c < names.size(); c++) {
                if (columns[c].type == TypeId.STRING) {
                    strings[c] = new StringSink(rows);
                }
            }
            // a row group is read when its midpoint lies in the byte range; row groups follow one another
            // in the file, so the range from the first's start to the next one's start holds exactly them
            long from = start(groups.get(first));
            long to = first + count < groups.size() ? start(groups.get(first + count)) : Long.MAX_VALUE;
            try (ColumnReaders readers = reader.buildColumnReaders(ColumnProjection.columns(projected.toArray(String[]::new)))
                    .filter(RowGroupPredicate.byteRange(from, to)).build()) {
                int row = 0;
                while (readers.nextBatch()) {
                    int n = readers.getRecordCount();
                    for (int c = 0; c < names.size(); c++) {
                        if (columns[c].type != TypeId.UNSUPPORTED) {
                            decode(readers.getColumnReader(names.get(c)), columns[c], row, n, strings[c]);
                        }
                    }
                    row += n;
                }
                if (row != rows) {
                    throw new Refusal(2, what + ": " + path + " gave " + row + " rows where its row groups hold " + rows);
                }
            }
            for (int c = 0; c < names.size(); c++) {
                if (strings[c] != null) {
                    columns[c].offsets = strings[c].offsets;
                    columns[c].chars = Arrays.copyOf(strings[c].bytes, strings[c].size);
                }
            }
            return columns;
        }
    }

    /** Where a row group's bytes start: its first column chunk in the file. */
    private static long start(RowGroup group) {
        long start = Long.MAX_VALUE;
        for (ColumnChunk chunk : group.columns()) {
            start = Math.min(start, chunk.chunkStartOffset());
        }
        return start;
    }

    private static List<String> schemaNamesOf(FileSchema schema) {
        List<String> names = new ArrayList<>();
        for (SchemaNode field : schema.getRootNode().children()) {
            names.add(field.name());
        }
        return names;
    }

    /** A growable byte blob for a string column, with its offsets. */
    private static final class StringSink {
        final int[] offsets;
        byte[] bytes = new byte[1 << 16];
        int size;

        StringSink(int rows) {
            offsets = new int[rows + 1];
        }

        void add(int row, byte[] value, int offset, int length) {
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

        void addNull(int row) {
            offsets[row + 1] = size;
        }
    }

    /** Copies a batch of {@code rows} values of {@code reader} to rows {@code base..} of {@code column}; a null's payload is 0. */
    private static void decode(ColumnReader reader, Column column, int base, int rows, StringSink strings) {
        Validity validity = reader.getLeafValidity();
        for (int i = 0; i < rows; i++) {
            if (validity.isNull(i)) {
                column.nulls++;
            } else {
                column.valid[base + i] = 1;
            }
        }
        switch (column.type) {
            case STRING -> {
                BinaryValues values = reader.getBinaryValues();
                for (int i = 0; i < rows; i++) {
                    if (column.valid[base + i] == 0) {
                        strings.addNull(base + i);
                    } else {
                        strings.add(base + i, values.buffer(i), values.start(i), values.length(i));
                    }
                }
            }
            case FLOAT32 -> {
                float[] values = reader.getFloats();
                for (int i = 0; i < rows; i++) {
                    column.doubles[base + i] = values[i];
                }
            }
            case FLOAT64 -> System.arraycopy(reader.getDoubles(), 0, column.doubles, base, rows);
            case BOOL8 -> {
                boolean[] values = reader.getBooleans();
                for (int i = 0; i < rows; i++) {
                    column.longs[base + i] = values[i] ? 1 : 0;
                }
            }
            default -> decodeIntegral(reader, column, base, rows);
        }
    }

    private static void decodeIntegral(ColumnReader reader, Column column, int base, int rows) {
        switch (reader.getColumnSchema().type()) {
            case INT32 -> {
                int[] values = reader.getInts();
                for (int i = 0; i < rows; i++) {
                    column.longs[base + i] = values[i];
                }
            }
            case INT96 -> {
                BinaryValues values = reader.getBinaryValues();
                for (int i = 0; i < rows; i++) {
                    if (column.valid[base + i] != 0) {
                        column.longs[base + i] = int96ToEpochNanos(values.buffer(i), values.start(i));
                    }
                }
            }
            default -> System.arraycopy(reader.getLongs(), 0, column.longs, base, rows);
        }
    }

    /** Julian day and nanoseconds of the day, little-endian at {@code offset}, to nanoseconds since the epoch. */
    private static long int96ToEpochNanos(byte[] value, int offset) {
        ByteBuffer bytes = ByteBuffer.wrap(value, offset, 12).order(ByteOrder.LITTLE_ENDIAN);
        long nanosOfDay = bytes.getLong();
        int julianDay = bytes.getInt();
        return (julianDay - 2_440_588L) * 86_400_000_000_000L + nanosOfDay;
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
