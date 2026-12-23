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
package uk.ac.manchester.tornado.tc.frontend;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import uk.ac.manchester.tornado.tc.ir.Diagnostic;
import uk.ac.manchester.tornado.tc.ir.Verifier;

/** Vectors that helper methods change or return: compiled as Java runs them, or refused. */
public class VectorHelpersTest {

    private static final String KERNELS = "uk.ac.manchester.tornado.tc.frontend.kernels.VectorHelperKernels";

    private static List<String> codes(String kernel) {
        var source = Frontend.BytecodeSource.classpath(String.join(File.pathSeparator, "target/test-classes", "../../tornado-api/target/classes"));
        var result = Frontend.translateWithCallees(source, KERNELS, kernel, null);
        result.module().ifPresent(module -> module.functions().forEach(f -> assertEquals(List.of(), Verifier.verify(f), f.name())));
        return result.diagnostics().stream().map(Diagnostic::code).toList();
    }

    @ParameterizedTest
    @ValueSource(strings = { "returnsChanged", "returnsChangedNested", "picked", "largest", "libraryCall" })
    public void compiles(String kernel) {
        assertEquals(List.of(), codes(kernel));
    }

    @Test
    public void refusesAnAliasThatDependsOnThePath() {
        assertEquals(List.of("TC-E1018"), codes("pickedRead"));
    }

    @Test
    public void refusesAChangeTheCallerCannotSee() {
        assertEquals(List.of("TC-E1012"), codes("changeNotReturned"));
        assertEquals(List.of("TC-E1012"), codes("changeSometimesReturned"));
    }
}
