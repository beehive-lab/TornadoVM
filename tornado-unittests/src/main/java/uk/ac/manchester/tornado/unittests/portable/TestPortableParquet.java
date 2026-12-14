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
package uk.ac.manchester.tornado.unittests.portable;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.cudf.Cudf;
import uk.ac.manchester.tornado.cudf.enums.CudfType;
import uk.ac.manchester.tornado.cudf.enums.ParquetColumnType;
import uk.ac.manchester.tornado.cudf.provider.CudfLibraryProvider;
import uk.ac.manchester.tornado.portable.Capabilities;
import uk.ac.manchester.tornado.portable.Capabilities.Tier;
import uk.ac.manchester.tornado.runtime.library.LibraryRegistry;
import uk.ac.manchester.tornado.unittests.common.TornadoVMCUDANotSupported;
import uk.ac.manchester.tornado.unittests.common.TornadoVMHIPNotSupported;
import uk.ac.manchester.tornado.unittests.cudf.TestCudfColumns;

/**
 * Tier C of the cuDF library tasks: the Parquet reads and writes on the host (tornado-portable-parquet),
 * on a CUDA or HIP device. Every {@link TestCudfColumns} test runs again here with the tier forced
 * ({@code -Dtornado.lib.tier=portable}): its Parquet reads and writes go through tier C, and the
 * cuDF compute functions it mixes in go to the portable compute provider (tier B). The
 * tests of this class add every writer type under every codec, the key-and-values and string
 * readers, and, where the native shim runs, byte-for-byte equivalence with it in both directions.
 *
 * <p>
 * How to run:
 *
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.portable.TestPortableParquet
 * </code>
 */
public class TestPortableParquet extends TestCudfColumns {

    private static final String TIER = "tornado.lib.tier";
    private static final int N = 1000;
    private static final int STRIDE = 1024;
    private static final String NAMES = "i32\ni64\nf64\nd\nts\nf32\ndec7\ndec15\ni8\ni16";
    private static final ParquetColumnType[] WRITTEN = { ParquetColumnType.INT32, ParquetColumnType.INT64, ParquetColumnType.FLOAT64, ParquetColumnType.DATE,
            ParquetColumnType.TIMESTAMP_MICROS, ParquetColumnType.FLOAT32, ParquetColumnType.DECIMAL64, ParquetColumnType.DECIMAL64, ParquetColumnType.INT8,
            ParquetColumnType.INT16 };
    private static final CudfType[] READ = { CudfType.INT32, CudfType.INT64, CudfType.FLOAT64, CudfType.INT32, CudfType.INT64, CudfType.FLOAT32, CudfType.DECIMAL64,
            CudfType.DECIMAL64, CudfType.INT32, CudfType.INT32 };

    private String previousTier;

    private static TornadoDevice device() {
        return getTornadoRuntime().getDefaultDevice();
    }

    private static TornadoVMBackendType backend() {
        return device().getTornadoVMBackend();
    }

    /** Forces the portable tiers, then requires that tier C serves the device. */
    @Override
    protected void requireProvider() {
        TornadoVMBackendType backend = backend();
        if (backend != TornadoVMBackendType.CUDA && backend != TornadoVMBackendType.HIP) {
            assertNotBackend(backend, "tier C Parquet copies through the CUDA or HIP runtime");
            throw new TornadoVMCUDANotSupported("tier C Parquet needs a CUDA or HIP device, not " + backend);
        }
        previousTier = System.getProperty(TIER);
        System.setProperty(TIER, "portable");
        if (!LibraryRegistry.isSupported(Cudf.LIBRARY_NAME, device())) {
            throw new TornadoVMHIPNotSupported("tier C (tornado-portable-parquet) is not on the module path");
        }
    }

    @AfterEach
    public void restoreTier() {
        if (previousTier == null) {
            System.clearProperty(TIER);
        } else {
            System.setProperty(TIER, previousTier);
        }
    }

    @Override
    protected boolean stringColumnsAvailable() {
        return true;
    }

