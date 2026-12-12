/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.drivers.common.mm;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.api.exceptions.TornadoMemoryException;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;

/**
 * Host-to-device and device-to-host copies of a native array, expressed on the array's <em>image</em>: the
 * {@link TornadoNativeArray#ARRAY_HEADER} header bytes followed by the element bytes, which is also the layout of
 * its device buffer.
 *
 * <p>
 * For an ordinary array the image is its host segment, so a copy goes straight through. An array made by a
 * {@code wrap} factory keeps its header apart from the data, so a copy that covers both is split: the header
 * part comes from {@link TornadoNativeArray#getHostHeader()} and the element part from the wrapped segment.
 * Copies back to the host only ever fill the element part; the device header is the one written from the host
 * and kernels do not change it.
 * </p>
 */
public final class HostArrayTransfers {

    /** One device copy: {@code bytes} bytes at {@code deviceOffset} of the device buffer, and at {@code hostAddress + hostOffset}. */
    @FunctionalInterface
    public interface Copy {
        int copy(long deviceOffset, long bytes, long hostAddress, long hostOffset);
    }

    private HostArrayTransfers() {
    }

    private static TornadoNativeArray headerless(Object reference) {
        return reference instanceof TornadoNativeArray array && array.isHostHeaderless() ? array : null;
    }

    /** Whether {@code reference} is an array made by a {@code wrap} factory, whose host memory belongs to the caller. */
    public static boolean isHeaderless(Object reference) {
        return headerless(reference) != null;
    }

    /**
     * The host segment transfers start from: the whole segment, header included, for an ordinary array, and the
     * element data alone for a {@code wrap}-ed one.
     */
    public static MemorySegment hostSegment(TornadoNativeArray array) {
        if (!array.isHostHeaderless()) {
            return array.getSegmentWithHeader();
        }
        MemorySegment data = array.getSegment();
        // The caller owns this memory and may have closed its arena: copying from the address then would touch freed memory.
        if (!data.scope().isAlive()) {
            throw new TornadoMemoryException("The memory of an array created by wrap() has been freed: its arena was closed while the array was still in use");
        }
        return data;
    }

    /** Size in bytes of the image of {@code reference}, whose host segment is {@code host}: what its device buffer holds. */
    public static long imageSize(Object reference, MemorySegment host) {
        return headerless(reference) != null ? TornadoNativeArray.ARRAY_HEADER + host.byteSize() : host.byteSize();
    }

    private static void checkRange(MemorySegment host, long imageOffset, long bytes) {
        long imageSize = TornadoNativeArray.ARRAY_HEADER + host.byteSize();
        if (imageOffset < 0 || bytes < 0 || imageOffset > imageSize - bytes) {
            throw new TornadoMemoryException(String.format("Transfer of %d bytes at offset %d is outside the %d bytes of the wrapped array (header included)", bytes, imageOffset, imageSize));
        }
    }

    /**
     * Copies {@code bytes} bytes of the device buffer, starting at {@code deviceOffset}, back to the image of
     * {@code reference} at {@code imageOffset}.
     *
     * @return The event of the copy.
     */
    public static int read(Object reference, MemorySegment host, long deviceOffset, long bytes, long imageOffset, Copy copy) {
        TornadoNativeArray array = headerless(reference);
        if (array == null) {
            return copy.copy(deviceOffset, bytes, host.address(), imageOffset);
        }
        checkRange(host, imageOffset, bytes);
        final long header = TornadoNativeArray.ARRAY_HEADER;
        final long end = imageOffset + bytes;
        if (end <= header) {
            // Only header bytes were asked for. They are the ones the host wrote, so reading them into the array's
            // own header changes nothing, and still gives the caller an event to wait on.
            return copy.copy(deviceOffset, bytes, array.getHostHeader().address(), imageOffset);
        }
        if (host.isReadOnly()) {
            throw new TornadoMemoryException("Cannot copy device results into a wrapped array whose memory is read-only");
        }
        final long start = Math.max(imageOffset, header);
        return copy.copy(deviceOffset + (start - imageOffset), end - start, host.address(), start - header);
    }

    /**
     * Copies {@code bytes} bytes of the image of {@code reference}, starting at {@code imageOffset}, to the device
     * buffer at {@code deviceOffset}.
     *
     * @return The events of the copies: one, or two for a {@code wrap}-ed array whose header and data are both copied.
     */
    public static List<Integer> write(Object reference, MemorySegment host, long deviceOffset, long bytes, long imageOffset, Copy copy) {
        TornadoNativeArray array = headerless(reference);
        if (array == null) {
            return List.of(copy.copy(deviceOffset, bytes, host.address(), imageOffset));
        }
        checkRange(host, imageOffset, bytes);
        final long header = TornadoNativeArray.ARRAY_HEADER;
        final long end = imageOffset + bytes;
        List<Integer> events = new ArrayList<>(2);
        if (imageOffset < header) {
            events.add(copy.copy(deviceOffset, Math.min(end, header) - imageOffset, array.getHostHeader().address(), imageOffset));
        }
        if (end > header) {
            final long start = Math.max(imageOffset, header);
            events.add(copy.copy(deviceOffset + (start - imageOffset), end - start, host.address(), start - header));
        }
        return events;
    }
}
