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
package uk.ac.manchester.tornado.tc.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.ErrorCodes;

/** Every TC-Exxxx and TC-Wxxxx code in the compiler and the runtime hook has a category and an entry in ErrorCodes. */
public class ErrorCodesTest {

    @Test
    public void everyCodeIsRegistered() throws IOException {
        var code = Pattern.compile("\"(TC-[EW]\\d{4})\"");
        var missing = new TreeSet<String>();
        for (var root : new Path[] { Path.of(".."), Path.of("../../tornado-drivers/drivers-common/src/main/java") }) {
            for (var file : sources(root)) {
                var m = code.matcher(Files.readString(file));
                while (m.find()) {
                    if (ErrorCodes.lookup(m.group(1)).isEmpty()) {
                        missing.add(m.group(1) + " (" + file.getFileName() + ")");
                    }
                }
            }
        }
        assertTrue(missing.isEmpty(), "codes without an ErrorCodes entry: " + missing);
    }

    @Test
    public void userFacingCodesHaveHints() {
        for (var c : ErrorCodes.codes()) {
            if (ErrorCodes.category(c) != ErrorCodes.Category.INTERNAL) {
                assertTrue(!ErrorCodes.hint(c).isBlank(), c + " has no hint");
            }
        }
    }

    /**
     * The main Java sources under {@code root}. Build output is skipped and a file that vanishes during the walk is
     * ignored: CI builds modules in parallel, and a plain walk into a {@code target/} being rewritten threw
     * {@code NoSuchFileException}.
     */
    private static List<Path> sources(Path root) throws IOException {
        var files = new ArrayList<Path>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                var name = directory.getFileName();
                return name != null && (name.toString().equals("target") || name.toString().equals(".git")) ? FileVisitResult.SKIP_SUBTREE
                        : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (file.toString().endsWith(".java") && file.toString().contains("src/main/java")) {
                    files.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        return files;
    }
}
