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

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.frontend.Frontend;
import uk.ac.manchester.tornado.tc.ir.Diagnostic;
import uk.ac.manchester.tornado.tc.ir.analysis.DivergenceCheck;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;

/**
 * Barriers and warp operations that only some threads reach (TC-W4020), on Java kernels: the finding
 * names the operation's source line and does not fail the compilation, and no correct test kernel is
 * reported.
 */
public class DivergenceCheckTest {

    private static final Path CLASSES = Path.of("../tc-frontend/target/test-classes");
    private static final String PACKAGE = "uk.ac.manchester.tornado.tc.frontend.kernels.";

    private static TcCompiler.Compilation compile(String cls, String method) {
        return TcCompiler.compileJava(Frontend.BytecodeSource.classpath(CLASSES.toString()), PACKAGE + cls, method, TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, List.of());
    }

    private static List<Diagnostic> findings(TcCompiler.Compilation c) {
        return c.diagnostics().stream().filter(d -> d.code().equals(DivergenceCheck.WARNING)).toList();
    }

    @Test
    public void barrierUnderThreadBranchIsReported() {
        var c = compile("DivergenceKernels", "divergentBarrier");
        assertTrue(c.succeeded(), "a warning does not refuse the kernel: " + c.diagnostics());
        var found = findings(c);
        assertEquals(1, found.size(), found.toString());
        var d = found.get(0);
        assertTrue(d.isWarning());
        assertTrue(d.message().contains("work-group barrier tornado.barrier.local"), d.message());
        assertTrue(d.message().contains("(branch at DivergenceKernels.java:"), d.message());
        assertEquals("DivergenceKernels.java", d.loc().file());
        assertTrue(d.render().startsWith("warning TC-W4020: "), d.render());
    }

    @Test
    public void barrierInThreadDependentLoopIsReported() {
        assertEquals(1, findings(compile("DivergenceKernels", "divergentLoopBarrier")).size());
    }

    @Test
    public void warpSumOnSomeLanesIsReported() {
        var found = findings(compile("DivergenceKernels", "divergentWarpSum"));
        assertEquals(1, found.size(), found.toString());
        assertTrue(found.get(0).message().contains("warp-collective operation tornado.simd.sum"), found.get(0).message());
    }

    /** Every test kernel compiles without a finding, except the deliberately divergent ones. */
    @Test
    public void correctKernelsAreNotReported() throws Exception {
        var urls = new URL[] { CLASSES.toUri().toURL(), Path.of("../../tornado-api/target/classes").toUri().toURL() };
        var unexpected = new TreeSet<String>();
        var missed = new ArrayList<String>();
        int checked = 0;
        try (var loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader());
                var files = Files.walk(CLASSES.resolve(PACKAGE.replace('.', '/')))) {
            var source = Frontend.BytecodeSource.classLoader(loader);
            for (var f : files.filter(p -> p.toString().endsWith(".class") && !p.toString().contains("$")).toList()) {
                var cls = PACKAGE + f.getFileName().toString().replace(".class", "");
                for (var m : Class.forName(cls, false, loader).getDeclaredMethods()) {
                    if (!Modifier.isStatic(m.getModifiers()) || !Modifier.isPublic(m.getModifiers())) {
                        continue;
                    }
                    var c = TcCompiler.compileJava(source, cls, m.getName(), TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, List.of());
                    boolean reported = !findings(c).isEmpty();
                    boolean expected = m.getName().startsWith("divergent");
                    checked++;
                    if (reported && !expected) {
                        unexpected.add(cls + "." + m.getName() + ": " + findings(c).get(0).message());
                    } else if (expected && !reported) {
                        missed.add(cls + "." + m.getName());
                    }
                }
            }
        }
        assertTrue(checked > 100, "kernels checked: " + checked);
        assertTrue(unexpected.isEmpty(), "false positives: " + unexpected);
        assertTrue(missed.isEmpty(), "not reported: " + missed);
    }
}
