/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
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
package uk.ac.manchester.tornado.drivers.cuda.ffm;

import uk.ac.manchester.tornado.runtime.ffm.DowncallHandles;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;
import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_INT;
import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_LONG;
import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_POINTER;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.findSymbol;

import java.io.File;
import java.io.IOException;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Panama bindings for NVRTC, the runtime CUDA C compiler the backend uses to turn generated kernel
 * sources into a loadable module image.
 *
 * <p>
 * Unlike libcuda, NVRTC ships with the CUDA toolkit rather than the driver, so it is not guaranteed
 * to be on the loader path. The lookup therefore tries the sonames first and then the {@code lib64}
 * directory of every toolkit root the environment names, which is the same search the backend's
 * header probing already performs.
 */
public final class NVRTCAPI {

    /** nvrtcResult success code. */
    public static final int NVRTC_SUCCESS = 0;

    private static final String LIBNVRTC_SO_PREFIX = "libnvrtc.so.";

    /**
     * Directories under a toolkit root that may hold NVRTC. {@code bin/x64} is where CUDA 13.x
     * moved the Windows runtime DLLs (older toolkits kept them directly in {@code bin}), and the
     * multiarch directories are where Debian and Ubuntu package the distribution's own CUDA
     * runtime - a toolkit root ({@code /usr}) whose libraries live in none of the others, so
     * without them the packaged NVRTC was reachable only by soname and never version-ranked
     * against the toolkits installed under {@code /usr/local}.
     */
    private static final String[] LIB_DIRS = { "lib64", "lib", "lib/x64", "bin", "bin/x64", "lib/x86_64-linux-gnu", "lib/aarch64-linux-gnu" };

    /**
     * The candidate {@link #loadNvrtc()} actually loaded. Assigned before {@link #LIBNVRTC} is,
     * since it is set from that field's own initializer. A host can hold several toolkits and the
     * one in use decides which architectures can be targeted, so measurements have to be able to
     * state which NVRTC produced them rather than inferring it from what is installed.
     */
    private static String loadedLibrary;

    private static final SymbolLookup LIBNVRTC = loadNvrtc();

    private static final MemorySegment NVRTC_VERSION;
    private static final MemorySegment NVRTC_GET_ERROR_STRING;
    private static final MemorySegment NVRTC_CREATE_PROGRAM;
    private static final MemorySegment NVRTC_DESTROY_PROGRAM;
    private static final MemorySegment NVRTC_COMPILE_PROGRAM;
    private static final MemorySegment NVRTC_GET_PROGRAM_LOG_SIZE;
    private static final MemorySegment NVRTC_GET_PROGRAM_LOG;
    private static final MemorySegment NVRTC_GET_PTX_SIZE;
    private static final MemorySegment NVRTC_GET_PTX;
    private static final MemorySegment NVRTC_GET_CUBIN_SIZE;
    private static final MemorySegment NVRTC_GET_CUBIN;
    private static final MemorySegment NVRTC_GET_NUM_SUPPORTED_ARCHS;
    private static final MemorySegment NVRTC_GET_SUPPORTED_ARCHS;

    static {
        if (LIBNVRTC == null) {
            NVRTC_VERSION = null;
            NVRTC_GET_ERROR_STRING = null;
            NVRTC_CREATE_PROGRAM = null;
            NVRTC_DESTROY_PROGRAM = null;
            NVRTC_COMPILE_PROGRAM = null;
            NVRTC_GET_PROGRAM_LOG_SIZE = null;
            NVRTC_GET_PROGRAM_LOG = null;
            NVRTC_GET_PTX_SIZE = null;
            NVRTC_GET_PTX = null;
            NVRTC_GET_CUBIN_SIZE = null;
            NVRTC_GET_CUBIN = null;
            NVRTC_GET_NUM_SUPPORTED_ARCHS = null;
            NVRTC_GET_SUPPORTED_ARCHS = null;
        } else {
            NVRTC_VERSION = findSymbol(LIBNVRTC, "nvrtcVersion");
            NVRTC_GET_ERROR_STRING = findSymbol(LIBNVRTC, "nvrtcGetErrorString");
            NVRTC_CREATE_PROGRAM = findSymbol(LIBNVRTC, "nvrtcCreateProgram");
            NVRTC_DESTROY_PROGRAM = findSymbol(LIBNVRTC, "nvrtcDestroyProgram");
            NVRTC_COMPILE_PROGRAM = findSymbol(LIBNVRTC, "nvrtcCompileProgram");
            NVRTC_GET_PROGRAM_LOG_SIZE = findSymbol(LIBNVRTC, "nvrtcGetProgramLogSize");
            NVRTC_GET_PROGRAM_LOG = findSymbol(LIBNVRTC, "nvrtcGetProgramLog");
            NVRTC_GET_PTX_SIZE = findSymbol(LIBNVRTC, "nvrtcGetPTXSize");
            NVRTC_GET_PTX = findSymbol(LIBNVRTC, "nvrtcGetPTX");
            NVRTC_GET_CUBIN_SIZE = findSymbol(LIBNVRTC, "nvrtcGetCUBINSize");
            NVRTC_GET_CUBIN = findSymbol(LIBNVRTC, "nvrtcGetCUBIN");
            NVRTC_GET_NUM_SUPPORTED_ARCHS = findSymbol(LIBNVRTC, "nvrtcGetNumSupportedArchs");
            NVRTC_GET_SUPPORTED_ARCHS = findSymbol(LIBNVRTC, "nvrtcGetSupportedArchs");
        }
    }

