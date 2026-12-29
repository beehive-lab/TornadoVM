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

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.TornadoDeviceType;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoDeviceNotFound;
import uk.ac.manchester.tornado.runtime.TornadoAcceleratorBackend;
import uk.ac.manchester.tornado.runtime.common.TornadoLogger;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;

/**
 * The devices of a backend and the order in which users see them. A backend only has to find its
 * platforms and devices, and pass them to the constructor.
 *
 * @param <C>
 *     the platform context of the backend
 * @param <B>
 *     the devices of the backend
 */
public abstract class AbstractBackend<C, B extends DeviceBackend<?>> implements TornadoAcceleratorBackend {

    /** The order of the devices by type. Devices of any other type are not offered to users. */
    private static final List<TornadoDeviceType> DEVICE_TYPE_ORDER = List.of(//
            TornadoDeviceType.GPU, //
            TornadoDeviceType.CPU, //
            TornadoDeviceType.ACCELERATOR, //
            TornadoDeviceType.CUSTOM);

    /** A platform of the driver, with its devices in the order of the driver. */
    public record Platform<C, B>(C context, List<B> devices) {
    }

    private final String name;
    private final TornadoVMBackendType backendType;
    private final List<Platform<C, B>> platforms;
    /** The devices of all platforms in the order users see them; the first one is the default. */
    private final List<B> orderedDevices;
    private volatile List<TornadoDevice> devices;

    protected AbstractBackend(String name, TornadoVMBackendType backendType, List<Platform<C, B>> platforms) {
        if (platforms.isEmpty()) {
            throw new TornadoBailoutRuntimeException("[WARNING] No " + name + " platforms found. Deoptimizing to sequential execution.");
        }
        this.name = name;
        this.backendType = backendType;
        this.platforms = List.copyOf(platforms);
        this.orderedDevices = orderDevices(platforms);
        logDevices();
    }

    /** Orders devices by type, and those of one type by how many threads fit in a block, most first. */
    private static <C, B extends DeviceBackend<?>> List<B> orderDevices(List<Platform<C, B>> platforms) {
        List<B> ordered = new ArrayList<>();
        for (Platform<C, B> platform : platforms) {
            for (B device : platform.devices()) {
                if (DEVICE_TYPE_ORDER.contains(device.getDeviceType())) {
                    ordered.add(device);
                }
            }
        }
        Comparator<B> byType = Comparator.comparingInt(device -> DEVICE_TYPE_ORDER.indexOf(device.getDeviceType()));
        Comparator<B> byThreads = Comparator.comparingInt(device -> device.getDeviceContext().getDevice().getMaxThreadsPerBlock());
        ordered.sort(byType.thenComparing(byThreads.reversed()));
        return ordered;
    }

    private void logDevices() {
        TornadoLogger logger = new TornadoLogger(getClass());
        for (int i = 0; i < platforms.size(); i++) {
            for (B device : platforms.get(i).devices()) {
                logger.info("%s[%d]: device=%s", name, i, device.getDeviceContext().getDevice().getDeviceName());
            }
        }
    }

    @Override
    public final TornadoXPUDevice getDefaultDevice() {
        return orderedDevices.get(0).toDevice();
    }

    @Override
    public final void setDefaultDevice(int index) {
        Collections.swap(orderedDevices, 0, index);
        orderedDevices.get(0).init();
    }

    @Override
    public final TornadoXPUDevice getDevice(int index) {
        if (index < orderedDevices.size()) {
            return orderedDevices.get(index).toDevice();
        }
        throw new TornadoDeviceNotFound("[ERROR] device required not found: " + index + " - Max: " + orderedDevices.size());
    }

    @Override
    public final List<TornadoDevice> getAllDevices() {
        if (devices == null) {
            synchronized (this) {
                if (devices == null) {
                    // Fill a local list and publish it only when complete: readers skip the lock once the field is set
                    List<TornadoDevice> allDevices = new ArrayList<>();
                    for (int deviceIndex = 0; deviceIndex < getNumDevices(); deviceIndex++) {
                        allDevices.add(getDevice(deviceIndex));
                    }
                    devices = Collections.unmodifiableList(allDevices);
                }
            }
        }
        return devices;
    }

    @Override
    public final int getNumDevices() {
        return platforms.stream().mapToInt(platform -> platform.devices().size()).sum();
    }

    @Override
    public final int getNumPlatforms() {
        return platforms.size();
    }

    /** Whether the device at this position in the driver is ready for use. */
    public final boolean isDeviceInitialised(int platform, int device) {
        return platforms.get(platform).devices().get(device).isInitialised();
    }

    /** A device by its position in the driver, ready for use: its context and memory. */
    public final B getDeviceBackend(int platform, int device) {
        B backend = platforms.get(platform).devices().get(device);
        if (!backend.isInitialised()) {
            backend.init();
        }
        return backend;
    }

    public final C getPlatformContext(int index) {
        return platforms.get(index < platforms.size() ? index : 0).context();
    }

    @Override
    public final String getName() {
        return name;
    }

    @Override
    public final TornadoVMBackendType getBackendType() {
        return backendType;
    }

    @Override
    public final TornadoDeviceType getTypeDefaultDevice() {
        return getDefaultDevice().getDeviceType();
    }
}
