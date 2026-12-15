/*
 * Copyright (c) 2020, 2022, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.unittests.virtual;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.annotations.Reduce;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.options.DebugFlags;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V --jvm="-Dtornado.device.desc=virtual-device-GPU.json -Dtornado.print.kernel=True -Dtornado.virtual.device=True
 * -Dtornado.print.kernel.dir=virtualKernelOut.out" uk.ac.manchester.tornado.unittests.virtual.TestVirtualDeviceKernel
 * </code>
 */
public class TestVirtualDeviceKernel extends TornadoTestBase {

    private static final String SOURCE_DIR = DebugFlags.PRINT_KERNEL_DIR.find().orElse(null);
    private static final int SIZE = 8192;

    /** The source position TC appends to a kernel line, e.g. {@code  // ReduceFactory.java:182}. */
    private static final Pattern SOURCE_POSITION = Pattern.compile("\\s*// [\\w$]+\\.java:\\d+$");

    private static void maxReduction(float[] input, @Reduce float[] result) {
        for (@Parallel int i = 0; i < input.length; i++) {
            result[0] = Math.max(result[0], input[i]);
        }
    }

    /**
     * The kernel text without the source positions of its lines: they change whenever the Java
     * source of a kernel (or of a helper such as {@code ReduceFactory}) is edited, the code does not.
     */
    private static String withoutSourcePositions(byte[] kernel) {
        return new String(kernel).lines().map(line -> SOURCE_POSITION.matcher(line).replaceFirst("").stripTrailing()).collect(Collectors.joining("\n")).strip();
    }

    @AfterEach
    public void after() {
        // make sure the source file generated is deleted
        if (SOURCE_DIR != null) {
            File fileLog = new File(SOURCE_DIR);
            if (fileLog.exists()) {
                fileLog.delete();
            }
        }
    }

    private void testVirtualDeviceKernel(String expectedCodeFile) throws TornadoExecutionPlanException {
        float[] input = new float[SIZE];
        float[] result = new float[1];
        IntStream.range(0, SIZE).forEach(idx -> input[idx] = idx);

        Arrays.fill(result, Float.MIN_VALUE);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input) //
                .task("t0", TestVirtualDeviceKernel::maxReduction, input, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.execute();
        }

        String tornadoSDK = System.getenv("TORNADOVM_HOME");
        String filePath = tornadoSDK + "/examples/generated/virtualDevice/" + expectedCodeFile;

        File fileLog = new File(SOURCE_DIR);
        File expectedKernelFile = new File(filePath);
        byte[] generatedKernel = null;
        byte[] expectedKernel = null;
        try {
            generatedKernel = Files.readAllBytes(fileLog.toPath());
            expectedKernel = Files.readAllBytes(expectedKernelFile.toPath());
        } catch (IOException e) {
            Assertions.fail();
        }

        Assertions.assertEquals(withoutSourcePositions(expectedKernel), withoutSourcePositions(generatedKernel), "There is a mismatch between pre-compiled and JIT compiled kernels.");
    }

    @Test
    public void testVirtualDeviceKernel() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.METAL);
        assertNotBackend(TornadoVMBackendType.CUDA);
        assertNotBackend(TornadoVMBackendType.HIP);

        boolean coops = TornadoNativeArray.ARRAY_HEADER == 16;
        String kernelFile = coops ? "virtualDeviceKernelGPU.cl" : "virtualDeviceKernelGPU_uncompressed.cl";
        testVirtualDeviceKernel(kernelFile);
    }
}
