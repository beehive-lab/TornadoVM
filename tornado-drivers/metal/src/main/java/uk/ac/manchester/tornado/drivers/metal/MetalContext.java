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
package uk.ac.manchester.tornado.drivers.metal;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.api.exceptions.TornadoNoMetalPlatformException;
import uk.ac.manchester.tornado.api.exceptions.TornadoOutOfMemoryException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.options.DebugFlags;
import uk.ac.manchester.tornado.api.options.MetalFlags;
import uk.ac.manchester.tornado.api.options.RuntimeFlags;
import uk.ac.manchester.tornado.drivers.metal.enums.MetalCommandQueueProperties;
import uk.ac.manchester.tornado.drivers.metal.exceptions.MetalException;
import uk.ac.manchester.tornado.drivers.metal.ffm.MetalObjects;
import uk.ac.manchester.tornado.runtime.common.RuntimeUtilities;
import uk.ac.manchester.tornado.runtime.common.TornadoLogger;

public class MetalContext implements MetalContextInterface {

    private final long contextID;
    private final List<MetalTargetDevice> devices;
    private final List<MetalDeviceContext> deviceContexts;

    private final MetalPlatform platform;

    private final TornadoLogger logger;

    public MetalContext(MetalPlatform platform, long contextPointer, List<MetalTargetDevice> devices) {
        this.platform = platform;
        this.contextID = contextPointer;
        this.devices = devices;
        this.deviceContexts = new ArrayList<>(devices.size());
        this.logger = new TornadoLogger(this.getClass());
    }

    void metalReleaseContext(long id) throws MetalException {
        MetalObjects.releaseContext(id);
    }

    void metalGetContextInfo(long id, int info, byte[] buffer) throws MetalException {
        MetalObjects.contextInfo(id, info, buffer);
    }

    public long metalCreateCommandQueue(long deviceId, int maxInFlight) throws MetalException {
        return MetalObjects.createCommandQueue(deviceId, maxInFlight);
    }

    public long metalReleaseCommandQueue(long queue_id) throws MetalException {
        MetalObjects.releaseCommandQueue(queue_id);
        return 0;
    }

    // creates an empty buffer on the device
    public MetalBufferResult createBuffer(long contextId, long flags, long size, long hostPointer) throws MetalException {
        var buffer = MetalObjects.createBuffer(contextId, size);
        if (buffer.handle() == 0) {
            throw new MetalException("newBufferWithLength returned no buffer for " + size + " bytes");
        }
        return new MetalBufferResult(buffer.handle(), buffer.cpuAddress(), buffer.status());
    }

    void metalReleaseMemObject(long memId) throws MetalException {
        MetalObjects.releaseMemObject(memId);
    }

    /**
     * @param compileFlags
     *     bitmask of MSL compile options forwarded to {@code MTLCompileOptions}.
     *     Bit 0 ({@link #METAL_COMPILE_FAST_MATH}) enables fast/relaxed math; bit 1
     *     ({@link #METAL_COMPILE_STRICT}) turns it off explicitly (a strict plan).
     */
    long metalCreateProgramWithSource(long contextId, byte[] data, long[] lengths, int compileFlags) throws MetalException {
        return MetalObjects.createProgramWithSource(contextId, data, compileFlags);
    }

    long metalCreateProgramWithBinary(long contextId, long deviceId, byte[] data, long[] lengths) throws MetalException {
        return MetalObjects.createProgramWithBinary(contextId, data);
    }

    long metalCreateProgramWithIL(long contextId, byte[] spirvBinaryCode, long[] lengths) throws MetalException {
        return -1;
    }

    public int getNumDevices() {
        return devices.size();
    }

    public List<MetalTargetDevice> devices() {
        return devices;
    }

    @Override
    public long getContextId() {
        return contextID;
    }

    private void createCommandQueue(int index, long properties) {
        MetalTargetDevice device = devices.get(index);
        try {

            final int platformVersion = Integer.parseInt(platform.getVersion().split(" ")[1].replace(".", "")) * 10;
            final int deviceVersion = Integer.parseInt(device.getVersion().split(" ")[1].replace(".", "")) * 10;

            logger.info("platform: version=%s (%s) on %s", platformVersion, platform.getVersion(), device.getDeviceName());
            logger.info("device  : version=%s (%s) on %s", deviceVersion, device.getVersion(), device.getDeviceName());

            // TODO: set max in flight here if needed
            metalCreateCommandQueue(device.getDevicePointer(), 0 /* maxInFlight */);
        } catch (MetalException e) {
            logger.error(e.getMessage());
            throw new TornadoRuntimeException("[ERROR] Metal Command Queue Initialization not valid");
        }
    }

    public long getProperties() {
        long properties = 0;
        if (MetalFlags.PROFILING.get()) {
            properties |= MetalCommandQueueProperties.METAL_QUEUE_PROFILING_ENABLE;
        }

        if (RuntimeFlags.OUT_OF_ORDER_EXECUTION.get()) {
            properties |= MetalCommandQueueProperties.METAL_QUEUE_OUT_OF_ORDER_EXEC_MODE_ENABLE;
        }
        return properties;
    }

    @Override
    public void createCommandQueue(int index) {
        long properties = getProperties();
        createCommandQueue(index, properties);
    }

