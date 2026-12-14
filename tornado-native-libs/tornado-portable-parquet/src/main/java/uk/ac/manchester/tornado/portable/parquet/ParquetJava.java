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
import java.nio.file.Path;
import java.util.HashMap;

import org.apache.parquet.ParquetReadOptions;
import org.apache.parquet.bytes.HeapByteBufferAllocator;
import org.apache.parquet.conf.PlainParquetConfiguration;
import org.apache.parquet.filter2.compat.FilterCompat;
import org.apache.parquet.format.converter.ParquetMetadataConverter;
import org.apache.parquet.hadoop.ParquetFileReader;
import org.apache.parquet.io.LocalInputFile;
import org.apache.parquet.schema.LogicalTypeAnnotation;
import org.apache.parquet.schema.PrimitiveType;
import org.apache.parquet.schema.Type;

import uk.ac.manchester.tornado.portable.parquet.HostColumns.TypeId;

/**
 * The parquet-java side of the device reader ({@link GpuParquetReader}), which walks a file's
 * column chunks and page headers itself: a Hadoop-free reader of a file, and the cuDF type a
 * parquet-java column is read as. The host tier reads through Hardwood ({@link HostColumns}).
 */
final class ParquetJava {

    private static final Constructor<?> READ_OPTIONS = readOptionsConstructor();

    private ParquetJava() {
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

}
