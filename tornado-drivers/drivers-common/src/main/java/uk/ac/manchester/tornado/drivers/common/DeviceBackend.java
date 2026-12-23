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
 *
 */
package uk.ac.manchester.tornado.drivers.common;

import uk.ac.manchester.tornado.api.TornadoDeviceContext;
import uk.ac.manchester.tornado.api.enums.TornadoDeviceType;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;

/**
 * A device of a backend: its context, and whether its memory regions are allocated.
 *
 * @param <D>
 *     the device context of the backend
 */
public abstract class DeviceBackend<D extends TornadoDeviceContext> {

    private final D deviceContext;
    private final TornadoDeviceType deviceType;
    private volatile boolean initialised;

    protected DeviceBackend(D deviceContext, TornadoDeviceType deviceType) {
        this.deviceContext = deviceContext;
        this.deviceType = deviceType;
    }

    public final D getDeviceContext() {
        return deviceContext;
    }

    final TornadoDeviceType getDeviceType() {
        return deviceType;
    }

    /** Prepares the device for its first use (once). */
    public final synchronized void init() {
        if (!initialised) {
            prepareDevice();
            initialised = true;
        }
    }

    final boolean isInitialised() {
        return initialised;
    }

    /** Allocates the TornadoVM memory regions, and whatever else the backend needs on the device. */
    protected abstract void prepareDevice();

    protected abstract TornadoXPUDevice toDevice();
}
