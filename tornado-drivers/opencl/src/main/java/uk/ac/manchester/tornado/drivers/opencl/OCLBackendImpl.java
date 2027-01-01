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

import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.drivers.common.AbstractBackend;

public final class OCLBackendImpl extends AbstractBackend<OCLContextInterface, OCLDeviceBackend> {

    public OCLBackendImpl() {
        super("OpenCL", TornadoVMBackendType.OPENCL, discoverPlatforms());
    }

    private static List<Platform<OCLContextInterface, OCLDeviceBackend>> discoverPlatforms() {
        List<Platform<OCLContextInterface, OCLDeviceBackend>> platforms = new ArrayList<>();
        for (int i = 0; i < OpenCL.getNumPlatforms(); i++) {
            OCLContextInterface context = OpenCL.getPlatform(i).createContext();
            List<OCLDeviceBackend> devices = new ArrayList<>();
            for (OCLTargetDevice device : context.devices()) {
                devices.add(new OCLDeviceBackend((OCLDeviceContextInterface) context.createDeviceContext(device.getIndex())));
            }
            platforms.add(new Platform<>(context, devices));
        }
        return platforms;
    }
}
