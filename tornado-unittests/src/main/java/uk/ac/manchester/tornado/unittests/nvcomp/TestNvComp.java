/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package uk.ac.manchester.tornado.unittests.nvcomp;

import static uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider.getTornadoRuntime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.nvcomp.NvComp;
import uk.ac.manchester.tornado.nvcomp.NvCompCodec;
import uk.ac.manchester.tornado.nvcomp.provider.NvCompLibraryProvider;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;
import uk.ac.manchester.tornado.unittests.common.TornadoVMCUDANotSupported;

/**
 * {@link NvComp#decompress} against chunks compressed by the reference libraries (zstd and Snappy as
 * Arrow's codecs write them, which is what Parquet writers produce): a column of longs, text, and
 * bytes that barely compress. The resources {@code chunks.zstd} and {@code chunks.snappy} hold the
 * three compressed back to back; the plain bytes are rebuilt here from the same formulas.
 *
 * <p>
 * How to run.
 *
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.nvcomp.TestNvComp
 * </code>
 */
public class TestNvComp extends TornadoTestBase {

    private static final int[] PLAIN_SIZES = { 32768, 16890, 1000 };
    private static final int[] ZSTD_SIZES = { 2739, 1662, 1010 };
    private static final int[] SNAPPY_SIZES = { 9550, 8263, 1005 };

    @BeforeEach
    public void nvcompMustBeAvailable() {
        TornadoVMBackendType backendType = getTornadoRuntime().getDefaultDevice().getTornadoVMBackend();
        if (backendType != TornadoVMBackendType.CUDA) {
            String message = "nvCOMP library tasks require the CUDA backend (default device is " + backendType + ")";
            switch (backendType) {
                case OPENCL, METAL, HIP -> assertNotBackend(backendType, message);
                default -> throw new TornadoVMCUDANotSupported(message);
            }
        }
        if (!NvCompLibraryProvider.isAvailable()) {
            throw new TornadoVMCUDANotSupported("nvCOMP 5 is not available on this host");
        }
    }

