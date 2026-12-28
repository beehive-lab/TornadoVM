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
package uk.ac.manchester.tornado.drivers.tpu;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;

/**
 * The devices the tests run on: those of the plugin {@code TPU_LIBRARY_PATH} or {@code tornado.tpu.plugin}
 * names, such as {@code libtpu.so} on a machine with a TPU. Else those of the CPU stand-in in
 * {@code src/test/native}, which is built here and needs a C compiler and, in the environment variable
 * {@code JAX_PYTHON}, a Python that has JAX. The tests are skipped without any of them.
 */
final class TestDevices {

    private static boolean prepared;

    private TestDevices() {
    }

    static TornadoDevice get(int index) {
        prepare();
        var runtime = TornadoRuntimeProvider.getTornadoRuntime();
        for (int i = 0; i < runtime.getNumBackends(); i++) {
            if (runtime.getBackendType(i) == TornadoVMBackendType.TPU) {
                var backend = runtime.getBackend(i);
                assumeTrue(index < backend.getNumDevices(), "there is no device " + index);
                return backend.getDevice(index);
            }
        }
        throw new AssertionError("the runtime has no TPU backend");
    }

    private static synchronized void prepare() {
        if (prepared || System.getenv("TPU_LIBRARY_PATH") != null || System.getProperty("tornado.tpu.plugin") != null) {
            return;
        }
        var python = System.getenv("JAX_PYTHON");
        assumeTrue(python != null, "neither TPU_LIBRARY_PATH nor JAX_PYTHON is set");
        try {
            var sources = Path.of("src/test/native").toAbsolutePath();
            var library = Files.createTempDirectory("pjrt_cpu").resolve("libpjrt_cpu.so");
            var compiler = new ProcessBuilder("cc", "-shared", "-fPIC", "-pthread", "-DPYTHON=\"" + python + "\"", "-DWORKER=\"" + sources.resolve("pjrt_cpu_worker.py") + "\"", //
                    "-o", library.toString(), sources.resolve("pjrt_cpu.c").toString()).inheritIO().start();
            if (compiler.waitFor() != 0) {
                throw new AssertionError("cannot build the CPU stand-in");
            }
            System.setProperty("tornado.tpu.plugin", library.toString());
        } catch (IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
        prepared = true;
    }
}
