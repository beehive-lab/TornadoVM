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
package uk.ac.manchester.tornado.drivers.webgpu;

import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

import uk.ac.manchester.tornado.api.enums.TornadoDeviceType;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.drivers.common.AbstractBackend;
import uk.ac.manchester.tornado.drivers.webgpu.ffm.WgpuAPI;

/** The GPUs wgpu-native finds that can run TornadoVM kernels. */
public final class WebGpuBackendImpl extends AbstractBackend<WebGpuBackendImpl.Platform, WebGpuDeviceBackend> {

    /** The one platform: the WebGPU implementation. */
    public record Platform(String name) {
    }

    public WebGpuBackendImpl() {
        super("WebGPU", TornadoVMBackendType.WEBGPU, discover());
    }

    private static List<AbstractBackend.Platform<Platform, WebGpuDeviceBackend>> discover() {
        if (!WgpuAPI.isAvailable()) {
            throw new TornadoBailoutRuntimeException("[WARNING] The WebGPU library (wgpu-native 29) was not found. Install it, or set tornado.webgpu.library to its path.");
        }
        long instance = WgpuAPI.createInstance();
        // A software implementation comes after the GPUs, so that it is not the default device.
        var adapters = WgpuAPI.adapters(instance).stream().map(WebGpuTargetDevice::new).filter(WebGpuTargetDevice::isSupported) //
                .sorted(Comparator.comparing(device -> device.type() == TornadoDeviceType.CPU)).toList();
        if (adapters.isEmpty()) {
            throw new TornadoBailoutRuntimeException("[WARNING] WebGPU found no device with 64-bit integers.");
        }
        var devices = IntStream.range(0, adapters.size()).mapToObj(i -> new WebGpuDeviceBackend(new WebGpuDeviceContext(adapters.get(i), i))).toList();
        return List.of(new AbstractBackend.Platform<>(new Platform("WebGPU"), devices));
    }
}
