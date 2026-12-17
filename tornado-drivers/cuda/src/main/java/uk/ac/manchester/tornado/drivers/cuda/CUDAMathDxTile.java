/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.drivers.cuda;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import uk.ac.manchester.tornado.api.exceptions.TornadoDeviceTileNotSupported;

/**
 * The MathDx Tile package for tile kernels that call cuSolverDx or cuBLASDx routines
 * ({@code TileContext.solver()}, {@code TileContext.blas()}).
 *
 * <p>
 * Such a kernel's source starts with a marker line naming the libraries it calls (emitted by the TC
 * code generator). Compiling it needs the CUDA Tile preview that links SIMT code into a tile kernel
 * ({@code --enable-tile --tile-preview=simt}), the MathDx Tile headers, and each library's
 * {@code .tilelib}, which {@code tileiras} loads with {@code -l}. The package is located from
 * {@code -Dtornado.cuda.mathdx.home} or the {@code MATHDX_TILE} environment variable: the unpacked
 * {@code mathdx-tile} archive, with {@code include/} and {@code lib/}.
 * </p>
 */
public final class CUDAMathDxTile {

    /** Must match the TC code generator's marker ({@code TileSpellings.MATHDX_MARKER}). */
    static final String MARKER = "// tornado-mathdx-tilelibs: ";

    /**
     * The CUDA release each MathDx Tile release is built for (MathDx Tile 0.5.0 requires CUDA 13.5
     * exactly), as major * 1000 + minor.
     */
    private static final Map<String, Integer> REQUIRED_TOOLKIT = Map.of("0.5", 13005);

    private static final Pattern LIBMATHDX = Pattern.compile("libmathdx\\.so\\.(\\d+)\\.(\\d+)\\.(\\d+)");

    private static final String DOWNLOAD = "https://developer.nvidia.com/mathdx-tile-downloads";

    private static Path resolvedHome;

    private CUDAMathDxTile() {
    }

    /**
     * @param source
     *     generated tile source
     * @return the MathDx libraries the kernel calls ({@code cusolverdx}, {@code cublasdx}), empty for
     *     a kernel that calls none
     */
    public static List<String> libraries(byte[] source) {
        var text = new String(source, StandardCharsets.UTF_8);
        int at = text.indexOf(MARKER);
        if (at < 0) {
            return List.of();
        }
        int end = text.indexOf('\n', at);
        var names = text.substring(at + MARKER.length(), end < 0 ? text.length() : end).strip();
        return names.isEmpty() ? List.of() : List.of(names.split("\\s+"));
    }

    /**
     * The nvcc flags that link these libraries into a tile kernel, after checking the package and
     * the toolkit fit together.
     *
     * @param libraries
     *     from {@link #libraries}
     * @param toolkitVersion
     *     the nvcc release as major * 1000 + minor
     * @return the extra nvcc arguments
     */
    public static List<String> flags(List<String> libraries, int toolkitVersion) {
        Path home = home();
        String version = version(home);
        Integer required = REQUIRED_TOOLKIT.get(version.substring(0, version.lastIndexOf('.')));
        if (required != null && required != toolkitVersion) {
            throw new TornadoDeviceTileNotSupported("MathDx Tile " + version + " (" + home + ") requires CUDA " + (required / 1000) + "." + (required % 1000)
                    + " exactly, but the tile compiler is CUDA " + (toolkitVersion / 1000) + "." + (toolkitVersion % 1000)
                    + ". Point -Dtornado.cuda.nvcc at a matching nvcc (pip install --user \"cuda-toolkit[nvcc,nvrtc]==" + (required / 1000) + "." + (required % 1000) + ".*\").");
        }
        var flags = new ArrayList<>(List.of("--enable-tile", "--tile-preview=simt", "-I" + home.resolve("include")));
        for (String library : libraries) {
            Path tilelib = home.resolve("lib").resolve(library + ".tilelib");
            if (!Files.isRegularFile(tilelib)) {
                throw new TornadoDeviceTileNotSupported("The MathDx Tile package at " + home + " has no " + library + ".tilelib (expected " + tilelib + ").");
            }
            flags.add("-Xtileiras=-l=" + tilelib);
        }
        return flags;
    }

    /**
     * Identity of the package, for the module cache key: a different MathDx release links different code.
     *
     * @return the home and version, or "unavailable"
     */
    public static synchronized String identity() {
        try {
            Path home = home();
            return home + "|" + version(home);
        } catch (TornadoDeviceTileNotSupported e) {
            return "unavailable";
        }
    }

    static synchronized Path home() {
        if (resolvedHome != null) {
            return resolvedHome;
        }
        var candidates = new ArrayList<String>();
        String configured = System.getProperty("tornado.cuda.mathdx.home");
        if (configured != null && !configured.isBlank()) {
            candidates.add(configured);
        }
        String environment = System.getenv("MATHDX_TILE");
        if (environment != null && !environment.isBlank()) {
            candidates.add(environment);
        }
        for (String candidate : candidates) {
            Path home = Paths.get(candidate);
            if (Files.isRegularFile(home.resolve("include").resolve("cusolverdx_tile.hpp")) && Files.isDirectory(home.resolve("lib"))) {
                resolvedHome = home;
                return home;
            }
        }
        throw new TornadoDeviceTileNotSupported("This tile kernel calls MathDx Tile routines (TileContext.solver() or blas()), which need the MathDx Tile package. "
                + "Download the mathdx-tile archive from " + DOWNLOAD + ", unpack it, and point -Dtornado.cuda.mathdx.home (or MATHDX_TILE) at it. Searched: "
                + candidates);
    }

    /** The package release, from its {@code libmathdx.so.X.Y.Z}; "0.0.0" when it cannot be read. */
    private static String version(Path home) {
        try (Stream<Path> files = Files.list(home.resolve("lib"))) {
            return files.map(p -> LIBMATHDX.matcher(p.getFileName().toString())).filter(java.util.regex.Matcher::matches)
                    .map(m -> m.group(1) + "." + m.group(2) + "." + m.group(3)).findFirst().orElse("0.0.0");
        } catch (java.io.IOException e) {
            return "0.0.0";
        }
    }
}
