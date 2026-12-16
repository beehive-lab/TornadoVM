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
package uk.ac.manchester.tornado.portable.parquet.hardwood;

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
import uk.ac.manchester.tornado.portable.parquet.HostColumns.Column;
import uk.ac.manchester.tornado.portable.parquet.HostColumns.Refusal;
import uk.ac.manchester.tornado.portable.parquet.HostColumns.StringSink;
import uk.ac.manchester.tornado.portable.parquet.HostColumns.TypeId;
import uk.ac.manchester.tornado.portable.parquet.HostReader;

/**
 * The host tier's reads through Hardwood, which decodes a read's pages in parallel into typed
 * arrays. It runs in a module layer of its own with Hardwood and its codecs ({@code HostReaders}),
 * so none of them is visible to an application.
 */
public final class HardwoodReader implements HostReader {

    /** Total rows, row groups and top-level columns, as {@code Cudf.parquetMetadata}. */
    @Override
    public long[] metadata(String path) throws IOException {
        try (ParquetFileReader reader = hardwood(path)) {
            FileMetaData meta = reader.getFileMetaData();
            return new long[] { meta.numRows(), meta.rowGroups().size(), reader.getFileSchema().getRootNode().children().size() };
        }
    }

    /** The rows of each row group, as {@code Cudf.parquetRowGroupRows}. */
    @Override
    public long[] rowGroupRows(String path, int capacity) throws IOException {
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
    @Override
    public List<String> schemaNames(String path) throws IOException {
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
    private static ParquetFileReader hardwood(String path) throws IOException {
        return ParquetFileReader.open(InputFile.of(Path.of(path)), Shared.CONTEXT);
    }

    /**
     * The cuDF type libcudf reads a top-level field as, with a decimal's scale in {@code scale[0]}:
     * the classification of the parquet-java reader, over Hardwood's schema.
     */
    private static TypeId classify(FileSchema schema, String name, int[] scale) {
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

    @Override
    public Column[] readFile(String path, int rowGroupStart, int rowGroupCount, List<String> names, String what) throws IOException {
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
}
