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

import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.drivers.common.AbstractBackend;
import uk.ac.manchester.tornado.drivers.neuron.ffm.NeuronRuntimeAPI;

/** The NeuronCores this process may use, one TornadoVM device each. */
public final class NeuronBackendImpl extends AbstractBackend<NeuronBackendImpl.Platform, NeuronDeviceBackend> {

    /** The one platform: the Neuron runtime. */
    public record Platform(String name) {
    }

    public NeuronBackendImpl() {
        super("Neuron", TornadoVMBackendType.NEURON, discover());
    }

    private static List<AbstractBackend.Platform<Platform, NeuronDeviceBackend>> discover() {
        if (!NeuronRuntimeAPI.isAvailable()) {
            throw new TornadoBailoutRuntimeException("[WARNING] The Neuron runtime (libnrt.so.1) was not found. Install aws-neuronx-runtime-lib, or set tornado.neuron.runtime.library.");
        }
        NeuronRuntimeAPI.initialise();
        int cores = NeuronRuntimeAPI.visibleCores();
        if (cores == 0) {
            throw new TornadoBailoutRuntimeException("[WARNING] The Neuron runtime found no NeuronCore.");
        }
        var devices = new ArrayList<NeuronDeviceBackend>();
        for (int core = 0; core < cores; core++) {
            devices.add(new NeuronDeviceBackend(new NeuronDeviceContext(new NeuronTargetDevice(core))));
        }
        return List.of(new AbstractBackend.Platform<>(new Platform("AWS Neuron"), devices));
    }
}
