/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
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
package uk.ac.manchester.tornado.runtime.library.spi;

import java.io.Serial;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;

/**
 * A call into a native library returned an error status (or the device failed it). A
 * {@link TornadoLibraryProvider#poolable poolable} provider throws it from {@code prepare} or
 * {@code dispatch} when the handle may be left in a bad state: the runtime then lends that context
 * to no other plan and destroys it as soon as nothing points at it. Failures that do not touch the
 * handle (an unknown function, bad arguments, a failed allocation) are plain
 * {@link TornadoRuntimeException}s, and the context stays in use.
 */
public class TornadoLibraryCallException extends TornadoRuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public TornadoLibraryCallException(String message) {
        super(message);
    }
}
