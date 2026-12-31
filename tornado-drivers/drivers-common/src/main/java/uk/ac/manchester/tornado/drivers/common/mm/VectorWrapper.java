/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2022,2024 APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.drivers.common.mm;

import static uk.ac.manchester.tornado.runtime.common.RuntimeUtilities.humanReadableByteCount;
import static uk.ac.manchester.tornado.runtime.common.RuntimeUtilities.primitiveSize;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.api.options.DebugFlags;
import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.exceptions.TornadoInternalError;
import uk.ac.manchester.tornado.api.exceptions.TornadoMemoryException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.internal.annotations.Payload;
import uk.ac.manchester.tornado.api.memory.HostMemory;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.api.types.common.PrimitiveStorage;
import uk.ac.manchester.tornado.runtime.common.TornadoLogger;
import uk.ac.manchester.tornado.runtime.utils.TornadoUtils;

/**
 * The device buffer of a vector-type object, for all backends. It mirrors the field of the object that is annotated with
 * {@link Payload}: a primitive array or a native array.
 */
public class VectorWrapper implements XPUBuffer {

    private static final int INIT_VALUE = -1;
    private final DeviceBufferOperations deviceContext;
    private final long batchSize;
    private final Class<?> elementType;
    private long bufferId;
    private long bufferOffset;
    private long bufferSize;
    private long setSubRegionSize;
    private Access access;

    public VectorWrapper(final DeviceBufferOperations device, final Object object, long batchSize, Access access) {
        TornadoInternalError.guarantee(object instanceof PrimitiveStorage, "Expecting a PrimitiveStorage type, but found: " + object.getClass());
        this.deviceContext = device;
        this.batchSize = batchSize;
        this.bufferId = INIT_VALUE;
        this.bufferOffset = 0;
        var payload = TornadoUtils.getAnnotatedObjectFromField(object, Payload.class);
        this.elementType = elementTypeOf(payload.getClass());
        this.bufferSize = sizeOf(payload);
        this.access = access;
    }

    public long getBatchSize() {
        return batchSize;
    }

    @Override
    public void allocate(Object value, long batchSize, Access access) {
        TornadoInternalError.guarantee(value instanceof PrimitiveStorage, "Expecting a PrimitiveStorage type");
        var hostArray = TornadoUtils.getAnnotatedObjectFromField(value, Payload.class);
        if (batchSize <= 0) {
            bufferSize = sizeOf(hostArray);
        } else {
            bufferSize = batchSize;
        }

        if (bufferSize <= 0) {
            throw new TornadoMemoryException("[ERROR] Bytes Allocated <= 0: " + bufferSize);
        }

        this.bufferId = deviceContext.getBufferProvider().getOrAllocateBufferWithSize(bufferSize, access);

        if (DebugFlags.FULL_DEBUG.get()) {
            new TornadoLogger().info("allocated: array kind=%s, size=%s, offset=%d", elementType.getSimpleName(), humanReadableByteCount(bufferSize, true), bufferOffset);
        }
    }

    @Override
    public void markAsFreeBuffer() {
        if (bufferId == INIT_VALUE) {
            // already released, e.g. by another task-graph of the plan that shares this buffer
            return;
        }

        deviceContext.getBufferProvider().markBufferReleased(bufferId, access);
        bufferId = INIT_VALUE;
        bufferSize = INIT_VALUE;

        if (DebugFlags.FULL_DEBUG.get()) {
            new TornadoLogger().info("deallocated: array kind=%s, size=%s, offset=%d", elementType.getSimpleName(), humanReadableByteCount(bufferSize, true), bufferOffset);
        }
    }

    @Override
    public long size() {
        return bufferSize;
    }

    @Override
    public void setSizeSubRegion(long batchSize) {
        this.setSubRegionSize = batchSize;
    }