    private NVRTCAPI() {
    }

    /**
     * The handles of the functions above, which take the address as their first argument. Initialised
     * when a native image is built, so nothing here may depend on the machine it runs on; see
     * {@link DowncallHandles}.
     */
    private static final class Handles {
        static final MethodHandle NVRTC_VERSION = DowncallHandles.ofInt(C_POINTER, C_POINTER);
        static final MethodHandle NVRTC_GET_ERROR_STRING = DowncallHandles.of(FunctionDescriptor.of(C_POINTER, C_INT));
        static final MethodHandle NVRTC_CREATE_PROGRAM = DowncallHandles.ofInt(C_POINTER, C_POINTER, C_POINTER, C_INT, C_POINTER, C_POINTER);
        static final MethodHandle NVRTC_DESTROY_PROGRAM = DowncallHandles.ofInt(C_POINTER);
        static final MethodHandle NVRTC_COMPILE_PROGRAM = DowncallHandles.ofInt(C_LONG, C_INT, C_POINTER);
        static final MethodHandle NVRTC_GET_PROGRAM_LOG_SIZE = DowncallHandles.ofInt(C_LONG, C_POINTER);
        static final MethodHandle NVRTC_GET_PROGRAM_LOG = DowncallHandles.ofInt(C_LONG, C_POINTER);
        static final MethodHandle NVRTC_GET_PTX_SIZE = DowncallHandles.ofInt(C_LONG, C_POINTER);
        static final MethodHandle NVRTC_GET_PTX = DowncallHandles.ofInt(C_LONG, C_POINTER);
        static final MethodHandle NVRTC_GET_CUBIN_SIZE = DowncallHandles.ofInt(C_LONG, C_POINTER);
        static final MethodHandle NVRTC_GET_CUBIN = DowncallHandles.ofInt(C_LONG, C_POINTER);
        static final MethodHandle NVRTC_GET_NUM_SUPPORTED_ARCHS = DowncallHandles.ofInt(C_POINTER);
        static final MethodHandle NVRTC_GET_SUPPORTED_ARCHS = DowncallHandles.ofInt(C_POINTER);

        private Handles() {
        }
    }

    private static SymbolLookup loadNvrtc() {
        List<String> candidates = new ArrayList<>();

        // Toolkit roots BEFORE the bare soname. The unversioned libnvrtc.so on the loader path
        // belongs to whichever toolkit the distribution packaged, and that is routinely OLDER than
        // one installed later under /usr/local: on a Blackwell host carrying Ubuntu's CUDA 12.0
        // nvidia-cuda-toolkit alongside a hand-installed CUDA 13.0, taking the soname first pins
        // the backend to the 12.0 NVRTC, which cannot emit sm_120 at all and so forces the
        // compute_90 PTX fallback - with the newer toolkit sitting unused on disk and nothing in
        // the log naming the older one as the reason. Ranking the toolkits actually present by
        // version and trying them first makes the newest installed NVRTC win, which is the
        // assumption the arch selection in CUDACompiler is written against.
        candidates.addAll(toolkitNvrtcFiles());

        // Versioned sonames next, newest major first, so a toolkit that IS on the loader path but
        // installed somewhere this scan does not know about is still found.
        for (int major = 13; major >= 10; major--) {
            candidates.add("libnvrtc.so." + major);
        }
        // Windows bakes the CUDA version into the DLL name and NVIDIA bumps it on every release
        // whose ABI changed: nvrtc64_120_0.dll served every CUDA 12.x release, CUDA 13.0
        // introduced nvrtc64_130_0.dll. A single hardcoded name goes stale the day a newer
        // toolkit ships, so every version this backend has ever been run against is tried here,
        // newest first.
        for (int major = 13; major >= 10; major--) {
            for (int minor = 9; minor >= 0; minor--) {
                candidates.add("nvrtc64_" + major + minor + "_0.dll");
            }
        }
        // Unversioned names last. They name no version, so they are the weakest evidence of which
        // toolkit is being loaded, and serve only as the fallback for an install neither the
        // environment nor the root scan located.
        candidates.add("libnvrtc.so");
        candidates.add("libnvrtc.dylib");

        // Tried one at a time rather than in a single call so the winning candidate can be
        // recorded; see loadedLibrary().
        for (var candidate : candidates) {
            var lookup = FFMSupport.loadLibrary(candidate);
            if (lookup != null) {
                loadedLibrary = candidate;
                return lookup;
            }
        }
        return null;
    }

