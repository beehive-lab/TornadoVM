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

public class TornadoBailoutRuntimeException extends RuntimeException implements TornadoError {

    static final String RESET = "\u001B[0m";
    static final String RED = "\u001B[31m";

    private final String errorCode;
    private final transient TornadoErrorContext errorContext;

    public TornadoBailoutRuntimeException(final String msg) {
        this(msg, null, TornadoErrorCode.BAILOUT.code(), TornadoErrorContext.UNKNOWN);
    }

    public TornadoBailoutRuntimeException(final String msg, Exception e) {
        this(msg, e, TornadoErrorCode.BAILOUT.code(), TornadoErrorContext.UNKNOWN);
    }

    /**
     * @param errorCode
     *     a {@link TornadoErrorCode#code()}, or the {@code TC-E} code of a compiler diagnostic
     */
    public TornadoBailoutRuntimeException(final String msg, final Throwable cause, final String errorCode, final TornadoErrorContext errorContext) {
        super(RED + msg + RESET, cause);
        this.errorCode = errorCode;
        this.errorContext = errorContext;
    }

    @Override
    public String getErrorCode() {
        return errorCode;
    }

    @Override
    public TornadoErrorContext getErrorContext() {
        return errorContext == null ? TornadoErrorContext.UNKNOWN : errorContext;
    }
}
