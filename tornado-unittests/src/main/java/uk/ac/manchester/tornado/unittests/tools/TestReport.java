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
package uk.ac.manchester.tornado.unittests.tools;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Optional;

import uk.ac.manchester.tornado.api.exceptions.TornadoError;
import uk.ac.manchester.tornado.api.exceptions.TornadoErrorContext;

/**
 * One JSON object per line and test, appended to the file {@code -Dtornado.unittests.report} names, which
 * {@code tornado-test --json} collects. Each line is written when its test ends, so a JVM crash loses none.
 */
final class TestReport {

    private static final String FILE = System.getProperty("tornado.unittests.report");

    private TestReport() {
    }

    static void add(String test, String status, long startNanos, Throwable failure) {
        if (FILE == null) {
            return;
        }
        StringBuilder json = new StringBuilder("{");
        field(json, "test", test);
        field(json, "status", status);
        json.append(", \"milliseconds\": ").append((System.nanoTime() - startNanos) / 1_000_000);
        if (failure != null) {
            Optional<TornadoError> error = TornadoError.find(failure);
            TornadoErrorContext context = TornadoError.findContext(failure);
            field(json, "exception", failure.getClass().getName());
            field(json, "code", error.map(TornadoError::getErrorCode).orElse(null));
            field(json, "message", failure.getMessage());
            field(json, "device", context.device());
            field(json, "task", context.task());
        }
        json.append("}\n");
        try {
            Files.writeString(Path.of(FILE), json, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot write the test report " + FILE, e);
        }
    }

    private static void field(StringBuilder json, String name, String value) {
        if (value == null) {
            return;
        }
        if (json.length() > 1) {
            json.append(", ");
        }
        json.append('"').append(name).append("\": \"");
        // The terminal colours of some messages are of no use in a file.
        for (char c : value.replaceAll("\u001B\\[[;\\d]*m", "").toCharArray()) {
            switch (c) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                case '\n' -> json.append("\\n");
                default -> {
                    if (c < ' ') {
                        json.append(String.format("\\u%04x", (int) c));
                    } else {
                        json.append(c);
                    }
                }
            }
        }
        json.append('"');
    }
}