    @Override
    protected boolean writerAvailable() {
        return true;
    }

    private static String causeChain(Throwable t) {
        StringBuilder chain = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            chain.append(c).append(" | ");
        }
        return chain.toString();
    }

    private static boolean isNull(int row, int column) {
        return (row + column) % 5 == 0;
    }

    /** The source columns: values of every type, laid out as the writer reads them. */
    private static final class Source {
        final IntArray ints = new IntArray(4 * STRIDE);
        final LongArray longs = new LongArray(4 * STRIDE);
        final DoubleArray doubles = new DoubleArray(2 * STRIDE);
        final ByteArray valid = new ByteArray(10 * STRIDE);

        Source() {
            for (int i = 0; i < N; i++) {
                ints.set(i, 7 * i - 3);
                ints.set(STRIDE + i, 19_000 + i);
                ints.set(2 * STRIDE + i, i % 200 - 100);
                ints.set(3 * STRIDE + i, 3 * i - 1000);
                longs.set(i, 1_000_000_000_000L + i);
                longs.set(STRIDE + i, 1_700_000_000_000_000L + 1_000_001L * i);
                longs.set(2 * STRIDE + i, 13L * i);
                longs.set(3 * STRIDE + i, 10_000_000_000_000L + i);
                doubles.set(i, 0.5 * i);
                doubles.set(STRIDE + i, 0.25 * i);
                for (int c = 0; c < 10; c++) {
                    valid.set(c * STRIDE + i, (byte) (isNull(i, c) ? 0 : 1));
                }
            }
        }
    }

    private static void write(Source source, Path path, int compression, int rowGroupRows) throws TornadoExecutionPlanException {
        int[] precision = { 0, 0, 0, 0, 0, 0, 7, 15, 0, 0 };
        int[] scale = { 0, 0, 0, 0, 0, 0, 2, 4, 0, 0 };
        boolean[] optional = new boolean[10];
        java.util.Arrays.fill(optional, true);
        TaskGraph graph = new TaskGraph("write") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, source.ints, source.longs, source.doubles, source.valid) //
                .libraryTask("write", Cudf::writeParquetColumns, new StringBuilder(path.toString()), NAMES, new int[] { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10 }, WRITTEN, optional,
                        precision, scale, new long[] { N }, new IntArray(1), STRIDE, source.ints, source.longs, source.doubles, source.valid, compression, rowGroupRows);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.execute();
        }
    }

    /** What a read of the ten columns returns: the buffers, laid out as the source. */
    private static final class Back {
        final IntArray ints = new IntArray(4 * STRIDE);
        final LongArray longs = new LongArray(4 * STRIDE);
        final DoubleArray doubles = new DoubleArray(2 * STRIDE);
        final ByteArray valid = new ByteArray(10 * STRIDE);
    }

    private static Back read(Path path) throws TornadoExecutionPlanException {
        Back back = new Back();
        TaskGraph graph = new TaskGraph("read") //
                .libraryTask("read", Cudf::readParquetColumns, new StringBuilder(path.toString()), 0, 0, new int[] { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9 }, READ, new long[] { N },
                        STRIDE, back.ints, back.longs, back.doubles, back.valid, true) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, back.ints, back.longs, back.doubles, back.valid);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.execute();
        }
        return back;
    }

    /** The read gives back every value and every null the source had. */
    private static void assertSame(Source source, Back back, String what) {
        // column c of the write, and its (kind, slot): i32 d i8 i16 in the ints, i64 ts dec7 dec15 in the longs, f64 f32 in the doubles
        int[] kind = { 0, 1, 2, 0, 1, 2, 1, 1, 0, 0 };
        int[] slot = { 0, 0, 0, 1, 1, 1, 2, 3, 2, 3 };
        for (int i = 0; i < N; i++) {
            for (int c = 0; c < 10; c++) {
                String where = what + ": row " + i + " column " + c;
                assertEquals(source.valid.get(c * STRIDE + i), back.valid.get(c * STRIDE + i), where + " validity");
                if (isNull(i, c)) {
                    continue;
                }
                int at = slot[c] * STRIDE + i;
                switch (kind[c]) {
                    case 0 -> assertEquals(source.ints.get(at), back.ints.get(at), where);
                    case 1 -> assertEquals(source.longs.get(at), back.longs.get(at), where);
                    default -> assertEquals(source.doubles.get(at), back.doubles.get(at), 0.0, where);
                }
            }
        }
    }

    /**
     * A read hinted ahead of time (CudfPrefetch, as a table scan would for its batches) gives back
     * exactly what an unhinted read does, under each codec; a hint for a read nobody makes is
     * harmless.
     */
    @Test
    public void testHintedReadMatchesUnhinted() throws TornadoExecutionPlanException, IOException {
        Source source = new Source();
        int[] columns = { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9 };
        int[] kinds = java.util.Arrays.stream(READ).mapToInt(CudfType::code).toArray();
        for (int compression = 0; compression <= 2; compression++) {
            Path path = Files.createTempFile("tornado-tierc-hint-" + compression, ".parquet");
            path.toFile().deleteOnExit();
            write(source, path, compression, 97);
            assertSame(source, read(path), "codec " + compression + ", unhinted");
            uk.ac.manchester.tornado.cudf.CudfPrefetch.parquet(path.toString(), 0, 0, columns, kinds, N, true);
            uk.ac.manchester.tornado.cudf.CudfPrefetch.parquet(path.toString() + ".never-read", 0, 0, columns, kinds, N, true);
            assertSame(source, read(path), "codec " + compression + ", hinted");
        }
    }

    /**
     * A hinted read of null-free columns (the ones the device reader prepares ahead) uses the
     * prepared host stage, with the upload ahead on and off, under each codec, and returns exactly
     * the values written. The count of prepared reads is asserted where a provider takes hints (the
     * device reader is on).
     */
    @Test
    public void testHintedReadUsesThePreparedRead() throws TornadoExecutionPlanException, IOException {
        int n = 4096;
        IntArray keys = new IntArray(n);
        DoubleArray values = new DoubleArray(n);
        for (int i = 0; i < n; i++) {
            keys.set(i, 3 * i - 7);
            values.set(i, i * 0.75);
        }
        int[] columns = { 0, 1 };
        CudfType[] types = { CudfType.INT32, CudfType.FLOAT64 };
        int[] kinds = java.util.Arrays.stream(types).mapToInt(CudfType::code).toArray();
        String previous = System.getProperty("tornado.parquet.prefetchUpload");
        try {
            for (String upload : new String[] { "true", "false" }) {
                System.setProperty("tornado.parquet.prefetchUpload", upload);
                for (int compression = 0; compression <= 2; compression++) {
                    String what = "upload ahead " + upload + ", codec " + compression;
                    Path path = Files.createTempFile("tornado-tierc-prepared-" + compression, ".parquet");
                    path.toFile().deleteOnExit();
                    TaskGraph write = new TaskGraph("write") //
                            .transferToDevice(DataTransferMode.EVERY_EXECUTION, keys, values) //
                            .libraryTask("write", Cudf::writeParquetColumns, new StringBuilder(path.toString()), "k\nv", new int[] { -1, -1 },
                                    new ParquetColumnType[] { ParquetColumnType.INT32, ParquetColumnType.FLOAT64 }, new boolean[2], new long[] { n }, new IntArray(1), n, keys,
                                    new LongArray(1), values, new ByteArray(1), compression, 1024);
                    try (TornadoExecutionPlan plan = new TornadoExecutionPlan(write.snapshot())) {
                        plan.execute();
                    }
                    readNullFree(path, columns, types, n, keys, values, what + ", unhinted");
                    long before = uk.ac.manchester.tornado.cudf.CudfPrefetch.preparedReads();
                    boolean taken = uk.ac.manchester.tornado.cudf.CudfPrefetch.parquet(path.toString(), 0, 0, columns, kinds, n, false);
                    readNullFree(path, columns, types, n, keys, values, what + ", hinted");
                    if (taken) {
                        assertEquals(before + 1, uk.ac.manchester.tornado.cudf.CudfPrefetch.preparedReads(), what + ": the hinted read used its prepared host stage");
                    }
                }
            }
        } finally {
            if (previous == null) {
                System.clearProperty("tornado.parquet.prefetchUpload");
            } else {
                System.setProperty("tornado.parquet.prefetchUpload", previous);
            }
        }
    }

    private static void readNullFree(Path path, int[] columns, CudfType[] types, int n, IntArray keys, DoubleArray values, String what) throws TornadoExecutionPlanException {
        IntArray ints = new IntArray(n);
        DoubleArray doubles = new DoubleArray(n);
        TaskGraph read = new TaskGraph("read") //
                .libraryTask("read", Cudf::readParquetColumns, new StringBuilder(path.toString()), 0, 0, columns, types, new long[] { n }, n, ints, new LongArray(1), doubles,
                        new ByteArray(2 * n), false) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, ints, doubles);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(read.snapshot())) {
            plan.execute();
        }
        for (int i = 0; i < n; i++) {
            assertEquals(keys.get(i), ints.get(i), what + ": key " + i);
            assertEquals(values.get(i), doubles.get(i), 0.0, what + ": value " + i);
        }
    }

    /**
     * Every type the writer takes, every one of them optional with nulls, under each codec, in row
     * groups of 97 rows: written and read back through tier C, with the footer to match.
     */
    @Test
    public void testEveryTypeUnderEveryCodec() throws TornadoExecutionPlanException, IOException {
        Source source = new Source();
        for (int compression = 0; compression <= 2; compression++) {
            Path path = Files.createTempFile("tornado-tierc-" + compression, ".parquet");
            path.toFile().deleteOnExit();
            write(source, path, compression, 97);
            assertSame(source, read(path), "codec " + compression);
            long[] meta = Cudf.parquetMetadata(path.toString());
            assertEquals(N, meta[0], "rows");
            assertEquals((N + 96) / 97, meta[1], "row groups");
            assertEquals(10, meta[2], "columns");
            long[] groups = Cudf.parquetRowGroupRows(path.toString(), (int) meta[1]);
            long total = 0;
            for (long g : groups) {
                assertTrue(g <= 97, "a row group holds at most 97 rows, not " + g);
                total += g;
            }
            assertEquals(N, total, "rows over the row groups");
        }
    }

    /**
     * The host tier reads Snappy and Zstandard pages through Hardwood and its JNI codecs, which an SDK
     * defines in a module layer of their own: after a read under every codec, none of them is a
     * module of the boot layer or a class the application can load, so an application that brings
     * its own versions of them keeps those.
     */
    @Test
    public void testHostTierLibrariesStayPrivate() throws TornadoExecutionPlanException, IOException {
        Source source = new Source();
        for (int compression = 0; compression <= 2; compression++) {
            Path path = Files.createTempFile("tornado-tierc-private-" + compression, ".parquet");
            path.toFile().deleteOnExit();
            write(source, path, compression, 97);
            assertSame(source, read(path), "codec " + compression);
        }
        for (String module : List.of("com.github.luben.zstd_jni", "snappy.java", "dev.hardwood.core", "tornado.portable.parquet.hardwood")) {
            assertTrue(ModuleLayer.boot().findModule(module).isEmpty(), module + " is a module of the boot layer");
        }
        ClassLoader application = TestPortableParquet.class.getClassLoader();
        for (String type : List.of("com.github.luben.zstd.Zstd", "org.xerial.snappy.Snappy", "dev.hardwood.reader.ParquetFileReader")) {
            assertThrows(ClassNotFoundException.class, () -> Class.forName(type, false, application), type + " is visible to the application");
        }
    }

    /** One INT32 key and FP64 values from a row-group range, and FP32 values into a FloatArray. */
    @Test
    public void testReadParquetKeysAndValues() throws TornadoExecutionPlanException, IOException {
        int n = 500;
        IntArray keys = new IntArray(n);
        DoubleArray values = new DoubleArray(2 * n);
        for (int i = 0; i < n; i++) {
            keys.set(i, i);
            values.set(i, i * 1.5);
            values.set(n + i, -i * 0.125);
        }
        Path path = Files.createTempFile("tornado-tierc-kv", ".parquet");
        path.toFile().deleteOnExit();
        TaskGraph write = new TaskGraph("write") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, keys, values) //
                .libraryTask("write", Cudf::writeParquetColumns, new StringBuilder(path.toString()), "k\na\nb", new int[] { -1, -1, -1 },
                        new ParquetColumnType[] { ParquetColumnType.INT32, ParquetColumnType.FLOAT64, ParquetColumnType.FLOAT64 }, new boolean[3], new long[] { n },
                        new IntArray(1), n, keys, new LongArray(1), values, new ByteArray(1), 1, 100);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(write.snapshot())) {
            plan.execute();
        }
        int rows = 200;
        IntArray outKeys = new IntArray(rows);
        DoubleArray outValues = new DoubleArray(2 * rows);
        TaskGraph read = new TaskGraph("read") //
                .libraryTask("read", Cudf::readParquet, new StringBuilder(path.toString()), 1, 2, 0, new int[] { 1, 2 }, (long) rows, outKeys, outValues) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, outKeys, outValues);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(read.snapshot())) {
            plan.execute();
        }
        for (int i = 0; i < rows; i++) {
            int row = 100 + i;
            assertEquals(row, outKeys.get(i), "key " + i);
            assertEquals(row * 1.5, outValues.get(i), 0.0, "a " + i);
            assertEquals(-row * 0.125, outValues.get(rows + i), 0.0, "b " + i);
        }

        Path floats = Files.createTempFile("tornado-tierc-fp32", ".parquet");
        floats.toFile().deleteOnExit();
        TaskGraph writeFloats = new TaskGraph("write") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, keys, values) //
                .libraryTask("write", Cudf::writeParquetColumns, new StringBuilder(floats.toString()), "k\nx", new int[] { -1, -1 },
                        new ParquetColumnType[] { ParquetColumnType.INT32, ParquetColumnType.FLOAT32 }, new boolean[2], new long[] { n }, new IntArray(1), n, keys,
                        new LongArray(1), values, new ByteArray(1), 2, 0);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(writeFloats.snapshot())) {
            plan.execute();
        }
        IntArray floatKeys = new IntArray(n);
        FloatArray floatValues = new FloatArray(n);
        TaskGraph readFloats = new TaskGraph("read") //
                .libraryTask("read", Cudf::readParquet, new StringBuilder(floats.toString()), 0, 0, 0, new int[] { 1 }, (long) n, floatKeys, floatValues) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, floatKeys, floatValues);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(readFloats.snapshot())) {
            plan.execute();
        }
        for (int i = 0; i < n; i++) {
            assertEquals(i, floatKeys.get(i), "fp32 key " + i);
            assertEquals((float) (i * 1.5), floatValues.get(i), 0.0f, "fp32 value " + i);
        }
    }

    private static final String[] WORDS = { "alpha", "", "gamma", "δέλτα", "e", "a longer string of bytes" };

    /** Read rows of a string column, laid out as readParquetStringColumns leaves them. */
    private static final class Strings {
        final int stride = 8;
        final long charsStride = 256;
        final IntArray offsets = new IntArray(stride + 1);
        final ByteArray chars = new ByteArray(charsStride);
        final ByteArray valid = new ByteArray(stride);

        Strings(boolean withNull) {
            int at = 0;
            for (int r = 0; r < WORDS.length; r++) {
                offsets.set(r, at);
                boolean isNull = withNull && r == 2;
                valid.set(r, (byte) (isNull ? 0 : 1));
                if (!isNull) {
                    for (byte b : WORDS[r].getBytes(StandardCharsets.UTF_8)) {
                        chars.set(at++, b);
                    }
                }
            }
            offsets.set(WORDS.length, at);
        }
    }

    private static void writeStrings(Path path, Strings strings, int[] gather, boolean optional) throws TornadoExecutionPlanException {
        int rows = gather.length;
        LongArray ids = new LongArray(strings.stride);
        IntArray map = new IntArray(rows);
        for (int i = 0; i < rows; i++) {
            ids.set(i, 100L + gather[i]);
            map.set(i, gather[i]);
        }
        TaskGraph graph = new TaskGraph("write") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, ids, map, strings.offsets, strings.chars, strings.valid) //
                .libraryTask("write", Cudf::writeParquetColumnsWithStrings, new StringBuilder(path.toString()), "id\ns", new int[] { 1, 2 },
                        new ParquetColumnType[] { ParquetColumnType.INT64, ParquetColumnType.STRING }, new boolean[] { false, optional }, new int[] { 0, 0 },
                        new long[] { rows }, new IntArray(1), strings.stride, new IntArray(1), ids, new DoubleArray(1), new ByteArray(2 * strings.stride), strings.offsets,
                        strings.chars, strings.valid, map, new long[] { 2, 0, strings.charsStride, WORDS.length });
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.execute();
        }
    }

    /** Strings gathered to the written rows, a null among them; then both string readers. */
    @Test
    public void testStringsWrittenAndRead() throws TornadoExecutionPlanException, IOException {
        int[] gather = { 5, 0, 2, 3, 1 };
        Path path = Files.createTempFile("tornado-tierc-strings", ".parquet");
        path.toFile().deleteOnExit();
        writeStrings(path, new Strings(true), gather, true);

        int stride = 8;
        long charsStride = 256;
        IntArray offsets = new IntArray(stride + 1);
        ByteArray chars = new ByteArray(charsStride);
        ByteArray valid = new ByteArray(stride);
        TaskGraph read = new TaskGraph("read") //
                .libraryTask("read", Cudf::readParquetStringColumns, new StringBuilder(path.toString()), new int[] { 1 }, new long[] { gather.length }, stride, offsets, chars,
                        charsStride, valid, 0) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, offsets, chars, valid);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(read.snapshot())) {
            plan.execute();
        }
        assertEquals(0, offsets.get(0), "offsets start at 0");
        for (int i = 0; i < gather.length; i++) {
            boolean isNull = gather[i] == 2;
            assertEquals(isNull ? 0 : 1, valid.get(i), "validity " + i);
            byte[] got = new byte[offsets.get(i + 1) - offsets.get(i)];
            for (int b = 0; b < got.length; b++) {
                got[b] = chars.get(offsets.get(i) + b);
            }
            assertArrayEquals(isNull ? new byte[0] : WORDS[gather[i]].getBytes(StandardCharsets.UTF_8), got, "string " + i);
        }

        // readParquetStrings refuses the nulls, then reads a column without them
        IntArray offsets1 = new IntArray(gather.length + 1);
        ByteArray chars1 = new ByteArray(charsStride);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(new TaskGraph("read1") //
                .libraryTask("read", Cudf::readParquetStrings, new StringBuilder(path.toString()), 0, 0, 1, (long) gather.length, offsets1, chars1, charsStride) //
                .snapshot())) {
            plan.execute();
            fail("a string column with nulls must be refused by readParquetStrings");
        } catch (Exception expected) {
            assertTrue(causeChain(expected).contains("nulls"), "the refusal should say why; got: " + causeChain(expected));
        }
        Path dense = Files.createTempFile("tornado-tierc-dense", ".parquet");
        dense.toFile().deleteOnExit();
        int[] denseGather = { 0, 1, 3, 4, 5 };
        writeStrings(dense, new Strings(false), denseGather, false);
        TaskGraph readDense = new TaskGraph("read2") //
                .libraryTask("read", Cudf::readParquetStrings, new StringBuilder(dense.toString()), 0, 0, 1, (long) denseGather.length, offsets1, chars1, charsStride) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, offsets1, chars1);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(readDense.snapshot())) {
            plan.execute();
        }
        for (int i = 0; i < denseGather.length; i++) {
            byte[] got = new byte[offsets1.get(i + 1) - offsets1.get(i)];
            for (int b = 0; b < got.length; b++) {
                got[b] = chars1.get(offsets1.get(i) + b);
            }
            assertArrayEquals(WORDS[denseGather[i]].getBytes(StandardCharsets.UTF_8), got, "dense string " + i);
        }
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(new TaskGraph("read3") //
                .libraryTask("read", Cudf::readParquetStrings, new StringBuilder(dense.toString()), 0, 0, 1, (long) denseGather.length, offsets1, chars1, 4L) //
                .snapshot())) {
            plan.execute();
            fail("a capacity smaller than the column must be refused");
        } catch (Exception expected) {
            assertTrue(causeChain(expected).contains("decodes to"), "the refusal should say why; got: " + causeChain(expected));
        }
    }

    /** Capabilities reports tier C for the Parquet tasks when the tier is forced. */
    @Test
    public void testCapabilitiesReportHostTier() {
        assertEquals(Tier.PORTABLE, Capabilities.cudf(device()), "forced: cuDF compute is tier B");
        assertEquals(Tier.HOST, Capabilities.parquet(device()), "forced: Parquet is tier C");
    }

    /**
     * Without the tier forced, {@code Capabilities.parquet} names the tier that serves the Parquet
     * tasks: NATIVE where the cuDF shim serves this device, HOST (tier C) otherwise, since tier C is
     * on the module path here and the device is CUDA or HIP. A framework gates its Parquet path on
     * this rather than on {@code Cudf.isParquetAvailable()}, which asks about the shim alone.
     */
    @Test
    public void testCapabilitiesParquetUnforced() {
        System.clearProperty(TIER);
        boolean shim = CudfLibraryProvider.isAvailable() && backend() == (CudfLibraryProvider.isHipdf() ? TornadoVMBackendType.HIP : TornadoVMBackendType.CUDA);
        assertEquals(shim ? Tier.NATIVE : Tier.HOST, Capabilities.parquet(device()), "the tier that serves readParquetColumns/writeParquetColumns");
        assertEquals(shim ? Tier.NATIVE : Tier.PORTABLE, Capabilities.cudf(device()), "tier C is not the native library");
        assertTrue(LibraryRegistry.isSupported(Cudf.LIBRARY_NAME, device()), "some provider of rapids/cudf serves this device");
    }

    /**
     * Where the native shim runs (CUDA with RAPIDS): a file the shim writes and a file tier C writes,
     * from the same device buffers, each read by both, all four reads alike.
     */
    @Test
    public void testEquivalenceWithTheNativeShim() throws TornadoExecutionPlanException, IOException {
        if (!CudfLibraryProvider.isAvailable() || CudfLibraryProvider.isHipdf() || backend() != TornadoVMBackendType.CUDA) {
            throw new TornadoVMCUDANotSupported("the comparison needs the native cuDF shim on a CUDA device");
        }
        Source source = new Source();
        Path byHost = Files.createTempFile("tornado-tierc-host", ".parquet");
        Path byShim = Files.createTempFile("tornado-tierc-shim", ".parquet");
        byHost.toFile().deleteOnExit();
        byShim.toFile().deleteOnExit();
        write(source, byHost, 2, 97);
        Back hostOfHost = read(byHost);
        System.clearProperty(TIER);
        write(source, byShim, 2, 97);
        Back shimOfShim = read(byShim);
        Back shimOfHost = read(byHost);
        System.setProperty(TIER, "portable");
        Back hostOfShim = read(byShim);
        assertSame(source, hostOfHost, "tier C wrote, tier C read");
        assertSame(source, shimOfShim, "the shim wrote, the shim read");
        assertSame(source, shimOfHost, "tier C wrote, the shim read");
        assertSame(source, hostOfShim, "the shim wrote, tier C read");
    }
}
