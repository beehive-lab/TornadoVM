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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.apache.parquet.column.ColumnDescriptor;
import org.apache.parquet.column.ColumnReader;
import org.apache.parquet.column.impl.ColumnReadStoreImpl;
import org.apache.parquet.column.page.PageReadStore;
import org.apache.parquet.hadoop.ParquetFileReader;
import org.apache.parquet.hadoop.metadata.BlockMetaData;
import org.apache.parquet.io.api.Binary;
import org.apache.parquet.io.api.Converter;
import org.apache.parquet.io.api.GroupConverter;
import org.apache.parquet.io.api.PrimitiveConverter;
import org.apache.parquet.schema.MessageType;
import org.apache.parquet.schema.PrimitiveType;
import org.apache.parquet.schema.Type;

import uk.ac.manchester.tornado.portable.parquet.HostColumns.Column;
import uk.ac.manchester.tornado.portable.parquet.HostColumns.Refusal;
import uk.ac.manchester.tornado.portable.parquet.HostColumns.StringSink;
import uk.ac.manchester.tornado.portable.parquet.HostColumns.TypeId;

/**
 * The host tier's reads through parquet-java's record-level column readers, value by value: the
 * reader when the SDK carries no Hardwood layer ({@code HostReaders}).
 */
final class ParquetJavaReader implements HostReader {

    /** Total rows, row groups and top-level columns, as {@code Cudf.parquetMetadata}. */
    @Override
    public long[] metadata(String path) throws IOException {
        try (ParquetFileReader reader = ParquetJava.open(path)) {
            long rows = 0;
            for (BlockMetaData block : reader.getRowGroups()) {
                rows += block.getRowCount();
            }
            return new long[] { rows, reader.getRowGroups().size(), reader.getFileMetaData().getSchema().getFieldCount() };
        }
    }

    /** The rows of each row group, as {@code Cudf.parquetRowGroupRows}. */
    @Override
    public long[] rowGroupRows(String path, int capacity) throws IOException {
        try (ParquetFileReader reader = ParquetJava.open(path)) {
            List<BlockMetaData> blocks = reader.getRowGroups();
            if (capacity < blocks.size()) {
                throw new Refusal(6, "parquetRowGroupRows: capacity " + capacity + " is smaller than the row-group count " + blocks.size());
            }
            long[] rows = new long[capacity];
            for (int i = 0; i < blocks.size(); i++) {
                rows[i] = blocks.get(i).getRowCount();
            }
            return rows;
        }
    }

    /** The top-level column names of a file's schema, by index. */
    @Override
    public List<String> schemaNames(String path) throws IOException {
        try (ParquetFileReader reader = ParquetJava.open(path)) {
            List<String> names = new ArrayList<>();
            for (Type field : reader.getFileMetaData().getSchema().getFields()) {
                names.add(field.getName());
            }
            return names;
        }
    }

