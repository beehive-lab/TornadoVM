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
package uk.ac.manchester.tornado.unittests.dnn;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.cudnn.CuDnn;
import uk.ac.manchester.tornado.cudnn.provider.MIOpenLibraryProvider;
import uk.ac.manchester.tornado.unittests.common.TornadoVMHIPNotSupported;

/**
 * cuDNN library tasks on the HIP backend, where they run on MIOpen (and the fused attention on
 * Composable Kernel): the tests in {@link DnnLibraryTestBase}, plus the checks that only apply to the
 * HIP implementation. Skipped ([UNSUPPORTED]) unless the default device is on the HIP backend and
 * MIOpen is loadable. The same tasks on the CUDA backend are tested by {@link TestCuDnn}.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.dnn.TestMIOpen
 * </code>
 */
public class TestMIOpen extends DnnLibraryTestBase {

    @BeforeEach
    public void miOpenMustBeAvailable() {
        TornadoVMBackendType backendType = getTornadoRuntime().getDefaultDevice().getTornadoVMBackend();
        if (backendType != TornadoVMBackendType.HIP) {
            String message = "MIOpen tests run on the HIP backend only (default device is " + backendType + "); TestCuDnn covers CUDA";
            switch (backendType) {
                case OPENCL, METAL, CUDA -> assertNotBackend(backendType, message);
                default -> throw new TornadoVMHIPNotSupported(message);
            }
        }
        if (!MIOpenLibraryProvider.isAvailable()) {
            throw new TornadoVMHIPNotSupported("MIOpen is not available on this host");
        }
    }

    /**
     * An empty sequence on a HIP device is refused with an error. The attention kernel launcher
     * throws a C++ exception for it, which used to cross the C entry point and end the process.
     */
    @Test
    public void testSdpaForwardRejectsEmptySequenceOnHip() {
        final int b = 1;
        final int h = 2;
        final int d = 64;
        HalfFloatArray q = randomHalfArray(h * d);
        HalfFloatArray k = randomHalfArray(h * d);
        HalfFloatArray v = randomHalfArray(h * d);
        HalfFloatArray o = new HalfFloatArray(h * d);

        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, q, k, v) //
                .libraryTask("sdpa", CuDnn::sdpaForward, q, k, v, o, b, h, 0, 1, d, 0.125f, false) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, o);

        assertThrows(RuntimeException.class, () -> {
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                plan.execute();
            }
        });
    }
}
