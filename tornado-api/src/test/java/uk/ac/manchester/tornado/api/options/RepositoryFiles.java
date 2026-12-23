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
package uk.ac.manchester.tornado.api.options;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The files of the repository the catalog tests scan, without the build output.
 *
 * <p>
 * A plain {@code Files.walk} of the repository also descends into every module's {@code target/}, which the
 * CI build rewrites while these tests run (Maven builds modules in parallel): a class file deleted between
 * listing a directory and reading its entry made the walk throw {@code NoSuchFileException} and fail the test.
 * Build output and VCS metadata are skipped, and a file that disappears during the walk is ignored.
 * </p>
 */
final class RepositoryFiles {

    private static final Set<String> SKIPPED = Set.of("target", ".git", "node_modules");

    private RepositoryFiles() {
    }

    /** The regular files under {@code root}, outside build output and VCS directories. */
    static List<Path> list(Path root) throws IOException {
        List<Path> files = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                Path name = directory.getFileName();
                return name != null && SKIPPED.contains(name.toString()) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.isRegularFile()) {
                    files.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                // Deleted or rewritten by a concurrent build step after its directory was listed.
                return FileVisitResult.CONTINUE;
            }
        });
        return files;
    }
}
