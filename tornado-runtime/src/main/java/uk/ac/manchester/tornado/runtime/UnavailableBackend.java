/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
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
 */
package uk.ac.manchester.tornado.runtime;

import java.util.List;

import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.TornadoDeviceType;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoBackendNotFound;

/**
 * An installed backend that this host cannot run: its vendor runtime is not installed (no
 * {@code libamdhip64} for HIP, no {@code libcuda} for CUDA), or it is installed and finds no platform.
 * It reports no devices, so code that walks every backend -- the device listing, test clean-up,
 * device maps -- keeps working, and an SDK built for several vendors starts on a host that has one.
 * Asking it for a device fails with the reason.
 */
final class UnavailableBackend implements TornadoAcceleratorBackend {

    private final String name;
    private final TornadoVMBackendType type;
    private final String reason;

    UnavailableBackend(String name, TornadoVMBackendType type, String reason) {
        this.name = name;
        this.type = type;
        this.reason = reason;
    }

    /** Why this backend cannot run here. */
    String reason() {
        return reason;
    }

    private TornadoBackendNotFound unavailable() {
        return new TornadoBackendNotFound(name + " is not available on this host: " + reason);
    }

    @Override
    public TornadoDevice getDefaultDevice() {
        throw unavailable();
    }

    @Override
    public void setDefaultDevice(int index) {
        throw unavailable();
    }

    @Override
    public int getNumDevices() {
        return 0;
    }

    @Override
    public TornadoDevice getDevice(int index) {
        throw unavailable();
    }

    @Override
    public List<TornadoDevice> getAllDevices() {
        return List.of();
    }

    @Override
    public TornadoDeviceType getTypeDefaultDevice() {
        throw unavailable();
    }

    @Override
    public String getName() {
        return name + " (unavailable: " + reason + ")";
    }

    @Override
    public int getNumPlatforms() {
        return 0;
    }

    @Override
    public TornadoVMBackendType getBackendType() {
        return type;
    }
}
