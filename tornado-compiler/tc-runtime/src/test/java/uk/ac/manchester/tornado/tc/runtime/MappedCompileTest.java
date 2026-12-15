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
package uk.ac.manchester.tornado.tc.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import uk.ac.manchester.tornado.tc.frontend.Frontend;
import uk.ac.manchester.tornado.tc.frontend.MappedType;
import uk.ac.manchester.tornado.tc.frontend.MappedType.Kind;
import uk.ac.manchester.tornado.tc.frontend.MappedTypes;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;

/**
 * A kernel over an interface-mapped buffer compiles to device source without a device: its byte array,
 * read only as floats at multiples of 4, is a {@code float} pointer.
 */
class MappedCompileTest {

    static final String F32_ARRAY = "uk/ac/manchester/tornado/tc/frontend/kernels/MappedKernels$F32Array";

    static final MappedType TYPE = MappedTypes.buffer(F32_ARRAY, List.of( //
            new MappedTypes.Member("length", "()I", Kind.GET, "I", 0, 0, 0, true), //
            new MappedTypes.Member("array", "(J)F", Kind.GET_AT, "F", 0, 4, 4, false), //
            new MappedTypes.Member("array", "(JF)V", Kind.SET_AT, "F", 0, 4, 4, false)), //
            List.of(new MappedTypes.Array(4, 4, 1, List.of("length"))), 0);

    enum Target {
        CUDA(TargetCaps.CUDA_SM89, "float *x_data"), OPENCL(TargetCaps.OPENCL_GENERIC, "__global float *x_data");

        final TargetCaps caps;
        final String pointer;

        Target(TargetCaps caps, String pointer) {
            this.caps = caps;
            this.pointer = pointer;
        }
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    void saxpyIndexesItsBuffersAsFloats(Target target) {
        var source = Frontend.BytecodeSource.withMappedTypes(Frontend.BytecodeSource.classpath("../tc-frontend/target/test-classes"),
                name -> name.equals(F32_ARRAY) ? Optional.of(TYPE) : Optional.empty());
        var c = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.MappedKernels", "saxpy", target.caps, TcOptions.DEFAULTS, List.of());
        assertTrue(c.succeeded(), c.diagnostics().toString());
        var text = c.source();
        assertTrue(text.contains(target.pointer), text);
        assertTrue(text.contains("x_data[(long"), text);
        assertFalse(text.contains("unsigned char *x_data") || text.contains("uchar *x_data"), "the buffer is not indexed in bytes:\n" + text);
    }
}
