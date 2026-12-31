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

/**
 * A failed internal check: a bug in TornadoVM, not in the program that uses it.
 *
 * <p>
 * The static methods never return. The ones for code that must not run declare a return type, so that
 * a caller can write {@code throw shouldNotReachHere()} where the compiler asks for a value.
 */
public class TornadoInternalError extends Error implements TornadoError {

    private static final long serialVersionUID = 1L;

    private String errorCode = TornadoErrorCode.INTERNAL_ERROR.code();

    /** {@code format} follows {@link String#format}; without {@code args} it is taken as it is. */
    public TornadoInternalError(String format, Object... args) {
        super(text(format, args));
    }

    public TornadoInternalError(Throwable cause) {
        super(cause);
    }

    /** An error that carries the {@code TC-E} code of a compiler diagnostic; {@code msg} is not a format. */
    public static TornadoInternalError withErrorCode(String errorCode, String msg) {
        TornadoInternalError error = new TornadoInternalError("%s", msg);
        error.errorCode = errorCode;
        return error;
    }

    /** Reports a feature that TornadoVM does not have yet. */
    public static TornadoInternalError unimplemented() {
        throw new TornadoInternalError("Not implemented in TornadoVM");
    }

    /** Reports a feature that TornadoVM does not have yet, described by {@code what}. */
    public static TornadoInternalError unimplemented(String what, Object... args) {
        throw new TornadoInternalError("%s", "Not implemented in TornadoVM: " + text(what, args));
    }

    /** Reports that code ran which the surrounding logic rules out. */
    public static TornadoInternalError shouldNotReachHere() {
        throw new TornadoInternalError("Unexpected state in TornadoVM");
    }

    /** Reports that code ran which the surrounding logic rules out; {@code why} says how it got there. */
    public static TornadoInternalError shouldNotReachHere(String why, Object... args) {
        throw new TornadoInternalError("%s", "Unexpected state in TornadoVM: " + text(why, args));
    }

    /** Reports an exception that the surrounding logic rules out. */
    public static TornadoInternalError shouldNotReachHere(Throwable cause) {
        throw new TornadoInternalError(cause);
    }

    /** Throws unless {@code holds}; {@code requirement} describes what was violated. */
    public static void guarantee(boolean holds, String requirement, Object... args) {
        if (holds) {
            return;
        }
        throw new TornadoInternalError("%s", "TornadoVM internal check failed: " + text(requirement, args));
    }

    private static String text(String format, Object... args) {
        return args.length == 0 ? format : String.format(format, args);
    }

    @Override
    public String getErrorCode() {
        return errorCode;
    }
}
