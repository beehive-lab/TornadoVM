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
package uk.ac.manchester.tornado.nvcomp;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;

/**
 * Batched decompression on the device through NVIDIA nvCOMP, as a TornadoVM library task.
 *
 * <p>
 * Many independent compressed chunks -- the pages of a Parquet column chunk, say -- are
 * decompressed in one call, from one TornadoVM array into another, without a round trip through
 * the host:
 *
 * <pre>{@code
 * TaskGraph graph = new TaskGraph("pages")
 *         .transferToDevice(DataTransferMode.EVERY_EXECUTION, compressed, compressedOffsets, plainOffsets)
 *         .libraryTask("decompress", NvComp.decompress(NvCompCodec.ZSTD, compressed, compressedOffsets, plain, plainOffsets, pages))
 *         .task("decode", MyKernels::decode, context, plain, ...)
 *         .transferToHost(DataTransferMode.EVERY_EXECUTION, result);
 * }</pre>
 *
 * <p>
 * Chunk {@code i} is the bytes of {@code compressed} from {@code compressedOffsets[i]} to
 * {@code compressedOffsets[i + 1]}; it decompresses into {@code plain} from
 * {@code plainOffsets[i]} to {@code plainOffsets[i + 1]}, which must be its exact decompressed
 * size. Both offset arrays hold {@code chunks + 1} values, ascending. They are read on the host
 * when the task runs: the layout is the caller's, known before the bytes reach the device.
 *
 * <p>
 * Every chunk's outcome is checked before the task returns: a chunk nvCOMP reports as failed, or
 * one whose decompressed size is not the size given for it, fails the execution with the chunk's
 * index. The check waits for the device, so the task cannot be recorded into a CUDA graph.
 *
 * <p>
 * The input must be well formed. nvCOMP does not validate a damaged ZSTD chunk: it may report a
 * wrong size for it, which fails the execution as above, or its kernel may read out of bounds and
 * fault the device, which leaves the CUDA context unusable. A caller reading untrusted data checks
 * it first (a Parquet page's CRC, say) or decompresses it on the host.
 *
 * <p>
 * The provider needs {@code libnvcomp.so} (nvCOMP 5), which cuDF's packages also ship, on the
 * library path, and runs on the CUDA backend only.
 */
public final class NvComp {

    public static final String LIBRARY_NAME = "nvidia/nvcomp";

    /** The function name a {@link LibraryTaskDescriptor} of {@link #decompress} carries. */
    public static final String DECOMPRESS = "nvcompBatchedDecompress";

    private NvComp() {
    }

    /**
     * Decompresses {@code chunks} chunks of {@code compressed} into {@code plain} in one batched
     * call.
     *
     * @param codec
     *     the codec every chunk is compressed with
     * @param compressed
     *     the compressed chunks, back to back
     * @param compressedOffsets
     *     {@code chunks + 1} ascending byte offsets into {@code compressed}
     * @param plain
     *     receives the decompressed chunks
     * @param plainOffsets
     *     {@code chunks + 1} ascending byte offsets into {@code plain}: chunk {@code i}'s
     *     exact decompressed extent
     * @param chunks
     *     the number of chunks, 0 or more
     * @return the library task
     * @throws IllegalArgumentException
     *     if {@code chunks} is negative or an offset array is too short for it
     */
    public static LibraryTaskDescriptor decompress(NvCompCodec codec, ByteArray compressed, LongArray compressedOffsets, ByteArray plain, LongArray plainOffsets, int chunks) {
        if (codec == null) {
            throw new IllegalArgumentException("NvComp.decompress: no codec");
        }
        if (chunks < 0) {
            throw new IllegalArgumentException("NvComp.decompress: " + chunks + " chunks");
        }
        if (compressedOffsets.getSize() < chunks + 1L || plainOffsets.getSize() < chunks + 1L) {
            throw new IllegalArgumentException("NvComp.decompress: " + chunks + " chunks need " + (chunks + 1L) + " offsets each, not " + compressedOffsets.getSize() + " and "
                    + plainOffsets.getSize());
        }
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction(DECOMPRESS) //
                .withParameters(new Object[] { compressed, compressedOffsets, plain, plainOffsets, chunks, codec.ordinal() }) //
                .withAccess(new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.READ_WRITE, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY });
    }

    /**
     * As {@link #decompress(NvCompCodec, ByteArray, LongArray, ByteArray, LongArray, int)}, with the
     * chunk count read from {@code chunkCount[0]} on the host each time the task runs: a plan built
     * once then decompresses a different number of chunks on each execution, which the offset
     * arrays, sized for the most, then describe.
     *
     * @throws IllegalArgumentException
     *     if {@code chunkCount} is empty
     */
    public static LibraryTaskDescriptor decompress(NvCompCodec codec, ByteArray compressed, LongArray compressedOffsets, ByteArray plain, LongArray plainOffsets, IntArray chunkCount) {
        if (codec == null) {
            throw new IllegalArgumentException("NvComp.decompress: no codec");
        }
        if (chunkCount.getSize() < 1) {
            throw new IllegalArgumentException("NvComp.decompress: the chunk count holder is empty");
        }
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction(DECOMPRESS) //
                .withParameters(new Object[] { compressed, compressedOffsets, plain, plainOffsets, chunkCount, codec.ordinal() }) //
                .withAccess(new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.READ_WRITE, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY });
    }
}
