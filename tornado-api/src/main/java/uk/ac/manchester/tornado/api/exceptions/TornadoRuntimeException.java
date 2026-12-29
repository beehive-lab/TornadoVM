/*
 * Copyright (c) 2013-2023, APT Group, Department of Computer Science,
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

public class TornadoRuntimeException extends RuntimeException implements TornadoError {

    @Serial
    private static final long serialVersionUID = -7515308573010965892L;

    public TornadoRuntimeException(final String msg) {
        super(msg);
    }

    public TornadoRuntimeException(Exception e) {
        super(e);
    }

    public TornadoRuntimeException(final String msg, final Throwable cause) {
        super(msg, cause);
    }

    @Override
    public String getErrorCode() {
        return TornadoErrorCode.RUNTIME_ERROR.code();
    }
}
