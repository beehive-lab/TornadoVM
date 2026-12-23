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
package uk.ac.manchester.tornado.api.exceptions;

/**
 * The device, driver or CUDA toolkit cannot run a kernel that launches kernels from device code
 * (CUDA Dynamic Parallelism, {@code KernelContext.launch}).
 */
public class TornadoDeviceDynamicParallelismNotSupported extends RuntimeException implements TornadoError {

    public TornadoDeviceDynamicParallelismNotSupported(final String msg) {
        super(msg);
    }

    @Override
    public String getErrorCode() {
        return TornadoErrorCode.DYNAMIC_PARALLELISM_NOT_SUPPORTED.code();
    }
}
