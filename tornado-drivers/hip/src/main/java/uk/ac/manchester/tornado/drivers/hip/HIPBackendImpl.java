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
package uk.ac.manchester.tornado.drivers.hip;

import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.drivers.common.AbstractBackend;

public final class HIPBackendImpl extends AbstractBackend<HIPContextInterface, HIPDeviceBackend> {

    public HIPBackendImpl() {
        super("HIPDriver", TornadoVMBackendType.HIP, discoverPlatforms());
    }

    private static List<Platform<HIPContextInterface, HIPDeviceBackend>> discoverPlatforms() {
        List<Platform<HIPContextInterface, HIPDeviceBackend>> platforms = new ArrayList<>();
        for (int i = 0; i < HIPDriver.getNumPlatforms(); i++) {
            HIPContextInterface context = HIPDriver.getPlatform(i).createContext();
            List<HIPDeviceBackend> devices = new ArrayList<>();
            for (HIPTargetDevice device : context.devices()) {
                devices.add(new HIPDeviceBackend((HIPDeviceContextInterface) context.createDeviceContext(device.getIndex())));
            }
            platforms.add(new Platform<>(context, devices));
        }
        return platforms;
    }
}
