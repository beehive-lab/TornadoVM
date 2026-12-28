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

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.options.TpuFlags;
import uk.ac.manchester.tornado.drivers.common.AbstractBackend;
import uk.ac.manchester.tornado.drivers.tpu.pjrt.PjrtApi;
import uk.ac.manchester.tornado.drivers.tpu.pjrt.PjrtClient;

/** The TPUs of this host, as the PJRT plugin named by {@code tornado.tpu.plugin} shows them. */
public final class TPUBackendImpl extends AbstractBackend<PjrtClient, TPUDeviceBackend> {

    public TPUBackendImpl() {
        super("TPU", TornadoVMBackendType.TPU, discoverPlatforms());
    }

    private static List<Platform<PjrtClient, TPUDeviceBackend>> discoverPlatforms() {
        var library = library();
        PjrtClient client;
        try {
            client = PjrtApi.load(library).map(PjrtClient::new).orElseThrow(
                    () -> new TornadoBailoutRuntimeException("[WARNING] No PJRT plugin " + library + ". Install libtpu and set TPU_LIBRARY_PATH or -D" + TpuFlags.PLUGIN.key()));
        } catch (TornadoRuntimeException e) {
            throw new TornadoBailoutRuntimeException("[WARNING] The TPU backend cannot start: " + e.getMessage());
        }
        var devices = new ArrayList<TPUDeviceBackend>();
        for (int i = 0; i < client.devices().size(); i++) {
            devices.add(new TPUDeviceBackend(new TPUDeviceContext(client, new TPUDevice(client, client.devices().get(i), i))));
        }
        if (devices.isEmpty()) {
            throw new TornadoBailoutRuntimeException("[WARNING] The PJRT plugin " + library + " found no device");
        }
        return List.of(new Platform<>(client, devices));
    }

    private static String library() {
        var configured = TpuFlags.PLUGIN.get();
        return !configured.isEmpty() ? configured : Optional.ofNullable(System.getenv("TPU_LIBRARY_PATH")).filter(path -> !path.isEmpty()).orElse("libtpu.so");
    }
}
