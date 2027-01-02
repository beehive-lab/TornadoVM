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
package uk.ac.manchester.tornado.nvcomp.provider;

import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_INT;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.nvcomp.NvComp;
import uk.ac.manchester.tornado.nvcomp.NvCompCodec;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryInvocation;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;

/**
 * Runs {@link NvComp#decompress} on a CUDA device.
 *
 * <p>
 * nvCOMP takes a chunk's pointers and sizes as device arrays. They are built on the host from the
 * offset arrays' host copies, uploaded into a table the context keeps and grows, and the batch is
 * queued on the plan's stream. The decompressed sizes and per-chunk statuses are then read back
 * and checked, so a corrupt chunk fails the execution rather than leaving its bytes undefined.
 */
public final class NvCompLibraryProvider implements TornadoLibraryProvider {

    /** Longs a chunk takes in the table: compressed pointer and size, buffer size, actual size, plain pointer. */
    private static final int TABLE_LONGS = 5;

    private static final class NvCompContext implements LibraryContext {
        private final Arena arena = FFMSupport.sharedArena();
        private MemorySegment hostTable = MemorySegment.NULL;
        private long deviceTable;
        private long deviceTableBytes;
        private long temp;
        private long tempBytes;

        /** Device and host room for {@code chunks} chunks' table and statuses. */
        private void ensureTable(long chunks) {
            long bytes = chunks * (TABLE_LONGS * Long.BYTES + Integer.BYTES);
            if (bytes > deviceTableBytes) {
                NvCompNativeLib.memFree(deviceTable);
                deviceTable = 0;
                long grown = Math.max(bytes, deviceTableBytes * 2);
                deviceTable = NvCompNativeLib.memAlloc(grown);
                deviceTableBytes = grown;
                hostTable = arena.allocate(grown, Long.BYTES);
            }
        }

        private void ensureTemp(long bytes) {
            if (bytes > tempBytes) {
                NvCompNativeLib.memFree(temp);
                temp = 0;
                long grown = Math.max(bytes, tempBytes * 2);
                temp = NvCompNativeLib.memAlloc(grown);
                tempBytes = grown;
            }
        }
    }

    public static boolean isAvailable() {
        return NvCompNativeLib.isAvailable();
    }

    @Override
    public String libraryName() {
        return NvComp.LIBRARY_NAME;
    }

    @Override
    public boolean canHandle(TornadoXPUDevice device) {
        return device.getTornadoVMBackend() == TornadoVMBackendType.CUDA && device instanceof TornadoNativeStreamSupport && NvCompNativeLib.isAvailable();
    }

    @Override
    public boolean supports(String functionName) {
        return NvComp.DECOMPRESS.equals(functionName);
    }

    @Override
    public LibraryContext createContext(TornadoXPUDevice device, long executionPlanId) {
        NvCompNativeLib.load();
        return new NvCompContext();
    }

