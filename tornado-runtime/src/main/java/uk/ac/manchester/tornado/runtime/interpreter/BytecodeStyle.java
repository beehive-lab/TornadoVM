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
package uk.ac.manchester.tornado.runtime.interpreter;

import java.util.Arrays;
import java.util.Locale;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.common.TornadoLogger;
import uk.ac.manchester.tornado.runtime.common.TornadoOptions;

/** How the bytecodes are shown: {@code -Dtornado.print.bytecodes.style=pretty|legacy}. */
enum BytecodeStyle {

    /** A table of the bytecodes each execution ran (the default). */
    PRETTY,
    /** One {@code bc:} line per bytecode, as before the table. */
    LEGACY;

    private static volatile boolean reported;

    /**
     * The style {@code tornado.print.bytecodes.style} selects. A value that is not a style is reported
     * once and the table is used, so that a typo in a debugging flag does not fail the execution.
     */
    static BytecodeStyle selected() {
        try {
            return parse(TornadoOptions.PRINT_BYTECODES_STYLE);
        } catch (TornadoRuntimeException e) {
            if (!reported) {
                reported = true;
                new TornadoLogger().warn("%s. The table is printed instead.", e.getMessage());
            }
            return PRETTY;
        }
    }

    static BytecodeStyle parse(String value) {
        try {
            return valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new TornadoRuntimeException("Unknown value '%s' for tornado.print.bytecodes.style: use one of %s".formatted(value, Arrays.toString(values()).toLowerCase(Locale.ROOT)));
        }
    }
}
