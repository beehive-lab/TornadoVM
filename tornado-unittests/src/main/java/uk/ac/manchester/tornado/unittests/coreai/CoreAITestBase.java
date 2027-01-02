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
package uk.ac.manchester.tornado.unittests.coreai;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.coreai.ComputeUnit;
import uk.ac.manchester.tornado.coreai.CoreAI;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;
import uk.ac.manchester.tornado.unittests.common.TornadoVMMetalNotSupported;

/**
 * Common set-up for the Core AI library-task tests: the Metal/Core AI guard and the test models, which
 * {@code tornado-native-libs/tornado-coreai/scripts/make_test_models.py} writes.
 */
public abstract class CoreAITestBase extends TornadoTestBase {

    private static final Map<String, Path> MODELS = new HashMap<>();

    /**
     * Core AI tasks need the Metal backend and Core AI. Unavailable configurations throw the typed
     * *NotSupported exceptions that TornadoTestRunner reports as [UNSUPPORTED].
     */
    @BeforeEach
    public void coreAIMustBeAvailable() {
        TornadoVMBackendType backend = getTornadoRuntime().getDefaultDevice().getTornadoVMBackend();
        if (backend != TornadoVMBackendType.METAL) {
            assertNotBackend(backend, "Core AI library tasks require the Metal backend (default device is " + backend + ")");
        }
        if (!CoreAI.isAvailable()) {
            throw new TornadoVMMetalNotSupported("Core AI (macOS 27 or newer, and a build with its SDK) is not available");
        }
    }

    /** The compute units to test on this host. */
    protected static ComputeUnit[] units() {
        return java.util.Arrays.stream(ComputeUnit.values()).filter(unit -> unit == ComputeUnit.DEFAULT || CoreAI.availableComputeUnits().contains(unit)).toArray(ComputeUnit[]::new);
    }

    /** A model of the test resources, unpacked into a temporary directory once. */
    private static synchronized String unpack(String name) {
        Path path = MODELS.get(name);
        if (path == null) {
            try {
                path = Files.createTempDirectory("tornado-coreai").resolve(name);
                Files.createDirectories(path);
                for (String file : new String[] { "main.hash", "main.mlirb", "metadata.json" }) {
                    try (InputStream in = CoreAITestBase.class.getResourceAsStream(name + "/" + file)) {
                        if (in == null) {
                            throw new IOException("missing test resource " + name + "/" + file);
                        }
                        Files.copy(in, path.resolve(file), StandardCopyOption.REPLACE_EXISTING);
                    }
                }
                MODELS.put(name, path);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return path.toString();
    }

    /** float32 [16]: {@code sum = 2x + y}, {@code diff = x - y}. */
    protected static String linearModel() {
        return unpack("Linear.aimodel");
    }

    /** float16 [64, 256]: {@code y = relu(x @ W1^T) @ W2^T}. */
    protected static String mlpModel() {
        return unpack("Mlp.aimodel");
    }

    /** float16: writes {@code x} [1, 1, 1, 16] into row {@code position} of the state {@code cache} [1, 1, 8, 16]; {@code y} is the sum of the rows. */
    protected static String cacheModel() {
        return unpack("Cache.aimodel");
    }

    /** int32 [16] {@code sum = a + b}, int8 [16] {@code negated = -c}. */
    protected static String integersModel() {
        return unpack("Integers.aimodel");
    }

    /** A one-dimensional grid for each of the tasks, over {@code size} work items. */
    protected static GridScheduler grid(int size, String... tasks) {
        GridScheduler scheduler = new GridScheduler();
        for (String task : tasks) {
            WorkerGrid1D worker = new WorkerGrid1D(size);
            worker.setLocalWork(16, 1, 1);
            scheduler.addWorkerGrid(task, worker);
        }
        return scheduler;
    }

    /** Within float16 rounding of the expected value: Core AI may compute in half precision. */
    protected static void assertClose(String what, int index, double expected, double actual) {
        assertEquals(expected, actual, 4e-3 + 4e-3 * Math.abs(expected), what + " element " + index);
    }

    /** The message of the exception at the root of {@code e}. */
    protected static String rootMessage(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return String.valueOf(cause.getMessage());
    }
}
