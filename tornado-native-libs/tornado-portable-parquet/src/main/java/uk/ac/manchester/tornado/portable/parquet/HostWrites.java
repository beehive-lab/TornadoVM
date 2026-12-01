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
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Path;
import java.util.HashMap;

import org.apache.parquet.conf.ParquetConfiguration;
import org.apache.parquet.conf.PlainParquetConfiguration;
import org.apache.parquet.hadoop.ParquetFileWriter;
import org.apache.parquet.hadoop.ParquetWriter;
import org.apache.parquet.hadoop.api.WriteSupport;
import org.apache.parquet.hadoop.metadata.CompressionCodecName;
import org.apache.parquet.io.LocalOutputFile;
import org.apache.parquet.io.OutputFile;
import org.apache.parquet.io.api.Binary;
import org.apache.parquet.io.api.RecordConsumer;
import org.apache.parquet.schema.LogicalTypeAnnotation;
import org.apache.parquet.schema.MessageType;
import org.apache.parquet.schema.PrimitiveType.PrimitiveTypeName;
import org.apache.parquet.schema.Type;
import org.apache.parquet.schema.Types;

import uk.ac.manchester.tornado.portable.parquet.HostColumns.Refusal;

/**
 * {@code tornado_cudf_write_parquet_columns} and its string variant on the host: the columns are
 * copied from the caller's device buffers, laid out as the shim reads them, and written with
 * parquet-java under the same schema the shim writes -- types, nullability, field ids, decimal
 * precision -- with statistics per row group.
 */
final class HostWrites {

    /** The string inputs of {@code writeParquetColumnsWithStrings}, as device addresses. */
    record StringInputs(long offsets, long chars, long charsStride, long valid, long gatherMap, long readRows) {
    }

    private static final int[] WIDTH = { Integer.BYTES, Long.BYTES, Double.BYTES };

    private HostWrites() {
    }

    /** One column to write, held on the host: numbers widened to long or double, strings as bytes. */
    private static final class Out {
        String name;
        int code;
        boolean optional;
        long[] longs;
        double[] doubles;
        byte[][] strings;
        byte[] valid;
    }

