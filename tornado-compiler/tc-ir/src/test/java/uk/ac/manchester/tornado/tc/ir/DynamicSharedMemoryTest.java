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
package uk.ac.manchester.tornado.tc.ir;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.target.DynamicSharedMemory;

/** The annotation the code generator writes for a kernel in dynamic shared memory, as the CUDA driver reads it back. */
public class DynamicSharedMemoryTest {

    private static byte[] source(String... lines) {
        return String.join("\n", lines).getBytes(StandardCharsets.UTF_8);
    }

    @Test
    public void readsTheBytesOfTheNamedKernel() {
        byte[] source = source("extern \"C\" __global__ void gemm(int n)", "{", "  " + DynamicSharedMemory.annotation("gemm", 98304), "}");
        assertEquals(98304, DynamicSharedMemory.requestedBytes(source, "gemm"));
    }

    @Test
    public void aKernelWithoutAnnotationRequestsNothing() {
        assertEquals(0, DynamicSharedMemory.requestedBytes(source("extern \"C\" __global__ void gemm(int n) {}"), "gemm"));
    }

    @Test
    public void aKernelWhoseNameStartsAnotherKernelsNameReadsOnlyItsOwn() {
        byte[] source = source(DynamicSharedMemory.annotation("gemm_large", 65536), DynamicSharedMemory.annotation("gemm", 50176));
        assertEquals(50176, DynamicSharedMemory.requestedBytes(source, "gemm"));
        assertEquals(65536, DynamicSharedMemory.requestedBytes(source, "gemm_large"));
        assertEquals(0, DynamicSharedMemory.requestedBytes(source, "gem"));
    }

    @Test
    public void offsetsAreRoundedUpToTheAlignment() {
        assertEquals(0, DynamicSharedMemory.align(0));
        assertEquals(DynamicSharedMemory.ALIGNMENT_BYTES, DynamicSharedMemory.align(1));
        assertEquals(32768 + DynamicSharedMemory.ALIGNMENT_BYTES, DynamicSharedMemory.align(32768 + 12));
    }
}