    /**
     * The NVRTC that was loaded - an absolute path when it was found under a toolkit root, or the
     * soname the loader resolved otherwise - or {@code null} when none could be loaded.
     */
    public static String loadedLibrary() {
        return loadedLibrary;
    }


    /**
     * Every NVRTC found under the toolkit roots, newest first. Roots the environment names keep
     * their stated priority ahead of the discovered ones - naming a toolkit is a deliberate act, so
     * it outranks a merely newer one found on disk. Within each group the files are ordered by the
     * CUDA version their soname carries, so an older toolkit cannot shadow a newer one just by
     * sorting earlier in a directory listing.
     */
    private static List<String> toolkitNvrtcFiles() {
        var named = environmentRoots();
        List<File> fromNamedRoots = new ArrayList<>();
        List<File> fromDiscoveredRoots = new ArrayList<>();
        for (var root : toolkitRoots()) {
            List<File> bucket = named.contains(root) ? fromNamedRoots : fromDiscoveredRoots;
            for (var libDir : LIB_DIRS) {
                var files = new File(root, libDir).listFiles();
                if (files == null) {
                    continue;
                }
                for (var file : files) {
                    if (isNvrtcLibrary(file.getName())) {
                        bucket.add(file);
                    }
                }
            }
        }
        List<String> ordered = new ArrayList<>();
        for (var bucket : List.of(fromNamedRoots, fromDiscoveredRoots)) {
            bucket.sort(Comparator.comparingInt(NVRTCAPI::nvrtcFileVersionKey).reversed());
            for (var file : bucket) {
                var path = file.getAbsolutePath();
                if (!ordered.contains(path)) {
                    ordered.add(path);
                }
            }
        }
        return ordered;
    }

    private static boolean isNvrtcLibrary(String name) {
        return name.equals("libnvrtc.so") || name.startsWith("libnvrtc.so.") || name.equals("libnvrtc.dylib") || (name.startsWith("nvrtc64_") && name.endsWith(".dll"));
    }

    /**
     * CUDA version of an NVRTC file as {@code major * 1000 + minor}. The soname normally carries it
     * (libnvrtc.so.13.0.88, nvrtc64_130_0.dll); an unversioned libnvrtc.so is usually a symlink, so
     * it is resolved before falling back to the version named by the toolkit directory holding it.
     * Anything that identifies no version sorts last rather than first, so an unrecognised file
     * cannot masquerade as the newest toolkit.
     */
    private static int nvrtcFileVersionKey(File file) {
        int key = sonameVersionKey(file.getName());
        if (key < 0) {
            try {
                key = sonameVersionKey(file.getCanonicalFile().getName());
            } catch (IOException e) {
                // Unreadable link: fall through to the directory-derived version below.
            }
        }
        if (key < 0) {
            for (var directory = file.getParentFile(); directory != null; directory = directory.getParentFile()) {
                int fromDirectory = cudaVersionKey(directory);
                if (fromDirectory >= 0) {
                    return fromDirectory;
                }
            }
        }
        return key;
    }

    /** Version encoded in an NVRTC library filename, or {@code -1} when it carries none. */
    private static int sonameVersionKey(String name) {
        if (name.startsWith(LIBNVRTC_SO_PREFIX)) {
            var parts = name.substring(LIBNVRTC_SO_PREFIX.length()).split("\\.");
            try {
                int major = Integer.parseInt(parts[0]);
                int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
                return major * 1000 + minor;
            } catch (NumberFormatException e) {
                return -1;
            }
        }
        if (name.startsWith("nvrtc64_") && name.endsWith(".dll")) {
            int end = name.indexOf('_', "nvrtc64_".length());
            if (end < 0) {
                return -1;
            }
            try {
                // nvrtc64_130_0.dll: the "130" field packs major 13 and minor 0 together.
                int packed = Integer.parseInt(name.substring("nvrtc64_".length(), end));
                return (packed / 10) * 1000 + packed % 10;
            } catch (NumberFormatException e) {
                return -1;
            }
        }
        return -1;
    }

