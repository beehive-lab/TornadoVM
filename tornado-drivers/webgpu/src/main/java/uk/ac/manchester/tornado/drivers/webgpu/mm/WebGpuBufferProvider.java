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
package uk.ac.manchester.tornado.drivers.webgpu.mm;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.drivers.common.TornadoBufferProvider;
import uk.ac.manchester.tornado.drivers.webgpu.WebGpuDeviceContext;

public final class WebGpuBufferProvider extends TornadoBufferProvider {

    private final WebGpuDeviceContext context;

    public WebGpuBufferProvider(WebGpuDeviceContext context) {
        super(context);
        this.context = context;
    }

    @Override
    protected long allocateBuffer(long size, Access access) {
        return context.createBuffer(size);
    }

    @Override
    protected void releaseBuffer(long buffer) {
        context.releaseBuffer(buffer);
    }
}
