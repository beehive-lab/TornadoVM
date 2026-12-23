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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.drivers.common.AbstractBackend;

public final class MetalBackendImpl extends AbstractBackend<MetalContextInterface, MetalDeviceBackend> {

    public MetalBackendImpl() {
        super("Metal", TornadoVMBackendType.METAL, discoverPlatforms());
    }

    private static List<Platform<MetalContextInterface, MetalDeviceBackend>> discoverPlatforms() {
        // Only allow Metal backend initialization on macOS hosts.
        String osName = System.getProperty("os.name").toLowerCase(Locale.ROOT); // check-flags: allow JDK property
        if (!osName.contains("mac") && !osName.contains("darwin")) {
            throw new TornadoBailoutRuntimeException("[WARNING] Metal backend only supported on macOS hosts. Deoptimizing to sequential execution.");
        }

        // Bail out early if native Metal JNI bindings are unavailable in this environment.
        if (!Metal.isNativeAvailable()) {
            throw new TornadoBailoutRuntimeException("[WARNING] Native Metal JNI bindings not available. Deoptimizing to sequential execution.");
        }

        List<Platform<MetalContextInterface, MetalDeviceBackend>> platforms = new ArrayList<>();
        for (int i = 0; i < Metal.getNumPlatforms(); i++) {
            MetalContextInterface context = Metal.getPlatform(i).createContext();
            List<MetalDeviceBackend> devices = new ArrayList<>();
            for (MetalTargetDevice device : context.devices()) {
                devices.add(new MetalDeviceBackend((MetalDeviceContextInterface) context.createDeviceContext(device.getIndex())));
            }
            platforms.add(new Platform<>(context, devices));
        }
        return platforms;
    }
}
