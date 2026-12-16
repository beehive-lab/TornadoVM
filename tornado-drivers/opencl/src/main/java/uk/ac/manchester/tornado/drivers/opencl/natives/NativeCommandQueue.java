/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2025, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.drivers.opencl.natives;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;
import uk.ac.manchester.tornado.drivers.opencl.ffm.OpenCLAPI;

public class NativeCommandQueue {

    /** {@code CL_MAP_READ} / {@code CL_MAP_WRITE}. */
    private static final long CL_MAP_READ = 1L;
    private static final long CL_MAP_WRITE = 1L << 1;

    /** Mapping a source region onto a destination simply yields the source pointer. */
    public static long mapOnDeviceMemoryRegion(long destDevicePtr, long srcDevicePtr) {
        return srcDevicePtr;
    }

    /**
     * Copies elements of one device buffer, from element {@code offset} on, to the start of another,
     * through host mappings.
     *
     * <p>
     * {@code offset} counts elements; the sizes are in bytes. The copy is clamped to what both
     * mappings hold.
     */
    public static long mapOnDeviceMemoryNDRegion(long commandQueuePtr, long destDevicePtr, long srcDevicePtr, long offset, int sizeDataType, long sizeSource, long sizeDest) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment status = FFMSupport.allocateInt(arena);
            long source = OpenCLAPI.clEnqueueMapBuffer(commandQueuePtr, srcDevicePtr, OpenCLAPI.CL_TRUE, CL_MAP_READ, 0, sizeSource, 0, MemorySegment.NULL, MemorySegment.NULL, status);
            long destination = OpenCLAPI.clEnqueueMapBuffer(commandQueuePtr, destDevicePtr, OpenCLAPI.CL_TRUE, CL_MAP_WRITE, 0, sizeDest, 0, MemorySegment.NULL, MemorySegment.NULL, status);
            if (source == 0 || destination == 0) {
                return destDevicePtr;
            }
            long sourceOffset = offset * sizeDataType;
            long payloadBytes = Math.min(sizeDest, sizeSource - sourceOffset);
            if (payloadBytes > 0) {
                MemorySegment from = FFMSupport.asSegment(source, sizeSource).asSlice(sourceOffset, payloadBytes);
                MemorySegment to = FFMSupport.asSegment(destination, sizeDest).asSlice(0, payloadBytes);
                MemorySegment.copy(from, 0, to, 0, payloadBytes);
            }
            OpenCLAPI.clEnqueueUnmapMemObject(commandQueuePtr, destDevicePtr, destination, 0, MemorySegment.NULL, MemorySegment.NULL);
            return destDevicePtr;
        }
    }
}
