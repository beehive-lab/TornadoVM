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
package uk.ac.manchester.tornado.tc.opt;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.IrParseException;
import uk.ac.manchester.tornado.tc.ir.IrParser;
import uk.ac.manchester.tornado.tc.ir.Verifier;

/**
 * The standard pass pipeline does not change what any function of TC's IR test files computes: every
 * pass that changes a function is checked by interpreting the function before and after it
 * ({@link PassEquivalence}). Needs no GPU.
 */
public class PassEquivalenceTest {

    /** Every IR file of the compiler's file tests and the selftest kernels. */
    private static List<Path> corpus() throws IOException {
        // Only the source directories that hold IR: walking whole modules races with their builds, which
        // create and delete target/ directories (surefire's) while this test runs.
        var files = new ArrayList<Path>();
        try (Stream<Path> modules = Files.list(Path.of(".."))) {
            for (var module : modules.sorted().toList()) {
                for (var dir : List.of(module.resolve("src/test/lit"), module.resolve("src/main/resources/selftest"))) {
                    if (Files.isDirectory(dir)) {
                        try (Stream<Path> walk = Files.walk(dir)) {
                            walk.filter(p -> p.toString().endsWith(".tcir")).sorted().forEach(files::add);
                        }
                    }
                }
            }
        }
        return files;
    }

    @Test
    public void standardPipelineKeepsSemantics() throws IOException {
        var checker = new PassEquivalence();
        var mismatches = new ArrayList<String>();
        int functions = 0;
        for (var file : corpus()) {
            uk.ac.manchester.tornado.tc.ir.IrModule module;
            try {
                module = IrParser.parseModule(Files.readString(file));
            } catch (IrParseException e) {
                continue; // a parser test of invalid text
            }
            for (var function : module.functions()) {
                Verifier.Stage stage;
                if (Verifier.verify(function, Verifier.Stage.PRE_ABI).isEmpty()) {
                    stage = Verifier.Stage.PRE_ABI;
                } else if (Verifier.verify(function, Verifier.Stage.POST_ABI).isEmpty()) {
                    stage = Verifier.Stage.POST_ABI;
                } else {
                    continue; // a verifier test of invalid IR
                }
                functions++;
                try {
                    PassManager.standard(stage).checkSemantics(checker).run(function);
                } catch (IllegalStateException e) {
                    mismatches.add(file.getFileName() + " @" + function.name() + ": " + e.getMessage());
                } catch (RuntimeException e) {
                    // A pass that rejects an input (a TC diagnostic) is not this test's subject.
                }
            }
        }
        var stats = checker.stats();
        System.out.println("[PassEquivalenceTest] " + functions + " functions; " + stats);
        assertTrue(functions > 150, "functions checked: " + functions);
        assertTrue(stats.inputsChecked > 500, "inputs checked: " + stats);
        assertTrue(mismatches.isEmpty(), String.join("\n", mismatches));
    }
}
