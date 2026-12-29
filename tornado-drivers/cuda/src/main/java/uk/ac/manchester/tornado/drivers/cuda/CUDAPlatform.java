/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2013-2020, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.drivers.cuda;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.api.options.CudaFlags;
import uk.ac.manchester.tornado.drivers.cuda.exceptions.CUDAException;
import uk.ac.manchester.tornado.drivers.cuda.ffm.CUDADriverAPI;
import uk.ac.manchester.tornado.drivers.cuda.ffm.CUDAHandles;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

public class CUDAPlatform implements TornadoPlatformInterface {

    private final int index;
    private final List<CUDATargetDevice> devices;

    public CUDAPlatform(int index) {
        this.index = index;
        this.devices = new ArrayList<>();

        final long[] ids = registerDevices();
        for (int i = 0; i < ids.length; i++) {
            devices.add(new CUDADevice(i, ids[i]));
        }
    }

    private static int deviceCount() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment count = FFMSupport.allocateInt(arena);
            if (CUDADriverAPI.cuDeviceGetCount(count) != CUDADriverAPI.CUDA_SUCCESS) {
                return 0;
            }
            return count.get(FFMSupport.C_INT, 0);
        }
    }

    /** Boxes each {@code CUdevice} behind a handle the Java layer addresses it by. */
    private static long[] registerDevices() {
        final long[] ids = new long[deviceCount()];
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment device = FFMSupport.allocateInt(arena);
            for (int i = 0; i < ids.length; i++) {
                // Device enumeration must degrade to "no devices" rather than abort discovery, so a
                // failing query leaves the ordinal's CUdevice at its zero default rather than throwing.
                CUDADriverAPI.cuDeviceGet(device, i);
                ids[i] = CUDAHandles.register(new CUDAHandles.Device(device.get(FFMSupport.C_INT, 0), i));
            }
        }
        return ids;
    }

    /**
     * How a host thread waits for the device: {@code tornado.cuda.sched} = {@code yield} (the
     * default), {@code spin}, {@code blocking} or {@code auto}. A waiting thread that spins or
     * yields keeps a core busy for as long as the device works; {@code blocking} puts it to sleep
     * until the device signals, which frees the host when many streams wait at once.
     */
    static int schedulingFlags() {
        return switch (CudaFlags.SCHEDULING.get()) {
            case "spin" -> CUDADriverAPI.CU_CTX_SCHED_SPIN;
            case "blocking" -> CUDADriverAPI.CU_CTX_SCHED_BLOCKING_SYNC;
            case "auto" -> CUDADriverAPI.CU_CTX_SCHED_AUTO;
            default -> CUDADriverAPI.CU_CTX_SCHED_YIELD;
        };
    }

    /**
     * Retains the primary context of one device and returns the handle the Java layer addresses it
     * by. The primary context is the one the CUDA runtime, and so cuBLAS, cuDNN or NCCL, use for
     * that device, which lets device pointers and streams cross between TornadoVM and those
     * libraries. Scheduling is set to yield first; the driver ignores the request when another user
     * already made the context active with other flags.
     */
    static long retainPrimaryContext(long deviceId) throws CUDAException {
        CUDAHandles.Device device = CUDAHandles.resolve(deviceId, CUDAHandles.Device.class);
        if (device == null) {
            return 0;
        }
        CUDADriverAPI.cuDevicePrimaryCtxSetFlags(device.device(), schedulingFlags());
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment context = FFMSupport.allocatePointer(arena);
            int result = CUDADriverAPI.cuDevicePrimaryCtxRetain(context, device.device());
            if (result != CUDADriverAPI.CUDA_SUCCESS) {
                throw new CUDAException(CUDADriverAPI.describe("cuDevicePrimaryCtxRetain", result));
            }
            long contextPointer = context.get(FFMSupport.C_POINTER, 0).address();
            return CUDAHandles.register(new CUDAHandles.Context(contextPointer, device.device(), device.ordinal()));
        }
    }

    public List<CUDATargetDevice> getDevices() {
        return devices;
    }

    public CUDAContext createContext() {
        return new CUDAContext(this, devices);
    }

    public void cleanup() {
    }

    /**
     * @return {@code "CUDA <major>.<minor>"}. Callers parse the number after the space.
     */
    @Override
    public String getVersion() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment version = FFMSupport.allocateInt(arena);
            CUDADriverAPI.cuDriverGetVersion(version);
            int driverVersion = version.get(FFMSupport.C_INT, 0);
            return "CUDA " + (driverVersion / 1000) + "." + ((driverVersion % 1000) / 10);
        }
    }

    @Override
    public String getName() {
        return "NVIDIA CUDA";
    }

    @Override
    public String getVendor() {
        return "NVIDIA Corporation";
    }

    @Override
    public String toString() {
        String sb = String.format("name=%s, num. devices=%d, ", getName(), devices.size()) + String.format("version=%s", getVersion());
        return sb.trim();
    }

    public int getIndex() {
        return index;
    }

}
