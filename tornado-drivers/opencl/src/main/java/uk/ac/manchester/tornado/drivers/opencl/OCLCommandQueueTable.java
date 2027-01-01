/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2024, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.drivers.opencl;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.drivers.common.CommandQueueTable;
import uk.ac.manchester.tornado.drivers.opencl.exceptions.OCLException;

public class OCLCommandQueueTable extends CommandQueueTable<OCLTargetDevice, OCLContext, OCLCommandQueue> {

    @Override
    protected OCLCommandQueue createQueue(OCLTargetDevice device, OCLContext context) {
        final long commandProperties = context.getProperties();
        try {
            final long commandQueuePtr = context.clCreateCommandQueue(context.getContextId(), device.getDevicePointer(), commandProperties);
            return new OCLCommandQueue(commandQueuePtr, commandProperties, device.deviceVersion());
        } catch (OCLException e) {
            throw new TornadoRuntimeException(e);
        }
    }
}