    @Override
    public int enqueueRead(long executionPlanId, final Object value, long hostOffset, final int[] events, boolean useDeps) {
        TornadoInternalError.guarantee(value instanceof PrimitiveStorage, "Expecting a PrimitiveStorage type");
        var actualValue = TornadoUtils.getAnnotatedObjectFromField(value, Payload.class);
        if (actualValue == null) {
            throw new TornadoRuntimeException("[ERROR] output data is NULL");
        }
        final int returnEvent = enqueueReadArrayData(executionPlanId, toBuffer(), bufferOffset, bufferSize, actualValue, hostOffset, (useDeps) ? events : null);
        return useDeps ? returnEvent : -1;
    }

    /**
     * Copy data from the device to the main host.
     *
     * @param bufferId
     *     Device Buffer ID
     * @param offset
     *     Offset within the device buffer
     * @param bytes
     *     Bytes to be copied back to the host
     * @param value
     *     Host array that resides the final data
     * @param waitEvents
     *     List of events to wait for.
     * @return Event information
     */
    private int enqueueReadArrayData(long executionPlanId, long bufferId, long offset, long bytes, Object value, long hostOffset, int[] waitEvents) {
        return switch (value) {
            case int[] array -> deviceContext.enqueueReadBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case float[] array -> deviceContext.enqueueReadBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case double[] array -> deviceContext.enqueueReadBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case long[] array -> deviceContext.enqueueReadBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case short[] array -> deviceContext.enqueueReadBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case byte[] array -> deviceContext.enqueueReadBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case TornadoNativeArray array -> deviceContext.enqueueReadBuffer(executionPlanId, bufferId, offset, bytes, HostMemory.writableAddress(array.getSegment()), hostOffset, waitEvents);
            default -> throw new TornadoRuntimeException("Type not supported: " + value.getClass());
        };
    }

    @Override
    public List<Integer> enqueueWrite(long executionPlanId, final Object value, long batchSize, long hostOffset, final int[] events, boolean useDeps) {
        TornadoInternalError.guarantee(value instanceof PrimitiveStorage, "Expecting a PrimitiveStorage type");
        var array = TornadoUtils.getAnnotatedObjectFromField(value, Payload.class);
        if (array == null) {
            throw new TornadoRuntimeException("ERROR] Data to be copied is NULL");
        }
        final int returnEvent = enqueueWriteArrayData(executionPlanId, toBuffer(), bufferOffset, bufferSize, array, hostOffset, (useDeps) ? events : null);
        List<Integer> listEvents = new ArrayList<>();
        listEvents.add(returnEvent);
        return listEvents;
    }

    private int enqueueWriteArrayData(long executionPlanId, long bufferId, long offset, long bytes, Object value, long hostOffset, int[] waitEvents) {
        return switch (value) {
            case int[] array -> deviceContext.enqueueWriteBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case float[] array -> deviceContext.enqueueWriteBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case double[] array -> deviceContext.enqueueWriteBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case long[] array -> deviceContext.enqueueWriteBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case short[] array -> deviceContext.enqueueWriteBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case byte[] array -> deviceContext.enqueueWriteBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case TornadoNativeArray array -> deviceContext.enqueueWriteBuffer(executionPlanId, bufferId, offset, bytes, array.getSegment().address(), hostOffset, waitEvents);
            default -> throw new TornadoRuntimeException("Type not supported: " + value.getClass());
        };
    }

    @Override
    public void read(long executionPlanId, final Object value) {
        // TODO: reading with offset != 0
        read(executionPlanId, value, 0, 0, null, false);
    }

    @Override
    public int read(long executionPlanId, final Object value, long hostOffset, long partialReadSize, int[] events, boolean useDeps) {
        TornadoInternalError.guarantee(value instanceof PrimitiveStorage, "Expecting a PrimitiveStorage type");
        var array = TornadoUtils.getAnnotatedObjectFromField(value, Payload.class);
        if (array == null) {
            throw new TornadoRuntimeException("[ERROR] output data is NULL");
        }
        return readArrayData(executionPlanId, toBuffer(), bufferOffset, bufferSize, array, hostOffset, (useDeps) ? events : null);
    }