    /**
     * CUDA toolkit roots to probe, in priority order. Shared with the header search so that the
     * NVRTC that gets loaded and the headers that get offered to it come from the same toolkit.
     */
    public static List<String> toolkitRoots() {
        List<String> roots = new ArrayList<>(environmentRoots());
        for (var root : localCudaRoots()) {
            if (!roots.contains(root)) {
                roots.add(root);
            }
        }
        if (!roots.contains("/usr")) {
            roots.add("/usr");
        }
        // Windows has no equivalent of /usr/local/cuda: the installer's default location instead
        // carries the version in the path itself (v13.2, v12.8, ...), and only sets the plain
        // CUDA_PATH to whichever toolkit was installed last - a machine with several toolkits, or
        // one where CUDA_PATH was never exported to this process, would otherwise find none of
        // them. Every version under the standard install root is offered here, newest first, so
        // NVRTC is still found without requiring any environment variable to be set.
        var programFiles = System.getenv("ProgramFiles");
        var cudaRoot = new File(programFiles != null ? programFiles : "C:\\Program Files", "NVIDIA GPU Computing Toolkit" + File.separator + "CUDA");
        var versions = cudaRoot.listFiles(File::isDirectory);
        if (versions != null) {
            // Lexicographic order on the directory name would rank "v9.0" above "v13.2" (a
            // character comparison sees '9' > '1'), so a stray old toolkit could shadow a newer
            // one; compare the parsed major/minor numerically instead.
            Arrays.sort(versions, Comparator.comparingInt(NVRTCAPI::cudaVersionKey).reversed());
            for (var version : versions) {
                var path = version.getAbsolutePath();
                if (!roots.contains(path)) {
                    roots.add(path);
                }
            }
        }
        return roots;
    }

    /** Toolkit roots the environment names, in the order the variables are consulted. */
    private static List<String> environmentRoots() {
        List<String> roots = new ArrayList<>();
        for (var var : new String[] { "CUDA_PATH", "CUDA_HOME", "CUDA_ROOT" }) {
            var value = System.getenv(var);
            if (value != null && !value.isEmpty() && !roots.contains(value)) {
                roots.add(value);
            }
        }
        return roots;
    }

    /**
     * CUDA toolkits installed under {@code /usr/local}, newest first. Linux installs one versioned
     * directory per toolkit (cuda-13.0, cuda-12.8) plus an optional {@code cuda} symlink naming a
     * default, so a host readily holds several at once. Only the symlink used to be consulted,
     * which left a toolkit installed beside it undiscoverable - the usual shape of adding CUDA 13
     * to a machine whose distribution already packaged an older one. The versioned directories are
     * enumerated and ranked here for the same reason the Windows branch ranks its own: the newest
     * toolkit present should win, not whichever one a symlink or a directory listing happens to
     * name first.
     */
    private static List<String> localCudaRoots() {
        var entries = new File("/usr/local").listFiles(f -> f.isDirectory() && (f.getName().equals("cuda") || f.getName().startsWith("cuda-")));
        if (entries == null) {
            // No /usr/local/cuda* at all; still offer the conventional path in case it appears as
            // something this filter cannot see (a symlink to an unreadable directory, say).
            return List.of("/usr/local/cuda");
        }
        Arrays.sort(entries, Comparator.comparingInt(NVRTCAPI::localCudaVersionKey).reversed());
        List<String> roots = new ArrayList<>();
        for (var entry : entries) {
            roots.add(entry.getAbsolutePath());
        }
        return roots;
    }

    /**
     * Version of a {@code /usr/local} CUDA directory, resolving the unversioned {@code cuda}
     * symlink to the versioned directory it points at so it ranks alongside its siblings instead
     * of sorting last.
     */
    private static int localCudaVersionKey(File directory) {
        int key = cudaVersionKey(directory);
        if (key < 0) {
            try {
                key = cudaVersionKey(directory.getCanonicalFile());
            } catch (IOException e) {
                // Unreadable link: leave it unversioned so it sorts last.
            }
        }
        return key;
    }

