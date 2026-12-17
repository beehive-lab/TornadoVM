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
package uk.ac.manchester.tornado.portable;

import uk.ac.manchester.tornado.api.options.LibraryFlags;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.drivers.common.tc.TcTargetDevice;
import uk.ac.manchester.tornado.runtime.library.LibraryRegistry;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;

/**
 * What a device can do, asked of the device and of the library providers, never inferred from
 * its vendor. Frameworks use this in place of {@code getTornadoVMBackend() == CUDA}: a check for
 * the backend is wrong on AMD GPUs, where the same library tasks run through HIP providers, and
 * wrong again on an NVIDIA machine without RAPIDS installed.
 *
 * <pre>{@code
 * TornadoDevice d = plan.getDevice(0, 0);
 * if (Capabilities.cudf(d) == Tier.NATIVE) { graph.libraryTask("sort", Cudf::sortKeys, size, keys, out); }
 * else { PortableCudf.sortKeys(new PortableGraph(graph, grid, "sort"), meta, capacity, keys, out); }
 * }</pre>
 */
public final class Capabilities {

    /** Which implementation of a library operation a device gets. */
    public enum Tier {
        /** The native library through a TornadoVM provider: RAPIDS on CUDA, ROCm-DS on HIP. */
        NATIVE,
        /** {@link PortableCudf} / {@link PortableCuVS}: KernelContext kernels, any device. */
        PORTABLE,
        /** Tier C: on the host, then uploaded (the Parquet reads and writes, tornado-portable-parquet). */
        HOST,
        /** Nothing serves it on this device. */
        NONE
    }

    /** Library name of the cuDF tasks ({@code Cudf.LIBRARY_NAME}), repeated so this class does not need the module. */
    public static final String CUDF = "rapids/cudf";
    /** Library name of the cuVS tasks ({@code CuVS.LIBRARY_NAME}). */
    public static final String CUVS = "nvidia/cuvs";
    /** Library name of the cuBLAS tasks ({@code CuBlas.LIBRARY_NAME}). */
    public static final String CUBLAS = "nvidia/cublas";

    private Capabilities() {
    }

