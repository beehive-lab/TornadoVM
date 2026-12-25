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
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.types.common.PrimitiveStorage;
import uk.ac.manchester.tornado.drivers.common.tc.TensorFields;
import uk.ac.manchester.tornado.runtime.common.WrappedArray;

/** The device buffer of a vector, a vector collection, an image or a matrix: that of the array it wraps. */
final class TPUWrappedArrayBuffer implements XPUBuffer {

    private final XPUBuffer buffer;
    private PrimitiveStorage<?> object;

    /** @param buffer a buffer for the wrapped array */
    TPUWrappedArrayBuffer(XPUBuffer buffer) {
        this.buffer = buffer;
    }

    private static Object array(Object object) {
        return WrappedArray.of((PrimitiveStorage<?>) object);
    }

    @Override
    public void allocate(Object object, long batchSize, Access access) {
        this.object = (PrimitiveStorage<?>) object;
        buffer.allocate(array(object), batchSize, access);
    }

    @Override
    public void markAsFreeBuffer() {
        buffer.markAsFreeBuffer();
    }

    @Override
    public long deallocate() {
        return buffer.deallocate();
    }

    @Override
    public void read(long executionPlanId, Object object) {
        buffer.read(executionPlanId, array(object));
    }

    @Override
    public int read(long executionPlanId, Object object, long hostOffset, long partialReadSize, int[] events, boolean useDeps) {
        return buffer.read(executionPlanId, array(object), hostOffset, partialReadSize, events, useDeps);
    }

    @Override
    public int enqueueRead(long executionPlanId, Object object, long hostOffset, int[] events, boolean useDeps) {
        return buffer.enqueueRead(executionPlanId, array(object), hostOffset, events, useDeps);
    }

    @Override
    public void write(long executionPlanId, Object object) {
        buffer.write(executionPlanId, array(object));
    }

    @Override
    public List<Integer> enqueueWrite(long executionPlanId, Object object, long batchSize, long hostOffset, int[] events, boolean useDeps) {
        return buffer.enqueueWrite(executionPlanId, array(object), batchSize, hostOffset, events, useDeps);
    }

    /** The value of the field at {@code path} as an array of one element, such as the number of rows of a matrix; null for the wrapped array. */
    Object primitiveField(String path) {
        return path.equals(TPUObjectBuffer.WHOLE) ? null
                : TensorFields.of(object).stream().filter(slot -> slot.path().equals(path) && slot.array() == null).findFirst().map(TPUObjectBuffer::primitive).orElse(null);
    }

    @Override
    public Object kernelArgument() {
        return this;
    }

    @Override
    public long toBuffer() {
        return buffer.toBuffer();
    }

    @Override
    public void setBuffer(XPUBufferWrapper wrapper) {
        buffer.setBuffer(wrapper);
    }

    @Override
    public long getBufferOffset() {
        return buffer.getBufferOffset();
    }

    @Override
    public long size() {
        return buffer.size();
    }

    @Override
    public void setSizeSubRegion(long batchSize) {
        buffer.setSizeSubRegion(batchSize);
    }

    @Override
    public long getSizeSubRegionSize() {
        return buffer.getSizeSubRegionSize();
    }

    @Override
    public void mapOnDeviceMemoryRegion(long executionPlanId, XPUBuffer source, long offset) {
        buffer.mapOnDeviceMemoryRegion(executionPlanId, source, offset);
    }

    @Override
    public int getSizeOfType() {
        return buffer.getSizeOfType();
    }
}
