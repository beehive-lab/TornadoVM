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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.frontend.Frontend;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;
import uk.ac.manchester.tornado.tc.tornado.BoundsChecks;

/**
 * Bounds checks ({@link BoundsChecks}) on every test kernel of the frontend: a kernel that compiles without
 * them compiles with them, on every target, and the checks that stay are counted.
 */
public class BoundsChecksTest {

    private static final Path CLASSES = Path.of("../tc-frontend/target/test-classes");
    private static final String PACKAGE = "uk.ac.manchester.tornado.tc.frontend.kernels";

    @AfterEach
    public void reset() {
        BoundsChecks.enabledFrom(() -> false);
    }

    /** Every public static void method of the kernel classes, read from their class files (no class loading). */
    private static List<String[]> kernels(Frontend.BytecodeSource source) throws IOException {
        var kernels = new ArrayList<String[]>();
        var dir = CLASSES.resolve(PACKAGE.replace('.', '/'));
        try (var files = Files.list(dir)) {
            for (var file : files.sorted().toList()) {
                var name = file.getFileName().toString();
                if (!name.endsWith(".class") || name.contains("$")) {
                    continue;
                }
                var className = PACKAGE + "." + name.substring(0, name.length() - ".class".length());
                var classFile = source.classFile(className.replace('.', '/'));
                if (classFile.isEmpty()) {
                    continue;
                }
                for (var m : classFile.get().methods()) {
                    if (m.isStatic() && (m.access() & 0x0001) != 0 && m.descriptor().endsWith(")V") && !m.name().startsWith("<")) {
                        kernels.add(new String[] { className, m.name() });
                    }
                }
            }
        }
        return kernels;
    }

    @Test
    public void everyKernelStillCompiles() throws IOException {
        var source = Frontend.BytecodeSource.classpath(CLASSES.toString());
        var kernels = kernels(source);
        assertTrue(kernels.size() > 50, "found " + kernels.size() + " kernels");
        var perTarget = new TreeMap<String, int[]>();
        for (var target : List.of(TargetCaps.CUDA_SM89, TargetCaps.OPENCL_GENERIC, TargetCaps.HIP_GFX942, TargetCaps.METAL_APPLE)) {
            int compiled = 0;
            int checked = 0;
            int withChecks = 0;
            for (var k : kernels) {
                BoundsChecks.enabledFrom(() -> false);
                var plain = TcCompiler.compileJava(source, k[0], k[1], target, TcOptions.DEFAULTS, List.of());
                BoundsChecks.enabledFrom(() -> true);
                var guarded = TcCompiler.compileJava(source, k[0], k[1], target, TcOptions.DEFAULTS, List.of());
                assertEquals(plain.succeeded(), guarded.succeeded(), k[0] + "." + k[1] + " on " + target.dialect() + ": " + guarded.diagnostics());
                if (guarded.succeeded()) {
                    compiled++;
                    int sites = guarded.atomics().boundsSites().size();
                    checked += sites;
                    withChecks += sites > 0 ? 1 : 0;
                    assertTrue(sites == 0 || guarded.source().contains("_atomics"), k[1]);
                }
            }
            perTarget.put(target.dialect().toString(), new int[] { compiled, withChecks, checked });
        }
        perTarget.forEach((t, n) -> System.out.printf("[BoundsChecksTest] %s: %d kernels compiled, %d keep checks, %d checked accesses%n", t, n[0], n[1], n[2]));
    }
}
