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
import java.lang.reflect.Constructor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

import org.apache.parquet.ParquetReadOptions;
import org.apache.parquet.bytes.HeapByteBufferAllocator;
import org.apache.parquet.column.ColumnDescriptor;
import org.apache.parquet.column.ColumnReader;
import org.apache.parquet.column.impl.ColumnReadStoreImpl;
import org.apache.parquet.column.page.PageReadStore;
import org.apache.parquet.conf.PlainParquetConfiguration;
import org.apache.parquet.filter2.compat.FilterCompat;
import org.apache.parquet.format.converter.ParquetMetadataConverter;
import org.apache.parquet.hadoop.ParquetFileReader;
import org.apache.parquet.hadoop.metadata.BlockMetaData;
import org.apache.parquet.io.LocalInputFile;
import org.apache.parquet.io.api.Binary;
import org.apache.parquet.io.api.Converter;
import org.apache.parquet.io.api.GroupConverter;
import org.apache.parquet.io.api.PrimitiveConverter;
import org.apache.parquet.schema.LogicalTypeAnnotation;
import org.apache.parquet.schema.MessageType;
import org.apache.parquet.schema.PrimitiveType;
import org.apache.parquet.schema.Type;

/**
 * Decodes columns of Parquet files on the host into Java arrays, with the column types libcudf
 * would give them, so that tier C can apply the same checks the cuDF shim applies to cuDF's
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

    private static final Constructor<?> READ_OPTIONS = readOptionsConstructor();

    private HostColumns() {
    }

    /**
     * {@code ParquetReadOptions}' builders consult Hadoop (through {@code ParquetInputFormat}) even
     * when given a Hadoop-free configuration, so the options are built through the constructor the
     * builders call, with every filter off and {@link HostCodecs}. Pinned to the parquet-java version
     * this module shades, whose constructor has these 18 parameters.
     */
    private static Constructor<?> readOptionsConstructor() {
        for (Constructor<?> c : ParquetReadOptions.class.getDeclaredConstructors()) {
            if (c.getParameterCount() == 18) {
                c.setAccessible(true);
                return c;
            }
        }
        throw new IllegalStateException("tier C: this parquet-java has no 18-argument ParquetReadOptions constructor; it shades 1.16.0");
    }

    static ParquetFileReader open(String path) throws IOException {
        ParquetReadOptions options;
        try {
            options = (ParquetReadOptions) READ_OPTIONS.newInstance(false, false, false, false, false, false, false, false, false, FilterCompat.NOOP,
                    ParquetMetadataConverter.NO_FILTER, HostCodecs.INSTANCE, new HeapByteBufferAllocator(), 8 << 20, new HashMap<String, String>(), null, null,
                    new PlainParquetConfiguration());
        } catch (ReflectiveOperationException e) {
            throw new IOException("tier C: cannot build parquet read options", e);
        }
        return ParquetFileReader.open(new LocalInputFile(Path.of(path)), options);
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
        try (ParquetFileReader reader = open(path)) {
            long rows = 0;
            for (BlockMetaData block : reader.getRowGroups()) {
                rows += block.getRowCount();
            }
            return new long[] { rows, reader.getRowGroups().size(), reader.getFileMetaData().getSchema().getFieldCount() };
        }
    }

    /** The rows of each row group, as {@code Cudf.parquetRowGroupRows}. */
    static long[] rowGroupRows(String path, int capacity) throws IOException {
        try (ParquetFileReader reader = open(path)) {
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
    static List<String> schemaNames(String path) throws IOException {
        try (ParquetFileReader reader = open(path)) {
            List<String> names = new ArrayList<>();
            for (Type field : reader.getFileMetaData().getSchema().getFields()) {
                names.add(field.getName());
            }
            return names;
        }
    }

    /** The cuDF type libcudf reads a Parquet column as, with a decimal's scale in {@code scale[0]}. */
    static TypeId classify(Type field, int[] scale) {
        if (!field.isPrimitive() || field.isRepetition(Type.Repetition.REPEATED)) {
            return TypeId.UNSUPPORTED;
        }
        PrimitiveType p = field.asPrimitiveType();
        LogicalTypeAnnotation logical = p.getLogicalTypeAnnotation();
        if (logical instanceof LogicalTypeAnnotation.DecimalLogicalTypeAnnotation decimal) {
            scale[0] = decimal.getScale();
            return switch (p.getPrimitiveTypeName()) {
                case INT32 -> TypeId.DECIMAL32;
                case INT64 -> TypeId.DECIMAL64;
                default -> TypeId.UNSUPPORTED; // FIXED_LEN_BYTE_ARRAY and BINARY decimals are refused
            };
        }
        return switch (p.getPrimitiveTypeName()) {
            case BOOLEAN -> TypeId.BOOL8;
            case INT32 -> {
                if (logical == null) {
                    yield TypeId.INT32;
                }
                if (logical instanceof LogicalTypeAnnotation.DateLogicalTypeAnnotation) {
                    yield TypeId.TIMESTAMP_DAYS;
                }
                if (logical instanceof LogicalTypeAnnotation.IntLogicalTypeAnnotation i && i.isSigned()) {
                    yield i.getBitWidth() == 8 ? TypeId.INT8 : i.getBitWidth() == 16 ? TypeId.INT16 : TypeId.INT32;
                }
                yield TypeId.UNSUPPORTED;
            }
            case INT64 -> {
                if (logical == null || logical instanceof LogicalTypeAnnotation.IntLogicalTypeAnnotation i && i.isSigned()) {
                    yield TypeId.INT64;
                }
                if (logical instanceof LogicalTypeAnnotation.TimestampLogicalTypeAnnotation ts) {
                    yield switch (ts.getUnit()) {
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
            case BINARY -> logical == null || logical instanceof LogicalTypeAnnotation.StringLogicalTypeAnnotation
                    || logical instanceof LogicalTypeAnnotation.EnumLogicalTypeAnnotation || logical instanceof LogicalTypeAnnotation.JsonLogicalTypeAnnotation ? TypeId.STRING
                    : TypeId.UNSUPPORTED;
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
        try (ParquetFileReader reader = open(path)) {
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
                TypeId type = classify(field, scale);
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
