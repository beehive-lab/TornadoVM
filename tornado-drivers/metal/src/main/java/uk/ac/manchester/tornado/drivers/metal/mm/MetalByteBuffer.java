/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.drivers.metal.mm;

import java.nio.ByteBuffer;

import uk.ac.manchester.tornado.drivers.metal.MetalDeviceContext;

/**
 * A device buffer with a host copy that is not backed by any userspace object. {@link MetalKernelStackFrame} fills the
 * host copy and writes it to the device.
 */
public class MetalByteBuffer {

    protected final long bytes;
    protected final MetalDeviceContext deviceContext;
    private final long bufferId;
    private final long offset;
    protected ByteBuffer buffer;

    public MetalByteBuffer(MetalDeviceContext deviceContext, final long bufferId, final long offset, final long numBytes) {
        this.deviceContext = deviceContext;
        this.bufferId = bufferId;
        this.bytes = numBytes;
        this.offset = offset;
        buffer = ByteBuffer.allocate((int) numBytes);
        buffer.order(this.deviceContext.getByteOrder());
    }

    public void write(long executionPlanId) {
        write(executionPlanId, null);
    }

    public void write(long executionPlanId, final int[] events) {
        deviceContext.writeBuffer(executionPlanId, toBuffer(), offset, bytes, buffer.array(), 0, events);
    }

    public int enqueueWrite(long executionPlanId) {
        return enqueueWrite(executionPlanId, null);
    }

    public int enqueueWrite(long executionPlanId, final int[] events) {
        return deviceContext.enqueueWriteBuffer(executionPlanId, toBuffer(), offset, bytes, buffer.array(), 0, events);
    }

    public long toBuffer() {
        return bufferId;
    }

    public long getOffset() {
        return offset;
    }

    public long getSize() {
        return bytes;
    }

    public long toConstantAddress() {
        return deviceContext.getMemoryManager().toConstantAddress();
    }

    public long toAtomicAddress() {
        return deviceContext.getMemoryManager().toAtomicAddress();
    }

}