    /**
     * Numeric sort key for a toolkit directory named {@code vMAJOR.MINOR} (as the Windows
     * installer names them) or {@code cuda-MAJOR.MINOR} (as Linux installs them), highest first.
     * Anything that does not parse sorts last rather than first, so an unrecognised entry cannot
     * masquerade as the newest toolkit.
     */
    private static int cudaVersionKey(File versionDir) {
        var name = versionDir.getName();
        if (name.startsWith("cuda-")) {
            name = name.substring("cuda-".length());
        } else if (!name.isEmpty() && (name.charAt(0) == 'v' || name.charAt(0) == 'V')) {
            name = name.substring(1);
        }
        var parts = name.split("\\.", 2);
        try {
            int major = Integer.parseInt(parts[0]);
            int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            return major * 1000 + minor;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Whether an NVRTC could be loaded; false when no CUDA toolkit is reachable. */
    public static boolean isAvailable() {
        return LIBNVRTC != null && NVRTC_CREATE_PROGRAM != null;
    }

    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException e) {
            throw e;
        }
        if (t instanceof Error e) {
            throw e;
        }
        throw new IllegalStateException(t);
    }

    public static int nvrtcVersion(MemorySegment major, MemorySegment minor) {
        try {
            return (int) Handles.NVRTC_VERSION.invokeExact(NVRTC_VERSION, major, minor);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static String nvrtcGetErrorString(int result) {
        try {
            var text = (MemorySegment) Handles.NVRTC_GET_ERROR_STRING.invokeExact(NVRTC_GET_ERROR_STRING, result);
            var value = FFMSupport.readCString(text);
            return value == null ? Integer.toString(result) : value;
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int nvrtcCreateProgram(MemorySegment program, MemorySegment source, MemorySegment name, int numHeaders, MemorySegment headers, MemorySegment includeNames) {
        try {
            return (int) Handles.NVRTC_CREATE_PROGRAM.invokeExact(NVRTC_CREATE_PROGRAM, program, source, name, numHeaders, headers, includeNames);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int nvrtcDestroyProgram(MemorySegment program) {
        try {
            return (int) Handles.NVRTC_DESTROY_PROGRAM.invokeExact(NVRTC_DESTROY_PROGRAM, program);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int nvrtcCompileProgram(long program, int numOptions, MemorySegment options) {
        try {
            return (int) Handles.NVRTC_COMPILE_PROGRAM.invokeExact(NVRTC_COMPILE_PROGRAM, program, numOptions, options);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int nvrtcGetProgramLogSize(long program, MemorySegment logSize) {
        try {
            return (int) Handles.NVRTC_GET_PROGRAM_LOG_SIZE.invokeExact(NVRTC_GET_PROGRAM_LOG_SIZE, program, logSize);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int nvrtcGetProgramLog(long program, MemorySegment log) {
        try {
            return (int) Handles.NVRTC_GET_PROGRAM_LOG.invokeExact(NVRTC_GET_PROGRAM_LOG, program, log);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int nvrtcGetPTXSize(long program, MemorySegment size) {
        try {
            return (int) Handles.NVRTC_GET_PTX_SIZE.invokeExact(NVRTC_GET_PTX_SIZE, program, size);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int nvrtcGetPTX(long program, MemorySegment ptx) {
        try {
            return (int) Handles.NVRTC_GET_PTX.invokeExact(NVRTC_GET_PTX, program, ptx);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int nvrtcGetCUBINSize(long program, MemorySegment size) {
        try {
            return (int) Handles.NVRTC_GET_CUBIN_SIZE.invokeExact(NVRTC_GET_CUBIN_SIZE, program, size);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int nvrtcGetCUBIN(long program, MemorySegment cubin) {
        try {
            return (int) Handles.NVRTC_GET_CUBIN.invokeExact(NVRTC_GET_CUBIN, program, cubin);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Not present before CUDA 11.2; callers fall back to the GPU's own arch when it is missing. */
    public static boolean hasSupportedArchsQuery() {
        return NVRTC_GET_NUM_SUPPORTED_ARCHS != null && NVRTC_GET_SUPPORTED_ARCHS != null;
    }

    public static int nvrtcGetNumSupportedArchs(MemorySegment numArchs) {
        try {
            return (int) Handles.NVRTC_GET_NUM_SUPPORTED_ARCHS.invokeExact(NVRTC_GET_NUM_SUPPORTED_ARCHS, numArchs);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static int nvrtcGetSupportedArchs(MemorySegment supportedArchs) {
        try {
            return (int) Handles.NVRTC_GET_SUPPORTED_ARCHS.invokeExact(NVRTC_GET_SUPPORTED_ARCHS, supportedArchs);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }
}
