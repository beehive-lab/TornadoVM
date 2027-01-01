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
package uk.ac.manchester.tornado.runtime.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoError;
import uk.ac.manchester.tornado.api.exceptions.TornadoErrorCode;
import uk.ac.manchester.tornado.api.exceptions.TornadoErrorContext;
import uk.ac.manchester.tornado.api.exceptions.TornadoInternalError;
import uk.ac.manchester.tornado.api.exceptions.TornadoOutOfMemoryException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.options.DebugFlags;

/** Errors reach the user without debug flags, and carry a code, a cause and a context. */
public class ErrorReportingTest {

    private static final TornadoErrorContext CONTEXT = new TornadoErrorContext("device", "graph.task", 1L);

    @Test
    public void testErrorsAndWarningsAreLoggedWithoutDebug() {
        assumeFalse(DebugFlags.DEBUG.get() || DebugFlags.FULL_DEBUG.get());
        List<String> messages = new ArrayList<>();
        Logger logger = Logger.getLogger(ErrorReportingTest.class.getName());
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord entry) {
                messages.add(entry.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.addHandler(handler);
        logger.setUseParentHandlers(false);
        try {
            TornadoLogger tornadoLogger = new TornadoLogger(ErrorReportingTest.class);
            tornadoLogger.debug("debug");
            tornadoLogger.info("info");
            tornadoLogger.trace("trace");
            tornadoLogger.warn("warn %d", 1);
            tornadoLogger.error("error %d", 2);
            tornadoLogger.fatal("100% fatal");
        } finally {
            logger.removeHandler(handler);
            logger.setUseParentHandlers(true);
        }
        assertEquals(List.of("warn 1", "error 2", "100% fatal"), messages);
    }

    @Test
    public void testFindPrefersTheSpecificCause() {
        TornadoOutOfMemoryException outOfMemory = new TornadoOutOfMemoryException("full", new IllegalStateException());
        TornadoBailoutRuntimeException launch =
                new TornadoBailoutRuntimeException("launch", new TornadoRuntimeException("generic", outOfMemory), TornadoErrorCode.KERNEL_LAUNCH_FAILED.code(), CONTEXT);
        RuntimeException outer = new RuntimeException(new TornadoBailoutRuntimeException("disabled", launch));

        assertSame(outOfMemory, TornadoError.find(outer).orElseThrow());
        assertEquals(CONTEXT, TornadoError.findContext(outer));

        TornadoBailoutRuntimeException generic =
                new TornadoBailoutRuntimeException("launch", new TornadoRuntimeException("driver"), TornadoErrorCode.KERNEL_LAUNCH_FAILED.code(), CONTEXT);
        assertEquals("TVM-4001", TornadoError.find(generic).orElseThrow().getErrorCode());
        assertEquals("TVM-1000", TornadoError.find(new TornadoRuntimeException("alone")).orElseThrow().getErrorCode());
        assertTrue(TornadoError.find(new IllegalStateException()).isEmpty());
        assertEquals(TornadoErrorContext.UNKNOWN, TornadoError.findContext(null));
    }

    @Test
    public void testCompilerCodeIsKept() {
        TornadoInternalError error = TornadoInternalError.withErrorCode("TC-E1002", "100% literal text");
        assertEquals("TC-E1002", error.getErrorCode());
        assertEquals("100% literal text", error.getMessage());
        assertEquals("TVM-1005", new TornadoInternalError("a %s", "b").getErrorCode());
    }

    @Test
    public void testInternalErrorMessages() {
        TornadoInternalError.guarantee(true, "not used: %s");
        var failed = assertThrows(TornadoInternalError.class, () -> TornadoInternalError.guarantee(false, "size %d is not %s", 3, "even"));
        assertTrue(failed.getMessage().endsWith("size 3 is not even"));
        // Without arguments the text is not a format, and a percent sign in an argument is only text.
        assertTrue(assertThrows(TornadoInternalError.class, () -> TornadoInternalError.guarantee(false, "100% full")).getMessage().endsWith("100% full"));
        assertTrue(assertThrows(TornadoInternalError.class, () -> TornadoInternalError.shouldNotReachHere("load %s", "50% of x")).getMessage().endsWith("load 50% of x"));
        assertTrue(assertThrows(TornadoInternalError.class, () -> TornadoInternalError.unimplemented("fp%d", 8)).getMessage().endsWith("fp8"));
        var cause = new IllegalStateException("why");
        assertEquals(cause, assertThrows(TornadoInternalError.class, () -> TornadoInternalError.shouldNotReachHere(cause)).getCause());
    }

    /** A new exception or code must follow the convention: see docs/source/error-codes.rst. */
    @Test
    public void testEveryExceptionHasACodeAndEveryCodeIsDocumented() throws IOException, ClassNotFoundException {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("docs/source/error-codes.rst"))) {
            root = root.getParent();
        }
        assertTrue(root != null, "docs/source/error-codes.rst not found above " + Path.of("").toAbsolutePath());

        String documentation = Files.readString(root.resolve("docs/source/error-codes.rst"));
        Set<String> codes = new HashSet<>();
        for (TornadoErrorCode code : TornadoErrorCode.values()) {
            assertTrue(codes.add(code.code()), "duplicate code " + code.code());
            assertFalse(code.description().isBlank(), code.name());
            assertTrue(documentation.contains("* - " + code.code() + "\n     - ``" + code.name() + "``"), code + " is not in docs/source/error-codes.rst");
        }

        Path sources = root.resolve("tornado-api/src/main/java/uk/ac/manchester/tornado/api/exceptions");
        try (Stream<Path> files = Files.list(sources)) {
            for (Path file : files.toList()) {
                Class<?> type = Class.forName(TornadoError.class.getPackageName() + "." + file.getFileName().toString().replace(".java", ""));
                if (Throwable.class.isAssignableFrom(type)) {
                    assertTrue(TornadoError.class.isAssignableFrom(type), type + " must implement TornadoError");
                }
            }
        }
    }
}
