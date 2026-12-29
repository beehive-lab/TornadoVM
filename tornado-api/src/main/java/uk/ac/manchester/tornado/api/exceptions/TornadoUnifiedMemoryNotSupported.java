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

import java.io.Serial;

/**
 * Thrown when a device cannot consume an object's storage from unified memory: the device does not
 * share memory with the host, or the storage does not meet the requirements of
 * {@code TaskGraph.consumeFromUnifiedMemory}. The message names the requirement that is not met.
 */
public class TornadoUnifiedMemoryNotSupported extends TornadoRuntimeException {

    @Serial
    private static final long serialVersionUID = 4106412245693915583L;

    public TornadoUnifiedMemoryNotSupported(final String msg) {
        super(msg);
    }

    @Override
    public String getErrorCode() {
        return TornadoErrorCode.UNIFIED_MEMORY_NOT_SUPPORTED.code();
    }
}