    /**
     * Whether some provider of {@code libraryName} runs on {@code device}. A provider can still
     * report a single function unsupported at run time (hipDF and Parquet ZSTD, for one).
     */
    public static boolean hasNativeLibrary(String libraryName, TornadoDevice device) {
        try {
            return LibraryRegistry.isSupported(libraryName, device);
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /**
     * cuDF tier. Asks the native provider itself rather than the registry: tier C registers under
     * the same library name for the Parquet functions, and is not the native library.
     * {@code -Dtornado.lib.tier=portable} forces {@link Tier#PORTABLE}.
     */
    public static Tier cudf(TornadoDevice device) {
        return !forcedPortable() && nativeCudf(device) ? Tier.NATIVE : Tier.PORTABLE;
    }

    /**
     * Where a cuDF Parquet read or write runs on {@code device}: the native shim, tier C on the host
     * (tornado-portable-parquet, on CUDA and HIP devices), or nowhere.
     */
    public static Tier parquet(TornadoDevice device) {
        if (!forcedPortable() && nativeCudf(device)) {
            return Tier.NATIVE;
        }
        boolean hostTier;
        try {
            Class.forName("uk.ac.manchester.tornado.portable.parquet.HostParquetProvider");
            // per function: tier B serves rapids/cudf on the same devices, but no Parquet function
            hostTier = LibraryRegistry.isSupported(CUDF, "readParquetColumns", device);
        } catch (ClassNotFoundException | LinkageError e) {
            hostTier = false;
        }
        return hostTier ? Tier.HOST : Tier.NONE;
    }

    /** Whether {@code -Dtornado.lib.tier=portable} asks for the portable tiers everywhere. */
    public static boolean forcedPortable() {
        return "portable".equals(LibraryFlags.TIER.get());
    }

    private static boolean nativeCudf(TornadoDevice device) {
        try {
            Class<?> provider = Class.forName("uk.ac.manchester.tornado.cudf.provider.CudfLibraryProvider");
            if (!Boolean.TRUE.equals(provider.getMethod("isAvailable").invoke(null))) {
                return false;
            }
            boolean hipdf = Boolean.TRUE.equals(provider.getMethod("isHipdf").invoke(null));
            return device.getTornadoVMBackend() == (hipdf ? TornadoVMBackendType.HIP : TornadoVMBackendType.CUDA)
                    && Boolean.TRUE.equals(provider.getMethod("runsOnArchitecture", String.class).invoke(null, architecture(device)));
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }

    /**
     * cuVS tier. The cuVS provider accepts a CUDA or HIP device before it knows whether
     * {@code libcuvs_c.so} loads, so this also asks {@code CuVS.isAvailable()} when the module
     * is present.
     */
    public static Tier cuvs(TornadoDevice device) {
        if (!hasNativeLibrary(CUVS, device)) {
            return Tier.PORTABLE;
        }
        try {
            Class<?> cuvs = Class.forName("uk.ac.manchester.tornado.cuvs.CuVS");
            return Boolean.TRUE.equals(cuvs.getMethod("isAvailable").invoke(null)) ? Tier.NATIVE : Tier.PORTABLE;
        } catch (ReflectiveOperationException | LinkageError e) {
            return Tier.PORTABLE;
        }
    }

    /** The architecture a native library must have code for (HIP: {@code gcnArchName}), or {@code null}. */
    private static String architecture(TornadoDevice device) {
        return device instanceof TornadoNativeStreamSupport stream ? stream.getNativeArchitecture() : null;
    }

    /** The compiler's view of the device, or {@code null} for a device TC does not target. */
    public static TargetCaps target(TornadoDevice device) {
        return device instanceof TcTargetDevice t ? t.tcTarget() : null;
    }

    /**
     * Lanes that execute in lockstep: 32 on NVIDIA and AMD RDNA, 64 on AMD CDNA. A kernel that
     * hard-codes 32 is correct on CDNA only if it never waits on another 32-lane half of its own
     * wavefront (TC rejects the waits it can prove, TC-E4019); use this to size warp-level work.
     */
    public static int subgroupWidth(TornadoDevice device) {
        TargetCaps caps = target(device);
        return caps == null || caps.warpSize() <= 0 ? 32 : caps.warpSize();
    }

    /** Kernels may launch kernels ({@code KernelContext.launch}). CUDA only today. */
    public static boolean deviceLaunch(TornadoDevice device) {
        TargetCaps caps = target(device);
        return caps != null && caps.deviceLaunch();
    }

    /**
     * The KernelContext MMA API ({@code mma}, {@code mmaLoadA}, ...) lowers to matrix hardware:
     * tensor cores from sm_80 on CUDA; MFMA on CDNA (gfx90a, gfx94x, gfx95x) and WMMA on RDNA3/4 and
     * gfx1250 on HIP. Elsewhere a framework takes its non-MMA path.
     */
    public static boolean matrixUnits(TornadoDevice device) {
        TargetCaps caps = target(device);
        if (caps == null) {
            return false;
        }
        String dialect = caps.dialect().name();
        if (dialect.equals("CUDA")) {
            return caps.computeCapability() >= 80;
        }
        if (dialect.equals("HIP")) {
            String arch = caps.arch() == null ? "" : caps.arch();
            return arch.startsWith("gfx90a") || arch.startsWith("gfx94") || arch.startsWith("gfx95") || arch.startsWith("gfx11") || arch.startsWith("gfx12");
        }
        return false;
    }

    /** One line for logs: what this device gets. */
    public static String describe(TornadoDevice device) {
        TargetCaps caps = target(device);
        return device.getDeviceName() + " [" + device.getTornadoVMBackend() + (caps != null && caps.arch() != null ? " " + caps.arch() : "") + "] cudf=" + cudf(device) + " cuvs="
                + cuvs(device) + " parquet=" + parquet(device) + " subgroup=" + subgroupWidth(device) + " mma=" + matrixUnits(device) + " deviceLaunch=" + deviceLaunch(device);
    }
}