    /** Bit 0: compile MSL with fast/relaxed math (MTLMathModeFast). Mirrored in {@link MetalObjects}. */
    private static final int METAL_COMPILE_FAST_MATH = 1;

    /** Bit 1: compile MSL with fast math off (a strict-floating-point plan). Mirrored in {@link MetalObjects}. */
    private static final int METAL_COMPILE_STRICT = 2;

    public MetalProgram createProgramWithSource(byte[] source, long[] lengths, MetalDeviceContext deviceContext) {
        return createProgramWithSource(source, lengths, deviceContext, false);
    }

    /**
     * {@code strictFloatingPoint}: fast math off whatever {@code tornado.metal.fast.math} says. Without
     * options Metal compiles with its own default, which has fast math on.
     */
    public MetalProgram createProgramWithSource(byte[] source, long[] lengths, MetalDeviceContext deviceContext, boolean strictFloatingPoint) {
        int compileFlags = strictFloatingPoint ? METAL_COMPILE_STRICT : MetalFlags.FAST_MATH.get() ? METAL_COMPILE_FAST_MATH : 0;
        try {
            return new MetalProgram(metalCreateProgramWithSource(contextID, source, lengths, compileFlags), deviceContext);
        } catch (MetalException e) {
            throw new TornadoRuntimeException("Cannot create a program from source: " + e.getMessage(), e);
        }
    }

    public MetalProgram createProgramWithIL(byte[] spirvBinary, long[] lengths, MetalDeviceContext deviceContext) {
        MetalProgram program;
        try {
            long programID = metalCreateProgramWithIL(contextID, spirvBinary, lengths);
            if (programID == -1) {
                throw new TornadoNoMetalPlatformException("Metal version <= 2.1. metalCreateProgramWithIL is not supported");
            }
            program = new MetalProgram(programID, deviceContext);
        } catch (MetalException e) {
            throw new TornadoRuntimeException(e);
        }

        return program;
    }

    public MetalProgram createProgramWithBinary(long deviceId, byte[] binary, long[] lengths, MetalDeviceContext deviceContext) {
        try {
            return new MetalProgram(metalCreateProgramWithBinary(contextID, deviceId, binary, lengths), deviceContext);
        } catch (MetalException e) {
            throw new TornadoRuntimeException("Cannot create a program from a binary: " + e.getMessage(), e);
        }
    }

    public void cleanup() {

        try {
            long t1 = System.nanoTime();
            metalReleaseContext(contextID);
            long t2 = System.nanoTime();

            if (DebugFlags.FULL_DEBUG.get()) {
                System.out.printf("cleanup: %-10s..........%.9f s%n", "context", (t2 - t1) * 1e-9);
            }
        } catch (MetalException e) {
            throw new TornadoRuntimeException(e.getMessage(), e);
        }
    }

    @Override
    public String toString() {
        return String.format("id=0x%x, device count=%d", contextID, getNumDevices());
    }

    @Override
    public MetalDeviceContext createDeviceContext(int index) {
        logger.debug("creating device context for device: %s", devices.get(index).toString());
        createCommandQueue(index);
        final MetalDeviceContext deviceContext = new MetalDeviceContext(devices.get(index), this);
        deviceContexts.add(deviceContext);
        return deviceContext;
    }

    public MetalBufferResult createBuffer(long flags, long bytes) {
        return createBuffer(flags, bytes, 0L);
    }

    private MetalBufferResult createBuffer(long flags, long bytes, long hostPointer) {
        try {
            final MetalBufferResult result = createBuffer(contextID, flags, bytes, hostPointer);
            logger.info("buffer allocated %s @ 0x%x", RuntimeUtilities.humanReadableByteCount(bytes, false), result.getBuffer());
            return result;
        } catch (MetalException e) {
            throw new TornadoOutOfMemoryException("Unable to allocate " + RuntimeUtilities.humanReadableByteCount(bytes, false) + " on the Metal device: " + e.getMessage(), e);
        }
    }

    /** Maps the caller's host memory as a Metal buffer without copying it; the memory stays the caller's. */
    public long mapOnUnifiedMemory(MemorySegment segment) {
        long buffer = MetalObjects.mapOnUnifiedMemory(contextID, segment);
        logger.info("unified memory mapped %s @ 0x%x", RuntimeUtilities.humanReadableByteCount(segment.byteSize(), false), buffer);
        return buffer;
    }

    public void releaseBuffer(long bufferId) {
        try {
            metalReleaseMemObject(bufferId);
            logger.info("buffer released 0x%x", bufferId);
        } catch (MetalException e) {
            logger.error(e.getMessage());
        }
    }

    public int getPlatformIndex() {
        return platform.getIndex();
    }

    public MetalPlatform getPlatform() {
        return platform;
    }

    public static class MetalBufferResult {

        private final long oclBuffer;
        private final long address;
        private final int result;

        /**
         * Objects of this type are created in Native Code from the JNI-Metal layer of TornadoVM.
         */
        public MetalBufferResult(long oclBuffer, long address, int result) {
            this.oclBuffer = oclBuffer;
            this.address = address;
            this.result = result;
        }

        public long getBuffer() {
            return oclBuffer;
        }

        public long getAddress() {
            return address;
        }

        public int getResult() {
            return result;
        }
    }
}
