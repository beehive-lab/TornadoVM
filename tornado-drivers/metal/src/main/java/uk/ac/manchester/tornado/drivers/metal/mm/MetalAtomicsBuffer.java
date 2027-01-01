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
package uk.ac.manchester.tornado.drivers.metal.mm;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.drivers.common.mm.AtomicsBuffer;
import uk.ac.manchester.tornado.drivers.metal.MetalDeviceContext;

/** An atomics buffer on Metal, where library tasks cannot take it as an argument. */
public class MetalAtomicsBuffer extends AtomicsBuffer {

    public MetalAtomicsBuffer(int[] array, MetalDeviceContext device, Access access) {
        super(array, device, device.getMemoryManager(), access);
    }

    @Override
    public long libraryAddress() {
        throw new TornadoRuntimeException("[ERROR] An atomics buffer is not supported as a library-task argument on the Metal backend");
    }

    @Override
    public long libraryOffset() {
        throw new TornadoRuntimeException("[ERROR] An atomics buffer is not supported as a library-task argument on the Metal backend");
    }
}