    static void write(DeviceCopy copy, long stream, String path, String names, int[] fieldIds, int[] types, int[] optional, long rows, long deviceRows, long stride,
            long inInt32, long inInt64, long inFp64, long inValid, int compression, int rowGroupRows, StringInputs strings) throws IOException {
        if (path == null || names == null || fieldIds == null || types == null || optional == null || types.length == 0) {
            throw new Refusal(5, "writeParquetColumns: null argument or no columns");
        }
        int columnCount = types.length;
        Out[] columns = new Out[columnCount];
        try (Staging staging = new Staging(copy, stream)) {
            if (rows < 0) {
                if (deviceRows == 0) {
                    throw new Refusal(5, "writeParquetColumns: no row count");
                }
                MemorySegment count = staging.arena.allocate(Integer.BYTES, 8);
                copy.toHost(stream, count, deviceRows, Integer.BYTES);
                copy.synchronize(stream);
                rows = count.get(ValueLayout.JAVA_INT, 0);
            }
            if (rows > stride) {
                throw new Refusal(5, "writeParquetColumns: " + rows + " rows do not fit a stride of " + stride);
            }
            String[] columnNames = names.split("\n", -1);
            if (columnNames.length != columnCount) {
                throw new Refusal(5, "writeParquetColumns: " + columnNames.length + " names for " + columnCount + " columns");
            }
            int n = (int) rows;
            long[] base = { inInt32, inInt64, inFp64 };
            int[] slot = { 0, 0, 0 };
            int stringColumn = 0;
            // The string inputs are shared by every string column: the gather map once, each
            // column's read offsets, bytes and validity as it comes.
            int[] gather = null;
            for (int c = 0; c < columnCount; c++) {
                Out out = new Out();
                out.name = columnNames[c];
                out.code = types[c];
                out.optional = optional[c] != 0;
                columns[c] = out;
                int type = types[c] & 0xff;
                if (type == 7) {
                    if (strings == null || strings.offsets() == 0 || strings.chars() == 0 || strings.gatherMap() == 0) {
                        throw new Refusal(5, "writeParquetColumns: a STRING column needs the string inputs and a gather map");
                    }
                    int validSlot = (types[c] >> 8) & 0xffff;
                    long readRows = strings.readRows();
                    if (gather == null) {
                        gather = new int[n];
                        if (n > 0) {
                            MemorySegment map = staging.arena.allocate((long) n * Integer.BYTES, 8);
                            copy.toHost(stream, map, strings.gatherMap(), (long) n * Integer.BYTES);
                            copy.synchronize(stream);
                            MemorySegment.copy(map, ValueLayout.JAVA_INT, 0, gather, 0, n);
                        }
                    }
                    int[] offsets = new int[(int) readRows + 1];
                    MemorySegment off = staging.arena.allocate((readRows + 1) * Integer.BYTES, 8);
                    copy.toHost(stream, off, strings.offsets() + (long) stringColumn * (stride + 1) * Integer.BYTES, (readRows + 1) * Integer.BYTES);
                    copy.synchronize(stream);
                    MemorySegment.copy(off, ValueLayout.JAVA_INT, 0, offsets, 0, offsets.length);
                    long bytes = offsets[(int) readRows];
                    MemorySegment chars = staging.arena.allocate(Math.max(1, bytes), 8);
                    copy.toHost(stream, chars, strings.chars() + (long) stringColumn * strings.charsStride(), bytes);
                    byte[] readValid = null;
                    if (out.optional && readRows > 0) {
                        if (strings.valid() == 0) {
                            throw new Refusal(5, "writeParquetColumns: an optional STRING column with no validity");
                        }
                        MemorySegment v = staging.arena.allocate(readRows, 8);
                        copy.toHost(stream, v, strings.valid() + (long) validSlot * stride, readRows);
                        copy.synchronize(stream);
                        readValid = v.toArray(ValueLayout.JAVA_BYTE);
                    }
                    copy.synchronize(stream);
                    stringColumn++;
                    out.strings = new byte[n][];
                    out.valid = new byte[n];
                    for (int i = 0; i < n; i++) {
                        int row = gather[i];
                        if (row < 0 || row >= readRows) {
                            throw new Refusal(5, "writeParquetColumns: gather map row " + row + " is outside the " + readRows + " rows read");
                        }
                        boolean present = readValid == null || readValid[row] != 0;
                        out.valid[i] = (byte) (present ? 1 : 0);
                        if (present) {
                            int from = offsets[row];
                            int to = offsets[row + 1];
                            byte[] value = new byte[to - from];
                            MemorySegment.copy(chars, ValueLayout.JAVA_BYTE, from, value, 0, value.length);
                            out.strings[i] = value;
                        }
                    }
                    continue;
                }
                int kind;
                switch (type) {
                    case 0, 3, 8, 9 -> kind = 0;
                    case 1, 4 -> kind = 1;
                    case 2, 5 -> kind = 2;
                    case 6 -> {
                        kind = 1;
                        int precision = (types[c] >> 8) & 0xff;
                        int scale = (types[c] >> 16) & 0xff;
                        if (precision < 1 || precision > 18 || scale > precision) {
                            throw new Refusal(5, "writeParquetColumns: DECIMAL(" + precision + ", " + scale + ") is not a decimal of up to 18 digits");
                        }
                    }
                    default -> throw new Refusal(5, "writeParquetColumns: unknown type " + types[c]);
                }
                if (base[kind] == 0) {
                    throw new Refusal(5, "writeParquetColumns: a column needs a buffer that was not given");
                }
                MemorySegment data = staging.arena.allocate(Math.max(1, rows * WIDTH[kind]), 8);
                copy.toHost(stream, data, base[kind] + (long) slot[kind] * stride * WIDTH[kind], rows * WIDTH[kind]);
                slot[kind]++;
                MemorySegment v = null;
                if (out.optional && rows > 0) {
                    if (inValid == 0) {
                        throw new Refusal(5, "writeParquetColumns: an optional column with no validity buffer");
                    }
                    v = staging.arena.allocate(rows, 8);
                    copy.toHost(stream, v, inValid + (long) c * stride, rows);
                }
                copy.synchronize(stream);
                out.valid = new byte[n];
                if (v != null) {
                    MemorySegment.copy(v, ValueLayout.JAVA_BYTE, 0, out.valid, 0, n);
                } else {
                    java.util.Arrays.fill(out.valid, (byte) 1);
                }
                if (kind == 2) {
                    out.doubles = new double[n];
                    MemorySegment.copy(data, ValueLayout.JAVA_DOUBLE, 0, out.doubles, 0, n);
                } else {
                    out.longs = new long[n];
                    for (int i = 0; i < n; i++) {
                        out.longs[i] = kind == 0 ? data.getAtIndex(ValueLayout.JAVA_INT, i) : data.getAtIndex(ValueLayout.JAVA_LONG, i);
                    }
                }
            }
        }
        writeFile(path, columns, fieldIds, (int) Math.max(0, rows), compression, rowGroupRows);
    }

