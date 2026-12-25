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

import uk.ac.manchester.tornado.api.TornadoTargetDevice;
import uk.ac.manchester.tornado.api.options.RuntimeFlags;
import uk.ac.manchester.tornado.drivers.tpu.pjrt.PjrtClient;

/** A TPU chip or core: what the plugin says about it, and the limits TornadoVM asks a device for. */
public final class TPUDevice implements TornadoTargetDevice {

    /** Work-groups are tensor dimensions; this only bounds the ones TornadoVM chooses itself. */
    static final int WORK_GROUP_SIZE = 256;

    private final PjrtClient client;
    private final PjrtClient.Device device;
    private final int index;
    private final long memory;

    TPUDevice(PjrtClient client, PjrtClient.Device device, int index) {
        this.client = client;
        this.device = device;
        this.index = index;
        long bytes = client.memoryBytes(device);
        this.memory = bytes > 0 ? bytes : RuntimeFlags.DEVICE_MEMORY.get();
    }

    PjrtClient.Device handle() {
        return device;
    }

    int index() {
        return index;
    }

    @Override
    public String getDeviceName() {
        return device.kind();
    }

    @Override
    public long getDeviceGlobalMemorySize() {
        return memory;
    }

    @Override
    public long getDeviceLocalMemorySize() {
        return memory;
    }

    @Override
    public int getDeviceMaxComputeUnits() {
        return 1;
    }

    @Override
    public long[] getDeviceMaxWorkItemSizes() {
        return new long[] { WORK_GROUP_SIZE, WORK_GROUP_SIZE, WORK_GROUP_SIZE };
    }

    @Override
    public long[] getDeviceMaxWorkGroupSize() {
        return new long[] { WORK_GROUP_SIZE };
    }

    @Override
    public int getMaxThreadsPerBlock() {
        return WORK_GROUP_SIZE;
    }

    @Override
    public int getDeviceMaxClockFrequency() {
        return 0;
    }

    @Override
    public long getDeviceMaxConstantBufferSize() {
        return memory;
    }

    @Override
    public long getDeviceMaxAllocationSize() {
        return memory;
    }

    /** XLA may flush subnormals to zero, on any device. */
    @Override
    public boolean isDeviceSingleFPDenormSupported() {
        return false;
    }

    @Override
    public String getDeviceInfo() {
        return device.description() + ", platform " + client.platformName() + " (" + client.platformVersion() + "), PJRT C API " + client.api().version();
    }
}