    @Override
    public void dispatch(String functionName, LibraryInvocation invocation) {
        if (!NvComp.DECOMPRESS.equals(functionName)) {
            throw new TornadoRuntimeException("[ERROR] Unknown nvCOMP function: " + functionName);
        }
        if (invocation.isCapturing()) {
            throw new TornadoRuntimeException("[ERROR] NvComp.decompress checks every chunk on the host after the device runs it, which a CUDA graph cannot record");
        }
        ByteArray compressed = (ByteArray) invocation.getArg(0);
        LongArray compressedOffsets = (LongArray) invocation.getArg(1);
        ByteArray plain = (ByteArray) invocation.getArg(2);
        LongArray plainOffsets = (LongArray) invocation.getArg(3);
        int chunks = invocation.getArg(4) instanceof IntArray holder ? holder.get(0) : ((Number) invocation.getArg(4)).intValue();
        if (chunks < 0 || compressedOffsets.getSize() < chunks + 1L || plainOffsets.getSize() < chunks + 1L) {
            throw new TornadoRuntimeException("[ERROR] NvComp.decompress: " + chunks + " chunks need " + (chunks + 1L) + " offsets each, not " + compressedOffsets.getSize() + " and "
                    + plainOffsets.getSize());
        }
        NvCompCodec codec = NvCompCodec.values()[((Number) invocation.getArg(5)).intValue()];
        if (chunks == 0) {
            return;
        }
        NvCompContext context = (NvCompContext) invocation.getContext();
        long stream = ((TornadoNativeStreamSupport) invocation.getDevice()).getNativeStream(invocation.getExecutionPlanId());
        context.ensureTable(chunks);

        // the table: [compressed pointers][compressed sizes][buffer sizes][actual sizes][plain pointers], then the statuses
        MemorySegment table = context.hostTable;
        long compressedBase = invocation.getDevicePointer(0);
        long plainBase = invocation.getDevicePointer(2);
        long maxChunk = 0;
        for (int i = 0; i < chunks; i++) {
            long from = compressedOffsets.get(i);
            long to = compressedOffsets.get(i + 1);
            long plainFrom = plainOffsets.get(i);
            long plainTo = plainOffsets.get(i + 1);
            if (from < 0 || to <= from || to > compressed.getSize()) {
                throw new TornadoRuntimeException("[ERROR] NvComp.decompress: chunk " + i + " spans compressed bytes " + from + " to " + to + " of " + compressed.getSize());
            }
            if (plainFrom < 0 || plainTo < plainFrom || plainTo > plain.getSize()) {
                throw new TornadoRuntimeException("[ERROR] NvComp.decompress: chunk " + i + " spans plain bytes " + plainFrom + " to " + plainTo + " of " + plain.getSize());
            }
            table.setAtIndex(C_LONG, i, compressedBase + from);
            table.setAtIndex(C_LONG, chunks + i, to - from);
            table.setAtIndex(C_LONG, 2L * chunks + i, plainTo - plainFrom);
            table.setAtIndex(C_LONG, 3L * chunks + i, 0);
            table.setAtIndex(C_LONG, 4L * chunks + i, plainBase + plainFrom);
            maxChunk = Math.max(maxChunk, plainTo - plainFrom);
        }
        long totalPlain = plainOffsets.get(chunks) - plainOffsets.get(0);
        long tableBytes = TABLE_LONGS * (long) chunks * Long.BYTES;
        long device = context.deviceTable;
        long statuses = device + tableBytes;
        NvCompNativeLib.copyToDevice(device, table, tableBytes, stream);

        context.ensureTemp(NvCompNativeLib.tempBytes(codec, chunks, maxChunk, totalPlain));
        long longs = (long) chunks * Long.BYTES;
        NvCompNativeLib.check(NvCompNativeLib.decompress(codec, device, device + longs, device + 2 * longs, device + 3 * longs, chunks, context.temp, context.tempBytes, device + 4 * longs,
                statuses, stream), "nvcompBatched" + codec + "DecompressAsync");

        // read back what each chunk decompressed to and its status: after the table, so one copy
        MemorySegment actual = table.asSlice(3 * longs, longs);
        MemorySegment status = table.asSlice(tableBytes, (long) chunks * Integer.BYTES);
        NvCompNativeLib.copyToHost(actual, device + 3 * longs, longs, stream);
        NvCompNativeLib.copyToHost(status, statuses, (long) chunks * Integer.BYTES, stream);
        NvCompNativeLib.synchronize(stream);
        for (int i = 0; i < chunks; i++) {
            int chunkStatus = status.getAtIndex(C_INT, i);
            if (chunkStatus != NvCompNativeLib.NVCOMP_SUCCESS) {
                throw new TornadoRuntimeException("[ERROR] NvComp.decompress: " + codec + " chunk " + i + " failed with nvcompStatus_t " + chunkStatus);
            }
            long expected = plainOffsets.get(i + 1) - plainOffsets.get(i);
            long got = actual.getAtIndex(C_LONG, i);
            if (got != expected) {
                throw new TornadoRuntimeException("[ERROR] NvComp.decompress: " + codec + " chunk " + i + " decompressed to " + got + " bytes, not the " + expected + " given for it");
            }
        }
    }

    @Override
    public void destroyContext(LibraryContext context) {
        if (context instanceof NvCompContext c) {
            NvCompNativeLib.memFree(c.deviceTable);
            NvCompNativeLib.memFree(c.temp);
            c.arena.close();
        }
    }
}
