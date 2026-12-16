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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.parquet.bytes.BytesInput;
import org.apache.parquet.column.ColumnDescriptor;
import org.apache.parquet.format.DataPageHeader;
import org.apache.parquet.format.DataPageHeaderV2;
import org.apache.parquet.format.Encoding;
import org.apache.parquet.format.PageHeader;
import org.apache.parquet.format.Util;
import org.apache.parquet.hadoop.ParquetFileReader;
import org.apache.parquet.hadoop.metadata.BlockMetaData;
import org.apache.parquet.hadoop.metadata.ColumnChunkMetaData;
import org.apache.parquet.hadoop.metadata.CompressionCodecName;
import org.apache.parquet.schema.MessageType;
import org.apache.parquet.schema.PrimitiveType.PrimitiveTypeName;
import org.apache.parquet.schema.Type;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.WorkerGrid2D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.portable.parquet.HostColumns.TypeId;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * {@code readParquetColumns} decoded on the device, after cuDF's Parquet reader: the host reads the
 * footer, the column chunks and the page headers, and decompresses the pages, in parallel across
 * every chunk of every file; the device then decodes the values (PLAIN and dictionary, with the
 * RLE / bit-packed indices), the nulls and the conversions, and writes them straight into the
 * task's output buffers, in tier C's layout ({@link HostReads#readParquetColumns}).
 *
 * <p>
 * It takes only what it decodes completely: flat (non-repeated, at most one definition level)
 * INT32, INT64, FLOAT and DOUBLE columns, in data pages v1 and v2 with PLAIN or dictionary values
 * and RLE levels, Snappy, ZSTD, GZIP or uncompressed. Anything else -- and every case in which tier C
 * refuses the call -- is a {@link Fallback}, raised before the device is touched, and the caller
 * hands the call to tier C, which reads it or refuses it with the shim's status. Pages that turn out
 * malformed on the device (levels, values or runs past a page's end, a dictionary index outside its
 * dictionary) are a {@link Fallback} too, raised before or right after the decode; tier C then
 * rewrites every output.
 */
final class GpuParquetReader {

    /** {@code -Dtornado.parquet.gpu=false} turns the device decode off (tier C reads everything). */
    static final String ENABLE_PROPERTY = "tornado.parquet.gpu";

    /**
     * {@code -Dtornado.parquet.stage2=false} keeps the per-page host path (pages decompressed and
     * parsed on the host). By default a read whose chunks have no nulls decompresses its pages in
     * parallel into one staging buffer and parses them on the device.
     */
    static final boolean STAGE2 = !"false".equalsIgnoreCase(System.getProperty("tornado.parquet.stage2", "true"));

    /** {@code -Dtornado.parquet.gpu.verbose=true} prints why a read falls back to tier C. */
    static final boolean VERBOSE = Boolean.getBoolean("tornado.parquet.gpu.verbose");

    private static final int[] WIDTH = { Integer.BYTES, Long.BYTES, Double.BYTES };

    /** A read this reader does not take: tier C reads it instead. */
    static final class Fallback extends RuntimeException {
        Fallback(String reason) {
            super(reason, null, false, false);
        }
    }

    static boolean enabled() {
        return !"false".equalsIgnoreCase(System.getProperty(ENABLE_PROPERTY, "true"));
    }

    /** Per (device, plan): staging buffers on the device, grown in powers of two, and the nested plans. */
    static final class GpuContext {
        final TornadoXPUDevice device;
        final DeviceCopy copy;
        long dataPtr;
        long dataCap;
        long pagesPtr;
        long pagesCap;
        long runsPtr;
        long runsCap;
        long vmapPtr;
        long vmapCap;
        long dummyValid;
        long compPtr;
        long compCap;
        long auxPtr;
        long auxCap;
        long tempPtr;
        long tempCap;
        Arena hostArena;
        MemorySegment host;
        /** Pinned host memory for the page table, which goes to the device and back every read. */
        Arena tableArena;
        MemorySegment table;
        final Map<String, Nested> plans = new HashMap<>();
        final Map<String, Multi> multis = new HashMap<>();
        final Map<String, Parse> parsers = new HashMap<>();
        int graphs;

        GpuContext(TornadoXPUDevice device, DeviceCopy copy) {
            this.device = device;
            this.copy = copy;
        }

        void close() {
            for (Nested nested : plans.values()) {
                try {
                    nested.plan.close();
                } catch (TornadoExecutionPlanException e) {
                    // released by the runtime regardless
                }
            }
            plans.clear();
            for (Multi m : multis.values()) {
                try {
                    m.plan.close();
                } catch (TornadoExecutionPlanException e) {
                    // released by the runtime regardless
                }
            }
            multis.clear();
            copy.free(dataPtr);
            copy.free(pagesPtr);
            copy.free(runsPtr);
            copy.free(vmapPtr);
            for (Parse parse : parsers.values()) {
                try {
                    parse.plan.close();
                } catch (TornadoExecutionPlanException e) {
                    // released by the runtime regardless
                }
            }
            parsers.clear();
            copy.free(dummyValid);
            copy.free(compPtr);
            copy.free(auxPtr);
            copy.free(tempPtr);
            releaseHost(this);
            dataPtr = pagesPtr = runsPtr = vmapPtr = dummyValid = compPtr = auxPtr = tempPtr = 0;
            dataCap = pagesCap = runsCap = vmapCap = compCap = auxCap = tempCap = 0;
        }
    }

    private record Parse(TornadoExecutionPlan plan, ByteArray data, IntArray pages, IntArray runs, IntArray meta) {
    }

    private record Nested(TornadoExecutionPlan plan, ByteArray data, IntArray pages, IntArray runs, IntArray vmap, IntArray meta, TornadoNativeArray out, ByteArray valid) {
    }

    /** One decoded page, before its byte offsets in the staging buffer are known. */
    private static final class Page {
        int rowStart;
        int rows;
        int encoding;
        byte[] values;
        int bitWidth;
        int[] runs = new int[0];
        int[] vmap;
    }

    /** A column chunk: its pages and its dictionary. */
    private static final class Chunk {
        byte[] dictionary;
        final List<Page> pages = new ArrayList<>();
        long nulls;
    }

    private record ChunkTask(String path, int column, int rowStart, int rows, long start, long size, CompressionCodecName codec, int maxDefinition, boolean noNulls) {
    }

    /** One requested column of the read. */
    private static final class Spec {
        int kind;
        int srcKind;
        int width;
        PrimitiveTypeName physical;
        TypeId type;
        int maxDefinition;
    }

    private GpuParquetReader() {
    }

    /** What each requested column is and the column chunks of the read. */
    record Plan(Spec[] specs, List<ChunkTask> tasks) {
    }

    /** Plans a read from the files' footers; {@link Fallback} for what the GPU reader does not take. */
    static Plan plan(List<String> paths, int rowGroupStart, int rowGroupCount, int[] columns, int[] kinds, long rows, boolean nullable) throws IOException {
        // what each requested column is, from the first file; every other file must agree exactly
        Spec[] specs = new Spec[columns.length];
        List<ChunkTask> tasks = new ArrayList<>();
        long totalRows = -1;
        for (int f = 0; f < paths.size(); f++) {
            String file = paths.get(f);
            try (ParquetFileReader reader = ParquetJava.open(file)) {
                MessageType schema = reader.getFileMetaData().getSchema();
                List<Type> fields = schema.getFields();
                for (int c = 0; c < columns.length; c++) {
                    if (columns[c] == -1) {
                        if (!nullable) {
                            throw new Fallback("absent column without validity");
                        }
                        continue;
                    }
                    if (columns[c] < 0 || columns[c] >= fields.size() || kinds[c] < 0 || kinds[c] > 4) {
                        throw new Fallback("column or kind out of range");
                    }
                    Spec spec = specOf(fields.get(columns[c]), schema, kinds[c]);
                    if (specs[c] == null) {
                        specs[c] = spec;
                    } else if (specs[c].physical != spec.physical || specs[c].type != spec.type || specs[c].maxDefinition != spec.maxDefinition) {
                        throw new Fallback("files differ in a column's type (tier C widens)");
                    }
                }
                List<BlockMetaData> blocks = reader.getRowGroups();
                int first = rowGroupCount > 0 ? rowGroupStart : 0;
                int count = rowGroupCount > 0 ? rowGroupCount : blocks.size();
                if (first < 0 || first + count > blocks.size()) {
                    throw new Fallback("row groups out of range");
                }
                long fileStart = Math.max(totalRows, 0);
                long row = fileStart;
                for (int g = first; g < first + count; g++) {
                    BlockMetaData block = blocks.get(g);
                    for (int c = 0; c < columns.length; c++) {
                        if (columns[c] == -1) {
                            continue;
                        }
                        String name = fields.get(columns[c]).getName();
                        ColumnChunkMetaData meta = chunkOf(block, name);
                        tasks.add(new ChunkTask(file, c, (int) row, (int) block.getRowCount(), meta.getStartingPos(), meta.getTotalSize(), meta.getCodec(),
                                specs[c].maxDefinition, specs[c].maxDefinition == 0 || knownNoNulls(meta)));
                    }
                    row += block.getRowCount();
                }
                totalRows = row;
            }
        }
        if (totalRows != rows) {
            throw new Fallback("row count differs from the caller's (tier C reports it)");
        }
        if (totalRows > Integer.MAX_VALUE) {
            throw new Fallback("more rows than one read holds");
        }

        return new Plan(specs, tasks);
    }

    /**
     * The host stage of a read the GPU reader would decompress on the host, done ahead of time by
     * {@link ParquetPrefetcher}: null for a read it would not take that way.
     */
    static Prepared prefetch(String path, int rowGroupStart, int rowGroupCount, int[] columns, int[] kinds, long rows, boolean nullable, Staging staging,
            java.util.function.Consumer<MemorySegment> giveBack, Runnable slotFreed) throws IOException {
        if (!STAGE2 || path == null || path.isEmpty() || columns == null || kinds == null || columns.length == 0 || rows <= 0 || kinds.length < columns.length) {
            return null;
        }
        List<String> paths = HostColumns.paths(path);
        if (paths.isEmpty() || paths.size() > 1 && rowGroupCount > 0) {
            return null;
        }
        Plan plan = plan(paths, rowGroupStart, rowGroupCount, columns, kinds, rows, nullable);
        if (!compressedEligible(plan.tasks(), false)) {
            return null;
        }
        MemorySegment[] held = new MemorySegment[1];
        try {
            return hostStage(plan.tasks(), plan.specs(), bytes -> held[0] = staging.get(bytes), () -> {
                giveBack.accept(held[0]);
                slotFreed.run();
            });
        } catch (RuntimeException e) {
            giveBack.accept(held[0]);
            throw e;
        }
    }

    /** @return how the pages were decompressed: on the device (hipCOMP) or on the host */
    static String readParquetColumns(GpuContext context, long stream, String path, int rowGroupStart, int rowGroupCount, int[] columns, int[] kinds, long rows, long stride,
            long outInt32, long outInt64, long outFp64, long outValid, boolean nullable) throws IOException {
        if (path == null || path.isEmpty() || columns == null || kinds == null || columns.length == 0 || rows <= 0 || rows > stride || kinds.length < columns.length) {
            throw new Fallback("argument cases are tier C's");
        }
        List<String> paths = HostColumns.paths(path);
        if (paths.isEmpty() || paths.size() > 1 && rowGroupCount > 0) {
            throw new Fallback("argument cases are tier C's");
        }
        String key = ParquetPrefetcher.key(path, rowGroupStart, rowGroupCount, columns, kinds, rows, nullable);
        Prepared prefetched = ParquetPrefetcher.take(key, path, context.device);
        if (prefetched != null) {
            if (GpuDecompress.forBackend(context.device.getTornadoVMBackend()) == null) {
                readHost(context, stream, prefetched.tasks(), prefetched.specs(), columns, kinds, rows, stride, outInt32, outInt64, outFp64, outValid, nullable, prefetched);
                return "prefetched parallel host decompress, device parse";
            }
            if (VERBOSE) {
                System.err.println("[tornado-parquet] prefetch of " + path + " not used: pages are decompressed on the device");
            }
            prefetched.release().run();
        }
        Plan plan = plan(paths, rowGroupStart, rowGroupCount, columns, kinds, rows, nullable);
        Spec[] specs = plan.specs();
        List<ChunkTask> tasks = plan.tasks();

        GpuDecompress decompressor = GpuDecompress.forBackend(context.device.getTornadoVMBackend());
        boolean onDevice = decompressor != null && compressedEligible(tasks, true);
        if (onDevice || STAGE2 && compressedEligible(tasks, false)) {
            readCompressed(context, onDevice ? decompressor : null, stream, tasks, specs, columns, kinds, rows, stride, outInt32, outInt64, outFp64, outValid, nullable);
            return onDevice ? "device decompress, device parse" : "parallel host decompress, device parse";
        }

        // read, parse and decompress every chunk in parallel
        Chunk[] chunks = new Chunk[tasks.size()];
        try {
            java.util.stream.IntStream.range(0, tasks.size()).parallel().forEach(i -> chunks[i] = readChunk(tasks.get(i), specs[tasks.get(i).column()].width));
        } catch (java.io.UncheckedIOException e) {
            throw e.getCause();
        }
        for (Chunk chunk : chunks) {
            if (chunk.nulls > 0 && !nullable) {
                throw new Fallback("nulls without validity (tier C refuses)");
            }
        }

        // lay the pages out: one byte buffer, one page table, one run table, one value map
        long dataBytes = 16;
        long pageCount = 0;
        long runInts = 0;
        long vmapInts = 0;
        for (Chunk chunk : chunks) {
            dataBytes += chunk.dictionary == null ? 0 : chunk.dictionary.length;
            for (Page page : chunk.pages) {
                dataBytes += page.values.length;
                pageCount++;
                runInts += page.runs.length;
                vmapInts += page.vmap == null ? 0 : page.vmap.length;
            }
        }
        if (dataBytes > (1L << 30) || pageCount * GpuParquetKernels.PAGE_INTS > Integer.MAX_VALUE || runInts > Integer.MAX_VALUE || vmapInts > Integer.MAX_VALUE) {
            throw new Fallback("a read larger than 1 GB of decoded pages");
        }
        int[] columnFirstPage = new int[columns.length];
        int[] columnPages = new int[columns.length];
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment data = arena.allocate(dataBytes, 64);
            MemorySegment pages = pinnedTable(context, Math.max(1, pageCount * GpuParquetKernels.PAGE_INTS) * Integer.BYTES);
            MemorySegment runs = arena.allocate(Math.max(1, runInts) * Integer.BYTES, 64);
            MemorySegment vmap = arena.allocate(Math.max(1, vmapInts) * Integer.BYTES, 64);
            long dataPos = 0;
            int pageIndex = 0;
            int runPos = 0;
            int vmapPos = 0;
            for (int c = 0; c < columns.length; c++) {
                columnFirstPage[c] = pageIndex;
                for (int t = 0; t < tasks.size(); t++) {
                    if (tasks.get(t).column() != c) {
                        continue;
                    }
                    Chunk chunk = chunks[t];
                    int dictOffset = 0;
                    if (chunk.dictionary != null) {
                        dictOffset = (int) dataPos;
                        MemorySegment.copy(chunk.dictionary, 0, data, ValueLayout.JAVA_BYTE, dataPos, chunk.dictionary.length);
                        dataPos += chunk.dictionary.length;
                    }
                    for (Page page : chunk.pages) {
                        int valuesOffset = (int) dataPos;
                        MemorySegment.copy(page.values, 0, data, ValueLayout.JAVA_BYTE, dataPos, page.values.length);
                        dataPos += page.values.length;
                        int runStart = runPos / GpuParquetKernels.RUN_INTS;
                        for (int r = 0; r < page.runs.length; r += GpuParquetKernels.RUN_INTS) {
                            runs.setAtIndex(ValueLayout.JAVA_INT, runPos++, page.runs[r]);
                            runs.setAtIndex(ValueLayout.JAVA_INT, runPos++, page.runs[r + 1]);
                            runs.setAtIndex(ValueLayout.JAVA_INT, runPos++, page.runs[r + 2]);
                            // a bit-packed run's payload is an offset into this page's values
                            runs.setAtIndex(ValueLayout.JAVA_INT, runPos++, page.runs[r + 2] == 1 ? valuesOffset + page.runs[r + 3] : page.runs[r + 3]);
                        }
                        int vmapOffset = -1;
                        if (page.vmap != null) {
                            vmapOffset = vmapPos;
                            MemorySegment.copy(page.vmap, 0, vmap, ValueLayout.JAVA_INT, (long) vmapPos * Integer.BYTES, page.vmap.length);
                            vmapPos += page.vmap.length;
                        }
                        long p = (long) pageIndex * GpuParquetKernels.PAGE_INTS;
                        int width = specs[c].width;
                        int dictValues = chunk.dictionary == null ? 0 : chunk.dictionary.length / width;
                        int[] entry = { page.rowStart, page.rows, page.encoding, valuesOffset, dictOffset, page.bitWidth, runStart, page.runs.length / GpuParquetKernels.RUN_INTS,
                                vmapOffset, valuesOffset, 0, page.runs.length / GpuParquetKernels.RUN_INTS, valuesOffset + page.values.length, dictValues, width };
                        for (int e = 0; e < entry.length; e++) {
                            pages.setAtIndex(ValueLayout.JAVA_INT, p + e, entry[e]);
                        }
                        pageIndex++;
                    }
                }
                columnPages[c] = pageIndex - columnFirstPage[c];
            }

            // stage on the device, on the task's stream
            ensureCapacity(context, dataBytes, Math.max(1, pageCount * GpuParquetKernels.PAGE_INTS), Math.max(1, runInts), Math.max(1, vmapInts));
            DeviceCopy copy = context.copy;
            copy.toDevice(stream, context.dataPtr, data, dataBytes);
            copy.toDevice(stream, context.pagesPtr, pages, Math.max(1, pageCount * GpuParquetKernels.PAGE_INTS) * Integer.BYTES);
            copy.toDevice(stream, context.runsPtr, runs, Math.max(1, runInts) * Integer.BYTES);
            copy.toDevice(stream, context.vmapPtr, vmap, Math.max(1, vmapInts) * Integer.BYTES);

            long[] base = { outInt32, outInt64, outFp64 };
            int[] slot = { 0, 0, 0 };
            for (int c = 0; c < columns.length; c++) {
                if (columns[c] == -1) {
                    int kind = kinds[c] == 3 ? 2 : kinds[c] == 4 ? 1 : kinds[c];
                    copy.toDevice(stream, base[kind] + (long) slot[kind] * stride * WIDTH[kind], arena.allocate(rows * WIDTH[kind], 8), rows * WIDTH[kind]);
                    copy.toDevice(stream, outValid + (long) c * stride, arena.allocate(rows, 8), rows);
                    slot[kind]++;
                }
            }
            copy.synchronize(stream);
            if (DECODE_ALL) {
                decodeAll(context, specs, columns, kinds, (int) rows, stride, columnFirstPage, columnPages, base, nullable ? outValid : 0);
            } else {
                slot = new int[] { 0, 0, 0 };
                for (int c = 0; c < columns.length; c++) {
                    if (columns[c] == -1) {
                        int kind = kinds[c] == 3 ? 2 : kinds[c] == 4 ? 1 : kinds[c];
                        slot[kind]++;
                        continue;
                    }
                    Spec spec = specs[c];
                    long out = base[spec.kind] + (long) slot[spec.kind] * stride * WIDTH[spec.kind];
                    slot[spec.kind]++;
                    decode(context, spec, (int) rows, stride, columnFirstPage[c], columnPages[c], out, nullable ? outValid + (long) c * stride : 0);
                }
            }
        }
        return "host decompress";
    }

    /** What a field is read as, or a {@link Fallback} when this reader does not decode it. */
    private static Spec specOf(Type field, MessageType schema, int requestedKind) {
        int[] scale = new int[1];
        TypeId id = ParquetJava.classify(field, scale);
        if (id == TypeId.UNSUPPORTED || id == TypeId.STRING || id == TypeId.BOOL8) {
            throw new Fallback("type " + id);
        }
        PrimitiveTypeName physical = field.asPrimitiveType().getPrimitiveTypeName();
        if (physical == PrimitiveTypeName.INT96) {
            throw new Fallback("INT96");
        }
        ColumnDescriptor descriptor = schema.getColumnDescription(new String[] { field.getName() });
        if (descriptor.getMaxRepetitionLevel() != 0 || descriptor.getMaxDefinitionLevel() > 1) {
            throw new Fallback("nested or repeated column");
        }
        boolean widenFloat = requestedKind == 3;
        boolean decimal = requestedKind == 4;
        int kind = widenFloat ? 2 : decimal ? 1 : requestedKind;
        boolean narrowInt = !decimal && (id == TypeId.INT8 || id == TypeId.INT16);
        boolean accepted = switch (kind) {
            case 0 -> id == TypeId.INT32 || id == TypeId.TIMESTAMP_DAYS || narrowInt;
            case 1 -> decimal ? id == TypeId.DECIMAL32 || id == TypeId.DECIMAL64
                    : id == TypeId.INT64 || id == TypeId.TIMESTAMP_MILLISECONDS || id == TypeId.TIMESTAMP_MICROSECONDS || id == TypeId.TIMESTAMP_NANOSECONDS || id == TypeId.INT32
                            || narrowInt;
            default -> widenFloat ? id == TypeId.FLOAT32 : id == TypeId.FLOAT64 || id == TypeId.FLOAT32;
        };
        if (!accepted) {
            throw new Fallback("kind mismatch (tier C refuses)");
        }
        Spec spec = new Spec();
        spec.kind = kind;
        spec.type = id;
        spec.physical = physical;
        spec.maxDefinition = descriptor.getMaxDefinitionLevel();
        switch (physical) {
            case INT32 -> {
                spec.srcKind = 0;
                spec.width = 4;
            }
            case INT64 -> {
                spec.srcKind = 1;
                spec.width = 8;
            }
            case FLOAT -> {
                spec.srcKind = 2;
                spec.width = 4;
            }
            case DOUBLE -> {
                spec.srcKind = 3;
                spec.width = 8;
            }
            default -> throw new Fallback("physical type " + physical);
        }
        return spec;
    }

    private static ColumnChunkMetaData chunkOf(BlockMetaData block, String name) {
        for (ColumnChunkMetaData meta : block.getColumns()) {
            String[] path = meta.getPath().toArray();
            if (path.length == 1 && path[0].equals(name)) {
                return meta;
            }
        }
        throw new Fallback("no column chunk " + name);
    }

    /** Reads one column chunk, parses its pages and decompresses them. */
    private static Chunk readChunk(ChunkTask task, int width) {
        byte[] bytes = new byte[(int) task.size()];
        try (FileChannel channel = FileChannel.open(Path.of(task.path()), StandardOpenOption.READ)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            long position = task.start();
            while (buffer.hasRemaining()) {
                int read = channel.read(buffer, position);
                if (read < 0) {
                    throw new Fallback("truncated column chunk");
                }
                position += read;
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        Chunk chunk = new Chunk();
        ByteArrayInputStream in = new ByteArrayInputStream(bytes);
        int row = task.rowStart();
        int rowsLeft = task.rows();
        try {
            while (in.available() > 0 && rowsLeft > 0) {
                PageHeader header = Util.readPageHeader(in);
                byte[] payload = in.readNBytes(header.getCompressed_page_size());
                switch (header.getType()) {
                    case DICTIONARY_PAGE -> {
                        Encoding encoding = header.getDictionary_page_header().getEncoding();
                        if (encoding != Encoding.PLAIN && encoding != Encoding.PLAIN_DICTIONARY) {
                            throw new Fallback("dictionary encoding " + encoding);
                        }
                        chunk.dictionary = decompress(task.codec(), payload, header.getUncompressed_page_size());
                    }
                    case DATA_PAGE -> {
                        DataPageHeader dh = header.getData_page_header();
                        byte[] body = decompress(task.codec(), payload, header.getUncompressed_page_size());
                        int n = dh.getNum_values();
                        int pos = 0;
                        byte[] levels = null;
                        int levelStart = 0;
                        int levelLength = 0;
                        if (task.maxDefinition() > 0) {
                            if (dh.getDefinition_level_encoding() != Encoding.RLE) {
                                throw new Fallback("definition levels " + dh.getDefinition_level_encoding());
                            }
                            levelLength = intLE(body, 0);
                            levelStart = 4;
                            levels = body;
                            pos = 4 + levelLength;
                        }
                        chunk.pages.add(page(chunk, body, levels, levelStart, levelLength, pos, n, dh.getEncoding(), row, width));
                        row += n;
                        rowsLeft -= n;
                    }
                    case DATA_PAGE_V2 -> {
                        DataPageHeaderV2 dh = header.getData_page_header_v2();
                        int repLength = dh.getRepetition_levels_byte_length();
                        int defLength = dh.getDefinition_levels_byte_length();
                        int n = dh.getNum_values();
                        int levelBytes = repLength + defLength;
                        byte[] values = Arrays.copyOfRange(payload, levelBytes, payload.length);
                        if (dh.isIs_compressed()) {
                            values = decompress(task.codec(), values, header.getUncompressed_page_size() - levelBytes);
                        }
                        byte[] body = new byte[defLength + values.length];
                        System.arraycopy(payload, repLength, body, 0, defLength);
                        System.arraycopy(values, 0, body, defLength, values.length);
                        chunk.pages.add(page(chunk, body, task.maxDefinition() > 0 ? body : null, 0, defLength, defLength, n, dh.getEncoding(), row, width));
                        row += n;
                        rowsLeft -= n;
                    }
                    default -> {
                        // index pages and the like carry no values
                    }
                }
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        if (rowsLeft != 0) {
            throw new Fallback("pages do not add up to the row group");
        }
        return chunk;
    }

    /** One data page: its levels give the nulls, its values are PLAIN or dictionary indices. */
    private static Page page(Chunk chunk, byte[] body, byte[] levels, int levelStart, int levelLength, int valuesStart, int rows, Encoding encoding, int rowStart, int width) {
        Page page = new Page();
        page.rowStart = rowStart;
        page.rows = rows;
        int nonNull = rows;
        if (levels != null) {
            byte[] defined = definitions(levels, levelStart, levelLength, rows);
            if (defined != null) {
                page.vmap = new int[rows];
                int v = 0;
                for (int r = 0; r < rows; r++) {
                    page.vmap[r] = defined[r] != 0 ? v++ : -1;
                }
                nonNull = v;
                chunk.nulls += rows - v;
            }
        }
        if (encoding == Encoding.PLAIN) {
            page.encoding = 0;
            page.values = Arrays.copyOfRange(body, valuesStart, body.length);
            if ((long) page.values.length < (long) nonNull * width) {
                throw new Fallback("short PLAIN page");
            }
        } else if (encoding == Encoding.PLAIN_DICTIONARY || encoding == Encoding.RLE_DICTIONARY) {
            if (chunk.dictionary == null) {
                throw new Fallback("dictionary page missing");
            }
            page.encoding = 1;
            page.bitWidth = body.length > valuesStart ? body[valuesStart] & 0xFF : 0;
            if (page.bitWidth > 32) {
                throw new Fallback("bit width " + page.bitWidth);
            }
            // indices without the bit-width byte, padded for the device's 5-byte window
            page.values = Arrays.copyOfRange(body, valuesStart + 1, body.length + 8);
            page.runs = indexRuns(page.values, body.length - valuesStart - 1, page.bitWidth, nonNull);
        } else {
            throw new Fallback("value encoding " + encoding);
        }
        return page;
    }

    /**
     * The definition levels of a page whose maximum level is 1: null when every value is defined
     * (one RLE run of ones, or several), else one byte a row.
     */
    private static byte[] definitions(byte[] b, int start, int length, int rows) {
        int pos = start;
        int end = start + length;
        int filled = 0;
        byte[] defined = null;
        while (filled < rows && pos < end) {
            long header = 0;
            int shift = 0;
            int x;
            do {
                x = b[pos++] & 0xFF;
                header |= (long) (x & 0x7F) << shift;
                shift += 7;
            } while ((x & 0x80) != 0);
            if ((header & 1) == 0) {
                int count = (int) Math.min(header >>> 1, rows - filled);
                int value = b[pos++] & 0xFF;
                if (value != 1 && defined == null) {
                    defined = new byte[rows];
                    Arrays.fill(defined, 0, filled, (byte) 1);
                }
                if (defined != null) {
                    Arrays.fill(defined, filled, filled + count, (byte) value);
                }
                filled += count;
            } else {
                int groups = (int) (header >>> 1);
                int count = Math.min(groups * 8, rows - filled);
                if (defined == null) {
                    defined = new byte[rows];
                    Arrays.fill(defined, 0, filled, (byte) 1);
                }
                for (int i = 0; i < count; i++) {
                    defined[filled + i] = (byte) ((b[pos + (i >>> 3)] >>> (i & 7)) & 1);
                }
                pos += groups;
                filled += count;
            }
        }
        if (filled != rows) {
            throw new Fallback("definition levels short of the page");
        }
        return defined;
    }

    /** The runs of RLE / bit-packed hybrid indices, {@link GpuParquetKernels#RUN_INTS} ints each. */
    private static int[] indexRuns(byte[] b, int length, int bitWidth, int values) {
        int[] runs = new int[64];
        int n = 0;
        int pos = 0;
        int filled = 0;
        int valueBytes = (bitWidth + 7) / 8;
        while (filled < values) {
            if (pos >= length) {
                throw new Fallback("dictionary indices short of the page");
            }
            long header = 0;
            int shift = 0;
            int x;
            do {
                x = b[pos++] & 0xFF;
                header |= (long) (x & 0x7F) << shift;
                shift += 7;
            } while ((x & 0x80) != 0);
            if (n + 4 > runs.length) {
                runs = Arrays.copyOf(runs, runs.length * 2);
            }
            if ((header & 1) == 0) {
                int count = (int) Math.min(header >>> 1, values - filled);
                int value = 0;
                for (int i = 0; i < valueBytes; i++) {
                    value |= (b[pos + i] & 0xFF) << (8 * i);
                }
                pos += valueBytes;
                runs[n++] = filled;
                runs[n++] = count;
                runs[n++] = 0;
                runs[n++] = value;
                filled += count;
            } else {
                int groups = (int) (header >>> 1);
                int count = Math.min(groups * 8, values - filled);
                runs[n++] = filled;
                runs[n++] = count;
                runs[n++] = 1;
                runs[n++] = pos;
                pos += groups * bitWidth;
                filled += count;
            }
        }
        return Arrays.copyOf(runs, n);
    }

    private static int intLE(byte[] b, int at) {
        return (b[at] & 0xFF) | (b[at + 1] & 0xFF) << 8 | (b[at + 2] & 0xFF) << 16 | (b[at + 3] & 0xFF) << 24;
    }

    private static byte[] decompress(CompressionCodecName codec, byte[] payload, int size) throws IOException {
        if (codec == CompressionCodecName.UNCOMPRESSED) {
            return payload;
        }
        if (codec != CompressionCodecName.SNAPPY && codec != CompressionCodecName.ZSTD && codec != CompressionCodecName.GZIP) {
            throw new Fallback("codec " + codec);
        }
        return HostCodecs.INSTANCE.getDecompressor(codec).decompress(BytesInput.from(payload), size).toByteArray();
    }

    private static long grow(long need) {
        long cap = 1024;
        while (cap < need) {
            cap <<= 1;
        }
        return cap;
    }

    private static void ensureCapacity(GpuContext context, long dataBytes, long pageInts, long runInts, long vmapInts) {
        DeviceCopy copy = context.copy;
        if (context.dataCap < dataBytes) {
            copy.free(context.dataPtr);
            context.dataCap = grow(dataBytes);
            // 16 bytes past the capacity: decodeColumns reads values as 32-bit words, up to 8 bytes beyond
            context.dataPtr = copy.allocate(context.dataCap + WORD_SLACK);
        }
        if (context.pagesCap < pageInts) {
            copy.free(context.pagesPtr);
            context.pagesCap = grow(pageInts);
            context.pagesPtr = copy.allocate(context.pagesCap * Integer.BYTES);
        }
        if (context.runsCap < runInts) {
            copy.free(context.runsPtr);
            context.runsCap = grow(runInts);
            context.runsPtr = copy.allocate(context.runsCap * Integer.BYTES);
        }
        if (context.vmapCap < vmapInts) {
            copy.free(context.vmapPtr);
            context.vmapCap = grow(vmapInts);
            context.vmapPtr = copy.allocate(context.vmapCap * Integer.BYTES);
        }
        if (context.dummyValid == 0) {
            context.dummyValid = copy.allocate(64);
        }
    }

    /** {@code -Dtornado.parquet.decodeAll=false} decodes a column a launch (the earlier path). */
    private static final boolean DECODE_ALL = !"false".equalsIgnoreCase(System.getProperty("tornado.parquet.decodeAll", "true"));

    /** Bytes allocated past the staging buffer's capacity, for {@link GpuParquetKernels#decodeColumns}' word reads. */
    static final long WORD_SLACK = 16;

    private record Multi(TornadoExecutionPlan plan, ByteArray data, IntArray words, IntArray pages, IntArray runs, IntArray vmap, IntArray table, IntArray ints, LongArray longs,
            DoubleArray doubles, ByteArray valid, IntArray status) {
    }

    /**
     * Decodes every column of a read in one launch ({@link GpuParquetKernels#decodeColumns}): one
     * table upload and one kernel a read instead of a nested execution per column. Columns the file
     * lacks ({@code columns[c] == -1}) were zero-filled by the caller and keep their output slots.
     */
    private static void decodeAll(GpuContext context, Spec[] specs, int[] columns, int[] kinds, int rows, long stride, int[] columnFirstPage, int[] columnPages, long[] base,
            long outValid) {
        int[] slot = { 0, 0, 0 };
        int decoded = 0;
        int[] cols = new int[columns.length * GpuParquetKernels.COL_INTS];
        for (int c = 0; c < columns.length; c++) {
            int kind = kinds[c] == 3 ? 2 : kinds[c] == 4 ? 1 : kinds[c];
            if (columns[c] != -1) {
                Spec spec = specs[c];
                kind = spec.kind;
                int at = decoded * GpuParquetKernels.COL_INTS;
                cols[at] = columnFirstPage[c];
                cols[at + 1] = columnPages[c];
                cols[at + 2] = spec.width;
                cols[at + 3] = spec.srcKind;
                cols[at + 4] = kind;
                cols[at + 5] = (int) (slot[kind] * stride);
                cols[at + 6] = outValid != 0 ? (int) (c * stride) : -1;
                decoded++;
            }
            slot[kind]++;
        }
        if (decoded == 0) {
            return;
        }
        long[] capacity = new long[3];
        for (int k = 0; k < 3; k++) {
            capacity[k] = Math.max(1, slot[k]) * stride;
        }
        String key = "all:" + decoded + ":" + context.dataCap + ":" + context.pagesCap + ":" + context.runsCap + ":" + context.vmapCap + ":" + stride + ":" + capacity[0] + ":"
                + capacity[1] + ":" + capacity[2] + ":" + columns.length;
        final int decodedColumns = decoded;
        Multi m = context.multis.computeIfAbsent(key, k -> buildMulti(context, decodedColumns, stride, capacity, columns.length));
        m.plan.bindDeviceBuffer(m.data, context.dataPtr, context.dataCap);
        m.plan.bindDeviceBuffer(m.words, context.dataPtr, context.dataCap + WORD_SLACK);
        m.plan.bindDeviceBuffer(m.pages, context.pagesPtr, context.pagesCap * Integer.BYTES);
        m.plan.bindDeviceBuffer(m.runs, context.runsPtr, context.runsCap * Integer.BYTES);
        m.plan.bindDeviceBuffer(m.vmap, context.vmapPtr, context.vmapCap * Integer.BYTES);
        bindOrDummy(context, m.plan, m.ints, base[0], slot[0] > 0, capacity[0] * WIDTH[0]);
        bindOrDummy(context, m.plan, m.longs, base[1], slot[1] > 0, capacity[1] * WIDTH[1]);
        bindOrDummy(context, m.plan, m.doubles, base[2], slot[2] > 0, capacity[2] * WIDTH[2]);
        bindOrDummy(context, m.plan, m.valid, outValid, outValid != 0, (long) columns.length * stride);
        m.table.set(0, rows);
        m.table.set(1, decoded);
        for (int i = 0; i < decoded * GpuParquetKernels.COL_INTS; i++) {
            m.table.set(GpuParquetKernels.TABLE_HEADER + i, cols[i]);
        }
        m.status.set(0, 0);
        m.plan.execute();
        context.device.sync(m.plan.getId());
        if (m.status.get(0) != 0) {
            // the outputs are rewritten by the host path that takes over
            throw new Fallback("a dictionary index lies outside its dictionary");
        }
    }

    /** Binds a view to its output buffer, or to the 64-byte dummy when the read has no column of that kind. */
    private static void bindOrDummy(GpuContext context, TornadoExecutionPlan plan, TornadoNativeArray view, long ptr, boolean present, long bytes) {
        if (present && ptr != 0) {
            plan.bindDeviceBuffer(view, ptr, bytes);
        } else {
            plan.bindDeviceBuffer(view, context.dummyValid, Math.min(64, view.getSize() * view.getElementSize()));
        }
    }

    private static Multi buildMulti(GpuContext context, int decoded, long stride, long[] capacity, int columnCount) {
        ByteArray data = ByteArray.deviceView((int) context.dataCap);
        IntArray words = IntArray.deviceView((int) ((context.dataCap + WORD_SLACK) / Integer.BYTES));
        IntArray pages = IntArray.deviceView((int) context.pagesCap);
        IntArray runs = IntArray.deviceView((int) context.runsCap);
        IntArray vmap = IntArray.deviceView((int) context.vmapCap);
        IntArray table = new IntArray(GpuParquetKernels.TABLE_HEADER + decoded * GpuParquetKernels.COL_INTS);
        IntArray ints = IntArray.deviceView((int) capacity[0]);
        LongArray longs = LongArray.deviceView((int) capacity[1]);
        DoubleArray doubles = DoubleArray.deviceView((int) capacity[2]);
        ByteArray valid = ByteArray.deviceView((int) Math.max(64, columnCount * stride));
        KernelContext kc = new KernelContext();
        String name = "gpqall" + (context.graphs++);
        IntArray status = new IntArray(1);
        TaskGraph graph = new TaskGraph(name).transferToDevice(DataTransferMode.EVERY_EXECUTION, table, status) //
                .task("d", GpuParquetKernels::decodeColumns, kc, words, pages, runs, vmap, table, ints, longs, doubles, valid, status) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, status);
        int perGroup = GpuParquetKernels.DECODE_BLOCK * GpuParquetKernels.ROWS_PER_THREAD;
        int groups = (int) ((stride + perGroup - 1) / perGroup);
        WorkerGrid2D worker = new WorkerGrid2D(Math.max(1, groups) * GpuParquetKernels.DECODE_BLOCK, decoded);
        worker.setLocalWork(GpuParquetKernels.DECODE_BLOCK, 1, 1);
        GridScheduler grid = new GridScheduler();
        grid.addWorkerGrid(name + ".d", worker);
        TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot());
        plan.withDevice(context.device).withGridScheduler(grid);
        return new Multi(plan, data, words, pages, runs, vmap, table, ints, longs, doubles, valid, status);
    }

    /** Decodes one column on the device, through a nested plan over views of the staging and output buffers. */
    private static void decode(GpuContext context, Spec spec, int rows, long stride, int firstPage, int pageCount, long out, long valid) {
        String key = spec.kind + ":" + context.dataCap + ":" + context.pagesCap + ":" + context.runsCap + ":" + context.vmapCap + ":" + stride;
        Nested nested = context.plans.computeIfAbsent(key, k -> build(context, spec.kind, stride));
        nested.plan.bindDeviceBuffer(nested.data, context.dataPtr, context.dataCap);
        nested.plan.bindDeviceBuffer(nested.pages, context.pagesPtr, context.pagesCap * Integer.BYTES);
        nested.plan.bindDeviceBuffer(nested.runs, context.runsPtr, context.runsCap * Integer.BYTES);
        nested.plan.bindDeviceBuffer(nested.vmap, context.vmapPtr, context.vmapCap * Integer.BYTES);
        nested.plan.bindDeviceBuffer(nested.out, out, (long) rows * WIDTH[spec.kind]);
        if (valid != 0) {
            nested.plan.bindDeviceBuffer(nested.valid, valid, rows);
        } else {
            nested.plan.bindDeviceBuffer(nested.valid, context.dummyValid, 1);
        }
        int[] meta = { rows, firstPage, pageCount, spec.width, spec.srcKind, valid != 0 ? 1 : 0 };
        for (int i = 0; i < meta.length; i++) {
            nested.meta.set(i, meta[i]);
        }
        nested.plan.execute();
        context.device.sync(nested.plan.getId());
    }

    private static Nested build(GpuContext context, int kind, long stride) {
        ByteArray data = ByteArray.deviceView((int) context.dataCap);
        IntArray pages = IntArray.deviceView((int) context.pagesCap);
        IntArray runs = IntArray.deviceView((int) context.runsCap);
        IntArray vmap = IntArray.deviceView((int) context.vmapCap);
        IntArray meta = new IntArray(GpuParquetKernels.META_INTS);
        ByteArray valid = ByteArray.deviceView((int) stride);
        KernelContext kc = new KernelContext();
        String name = "gpq" + (context.graphs++);
        TaskGraph graph = new TaskGraph(name).transferToDevice(DataTransferMode.EVERY_EXECUTION, meta);
        TornadoNativeArray out;
        switch (kind) {
            case 0 -> {
                IntArray o = IntArray.deviceView((int) stride);
                out = o;
                graph.task("d", GpuParquetKernels::decodeInt, kc, data, pages, runs, vmap, meta, o, valid);
            }
            case 1 -> {
                LongArray o = LongArray.deviceView((int) stride);
                out = o;
                graph.task("d", GpuParquetKernels::decodeLong, kc, data, pages, runs, vmap, meta, o, valid);
            }
            default -> {
                DoubleArray o = DoubleArray.deviceView((int) stride);
                out = o;
                graph.task("d", GpuParquetKernels::decodeDouble, kc, data, pages, runs, vmap, meta, o, valid);
            }
        }
        WorkerGrid1D worker = new WorkerGrid1D((int) ((stride + 255) / 256 * 256));
        worker.setLocalWork(256, 1, 1);
        GridScheduler grid = new GridScheduler();
        grid.addWorkerGrid(name + ".d", worker);
        ImmutableTaskGraph snapshot = graph.snapshot();
        TornadoExecutionPlan plan = new TornadoExecutionPlan(snapshot);
        plan.withDevice(context.device).withGridScheduler(grid);
        return new Nested(plan, data, pages, runs, vmap, meta, out, valid);
    }
    /** Whether the footer's statistics say the chunk has no nulls. */
    private static boolean knownNoNulls(ColumnChunkMetaData meta) {
        try {
            org.apache.parquet.column.statistics.Statistics<?> stats = meta.getStatistics();
            return stats != null && stats.isNumNullsSet() && stats.getNumNulls() == 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Whether the read can take the staged path: chunks without nulls (the device parses the pages
     * and skips their levels), and codecs the decompressor has -- hipCOMP's on the device, or ZSTD,
     * Snappy and GZIP on the host.
     */
    private static boolean compressedEligible(List<ChunkTask> tasks, boolean onDevice) {
        for (ChunkTask task : tasks) {
            CompressionCodecName codec = task.codec();
            boolean codecOk = codec == CompressionCodecName.UNCOMPRESSED
                    || (onDevice ? GpuDecompress.decompresses(codec) : codec == CompressionCodecName.ZSTD || codec == CompressionCodecName.SNAPPY || codec == CompressionCodecName.GZIP);
            if (!task.noNulls() || !codecOk) {
                return false;
            }
        }
        return !tasks.isEmpty();
    }

    /** Decompresses one page on the host straight into its slot in the staging buffer. */
    private static void hostDecompress(CompressionCodecName codec, RawChunk chunk, RawPage page, MemorySegment data, long outOffset) {
        MemorySegment src = chunk.bytes().asSlice(page.compOffset(), page.compressed() ? page.compSize() : page.outSize());
        MemorySegment dst = data.asSlice(outOffset, page.outSize());
        if (!page.compressed()) {
            MemorySegment.copy(src, 0, dst, 0, page.outSize());
            return;
        }
        if (codec == CompressionCodecName.ZSTD && NativeZstd.available()) {
            NativeZstd.decompress(src, dst);
            return;
        }
        try {
            byte[] out = decompress(codec, src.toArray(ValueLayout.JAVA_BYTE), page.outSize());
            if (out.length != page.outSize()) {
                throw new Fallback(codec + " page decompressed to " + out.length + " of " + page.outSize() + " bytes");
            }
            MemorySegment.copy(out, 0, dst, ValueLayout.JAVA_BYTE, 0, out.length);
        } catch (IOException e) {
            throw new Fallback(codec + ": " + e);
        }
    }

    /** A page of a chunk read raw: where its payload is and what it decodes to. */
    private record RawPage(int kind, int compOffset, int compSize, int outSize, int values, int encoding, int levelMode, boolean compressed) {
    }

    private record RawChunk(MemorySegment bytes, List<RawPage> pages) {
    }

    /** An InputStream over a mapped buffer, for the Thrift page headers. */
    private static final class BufferStream extends java.io.InputStream {
        private final ByteBuffer buffer;

        BufferStream(ByteBuffer buffer) {
            this.buffer = buffer;
        }

        @Override
        public int read() {
            return buffer.hasRemaining() ? buffer.get() & 0xFF : -1;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (!buffer.hasRemaining()) {
                return -1;
            }
            int n = Math.min(len, buffer.remaining());
            buffer.get(b, off, n);
            return n;
        }

        @Override
        public int available() {
            return buffer.remaining();
        }
    }

    /**
     * Maps a column chunk (no copy: the page cache's pages) and parses its page headers, without
     * touching the payloads.
     */
    private static RawChunk readRaw(ChunkTask task, Arena arena) {
        MemorySegment bytes;
        try (FileChannel channel = FileChannel.open(Path.of(task.path()), StandardOpenOption.READ)) {
            bytes = channel.map(FileChannel.MapMode.READ_ONLY, task.start(), task.size(), arena);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        List<RawPage> pages = new ArrayList<>();
        boolean compressedCodec = task.codec() != CompressionCodecName.UNCOMPRESSED;
        ByteBuffer buffer = bytes.asByteBuffer();
        BufferStream in = new BufferStream(buffer);
        int rowsLeft = task.rows();
        try {
            while (buffer.hasRemaining() && rowsLeft > 0) {
                PageHeader header = Util.readPageHeader(in);
                int offset = buffer.position();
                int compSize = header.getCompressed_page_size();
                int uncSize = header.getUncompressed_page_size();
                if (compSize < 0 || offset + compSize > buffer.limit()) {
                    throw new Fallback("page beyond its column chunk");
                }
                buffer.position(offset + compSize);
                switch (header.getType()) {
                    case DICTIONARY_PAGE -> {
                        Encoding encoding = header.getDictionary_page_header().getEncoding();
                        if (encoding != Encoding.PLAIN && encoding != Encoding.PLAIN_DICTIONARY) {
                            throw new Fallback("dictionary encoding " + encoding);
                        }
                        pages.add(new RawPage(0, offset, compSize, uncSize, header.getDictionary_page_header().getNum_values(), 0, 0, compressedCodec));
                    }
                    case DATA_PAGE -> {
                        DataPageHeader dh = header.getData_page_header();
                        if (task.maxDefinition() > 0 && dh.getDefinition_level_encoding() != Encoding.RLE) {
                            throw new Fallback("definition levels " + dh.getDefinition_level_encoding());
                        }
                        int n = dh.getNum_values();
                        pages.add(new RawPage(1, offset, compSize, uncSize, n, encodingOf(dh.getEncoding()), task.maxDefinition() > 0 ? 1 : 0, compressedCodec));
                        rowsLeft -= n;
                    }
                    case DATA_PAGE_V2 -> {
                        DataPageHeaderV2 dh = header.getData_page_header_v2();
                        int levelBytes = dh.getRepetition_levels_byte_length() + dh.getDefinition_levels_byte_length();
                        int n = dh.getNum_values();
                        // the levels are stored uncompressed before the values: decode only the values
                        pages.add(new RawPage(2, offset + levelBytes, compSize - levelBytes, uncSize - levelBytes, n, encodingOf(dh.getEncoding()), 0,
                                compressedCodec && dh.isIs_compressed()));
                        rowsLeft -= n;
                    }
                    default -> {
                        // index pages and the like carry no values
                    }
                }
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        if (rowsLeft != 0) {
            throw new Fallback("pages do not add up to the row group");
        }
        return new RawChunk(bytes, pages);
    }

    private static int encodingOf(Encoding encoding) {
        if (encoding == Encoding.PLAIN) {
            return 0;
        }
        if (encoding == Encoding.PLAIN_DICTIONARY || encoding == Encoding.RLE_DICTIONARY) {
            return 1;
        }
        throw new Fallback("value encoding " + encoding);
    }

    private static long align8(long n) {
        return (n + 7) & ~7L;
    }

    /**
     * The read with decompression on the device too, as cuDF does with nvCOMP: the compressed
     * column chunks go to the device as they are, hipCOMP decompresses every page in one batch per
     * codec, {@link GpuParquetKernels#parsePages} finds each page's values and dictionary runs, and
     * the decode kernels write the outputs. Nothing is written to an output before every page has
     * decompressed and parsed; a failure up to there is a {@link Fallback}.
     */
    private static void readCompressed(GpuContext context, GpuDecompress decompressor, long stream, List<ChunkTask> tasks, Spec[] specs, int[] columns, int[] kinds,
            long rows, long stride, long outInt32, long outInt64, long outFp64, long outValid, boolean nullable) {
        if (decompressor == null) {
            readHost(context, stream, tasks, specs, columns, kinds, rows, stride, outInt32, outInt64, outFp64, outValid, nullable, null);
            return;
        }
        // the column chunks stay mapped until the read is done
        try (Arena maps = FFMSupport.sharedArena()) {
            readMapped(maps, context, decompressor, stream, tasks, specs, columns, kinds, rows, stride, outInt32, outInt64, outFp64, outValid, nullable);
        }
    }

    /**
     * A read's host stage, done: its chunks mapped and their page headers parsed, every page
     * decompressed into {@code data} (pinned), and where each page landed. The mappings are closed;
     * only the page metadata is kept.
     */
    record Prepared(List<ChunkTask> tasks, Spec[] specs, RawChunk[] chunks, int[][] outOffset, long dataBytes, long pageCount, long runInts, long compBytes,
            MemorySegment data, Runnable release, long t0, long t1, long tDecompressed, long devicePtr, long deviceCap) {

        /** The same stage with another release action. */
        Prepared withRelease(Runnable r) {
            return new Prepared(tasks, specs, chunks, outOffset, dataBytes, pageCount, runInts, compBytes, data, r, t0, t1, tDecompressed, devicePtr, deviceCap);
        }

        /** The same stage, its pages now on the device at {@code ptr} (capacity {@code cap}, plus slack). */
        Prepared onDevice(long ptr, long cap, Runnable releaseAll) {
            return new Prepared(tasks, specs, chunks, outOffset, dataBytes, pageCount, runInts, compBytes, null, releaseAll, t0, t1, tDecompressed, ptr, cap);
        }
    }

    /** Pinned host memory of at least the given size. */
    interface Staging {
        MemorySegment get(long bytes);
    }

    /** Maps and parses every chunk of {@code tasks} and decompresses every page on the host, in parallel, into staging. */
    static Prepared hostStage(List<ChunkTask> tasks, Spec[] specs, Staging staging, Runnable release) {
        long t0 = System.nanoTime();
        try (Arena maps = FFMSupport.sharedArena()) {
            RawChunk[] chunks = new RawChunk[tasks.size()];
            try {
                java.util.stream.IntStream.range(0, tasks.size()).parallel().forEach(i -> chunks[i] = readRaw(tasks.get(i), maps));
            } catch (java.io.UncheckedIOException e) {
                throw new Fallback("read failed: " + e.getCause());
            }
            long compBytes = 0;
            for (RawChunk chunk : chunks) {
                compBytes += align8(chunk.bytes().byteSize());
            }
            long dataBytes = 0;
            long pageCount = 0;
            long runInts = 0;
            int[][] outOffset = new int[chunks.length][];
            List<int[]> work = new ArrayList<>();
            for (int t = 0; t < chunks.length; t++) {
                outOffset[t] = new int[chunks[t].pages().size()];
                for (int i = 0; i < chunks[t].pages().size(); i++) {
                    RawPage page = chunks[t].pages().get(i);
                    outOffset[t][i] = (int) dataBytes;
                    dataBytes += align8(page.outSize());
                    if (page.kind() != 0) {
                        pageCount++;
                        if (page.encoding() == 1) {
                            runInts += (long) (page.values() / 8 + 2) * GpuParquetKernels.RUN_INTS;
                        }
                    }
                    if (page.outSize() > 0) {
                        work.add(new int[] { t, i });
                    }
                }
            }
            dataBytes += 16;
            if (dataBytes > (1L << 30) || compBytes > (1L << 30) || runInts > Integer.MAX_VALUE / 2) {
                throw new Fallback("a read larger than 1 GB");
            }
            long t1 = System.nanoTime();
            MemorySegment data = staging.get(dataBytes);
            work.parallelStream().forEach(w -> hostDecompress(tasks.get(w[0]).codec(), chunks[w[0]], chunks[w[0]].pages().get(w[1]), data, outOffset[w[0]][w[1]]));
            long tDecompressed = System.nanoTime();
            return new Prepared(tasks, specs, chunks, outOffset, dataBytes, pageCount, runInts, compBytes, data, release, t0, t1, tDecompressed, 0, 0);
        }
    }

    /** The context's own pinned staging, grown to {@code bytes}. */
    private static MemorySegment contextStaging(GpuContext context, long bytes) {
        if (context.host == null || context.host.byteSize() < bytes) {
            releaseHost(context);
            context.hostArena = FFMSupport.sharedArena();
            context.host = context.hostArena.allocate(grow(bytes), 4096);
            context.copy.register(context.host);
        }
        return context.host.asSlice(0, bytes);
    }

    /**
     * The read with every page decompressed on the host: the host stage (done here, or ahead of
     * time by {@link ParquetPrefetcher} when {@code prepared} is given), one upload, then the device
     * stage.
     */
    private static void readHost(GpuContext context, long stream, List<ChunkTask> tasks, Spec[] specs, int[] columns, int[] kinds, long rows, long stride, long outInt32,
            long outInt64, long outFp64, long outValid, boolean nullable, Prepared prepared) {
        Prepared p = prepared != null ? prepared : hostStage(tasks, specs, bytes -> contextStaging(context, bytes), () -> {
        });
        long savedPtr = 0;
        long savedCap = 0;
        boolean uploaded = p.devicePtr() != 0;
        try {
            ensureCapacity(context, uploaded ? 1 : p.dataBytes(), Math.max(1, p.pageCount() * GpuParquetKernels.PAGE_INTS), Math.max(1, p.runInts()), 1);
            DeviceCopy copy = context.copy;
            long tStart = System.nanoTime();
            if (uploaded) {
                // the prefetcher uploaded the pages already: decode from its buffer
                savedPtr = context.dataPtr;
                savedCap = context.dataCap;
                context.dataPtr = p.devicePtr();
                context.dataCap = p.deviceCap();
            } else {
                copy.toDevice(stream, context.dataPtr, p.data(), p.dataBytes());
                copy.synchronize(stream);
            }
            long tUploaded = System.nanoTime();
            // a prefetched read's host stage ran earlier: its phases are reported as they took, ending where the upload began
            long shift = prepared != null ? tStart - p.tDecompressed() : 0;
            deviceFinish(context, stream, p.tasks(), p.specs(), p.chunks(), p.outOffset(), p.pageCount(), columns, kinds, rows, stride, outInt32, outInt64, outFp64, outValid,
                    nullable, uploaded ? "prefetched and uploaded" : prepared != null ? "prefetched host decompress" : "host decompress", p.compBytes(), p.dataBytes(),
                    new long[] { p.t0() + shift, p.t1() + shift, p.tDecompressed() + shift, tUploaded }, true);
        } finally {
            if (uploaded) {
                context.dataPtr = savedPtr;
                context.dataCap = savedCap;
            }
            p.release().run();
        }
    }

    private static void readMapped(Arena maps, GpuContext context, GpuDecompress decompressor, long stream, List<ChunkTask> tasks, Spec[] specs, int[] columns,
            int[] kinds, long rows, long stride, long outInt32, long outInt64, long outFp64, long outValid, boolean nullable) {
        long t0 = System.nanoTime();
        RawChunk[] chunks = new RawChunk[tasks.size()];
        try {
            java.util.stream.IntStream.range(0, tasks.size()).parallel().forEach(i -> chunks[i] = readRaw(tasks.get(i), maps));
        } catch (java.io.UncheckedIOException e) {
            throw new Fallback("read failed: " + e.getCause());
        }
        // layout: the compressed chunks back to back; each page's output in the data buffer
        long compBytes = 0;
        long[] chunkBase = new long[chunks.length];
        for (int t = 0; t < chunks.length; t++) {
            chunkBase[t] = compBytes;
            compBytes += align8(chunks[t].bytes().byteSize());
        }
        long dataBytes = 0;
        long pageCount = 0;
        long runInts = 0;
        int[][] outOffset = new int[chunks.length][];
        for (int t = 0; t < chunks.length; t++) {
            outOffset[t] = new int[chunks[t].pages().size()];
            for (int i = 0; i < chunks[t].pages().size(); i++) {
                RawPage page = chunks[t].pages().get(i);
                outOffset[t][i] = (int) dataBytes;
                dataBytes += align8(page.outSize());
                if (page.kind() != 0) {
                    pageCount++;
                    if (page.encoding() == 1) {
                        runInts += (long) (page.values() / 8 + 2) * GpuParquetKernels.RUN_INTS;
                    }
                }
            }
        }
        dataBytes += 16;
        if (dataBytes > (1L << 30) || compBytes > (1L << 30) || runInts > Integer.MAX_VALUE / 2) {
            throw new Fallback("a read larger than 1 GB");
        }
        ensureCapacity(context, dataBytes, Math.max(1, pageCount * GpuParquetKernels.PAGE_INTS), Math.max(1, runInts), 1);
        DeviceCopy copy = context.copy;
        if (decompressor != null && context.compCap < compBytes) {
            copy.free(context.compPtr);
            context.compCap = grow(compBytes);
            context.compPtr = copy.allocate(context.compCap);
        }
        long t1 = System.nanoTime();
        long tDecompressed = 0;
        long tUploaded = 0;
        try (Arena arena = FFMSupport.sharedArena()) {
            if (decompressor == null) {
                // every page decompressed on the host, in parallel, into one pinned staging buffer: one upload
                if (context.host == null || context.host.byteSize() < dataBytes) {
                    releaseHost(context);
                    context.hostArena = FFMSupport.sharedArena();
                    context.host = context.hostArena.allocate(grow(dataBytes), 4096);
                    copy.register(context.host);
                }
                MemorySegment data = context.host.asSlice(0, dataBytes);
                List<int[]> work = new ArrayList<>();
                for (int t = 0; t < chunks.length; t++) {
                    for (int i = 0; i < chunks[t].pages().size(); i++) {
                        if (chunks[t].pages().get(i).outSize() > 0) {
                            work.add(new int[] { t, i });
                        }
                    }
                }
                work.parallelStream().forEach(w -> hostDecompress(tasks.get(w[0]).codec(), chunks[w[0]], chunks[w[0]].pages().get(w[1]), data, outOffset[w[0]][w[1]]));
                tDecompressed = System.nanoTime();
                copy.toDevice(stream, context.dataPtr, data, dataBytes);
                copy.synchronize(stream);
                tUploaded = System.nanoTime();
            } else {
            // the compressed chunks, and every uncompressed page straight into its output slot
            MemorySegment comp = arena.allocate(Math.max(8, compBytes), 64);
            for (int t = 0; t < chunks.length; t++) {
                MemorySegment.copy(chunks[t].bytes(), 0, comp, chunkBase[t], chunks[t].bytes().byteSize());
            }
            copy.toDevice(stream, context.compPtr, comp, compBytes);
            copy.synchronize(stream);
            tUploaded = System.nanoTime();
            List<long[]> zstd = new ArrayList<>();
            List<long[]> snappy = new ArrayList<>();
            for (int t = 0; t < chunks.length; t++) {
                for (int i = 0; i < chunks[t].pages().size(); i++) {
                    RawPage page = chunks[t].pages().get(i);
                    if (page.outSize() <= 0) {
                        continue;
                    }
                    if (!page.compressed()) {
                        MemorySegment raw = arena.allocate(page.outSize(), 8);
                        MemorySegment.copy(chunks[t].bytes(), page.compOffset(), raw, 0, page.outSize());
                        copy.toDevice(stream, context.dataPtr + outOffset[t][i], raw, page.outSize());
                        continue;
                    }
                    long[] item = { context.compPtr + chunkBase[t] + page.compOffset(), page.compSize(), page.outSize(), context.dataPtr + outOffset[t][i] };
                    (tasks.get(t).codec() == CompressionCodecName.ZSTD ? zstd : snappy).add(item);
                }
            }
            for (int b = 0; b < 2; b++) {
                List<long[]> batch = b == 0 ? zstd : snappy;
                CompressionCodecName codec = b == 0 ? CompressionCodecName.ZSTD : CompressionCodecName.SNAPPY;
                if (batch.isEmpty()) {
                    continue;
                }
                int n = batch.size();
                long maxOut = 0;
                MemorySegment arrays = arena.allocate((long) n * 8 * 5 + (long) n * 4, 64);
                for (int i = 0; i < n; i++) {
                    long[] item = batch.get(i);
                    arrays.setAtIndex(ValueLayout.JAVA_LONG, i, item[0]);
                    arrays.setAtIndex(ValueLayout.JAVA_LONG, n + i, item[1]);
                    arrays.setAtIndex(ValueLayout.JAVA_LONG, 2L * n + i, item[2]);
                    arrays.setAtIndex(ValueLayout.JAVA_LONG, 3L * n + i, item[3]);
                    maxOut = Math.max(maxOut, item[2]);
                }
                long auxBytes = arrays.byteSize();
                if (context.auxCap < auxBytes) {
                    copy.free(context.auxPtr);
                    context.auxCap = grow(auxBytes);
                    context.auxPtr = copy.allocate(context.auxCap);
                }
                long temp = decompressor.tempBytes(codec, n, maxOut);
                if (context.tempCap < temp) {
                    copy.free(context.tempPtr);
                    context.tempCap = grow(Math.max(temp, 1));
                    context.tempPtr = copy.allocate(context.tempCap);
                }
                copy.toDevice(stream, context.auxPtr, arrays, auxBytes);
                long a = context.auxPtr;
                decompressor.decompress(codec, a, a + 8L * n, a + 16L * n, a + 32L * n, n, context.tempPtr, context.tempCap, a + 24L * n, a + 40L * n, stream);
                copy.synchronize(stream);
                // every page must have decompressed to its declared size
                copy.toHost(stream, arrays, context.auxPtr, auxBytes);
                copy.synchronize(stream);
                for (int i = 0; i < n; i++) {
                    int status = arrays.get(ValueLayout.JAVA_INT, 40L * n + 4L * i);
                    long actual = arrays.getAtIndex(ValueLayout.JAVA_LONG, 4L * n + i);
                    if (status != 0 || actual != batch.get(i)[2]) {
                        throw new Fallback("hipCOMP " + codec + " page " + i + ": status " + status + ", " + actual + " of " + batch.get(i)[2] + " bytes");
                    }
                }
            }

            tDecompressed = System.nanoTime();
            }

            deviceFinish(context, stream, tasks, specs, chunks, outOffset, pageCount, columns, kinds, rows, stride, outInt32, outInt64, outFp64, outValid, nullable,
                    decompressor == null ? "host decompress" : "hipCOMP", compBytes, dataBytes, new long[] { t0, t1, tDecompressed, tUploaded }, decompressor == null);
        }
    }

    /**
     * The device stage of a staged read, once every page is in the device's data buffer: the page
     * table, {@link GpuParquetKernels#parsePages}, the zero-filled absent columns and the decode.
     */
    private static void deviceFinish(GpuContext context, long stream, List<ChunkTask> tasks, Spec[] specs, RawChunk[] chunks, int[][] outOffset, long pageCount, int[] columns,
            int[] kinds, long rows, long stride, long outInt32, long outInt64, long outFp64, long outValid, boolean nullable, String mode, long compBytes, long dataBytes,
            long[] times, boolean hostDecompressed) {
        DeviceCopy copy = context.copy;
        long t0 = times[0];
        long t1 = times[1];
        long tDecompressed = times[2];
        long tUploaded = times[3];
        try (Arena arena = Arena.ofConfined()) {
        // the page table: host fields now, value offsets, bit widths and runs from parsePages
        MemorySegment pages = pinnedTable(context, Math.max(1, pageCount * GpuParquetKernels.PAGE_INTS) * Integer.BYTES);
        int[] columnFirstPage = new int[columns.length];
        int[] columnPages = new int[columns.length];
        int pageIndex = 0;
        int runSlot = 0;
        for (int c = 0; c < columns.length; c++) {
            columnFirstPage[c] = pageIndex;
            for (int t = 0; t < tasks.size(); t++) {
                if (tasks.get(t).column() != c) {
                    continue;
                }
                int dictOffset = -1;
                int dictValues = 0;
                int row = tasks.get(t).rowStart();
                for (int i = 0; i < chunks[t].pages().size(); i++) {
                    RawPage page = chunks[t].pages().get(i);
                    if (page.kind() == 0) {
                        dictOffset = outOffset[t][i];
                        // the values the dictionary page holds, never more than its bytes allow
                        dictValues = Math.min(page.values(), page.outSize() / specs[c].width);
                        continue;
                    }
                    if (page.encoding() == 1 && dictOffset < 0) {
                        throw new Fallback("dictionary page missing");
                    }
                    int capacity = page.encoding() == 1 ? page.values() / 8 + 2 : 0;
                    int[] entry = { row, page.values(), page.encoding(), outOffset[t][i], Math.max(dictOffset, 0), 0, runSlot, 0, -1, outOffset[t][i], page.levelMode(),
                            capacity, outOffset[t][i] + page.outSize(), dictValues, specs[c].width };
                    long p = (long) pageIndex * GpuParquetKernels.PAGE_INTS;
                    for (int e = 0; e < entry.length; e++) {
                        pages.setAtIndex(ValueLayout.JAVA_INT, p + e, entry[e]);
                    }
                    runSlot += capacity;
                    row += page.values();
                    pageIndex++;
                }
            }
            columnPages[c] = pageIndex - columnFirstPage[c];
        }
        long pageBytes = Math.max(1, pageCount * GpuParquetKernels.PAGE_INTS) * Integer.BYTES;
        long tTable0 = System.nanoTime();
        copy.toDevice(stream, context.pagesPtr, pages, pageBytes);
        copy.synchronize(stream);
        long tParse0 = System.nanoTime();
        parse(context, (int) pageCount);
        // a page whose runs did not parse is a fallback, before any output is written
        copy.toHost(stream, pages, context.pagesPtr, pageBytes);
        copy.synchronize(stream);
        for (int i = 0; i < pageCount; i++) {
            if (pages.getAtIndex(ValueLayout.JAVA_INT, (long) i * GpuParquetKernels.PAGE_INTS + 7) < 0) {
                throw new Fallback("page " + i + ": levels, values or dictionary runs out of the page's bounds");
            }
        }

        long tParsed = System.nanoTime();
        long[] base = { outInt32, outInt64, outFp64 };
        int[] slot = { 0, 0, 0 };
        for (int c = 0; c < columns.length; c++) {
            if (columns[c] == -1) {
                int kind = kinds[c] == 3 ? 2 : kinds[c] == 4 ? 1 : kinds[c];
                copy.toDevice(stream, base[kind] + (long) slot[kind] * stride * WIDTH[kind], arena.allocate(rows * WIDTH[kind], 8), rows * WIDTH[kind]);
                copy.toDevice(stream, outValid + (long) c * stride, arena.allocate(rows, 8), rows);
                slot[kind]++;
            }
        }
        copy.synchronize(stream);
        if (DECODE_ALL) {
            decodeAll(context, specs, columns, kinds, (int) rows, stride, columnFirstPage, columnPages, base, nullable ? outValid : 0);
        } else {
            slot = new int[] { 0, 0, 0 };
            for (int c = 0; c < columns.length; c++) {
                if (columns[c] == -1) {
                    int kind = kinds[c] == 3 ? 2 : kinds[c] == 4 ? 1 : kinds[c];
                    slot[kind]++;
                    continue;
                }
                Spec spec = specs[c];
                long out = base[spec.kind] + (long) slot[spec.kind] * stride * WIDTH[spec.kind];
                slot[spec.kind]++;
                decode(context, spec, (int) rows, stride, columnFirstPage[c], columnPages[c], out, nullable ? outValid + (long) c * stride : 0);
            }
        }
        long tDone = System.nanoTime();
        if (VERBOSE) {
            System.err.printf("[tornado-parquet] phases (%s): %d chunks, %d pages, %.1f MB compressed -> %.1f MB | read+headers %.1f ms, %s %.1f ms, upload %.1f ms, parse %.1f ms,"
                    + " table upload %.1f ms, decode %.1f ms, total %.1f ms%n", mode, chunks.length, pageCount, compBytes / 1e6, dataBytes / 1e6,
                    (t1 - t0) / 1e6, hostDecompressed ? "decompress" : "decompress (device)",
                    (hostDecompressed ? tDecompressed - t1 : tDecompressed - tUploaded) / 1e6,
                    (hostDecompressed ? tUploaded - tDecompressed : tUploaded - t1) / 1e6, (tParsed - tParse0) / 1e6, (tParse0 - tTable0) / 1e6, (tDone - tParsed) / 1e6, (tDone - t0) / 1e6);
        }
        }
    }

    /** Runs {@link GpuParquetKernels#parsePages} over the read's pages. */
    private static void parse(GpuContext context, int pageCount) {
        if (pageCount == 0) {
            return;
        }
        String key = context.dataCap + ":" + context.pagesCap + ":" + context.runsCap;
        Parse parse = context.parsers.computeIfAbsent(key, k -> {
            ByteArray data = ByteArray.deviceView((int) context.dataCap);
            IntArray pages = IntArray.deviceView((int) context.pagesCap);
            IntArray runs = IntArray.deviceView((int) context.runsCap);
            IntArray meta = new IntArray(1);
            String name = "gpqp" + (context.graphs++);
            TaskGraph graph = new TaskGraph(name).transferToDevice(DataTransferMode.EVERY_EXECUTION, meta).task("p", GpuParquetKernels::parsePages, new KernelContext(), data,
                    pages, runs, meta);
            // one thread a page; the page capacity bounds the grid
            int threads = (int) Math.max(64, (context.pagesCap / GpuParquetKernels.PAGE_INTS + 63) / 64 * 64);
            WorkerGrid1D worker = new WorkerGrid1D(threads);
            worker.setLocalWork(64, 1, 1);
            GridScheduler grid = new GridScheduler();
            grid.addWorkerGrid(name + ".p", worker);
            TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot());
            plan.withDevice(context.device).withGridScheduler(grid);
            return new Parse(plan, data, pages, runs, meta);
        });
        parse.plan.bindDeviceBuffer(parse.data, context.dataPtr, context.dataCap);
        parse.plan.bindDeviceBuffer(parse.pages, context.pagesPtr, context.pagesCap * Integer.BYTES);
        parse.plan.bindDeviceBuffer(parse.runs, context.runsPtr, context.runsCap * Integer.BYTES);
        parse.meta.set(0, pageCount);
        parse.plan.execute();
        context.device.sync(parse.plan.getId());
    }

    /** Unpins and frees a context's host staging buffer. */
    private static void releaseHost(GpuContext context) {
        if (context.host != null) {
            context.copy.unregister(context.host);
            context.hostArena.close();
            context.host = null;
            context.hostArena = null;
        }
        releaseTable(context);
    }

    private static void releaseTable(GpuContext context) {
        if (context.table != null) {
            context.copy.unregister(context.table);
            context.tableArena.close();
            context.table = null;
            context.tableArena = null;
        }
    }

    /**
     * {@code bytes} of pinned host memory for the page table, kept across reads. Pageable memory
     * would be staged by the runtime on each copy, and on ROCm a read then waits behind other
     * streams' work at the copy and its synchronisation.
     */
    private static MemorySegment pinnedTable(GpuContext context, long bytes) {
        if (context.table == null || context.table.byteSize() < bytes) {
            releaseTable(context);
            context.tableArena = FFMSupport.sharedArena();
            context.table = context.tableArena.allocate(grow(Math.max(bytes, 4096)), 4096);
            context.copy.register(context.table);
        }
        return context.table.asSlice(0, bytes);
    }
}
