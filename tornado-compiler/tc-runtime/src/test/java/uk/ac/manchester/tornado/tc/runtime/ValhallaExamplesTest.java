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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import javax.tools.ToolProvider;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import uk.ac.manchester.tornado.tc.frontend.Frontend;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;
import uk.ac.manchester.tornado.tc.tornado.ObjectLayout;
import uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation;

/**
 * The value-class examples in {@code tornado-examples/src/valhalla} (run on a device with its
 * {@code run.sh}) are compiled here with javac and their kernels with TC for OpenCL, CUDA and Metal,
 * so they stay in step with the code. Needs JDK 28 or later (value classes are a preview feature);
 * skipped otherwise. With {@code -Dvalhalla.printKernels=true} it prints each generated kernel, which
 * shows the scalarized code on a machine without a GPU.
 */
public class ValhallaExamplesTest {

    private static final Path EXAMPLES = Path.of("../../tornado-examples/src/valhalla/java");
    private static final String PACKAGE = "uk.ac.manchester.tornado.examples.valhalla.";
    private static Path classes;

    @BeforeAll
    public static void compileExamples() throws IOException {
        int feature = Runtime.version().feature();
        assumeTrue(feature >= 28, "value classes need JDK 28 or later");
        var javac = ToolProvider.getSystemJavaCompiler();
        assumeTrue(javac != null, "no system Java compiler");
        List<java.io.File> sources;
        try (Stream<Path> files = Files.walk(EXAMPLES)) {
            sources = files.filter(p -> p.toString().endsWith(".java")).map(Path::toFile).toList();
        }
        assertFalse(sources.isEmpty(), "no examples under " + EXAMPLES.toAbsolutePath());
        classes = Files.createTempDirectory("tc-valhalla-examples");
        var errors = new StringWriter();
        var options = List.of("--release", String.valueOf(feature), "--enable-preview", "-Xlint:-preview", "-g", "-cp", System.getProperty("java.class.path"), "-d", classes.toString());
        var units = javac.getStandardFileManager(null, null, null).getJavaFileObjectsFromFiles(sources);
        assertTrue(javac.getTask(errors, null, null, options, null, units).call(), errors.toString());
    }

    /**
     * What the runtime passes for {@code ValhallaParams.render(Camera cam, ...)}: the device layout of
     * the value-object parameter and of the {@code Vec2} it holds (as {@code TcArguments} describes
     * them from the host object). The other examples take only arrays and scalars.
     */
    private static List<ValueSpecialisation.Fact> facts(String example) {
        if (!example.equals("ValhallaParams")) {
            return List.of();
        }
        var camera = new ObjectLayout(PACKAGE + "ValhallaParams$Camera", java.util.Map.of("center", 12, "zoom", 16, "samples", 20),
                java.util.Map.of("center", PACKAGE + "ValhallaParams$Vec2"));
        var vec2 = new ObjectLayout(PACKAGE + "ValhallaParams$Vec2", java.util.Map.of("x", 12, "y", 16), java.util.Map.of());
        return List.of(new ValueSpecialisation.Fact.Instance(java.util.Map.of(), List.of(vec2, camera)), new ValueSpecialisation.Fact.Length(64 * 64),
                ValueSpecialisation.Fact.of(64), ValueSpecialisation.Fact.of(64));
    }

    @ParameterizedTest
    @CsvSource({ "ValhallaMandelbrot, mandelbrot", "ValhallaNBody, accelerations", "ValhallaParams, render", "ValhallaConformance, equality", "ValhallaConformance, rays",
            "ValhallaConformance, ternaryValue", "ValhallaConformance, ternaryField", "ValhallaConformance, small", "ValhallaConformance, chainedAndDelegation",
            "ValhallaConformance, prologue", "ValhallaConformance, vectorAndHalfFields", "ValhallaConformance, vectorBesideValueObject", "ValhallaConformance, contextMandelbrot" })
    public void kernelCompiles(String example, String kernel) {
        var source = Frontend.BytecodeSource.classpath(classes + java.io.File.pathSeparator + System.getProperty("java.class.path"));
        for (var target : List.of(TargetCaps.OPENCL_GENERIC, TargetCaps.CUDA_SM89, TargetCaps.METAL_APPLE)) {
            var c = TcCompiler.compileJava(source, PACKAGE + example, kernel, target, TcOptions.DEFAULTS, facts(example));
            assertTrue(c.succeeded(), example + "." + kernel + " on " + target.dialect() + ": " + c.diagnostics());
            assertFalse(c.source().contains("struct "), example + "." + kernel + " keeps an object:\n" + c.source());
            if (Boolean.getBoolean("valhalla.printKernels")) {
                // No GPU needed to see what TC makes of a value class: -Dvalhalla.printKernels=true
                System.out.printf("=== %s.%s, %s%n%s%n", example, kernel, target.dialect(), c.source());
            }
        }
    }
}