    private static MessageType schema(Out[] columns, int[] fieldIds) {
        Types.MessageTypeBuilder message = Types.buildMessage();
        for (int c = 0; c < columns.length; c++) {
            Out out = columns[c];
            Type.Repetition repetition = out.optional ? Type.Repetition.OPTIONAL : Type.Repetition.REQUIRED;
            int type = out.code & 0xff;
            Types.PrimitiveBuilder<org.apache.parquet.schema.PrimitiveType> field = switch (type) {
                case 0 -> Types.primitive(PrimitiveTypeName.INT32, repetition);
                case 1 -> Types.primitive(PrimitiveTypeName.INT64, repetition);
                case 2 -> Types.primitive(PrimitiveTypeName.DOUBLE, repetition);
                case 3 -> Types.primitive(PrimitiveTypeName.INT32, repetition).as(LogicalTypeAnnotation.dateType());
                case 4 -> Types.primitive(PrimitiveTypeName.INT64, repetition).as(LogicalTypeAnnotation.timestampType(true, LogicalTypeAnnotation.TimeUnit.MICROS));
                case 5 -> Types.primitive(PrimitiveTypeName.FLOAT, repetition);
                case 6 -> {
                    int precision = (out.code >> 8) & 0xff;
                    int scale = (out.code >> 16) & 0xff;
                    yield Types.primitive(precision <= 9 ? PrimitiveTypeName.INT32 : PrimitiveTypeName.INT64, repetition)
                            .as(LogicalTypeAnnotation.decimalType(scale, precision));
                }
                case 7 -> Types.primitive(PrimitiveTypeName.BINARY, repetition).as(LogicalTypeAnnotation.stringType());
                case 8 -> Types.primitive(PrimitiveTypeName.INT32, repetition).as(LogicalTypeAnnotation.intType(8, true));
                case 9 -> Types.primitive(PrimitiveTypeName.INT32, repetition).as(LogicalTypeAnnotation.intType(16, true));
                default -> throw new Refusal(5, "writeParquetColumns: unknown type " + out.code);
            };
            if (fieldIds[c] >= 0) {
                field = field.id(fieldIds[c]);
            }
            message.addField(field.named(out.name));
        }
        return message.named("schema");
    }

    private static void writeFile(String path, Out[] columns, int[] fieldIds, int rows, int compression, int rowGroupRows) throws IOException {
        MessageType schema = schema(columns, fieldIds);
        CompressionCodecName codec = compression == 2 ? CompressionCodecName.ZSTD : compression == 1 ? CompressionCodecName.SNAPPY : CompressionCodecName.UNCOMPRESSED;
        Builder builder = new Builder(new LocalOutputFile(Path.of(path)), new ColumnarWriteSupport(schema, columns)) //
                .withConf(new PlainParquetConfiguration()) //
                .withCodecFactory(HostCodecs.INSTANCE) //
                .withCompressionCodec(codec) //
                .withWriteMode(ParquetFileWriter.Mode.OVERWRITE);
        if (rowGroupRows > 0) {
            builder = builder.withRowGroupRowCountLimit(rowGroupRows);
        }
        try (ParquetWriter<Integer> writer = builder.build()) {
            for (int row = 0; row < rows; row++) {
                writer.write(row);
            }
        }
    }

    private static final class Builder extends ParquetWriter.Builder<Integer, Builder> {
        private final ColumnarWriteSupport support;

        Builder(OutputFile file, ColumnarWriteSupport support) {
            super(file);
            this.support = support;
        }

        @Override
        protected Builder self() {
            return this;
        }

        @Override
        protected WriteSupport<Integer> getWriteSupport(org.apache.hadoop.conf.Configuration conf) {
            return support;
        }

        @Override
        protected WriteSupport<Integer> getWriteSupport(ParquetConfiguration conf) {
            return support;
        }
    }

    /** Writes row {@code i} of the held columns: a null is a field left out. */
    private static final class ColumnarWriteSupport extends WriteSupport<Integer> {
        private final MessageType schema;
        private final Out[] columns;
        private RecordConsumer consumer;

        ColumnarWriteSupport(MessageType schema, Out[] columns) {
            this.schema = schema;
            this.columns = columns;
        }

        @Override
        public WriteContext init(org.apache.hadoop.conf.Configuration configuration) {
            return new WriteContext(schema, new HashMap<>());
        }

        @Override
        public WriteContext init(ParquetConfiguration configuration) {
            return new WriteContext(schema, new HashMap<>());
        }

        @Override
        public void prepareForWrite(RecordConsumer recordConsumer) {
            this.consumer = recordConsumer;
        }

        @Override
        public void write(Integer boxed) {
            int i = boxed;
            consumer.startMessage();
            for (int c = 0; c < columns.length; c++) {
                Out out = columns[c];
                if (out.valid[i] == 0 && out.optional) {
                    continue;
                }
                consumer.startField(out.name, c);
                switch (out.code & 0xff) {
                    case 0, 3 -> consumer.addInteger((int) out.longs[i]);
                    case 8 -> consumer.addInteger((byte) out.longs[i]);
                    case 9 -> consumer.addInteger((short) out.longs[i]);
                    case 1, 4 -> consumer.addLong(out.longs[i]);
                    case 2 -> consumer.addDouble(out.doubles[i]);
                    case 5 -> consumer.addFloat((float) out.doubles[i]);
                    case 6 -> {
                        if (((out.code >> 8) & 0xff) <= 9) {
                            consumer.addInteger((int) out.longs[i]);
                        } else {
                            consumer.addLong(out.longs[i]);
                        }
                    }
                    case 7 -> consumer.addBinary(Binary.fromConstantByteArray(out.strings[i] == null ? new byte[0] : out.strings[i]));
                    default -> throw new IllegalStateException("type " + out.code);
                }
                consumer.endField(out.name, c);
            }
            consumer.endMessage();
        }
    }
}
