/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester.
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
package uk.ac.manchester.tornado.drivers.neuron;

import uk.ac.manchester.tornado.api.TornadoTargetDevice;
import uk.ac.manchester.tornado.api.options.NeuronFlags;

/**
 * One NeuronCore. The runtime reports no memory size, so {@link #getDeviceGlobalMemorySize()} is the
 * core's share of the chip's memory for the configured instance family.
 */
public final class NeuronTargetDevice implements TornadoTargetDevice {

    private static final long GB = 1L << 30;

    private final int core;
    private final String target = NeuronFlags.TARGET.get();

    NeuronTargetDevice(int core) {
        this.core = core;
    }

    public int core() {
        return core;
    }

    @Override
    public String getDeviceName() {
        return "AWS Trainium NeuronCore " + core + " (" + target + ")";
    }

    @Override
    public long getDeviceGlobalMemorySize() {
        return switch (target) {
            case "trn1", "trn1n" -> 16 * GB;
            case "trn2", "trn2n" -> 12 * GB;
            default -> 18 * GB;
        };
    }

    /** Local arrays are tensors in device memory. */
    @Override
    public long getDeviceLocalMemorySize() {
        return getDeviceGlobalMemorySize();
    }

    @Override
    public int getDeviceMaxComputeUnits() {
        return 1;
    }

    /** Work-items are positions of a tensor, not threads: the grid is limited by memory only. */
    @Override
    public long[] getDeviceMaxWorkItemSizes() {
        return new long[] { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE };
    }

    @Override
    public long[] getDeviceMaxWorkGroupSize() {
        return new long[] { Integer.MAX_VALUE };
    }

    @Override
    public int getMaxThreadsPerBlock() {
        return Integer.MAX_VALUE;
    }

    @Override
    public int getDeviceMaxClockFrequency() {
        return 0;
    }

    @Override
    public long getDeviceMaxConstantBufferSize() {
        return getDeviceGlobalMemorySize();
    }

    @Override
    public long getDeviceMaxAllocationSize() {
        return getDeviceGlobalMemorySize();
    }

    @Override
    public String getDeviceInfo() {
        return getDeviceName();
    }
}
