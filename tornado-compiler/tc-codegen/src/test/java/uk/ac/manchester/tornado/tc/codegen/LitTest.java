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
package uk.ac.manchester.tornado.tc.codegen;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import uk.ac.manchester.tornado.tc.check.ExternalTool;
import uk.ac.manchester.tornado.tc.check.Lit;
import uk.ac.manchester.tornado.tc.codegen.tools.EmitTool;

/**
 * Runs every {@code .tcir} file under {@code src/test/lit}. When {@code nvcc} is available, CUDA tests
 * also compile the emitted CUDA to PTX for sm_89; when {@code utils/clbuild/clbuild} is built, OpenCL
 * tests are built with clBuildProgram on the GPUs; when {@code utils/metalc/metalc} is built (on a Mac),
 * Metal tests are compiled by the Metal framework on the GPU; when {@code utils/hiprtccheck/hiprtccheck}
 * is built, HIP tests are compiled by hipRTC for a 64-wide and a 32-wide AMD GPU. A RUN line naming one of these tools is
 * skipped on a machine without it. {@code utils/mslcheck} is not part of the build: it type-checks Metal
 * tests only when the environment sets {@code TC_MSLCHECK=1}.
 */
public class LitTest {

    private static final Path ROOT = Path.of("src", "test", "lit");
    private static final Lit LIT;

    static {
        var tools = new HashMap<String, Lit.Tool>();
        tools.put("tc-emit", (args, stdin) -> {
            var result = EmitTool.run(args, stdin);
            return new Lit.ToolResult(result.exitCode(), result.stdout(), result.stderr());
        });
        var features = new HashSet<String>();
        // An nvcc that cannot target sm_89 (older than CUDA 11.8) counts as absent, like no nvcc at all.
        ExternalTool.find("nvcc", "/usr/local/cuda/bin").filter(LitTest::supportsSm89).ifPresent(nvcc -> {
            features.add("nvcc");
            tools.put("nvcc-ptx", ExternalTool.of(".cu", List.of(nvcc.toString(), "--ptx", "-arch=sm_89", "-o", "/dev/null", "%in")));
        });
        // utils/clbuild (gcc -O2 -o clbuild clbuild.c -lOpenCL): clBuildProgram on the machine's GPUs.
        var clbuild = Path.of("..", "utils", "clbuild", "clbuild");
        if (java.nio.file.Files.isExecutable(clbuild)) {
            features.add("opencl");
            tools.put("clbuild", ExternalTool.of(".cl", List.of(clbuild.toAbsolutePath().toString(), "%in")));
        }
        // utils/mslcheck: Metal source type-checked by clang against a mock metal_stdlib (no Mac needed).
        // Opt-in (TC_MSLCHECK=1): the mock header needs a clang that supports _Float16 on the host, so a
        // build must not depend on whichever clang++ is on the PATH.
        var mslcheck = Path.of("..", "utils", "mslcheck", "mslcheck");
        if ("1".equals(System.getenv("TC_MSLCHECK")) && java.nio.file.Files.isExecutable(mslcheck)) {
            var clang = ExternalTool.find("clang++", System.getProperty("user.home") + "/.local/share/tc-llvm/bin");
            if (clang.isPresent()) {
                features.add("mslcheck");
                tools.put("mslcheck", ExternalTool.of(".metal", List.of("env", "CLANG=" + clang.get(), mslcheck.toAbsolutePath().toString(), "%in")));
            }
        }
        // utils/metalc (see metalc.m for the build line): newLibraryWithSource on the Mac's GPU, as the driver compiles.
        var metalc = Path.of("..", "utils", "metalc", "metalc");
        if (java.nio.file.Files.isExecutable(metalc)) {
            features.add("metal");
            tools.put("metalc", ExternalTool.of(".metal", List.of(metalc.toAbsolutePath().toString(), "%in")));
        }
        // utils/hiprtccheck (see hiprtccheck.c for the build line): hipRTC, as the HIP backend compiles; no GPU needed.
        var hiprtccheck = Path.of("..", "utils", "hiprtccheck", "hiprtccheck");
        if (java.nio.file.Files.isExecutable(hiprtccheck)) {
            features.add("hip");
            tools.put("hiprtccheck", ExternalTool.of(".hip", List.of(hiprtccheck.toAbsolutePath().toString(), "%in")));
        }
        var absent = new HashSet<>(List.of("nvcc-ptx", "clbuild", "mslcheck", "metalc", "hiprtccheck"));
        absent.removeAll(tools.keySet());
        LIT = new Lit(tools, features, absent);
    }

    /** Whether {@code nvcc} lists compute_89 among its GPU architectures. */
    private static boolean supportsSm89(Path nvcc) {
        try {
            var process = new ProcessBuilder(nvcc.toString(), "--list-gpu-arch").redirectErrorStream(true).start();
            var output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            return process.waitFor() == 0 && output.contains("compute_89");
        } catch (java.io.IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public static List<Object[]> files() {
        return Lit.discover(ROOT, ".tcir");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("files")
    public void run(String name, Path file) {
        var outcome = LIT.run(file);
        assumeFalse(outcome.unsupported(), outcome.log());
        assertTrue(outcome.passed(), name + "\n" + outcome.log());
    }
}