    private int readArrayData(long executionPlanId, long bufferId, long offset, long bytes, Object value, long hostOffset, int[] waitEvents) {
        return switch (value) {
            case int[] array -> deviceContext.readBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case float[] array -> deviceContext.readBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case double[] array -> deviceContext.readBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case long[] array -> deviceContext.readBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case short[] array -> deviceContext.readBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case byte[] array -> deviceContext.readBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case TornadoNativeArray array -> deviceContext.readBuffer(executionPlanId, bufferId, offset, bytes, HostMemory.writableAddress(array.getSegment()), hostOffset, waitEvents);
            default -> throw new TornadoRuntimeException("Type not supported: " + value.getClass());
        };
    }

    private long sizeOf(final Object array) {
        return switch (array) {
            case TornadoNativeArray nativeArray -> nativeArray.getNumBytesOfSegment();
            case HalfFloat[] halfFloats -> (long) halfFloats.length * Short.BYTES;
            default -> (long) Array.getLength(array) * primitiveSize(elementType);
        };
    }

    @Override
    public long toBuffer() {
        return bufferId;
    }

    @Override
    public void setBuffer(XPUBufferWrapper bufferWrapper) {
        this.bufferId = bufferWrapper.buffer;
        this.bufferOffset = bufferWrapper.bufferOffset;

        bufferWrapper.bufferOffset += size();
    }

    @Override
    public long getBufferOffset() {
        return bufferOffset;
    }

    @Override
    public String toString() {
        return String.format("buffer<%s> %s", elementType.getSimpleName(), humanReadableByteCount(bufferSize, true));
    }

    @Override
    public void write(long executionPlanId, final Object value) {
        TornadoInternalError.guarantee(value instanceof PrimitiveStorage, "Expecting a PrimitiveStorage type");
        var array = TornadoUtils.getAnnotatedObjectFromField(value, Payload.class);
        if (array == null) {
            throw new TornadoRuntimeException("[ERROR] data is NULL");
        }
        // TODO: Writing with offset != 0
        writeArrayData(executionPlanId, toBuffer(), bufferOffset, bufferSize, array, 0, null);
    }

    private void writeArrayData(long executionPlanId, long bufferId, long offset, long bytes, Object value, long hostOffset, int[] waitEvents) {
        switch (value) {
            case int[] array -> deviceContext.writeBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case float[] array -> deviceContext.writeBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case double[] array -> deviceContext.writeBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case long[] array -> deviceContext.writeBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case short[] array -> deviceContext.writeBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case byte[] array -> deviceContext.writeBuffer(executionPlanId, bufferId, offset, bytes, array, hostOffset, waitEvents);
            case TornadoNativeArray array -> deviceContext.writeBuffer(executionPlanId, bufferId, offset, bytes, array.getSegment().address(), hostOffset, waitEvents);
            default -> throw new TornadoRuntimeException("Type not supported: " + value.getClass());
        }
    }

    private static Class<?> elementTypeOf(Class<?> type) {
        if (TornadoNativeArray.class.isAssignableFrom(type) || type == HalfFloat[].class) {
            return Object.class;
        }
        TornadoInternalError.guarantee(type.isArray() && type.getComponentType().isPrimitive(), "The type should be an array, but found: " + type);
        return type.getComponentType();
    }

    @Override
    public long getSizeSubRegionSize() {
        return setSubRegionSize;
    }

    @Override
    public long deallocate() {
        return deviceContext.getBufferProvider().deallocate(access);
    }

    @Override
    public void mapOnDeviceMemoryRegion(long executionPlanId, XPUBuffer srcPointer, long offset) {
        throw new TornadoRuntimeException("Operation not supported");
    }

    @Override
    public int getSizeOfType() {
        throw new TornadoRuntimeException("[ERROR] not implemented");
    }
}
