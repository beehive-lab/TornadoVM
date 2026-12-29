/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2020-2024, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.drivers.opencl;

import uk.ac.manchester.tornado.api.enums.TornadoDeviceType;
import uk.ac.manchester.tornado.drivers.common.DeviceBackend;
import uk.ac.manchester.tornado.drivers.opencl.enums.OCLDeviceType;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;

/**
 * One OpenCL device as the runtime uses it: its device context and the TornadoVM memory regions on
 * it.
 */
public final class OCLDeviceBackend extends DeviceBackend<OCLDeviceContextInterface> {

    OCLDeviceBackend(OCLDeviceContextInterface deviceContext) {
        super(deviceContext, toDeviceType(deviceContext.getDevice().getDeviceType()));
    }

    private static TornadoDeviceType toDeviceType(OCLDeviceType type) {
        return switch (type) {
            case CL_DEVICE_TYPE_GPU -> TornadoDeviceType.GPU;
            case CL_DEVICE_TYPE_CPU -> TornadoDeviceType.CPU;
            case CL_DEVICE_TYPE_ACCELERATOR -> TornadoDeviceType.ACCELERATOR;
            case CL_DEVICE_TYPE_CUSTOM -> TornadoDeviceType.CUSTOM;
            case CL_DEVICE_TYPE_DEFAULT -> TornadoDeviceType.DEFAULT;
            case CL_DEVICE_TYPE_ALL -> TornadoDeviceType.ALL;
            case Unknown -> TornadoDeviceType.UNKNOWN;
        };
    }

    @Override
    protected void prepareDevice() {
        getDeviceContext().getMemoryManager().allocateDeviceMemoryRegions();
    }

    @Override
    protected TornadoXPUDevice toDevice() {
        return getDeviceContext().toDevice();
    }
}