    @Override
    public Column[] readFile(String path, int rowGroupStart, int rowGroupCount, List<String> names, String what) throws IOException {
        try (ParquetFileReader reader = ParquetJava.open(path)) {
            MessageType schema = reader.getFileMetaData().getSchema();
            List<BlockMetaData> blocks = reader.getRowGroups();
            int first = rowGroupCount > 0 ? rowGroupStart : 0;
            int count = rowGroupCount > 0 ? rowGroupCount : blocks.size();
            if (first < 0 || first + count > blocks.size()) {
                throw new Refusal(2, what + ": row groups " + first + ".." + (first + count - 1) + " are beyond the file's " + blocks.size());
            }
            long total = 0;
            for (int g = first; g < first + count; g++) {
                total += blocks.get(g).getRowCount();
            }
            if (total > Integer.MAX_VALUE) {
                throw new Refusal(2, what + ": " + total + " rows exceed what one read holds");
            }
            int rows = (int) total;

            Column[] columns = new Column[names.size()];
            ColumnDescriptor[] descriptors = new ColumnDescriptor[names.size()];
            List<Type> projected = new ArrayList<>();
            for (int c = 0; c < names.size(); c++) {
                String name = names.get(c);
                if (!schema.containsField(name)) {
                    throw new Refusal(2, what + ": " + path + " has no column " + name);
                }
                Type field = schema.getType(name);
                int[] scale = new int[1];
                TypeId type = ParquetJava.classify(field, scale);
                columns[c] = new Column(name, type, scale[0], rows);
                if (type != TypeId.UNSUPPORTED) {
                    descriptors[c] = schema.getColumnDescription(new String[] { name });
                    if (!projected.contains(field)) {
                        projected.add(field);
                    }
                }
            }
            MessageType projection = new MessageType(schema.getName(), projected);
            reader.setRequestedSchema(projection);
            String createdBy = reader.getFileMetaData().getCreatedBy();
            GroupConverter sink = new GroupConverter() {
                @Override
                public Converter getConverter(int fieldIndex) {
                    return new PrimitiveConverter() {
                    };
                }

                @Override
                public void start() {
                }

                @Override
                public void end() {
                }
            };
            StringSink[] strings = new StringSink[names.size()];
            int row = 0;
            for (int g = first; g < first + count; g++) {
                PageReadStore pages = reader.readRowGroup(g);
                int groupRows = (int) pages.getRowCount();
                ColumnReadStoreImpl store = new ColumnReadStoreImpl(pages, sink, projection, createdBy);
                for (int c = 0; c < names.size(); c++) {
                    if (descriptors[c] == null) {
                        continue;
                    }
                    if (columns[c].type == TypeId.STRING && strings[c] == null) {
                        strings[c] = new StringSink(rows);
                    }
                    decode(store.getColumnReader(descriptors[c]), descriptors[c].getMaxDefinitionLevel(), columns[c], row, groupRows, strings[c]);
                }
                row += groupRows;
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

    private static void decode(ColumnReader reader, int maxDefinition, Column column, int base, int rows, StringSink strings) {
        PrimitiveType.PrimitiveTypeName physical = reader.getDescriptor().getPrimitiveType().getPrimitiveTypeName();
        for (int i = 0; i < rows; i++) {
            int row = base + i;
            boolean present = reader.getCurrentDefinitionLevel() == maxDefinition;
            if (!present) {
                column.nulls++;
                if (strings != null) {
                    strings.addNull(row);
                }
                reader.consume();
                continue;
            }
            column.valid[row] = 1;
            switch (column.type) {
                case STRING -> {
                    Binary value = reader.getBinary();
                    ByteBuffer buffer = value.toByteBuffer();
                    if (buffer.hasArray()) {
                        strings.add(row, buffer.array(), buffer.arrayOffset() + buffer.position(), buffer.remaining());
                    } else {
                        byte[] copy = value.getBytes();
                        strings.add(row, copy, 0, copy.length);
                    }
                }
                case FLOAT32 -> column.doubles[row] = reader.getFloat();
                case FLOAT64 -> column.doubles[row] = reader.getDouble();
                case BOOL8 -> column.longs[row] = reader.getBoolean() ? 1 : 0;
                default -> {
                    if (physical == PrimitiveType.PrimitiveTypeName.INT32) {
                        column.longs[row] = reader.getInteger();
                    } else if (physical == PrimitiveType.PrimitiveTypeName.INT96) {
                        column.longs[row] = int96ToEpochNanos(reader.getBinary());
                    } else {
                        column.longs[row] = reader.getLong();
                    }
                }
            }
            reader.consume();
        }
    }

    /** Julian day and nanoseconds of the day, little-endian, to nanoseconds since the epoch. */
    private static long int96ToEpochNanos(Binary value) {
        ByteBuffer bytes = value.toByteBuffer().order(ByteOrder.LITTLE_ENDIAN);
        long nanosOfDay = bytes.getLong();
        int julianDay = bytes.getInt();
        return (julianDay - 2_440_588L) * 86_400_000_000_000L + nanosOfDay;
    }
}
