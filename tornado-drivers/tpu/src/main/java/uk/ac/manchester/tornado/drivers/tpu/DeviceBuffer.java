/*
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
package uk.ac.manchester.tornado.drivers.tpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

import uk.ac.manchester.tornado.drivers.tpu.pjrt.PjrtClient;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloType;

/**
 * A buffer as TornadoVM sees it: bytes that kernels and copies change in place. PJRT's buffers are typed
 * and never change, so this one holds the PJRT buffer with its present contents, which each kernel that
 * writes it replaces, and a copy in host memory, made when it is needed. A copy to the device is held on
 * the host until a kernel needs it, which also gives the element type and count to upload it with.
 */
final class DeviceBuffer {

    private final PjrtClient client;
    private final PjrtClient.Device device;
    private final long bytes;

    private Arena arena;
    /** All bytes; null until needed. */
    private MemorySegment host;
    /** The first {@link #count} elements of type {@link #type}; 0 when there is none. */
    private long buffer;
    private HloType type;
    private long count;
    /** Whether the bytes that {@link #buffer} covers are out of date in {@link #host}, or in {@link #buffer} itself. */
    private boolean hostStale;
    private boolean deviceStale = true;

    DeviceBuffer(PjrtClient client, PjrtClient.Device device, long bytes) {
        this.client = client;
        this.device = device;
        this.bytes = bytes;
    }

    private MemorySegment host() {
        if (host == null) {
            arena = FFMSupport.sharedArena();
            host = arena.allocate(bytes, 64);
        }
        return host;
    }

    private long deviceBytes() {
        return count * type.bytes();
    }

    private MemorySegment currentHost() {
        var all = host();
        if (hostStale) {
            client.download(buffer, all.asSlice(0, deviceBytes()));
            hostStale = false;
        }
        return all;
    }

    /** Copies {@code from}, which is not read any more after this call, to {@code offset}. */
    void write(long offset, MemorySegment from) {
        if (from.isNative() && type != null && offset == 0 && from.byteSize() == deviceBytes()) {
            // As the last time: no need to hold it.
            replace(client.upload(from, pjrtType(type), new long[] { count }, device));
            return;
        }
        boolean all = offset == 0 && type != null && from.byteSize() >= deviceBytes();
        var to = all ? host() : currentHost();
        MemorySegment.copy(from, 0, to, offset, from.byteSize());
        hostStale = false;
        deviceStale = true;
    }

    /** Copies the bytes from {@code offset} on to {@code to}, once the work that computes them has finished. */
    void read(long offset, MemorySegment to) {
        if (hostStale && to.isNative() && offset == 0 && to.byteSize() == deviceBytes()) {
            client.download(buffer, to);
        } else {
            MemorySegment.copy(currentHost(), offset, to, 0, to.byteSize());
        }
    }

    /** The PJRT buffer with the first {@code elements} elements. */
    long argument(HloType as, long elements) {
        if (buffer == 0 || deviceStale || type != as || count != elements) {
            var all = currentHost();
            long fresh = client.upload(all.asSlice(0, elements * as.bytes()), pjrtType(as), new long[] { elements }, device);
            replace(fresh);
            type = as;
            count = elements;
            hostStale = false;
        }
        return buffer;
    }

    /** Takes over {@code result}, the first {@code elements} elements as a kernel left them. */
    void update(long result, HloType as, long elements) {
        if (hostStale && deviceBytes() > elements * as.bytes()) {
            // Bytes the kernel did not see stay as they are.
            currentHost();
        }
        replace(result);
        type = as;
        count = elements;
    }

    private void replace(long fresh) {
        if (buffer != 0) {
            client.destroyBuffer(buffer);
        }
        buffer = fresh;
        hostStale = true;
        deviceStale = false;
    }

    void free() {
        if (buffer != 0) {
            client.destroyBuffer(buffer);
            buffer = 0;
        }
        if (arena != null) {
            arena.close();
            arena = null;
            host = null;
        }
    }

    /** {@code PJRT_Buffer_Type}, which numbers the types in another way than XLA. */
    static int pjrtType(HloType type) {
        return switch (type) {
            case PRED -> 1;
            case S8 -> 2;
            case S16 -> 3;
            case S32 -> 4;
            case S64 -> 5;
            case U8 -> 6;
            case U16 -> 7;
            case F16 -> 10;
            case F32 -> 11;
            case F64 -> 12;
            case BF16 -> 13;
        };
    }
}
