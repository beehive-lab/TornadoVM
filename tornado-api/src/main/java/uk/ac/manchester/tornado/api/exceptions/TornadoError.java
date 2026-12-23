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

import java.util.Optional;

/**
 * What every TornadoVM exception can tell a program about itself, without parsing its message.
 * It is an interface so that the exceptions keep their superclasses, and existing {@code catch}
 * blocks keep catching what they did.
 */
public interface TornadoError {

    /** A stable code: one of {@link TornadoErrorCode}, or the {@code TC-E} code of a compiler diagnostic. */
    String getErrorCode();

    /** Where the error happened; its fields are null where unknown. */
    default TornadoErrorContext getErrorContext() {
        return TornadoErrorContext.UNKNOWN;
    }

    /**
     * Finds the TornadoVM error that best describes a failure. Wrapping exceptions say less than the
     * one they wrap, so it is the innermost one in the chain of causes, ignoring the generic
     * {@link TornadoErrorCode#RUNTIME_ERROR} and {@link TornadoErrorCode#BAILOUT} if there is another.
     */
    static Optional<TornadoError> find(Throwable failure) {
        TornadoError specific = null;
        TornadoError generic = null;
        int depth = 0;
        // The bound guards against a cycle of causes.
        for (Throwable cause = failure; cause != null && depth < 64; cause = cause.getCause(), depth++) {
            if (cause instanceof TornadoError error) {
                String code = error.getErrorCode();
                if (code.equals(TornadoErrorCode.RUNTIME_ERROR.code()) || code.equals(TornadoErrorCode.BAILOUT.code())) {
                    generic = error;
                } else {
                    specific = error;
                }
            }
        }
        return Optional.ofNullable(specific != null ? specific : generic);
    }

    /** The outermost known context in the chain of causes: it is set where the runtime knows the task and device. */
    static TornadoErrorContext findContext(Throwable failure) {
        int depth = 0;
        for (Throwable cause = failure; cause != null && depth < 64; cause = cause.getCause(), depth++) {
            if (cause instanceof TornadoError error && !error.getErrorContext().equals(TornadoErrorContext.UNKNOWN)) {
                return error.getErrorContext();
            }
        }
        return TornadoErrorContext.UNKNOWN;
    }
}
