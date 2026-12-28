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

package uk.ac.manchester.tornado.unittests.common;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;

/**
 * The hand-written kernels the prebuilt-task tests load, kept as resources of this module
 * ({@code src/main/resources/prebuilt}). {@code prebuiltTask} takes a file path, so each kernel is
 * copied once to a temporary file.
 */
public final class PrebuiltKernels {

    private static final Map<String, Path> FILES = new ConcurrentHashMap<>();

    private PrebuiltKernels() {
    }

    /** The source file extension of {@code backend}'s kernels. */
    public static String extension(TornadoVMBackendType backend) {
        return switch (backend) {
            case OPENCL -> ".cl";
            case METAL -> ".metal";
            case CUDA -> ".cu";
            case HIP -> ".hip";
            case NEURON -> throw new TornadoVMNeuronNotSupported("Test not supported for the Neuron backend: it has no prebuilt kernels");
            default -> throw new IllegalArgumentException("no prebuilt kernels for the " + backend + " backend");
        };
    }

    /** A path to kernel {@code name} for {@code backend}, such as {@code add.cu}. */
    public static String path(String name, TornadoVMBackendType backend) {
        return path(name + extension(backend));
    }

    /** A path to the kernel file {@code fileName}, such as {@code atomics.cl}. */
    public static String path(String fileName) {
        return FILES.computeIfAbsent(fileName, PrebuiltKernels::copy).toString();
    }

    private static Path copy(String fileName) {
        try (var in = PrebuiltKernels.class.getResourceAsStream("/prebuilt/" + fileName)) {
            if (in == null) {
                throw new IllegalArgumentException("no prebuilt kernel " + fileName);
            }
            var dot = fileName.lastIndexOf('.');
            var file = Files.createTempFile("tornado-prebuilt-" + fileName.substring(0, dot) + "-", fileName.substring(dot));
            file.toFile().deleteOnExit();
            Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
