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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.frontend.Frontend;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;

/** Objects allocated in kernels: reduced to their fields when they stay in the kernel, refused otherwise. */
public class EscapeAnalysisTest {

    private static final String KERNELS = "uk.ac.manchester.tornado.tc.frontend.kernels.EscapeKernels";

    private static TcCompiler.Compilation compile(String method, TargetCaps target) {
        var source = Frontend.BytecodeSource.classpath("../tc-frontend/target/test-classes");
        return TcCompiler.compileJava(source, KERNELS, method, target, TcOptions.DEFAULTS, List.of());
    }

    private static String compiles(String method) {
        String opencl = null;
        for (var target : List.of(TargetCaps.OPENCL_GENERIC, TargetCaps.CUDA_SM89, TargetCaps.METAL_APPLE)) {
            var c = compile(method, target);
            assertTrue(c.succeeded(), method + " on " + target.dialect() + ": " + c.diagnostics());
            for (var name : List.of("Complex", "Accumulator", "Point", "Derived", "struct ")) {
                assertFalse(c.source().contains(name), method + " on " + target.dialect() + " mentions " + name + ":\n" + c.source());
            }
            if (target == TargetCaps.OPENCL_GENERIC) {
                opencl = c.source();
            }
        }
        return opencl;
    }

    private static void refused(String method, String code, String message) {
        var c = compile(method, TargetCaps.OPENCL_GENERIC);
        assertFalse(c.succeeded(), method + " should not compile:\n" + c.source());
        assertEquals(code, c.diagnostics().get(0).code(), c.diagnostics().toString());
        assertTrue(c.diagnostics().get(0).message().contains(message), c.diagnostics().toString());
    }

    @Test
    public void recordCarriedAroundALoop() {
        var source = compiles("mandelbrot");
        assertTrue(source.contains("get_global_id"), source);
    }

    @Test
    public void mutableObjectChangedInALoop() {
        compiles("rowMeans");
    }

    @Test
    public void fieldsWrittenOnBranches() {
        compiles("branches");
    }

    @Test
    public void inheritedAndSubIntFields() {
        compiles("inherited");
    }

    @Test
    public void aliasOfOneObject() {
        compiles("alias");
    }

    @Test
    public void objectWithAReferenceField() {
        refused("referenceField", "TC-E1011", "holds a reference");
    }

    @Test
    public void mergedObjectsChangedAfterwards() {
        refused("mergedThenChanged", "TC-E1011", "may be one of several objects");
    }

    @Test
    public void objectStoredIntoAnArgument() {
        refused("storedIntoArgument", "TC-E1011", "escapes");
    }

    @Test
    public void jdkObjectsAreStillRefused() {
        refused("jdkObject", "TC-E1011", "only application classes");
    }

    @Test
    public void overrideThroughTheSuperclass() {
        refused("viaBase", "TC-E1011", "overrides get of");
    }

    @Test
    public void overrideCalledFromAnInheritedMethod() {
        refused("viaThis", "TC-E1011", "overrides get of");
    }

    @Test
    public void overriddenDefaultMethod() {
        refused("viaDefault", "TC-E1011", "overrides the default method scale");
    }

    @Test
    public void inheritedDefaultMethod() {
        compiles("inheritedDefault");
    }

    @Test
    public void kernelContextKernel() {
        compiles("contextRowMeans");
    }

    @Test
    public void mergedObjectWhoseConstructorReadsAField() {
        refused("mergedNorm", "TC-E1011", "is read");
    }

    @Test
    public void mergedObjectWrittenOnABranchInItsConstructor() {
        refused("mergedAbs", "TC-E1011", "written on only some paths");
    }
}
