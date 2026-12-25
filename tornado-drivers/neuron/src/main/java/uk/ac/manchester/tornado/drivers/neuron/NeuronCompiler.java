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
package uk.ac.manchester.tornado.drivers.neuron;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import uk.ac.manchester.tornado.api.options.NeuronFlags;
import uk.ac.manchester.tornado.runtime.common.Tornado;
import uk.ac.manchester.tornado.runtime.common.TornadoLogger;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloKernel;

/** Compiles HLO modules to Neuron executables (NEFF) with {@code neuronx-cc}, and caches them in memory and on disk. */
final class NeuronCompiler {

    private static final int LOG_CHARACTERS = 4000;

    private static final Map<String, byte[]> EXECUTABLES = new ConcurrentHashMap<>();

    /** The compiler's version, part of the key of the cache on disk. */
    private static String version;

    private NeuronCompiler() {
    }

    /** The executable for {@code kernel}, compiled with {@code userFlags} (separated by spaces) besides the driver's own. */
    static byte[] compile(HloKernel kernel, String userFlags) {
        var options = options(kernel, split(userFlags));
        var key = key(kernel.proto(), options);
        var known = EXECUTABLES.get(key);
        if (known != null) {
            return known;
        }
        byte[] executable;
        try {
            var file = NeuronFlags.CODE_CACHE.get() ? cacheDirectory().resolve(key(kernel.proto(), with(options, version())) + ".neff") : null;
            if (file != null && Files.isRegularFile(file)) {
                executable = Files.readAllBytes(file);
            } else {
                executable = run(kernel, options);
                if (file != null) {
                    store(file, executable);
                }
            }
        } catch (IOException e) {
            throw new NeuronException("[ERROR] Cannot compile " + kernel.name() + " for Neuron: " + e);
        }
        EXECUTABLES.put(key, executable);
        return executable;
    }

    /**
     * Besides the target: one core per program, and no silent loss of precision. By default the compiler
     * computes 64-bit integers in 32 bits, and integer dot products and scatters in f32.
     */
    private static List<String> options(HloKernel kernel, List<String> user) {
        var options = new ArrayList<>(List.of("--framework", "XLA", "--target", NeuronFlags.TARGET.get()));
        add(options, user, "--lnc", "1");
        add(options, user, "--implicit-integer-downcast", "none");
        if (kernel.text().contains("s64[")) {
            if (NeuronFlags.TARGET.get().startsWith("trn1")) {
                throw new NeuronException("[ERROR] " + kernel.name() + " computes 64-bit integers, which need Trainium2 or later");
            }
            add(options, user, "--native-int64", "enabled");
        }
        options.addAll(user);
        return options;
    }

    private static void add(List<String> options, List<String> user, String name, String value) {
        if (user.stream().noneMatch(option -> option.equals(name) || option.startsWith(name + "="))) {
            options.add(name);
            options.add(value);
        }
    }

    private static List<String> with(List<String> options, String last) {
        var all = new ArrayList<>(options);
        all.add(last);
        return all;
    }

    private static List<String> split(String flags) {
        return flags == null || flags.isBlank() ? List.of() : List.of(flags.trim().split("\\s+"));
    }

    private static String key(byte[] proto, List<String> options) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(String.join("\n", options).getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            return HexFormat.of().formatHex(digest.digest(proto));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Path cacheDirectory() {
        return Path.of(Tornado.getTornadoHome() + "/" + NeuronFlags.CODE_CACHE_DIR.get());
    }

    /** Writes through a temporary file, so that another process never reads half an executable. */
    private static void store(Path file, byte[] executable) {
        try {
            Files.createDirectories(file.getParent());
            var temporary = Files.createTempFile(file.getParent(), "neff", ".tmp");
            Files.write(temporary, executable);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            new TornadoLogger(NeuronCompiler.class).warn("Cannot cache a Neuron executable in %s: %s", file, e);
        }
    }

    private static synchronized String version() throws IOException {
        if (version == null) {
            var directory = Files.createTempDirectory("tornado-neuron");
            try {
                version = execute(List.of("--version"), directory, "report its version").strip();
            } finally {
                delete(directory);
            }
        }
        return version;
    }

    private static byte[] run(HloKernel kernel, List<String> options) throws IOException {
        // The compiler writes logs and intermediate files to its working directory.
        var directory = Files.createTempDirectory("tornado-neuron");
        try {
            var hlo = Files.write(directory.resolve("kernel.hlo"), kernel.proto());
            var neff = directory.resolve("kernel.neff");
            var arguments = new ArrayList<>(List.of("compile", hlo.toString()));
            arguments.addAll(options);
            arguments.addAll(List.of("--output", neff.toString()));
            var log = execute(arguments, directory, "compile " + kernel.name());
            if (!Files.isRegularFile(neff)) {
                throw new NeuronException("[ERROR] The Neuron compiler produced no executable for " + kernel.name() + ":\n" + tail(log));
            }
            return Files.readAllBytes(neff);
        } finally {
            delete(directory);
        }
    }

    private static String execute(List<String> arguments, Path directory, String purpose) throws IOException {
        var command = new ArrayList<>(split(NeuronFlags.COMPILER.get()));
        command.addAll(arguments);
        Process process;
        try {
            process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
        } catch (IOException e) {
            throw new NeuronException("[ERROR] Cannot run the Neuron compiler to " + purpose + " (" + e.getMessage() + "). Install neuronx-cc, or set tornado.neuron.compiler.");
        }
        process.getOutputStream().close();
        var log = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        try {
            int status = process.waitFor();
            if (status != 0) {
                throw new NeuronException("[ERROR] The Neuron compiler could not " + purpose + " (exit status " + status + "):\n" + tail(log));
            }
        } catch (InterruptedException e) {
            process.destroy();
            Thread.currentThread().interrupt();
            throw new NeuronException("[ERROR] Interrupted while the Neuron compiler was to " + purpose);
        }
        return log;
    }

    private static String tail(String log) {
        return log.length() <= LOG_CHARACTERS ? log : "..." + log.substring(log.length() - LOG_CHARACTERS);
    }

    private static void delete(Path directory) throws IOException {
        try (var files = Files.walk(directory)) {
            for (var file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(file);
            }
        }
    }
}