    /** The three plain chunks, back to back: longs i / 3, lines "row i", and a poorly compressible sequence. */
    private static byte[] plain() {
        ByteBuffer out = ByteBuffer.allocate(PLAIN_SIZES[0] + PLAIN_SIZES[1] + PLAIN_SIZES[2]).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 4096; i++) {
            out.putLong(i / 3);
        }
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 2000; i++) {
            text.append("row ").append(i).append('\n');
        }
        out.put(text.toString().getBytes(StandardCharsets.US_ASCII));
        for (int i = 0; i < 1000; i++) {
            out.put((byte) (((i * i * 7 + i) >> 3) & 0xFF));
        }
        return out.array();
    }

    private static byte[] resource(String name) {
        try (InputStream in = TestNvComp.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException("missing test resource " + name);
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static LongArray offsets(int[] sizes) {
        LongArray offsets = new LongArray(sizes.length + 1);
        long at = 0;
        offsets.set(0, 0);
        for (int i = 0; i < sizes.length; i++) {
            at += sizes[i];
            offsets.set(i + 1, at);
        }
        return offsets;
    }

    private static ByteArray bytes(byte[] values) {
        ByteArray array = new ByteArray(values.length);
        for (int i = 0; i < values.length; i++) {
            array.set(i, values[i]);
        }
        return array;
    }

    private static byte[] toBytes(ByteArray array) {
        byte[] values = new byte[array.getSize()];
        for (int i = 0; i < values.length; i++) {
            values[i] = array.get(i);
        }
        return values;
    }

    private static byte[] decompress(NvCompCodec codec, byte[] compressedBytes, int[] compressedSizes, int[] plainSizes) throws TornadoExecutionPlanException {
        ByteArray compressed = bytes(compressedBytes);
        LongArray compressedOffsets = offsets(compressedSizes);
        LongArray plainOffsets = offsets(plainSizes);
        ByteArray plain = new ByteArray((int) plainOffsets.get(plainSizes.length));
        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, compressed, compressedOffsets, plainOffsets) //
                .libraryTask("decompress", NvComp::decompress, codec, compressed, compressedOffsets, plain, plainOffsets, compressedSizes.length) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, plain);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.execute();
        }
        return toBytes(plain);
    }

    @Test
    public void testZstdChunks() throws TornadoExecutionPlanException {
        assertArrayEquals(plain(), decompress(NvCompCodec.ZSTD, resource("chunks.zstd"), ZSTD_SIZES, PLAIN_SIZES));
    }

    @Test
    public void testSnappyChunks() throws TornadoExecutionPlanException {
        assertArrayEquals(plain(), decompress(NvCompCodec.SNAPPY, resource("chunks.snappy"), SNAPPY_SIZES, PLAIN_SIZES));
    }

    /** Many chunks in one batch, as a column chunk's pages: the three chunks a hundred times over. */
    @Test
    public void testManyChunks() throws TornadoExecutionPlanException {
        int copies = 100;
        byte[] once = resource("chunks.zstd");
        byte[] compressed = new byte[once.length * copies];
        byte[] expected = new byte[plain().length * copies];
        int[] compressedSizes = new int[3 * copies];
        int[] plainSizes = new int[3 * copies];
        for (int c = 0; c < copies; c++) {
            System.arraycopy(once, 0, compressed, c * once.length, once.length);
            System.arraycopy(plain(), 0, expected, c * plain().length, plain().length);
            System.arraycopy(ZSTD_SIZES, 0, compressedSizes, 3 * c, 3);
            System.arraycopy(PLAIN_SIZES, 0, plainSizes, 3 * c, 3);
        }
        assertArrayEquals(expected, decompress(NvCompCodec.ZSTD, compressed, compressedSizes, plainSizes));
    }

    /** One plan, a different number of chunks each execution: the count is read from its holder when the task runs. */
    @Test
    public void testChunkCountHolder() throws TornadoExecutionPlanException {
        ByteArray compressed = bytes(resource("chunks.zstd"));
        LongArray compressedOffsets = offsets(ZSTD_SIZES);
        LongArray plainOffsets = offsets(PLAIN_SIZES);
        ByteArray plain = new ByteArray((int) plainOffsets.get(PLAIN_SIZES.length));
        IntArray chunkCount = new IntArray(1);
        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, compressed, compressedOffsets, plainOffsets, chunkCount) //
                .libraryTask("decompress", NvComp::decompress, NvCompCodec.ZSTD, compressed, compressedOffsets, plain, plainOffsets, chunkCount) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, plain);
        byte[] expected = plain();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            for (int chunks = 1; chunks <= 3; chunks++) {
                plain.init((byte) 0);
                chunkCount.set(0, chunks);
                executionPlan.execute();
                byte[] got = toBytes(plain);
                int end = (int) plainOffsets.get(chunks);
                for (int i = 0; i < got.length; i++) {
                    assertEquals(i < end ? expected[i] : 0, got[i], chunks + " chunks, byte " + i);
                }
            }
        }
    }

    /** A plan executed again decompresses into the same buffers, reusing the context's tables. */
    @Test
    public void testRepeatedExecutions() throws TornadoExecutionPlanException {
        ByteArray compressed = bytes(resource("chunks.zstd"));
        LongArray compressedOffsets = offsets(ZSTD_SIZES);
        LongArray plainOffsets = offsets(PLAIN_SIZES);
        ByteArray plain = new ByteArray((int) plainOffsets.get(PLAIN_SIZES.length));
        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, compressed, compressedOffsets, plainOffsets) //
                .libraryTask("decompress", NvComp::decompress, NvCompCodec.ZSTD, compressed, compressedOffsets, plain, plainOffsets, ZSTD_SIZES.length) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, plain);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            for (int run = 0; run < 3; run++) {
                plain.init((byte) 0);
                executionPlan.execute();
                assertArrayEquals(plain(), toBytes(plain), "run " + run);
            }
        }
    }

    private static void plusOne(KernelContext context, ByteArray in, ByteArray out) {
        int i = context.globalIdx;
        if (i < in.getSize()) {
            out.set(i, (byte) (in.get(i) + 1));
        }
    }

    /** A kernel after the decompression reads its output on the device: the plain bytes never cross to the host. */
    @Test
    public void testKernelReadsDecompressedBytes() throws TornadoExecutionPlanException {
        ByteArray compressed = bytes(resource("chunks.snappy"));
        LongArray compressedOffsets = offsets(SNAPPY_SIZES);
        LongArray plainOffsets = offsets(PLAIN_SIZES);
        int size = (int) plainOffsets.get(PLAIN_SIZES.length);
        ByteArray plain = new ByteArray(size);
        ByteArray out = new ByteArray(size);
        KernelContext context = new KernelContext();
        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, compressed, compressedOffsets, plainOffsets) //
                .libraryTask("decompress", NvComp::decompress, NvCompCodec.SNAPPY, compressed, compressedOffsets, plain, plainOffsets, SNAPPY_SIZES.length) //
                .task("plusOne", TestNvComp::plusOne, context, plain, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        WorkerGrid1D grid = new WorkerGrid1D(size);
        grid.setLocalWork(256, 1, 1);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withGridScheduler(new GridScheduler("s0.plusOne", grid)).execute();
        }
        byte[] expected = plain();
        for (int i = 0; i < expected.length; i++) {
            expected[i]++;
        }
        assertArrayEquals(expected, toBytes(out));
    }

    /** A chunk that decompresses to another size than the one given for it fails the execution. */
    @Test
    public void testWrongPlainSizeFails() {
        int[] wrong = { PLAIN_SIZES[0], PLAIN_SIZES[1] + 8, PLAIN_SIZES[2] };
        Exception e = assertThrows(Exception.class, () -> decompress(NvCompCodec.SNAPPY, resource("chunks.snappy"), SNAPPY_SIZES, wrong));
        assertEquals("[ERROR] NvComp.decompress: SNAPPY chunk 1 decompressed to 16890 bytes, not the 16898 given for it", rootMessage(e));
    }

    private static String rootMessage(Throwable t) {
        Throwable cause = t;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause.getMessage();
    }
}
