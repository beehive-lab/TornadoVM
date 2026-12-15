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
package uk.ac.manchester.tornado.tc.tornado;

import uk.ac.manchester.tornado.tc.ir.Diagnostic;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;

/**
 * A tile kernel the typing rules reject. It carries the one diagnostic to report; the pass stops at
 * the first such error, as a later type would only follow from a wrong one.
 */
final class TileTypeError extends RuntimeException {

    /** A shape, axis or element type that is not a constant, or a shape that is not a power of two. */
    static final String NOT_CONSTANT = "TC-E3401";
    /** Operands that do not fit together, or a value whose type cannot be determined. */
    static final String MISMATCH = "TC-E3402";
    /** A tile operation TC does not compile, or one it cannot lower here. */
    static final String UNSUPPORTED = "TC-E3403";

    private final transient Diagnostic diagnostic;

    TileTypeError(String code, String message, Function function, Inst inst) {
        super(message, null, false, false);
        this.diagnostic = new Diagnostic(code, message, "@" + function.name(), inst.loc());
    }

    Diagnostic diagnostic() {
        return diagnostic;
    }
}
