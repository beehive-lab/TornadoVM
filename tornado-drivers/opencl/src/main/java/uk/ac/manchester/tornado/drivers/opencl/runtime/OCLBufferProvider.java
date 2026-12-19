/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2022, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.drivers.opencl.runtime;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.drivers.common.TornadoBufferProvider;
import uk.ac.manchester.tornado.drivers.opencl.OCLDeviceContext;
import uk.ac.manchester.tornado.drivers.opencl.enums.OCLMemFlags;

import static uk.ac.manchester.tornado.api.exceptions.TornadoInternalError.shouldNotReachHere;

public class OCLBufferProvider extends TornadoBufferProvider {

    public OCLBufferProvider(OCLDeviceContext deviceContext) {
        super(deviceContext);
    }

    /**
     * Every buffer is {@code CL_MEM_READ_WRITE}. {@code CL_MEM_READ_ONLY} and {@code CL_MEM_WRITE_ONLY} promise
     * that no kernel ever writes, or reads, the buffer, and a task graph cannot always keep that promise: the
     * access recorded for an object is merged across its tasks, so in {@code task(t0 writes c).task(t1 reads c)}
     * the buffer of {@code c} was created write-only and read by the second kernel. GPUs do not enforce the
     * flags, but the OpenCL specification makes such an access undefined (Oclgrind reports each one as an
     * invalid read from a write-only buffer). The access itself still decides the copies and the zeroing.
     */
    @Override
    public long allocateBuffer(long size, Access access) {
        return ((OCLDeviceContext) deviceContext).getMemoryManager().createBuffer(size, OCLMemFlags.CL_MEM_READ_WRITE).getBuffer();
    }

    @Override
    protected void releaseBuffer(long buffer) {
        ((OCLDeviceContext) deviceContext).getMemoryManager().releaseBuffer(buffer);
    }

}
