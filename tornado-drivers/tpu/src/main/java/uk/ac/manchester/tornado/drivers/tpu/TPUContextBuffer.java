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

import java.util.List;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;

/** What a {@code KernelContext} or {@code TileContext} has on the device: nothing, as its values are part of the module. */
final class TPUContextBuffer implements XPUBuffer {

    @Override
    public void allocate(Object reference, long batchSize, Access access) {
        // Nothing to allocate.
    }

    @Override
    public void markAsFreeBuffer() {
        // Nothing to free.
    }

    @Override
    public long deallocate() {
        return 0;
    }

    @Override
    public void read(long executionPlanId, Object reference) {
        // Nothing to copy.
    }

    @Override
    public int read(long executionPlanId, Object reference, long hostOffset, long partialReadSize, int[] events, boolean useDeps) {
        return -1;
    }

    @Override
    public int enqueueRead(long executionPlanId, Object reference, long hostOffset, int[] events, boolean useDeps) {
        return -1;
    }

    @Override
    public void write(long executionPlanId, Object reference) {
        // Nothing to copy.
    }

    @Override
    public List<Integer> enqueueWrite(long executionPlanId, Object reference, long batchSize, long hostOffset, int[] events, boolean useDeps) {
        return List.of();
    }

    @Override
    public long toBuffer() {
        return 0;
    }

    @Override
    public void setBuffer(XPUBufferWrapper wrapper) {
        // It takes no space there.
    }

    @Override
    public long getBufferOffset() {
        return 0;
    }

    @Override
    public long size() {
        return 0;
    }

    @Override
    public void setSizeSubRegion(long batchSize) {
        // Not part of a batch.
    }

    @Override
    public long getSizeSubRegionSize() {
        return 0;
    }

    @Override
    public void mapOnDeviceMemoryRegion(long executionPlanId, XPUBuffer source, long offset) {
        throw new TornadoRuntimeException("[ERROR] A kernel context has no device memory to map");
    }

    @Override
    public int getSizeOfType() {
        return 0;
    }
}
