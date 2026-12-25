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
package uk.ac.manchester.tornado.drivers.common.tc;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Collections;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.options.TcFlags;
import uk.ac.manchester.tornado.api.profiler.ProfilerType;
import uk.ac.manchester.tornado.api.profiler.TornadoProfiler;
import uk.ac.manchester.tornado.runtime.common.KernelBoundsChecks;
import uk.ac.manchester.tornado.runtime.common.KernelAccess;
import uk.ac.manchester.tornado.runtime.common.TornadoInstalledCode;
import uk.ac.manchester.tornado.runtime.tasks.CompilableTask;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;

/**
 * Compiles a task with TC and installs it on a device: what every driver's {@code compileTask}
 * does. The driver supplies its target capabilities and how it installs source; a kernel TC cannot
 * compile becomes the TornadoVM exception for its kind ({@link TcHook}), and the runtime runs the
 * task on the host if bailouts are recoverable.
 */
public final class TcKernels {

    /**
     * With {@code -Dtornado.tc.compile.times=true} (and the profiler on), one line per compiled task:
     * TC's time and the driver's (NVRTC, clBuildProgram, Metal library) time.
     */
    private static final boolean REPORT_COMPILE_TIMES = TcFlags.COMPILE_TIMES.get();

    /** The initial values of the {@code AtomicInteger}s a kernel creates, by kernel method. */
    public static final Map<Object, ArrayList<Integer>> ATOMICS = Collections.synchronizedMap(new HashMap<>());

    /** For {@code AtomicInteger} parameters: parameter index to atomics slot, by kernel method. */
    public static final Map<Object, HashMap<Integer, Integer>> ATOMIC_PARAMETERS = Collections.synchronizedMap(new HashMap<>());

    /** Installs emitted source on a device. */
    public interface Installer {
        TornadoInstalledCode install(String entryName, byte[] source);
    }

    private TcKernels() {
    }

    /** Whether emitted source uses matrix fragments ({@code KernelContext.fragment*}); compute it once per kernel. */
    public static boolean usesFragments(byte[] source) {
        return source != null && new String(source, java.nio.charset.StandardCharsets.UTF_8).contains("tc_frag_");
    }

    /**
     * Refuses a launch of a kernel that uses matrix fragments with a work-group whose size is not a whole number of
     * 32-thread fragment groups. A fragment group is a warp (or half a wavefront): a partial one would run the
     * warp-collective matrix instructions with missing lanes, which the hardware leaves undefined.
     *
     * @param name  the kernel's name, for the message
     * @param local the work-group size per dimension, or null when the driver chooses it
     */
    public static void checkFragmentWorkGroup(String name, long[] local) {
        if (local == null) {
            return;
        }
        long threads = 1;
        for (long l : local) {
            threads *= Math.max(l, 1);
        }
        if (threads % 32 != 0) {
            throw new uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException("[ERROR] Kernel " + name + " uses matrix fragments, which need a work-group of a whole number of "
                    + "32-thread fragment groups, but its work-group has " + threads + " threads " + java.util.Arrays.toString(local));
        }
    }

    /**
     * Compiles a task for {@code target} and installs it with {@code installer}.
     */
    public static TornadoInstalledCode compile(CompilableTask executable, TargetCaps target, Installer installer) {
        final Method method = executable.getMethod();
        final var taskMeta = executable.meta();
        final Access[] access = KernelAccess.of(method, taskMeta.getArgumentsAccess().length);
        System.arraycopy(access, 0, taskMeta.getArgumentsAccess(), 0, Math.min(access.length, taskMeta.getArgumentsAccess().length));

        TornadoProfiler profiler = executable.getProfiler();
        profiler.start(ProfilerType.TASK_COMPILE_TC_TIME, taskMeta.getId());
        var kernel = TcHook.compile(method, executable.getArguments(), target, executable.getBatchThreads(), taskMeta.getNumThreads(),
                (long) executable.getBatchNumber() * executable.getBatchSize(), taskMeta.getId(), taskMeta.isStrictFloatingPoint(), taskMeta.isWorkerGridAvailable(),
                taskMeta.isDynamicShapes()).orElseThrow();
        profiler.stop(ProfilerType.TASK_COMPILE_TC_TIME, taskMeta.getId());
        profiler.sum(ProfilerType.TOTAL_TC_COMPILE_TIME, profiler.getTaskTimer(ProfilerType.TASK_COMPILE_TC_TIME, taskMeta.getId()));

        profiler.start(ProfilerType.TASK_COMPILE_DRIVER_TIME, taskMeta.getId());
        kernel.domain().ifPresent(taskMeta::setDomain);
        // The runtime finds a task's atomics region through its compiled method.
        taskMeta.setCompiledGraph(method);
        var atomics = kernel.atomics();
        if (!atomics.isEmpty()) {
            ATOMICS.put(method, new ArrayList<>(atomics.initial()));
            if (!atomics.params().isEmpty()) {
                ATOMIC_PARAMETERS.put(method, new HashMap<>(atomics.params()));
            }
        }
        if (atomics.boundsChecked()) {
            KernelBoundsChecks.register(method, new KernelBoundsChecks.Sites(atomics.boundsSlot(), atomics.boundsSites()));
        } else {
            KernelBoundsChecks.unregister(method);
        }
        var shared = kernel;
        if (kernel.generic()) {
            kernel = TcHook.settled(method, kernel);
        }
        var installed = install(installer, kernel);
        // an installer that installs nothing returns null
        int maxThreads = installed != null ? installed.maxThreadsPerBlock() : Integer.MAX_VALUE;
        if (kernel.generic() && maxThreads < target.maxWorkGroupSize() && TcHook.unsettled(method, shared)) {
            // Code shared across tasks can need more registers than a task's own specialisation, and so
            // allow smaller blocks; the task's block is only known at launch. Compare once with this
            // task's specialisation: when it allows larger blocks, bound the shared code to them, and
            // keep the specialisation only when the bound does not take.
            var own = TcHook.compileSpecialised(method, executable.getArguments(), target, executable.getBatchThreads(), taskMeta.getNumThreads(),
                    (long) executable.getBatchNumber() * executable.getBatchSize(), taskMeta.getId(), taskMeta.isStrictFloatingPoint(), taskMeta.isWorkerGridAvailable());
            if (own.isPresent()) {
                var ownInstalled = install(installer, own.get());
                int ownThreads = ownInstalled.maxThreadsPerBlock();
                installed.invalidate();
                if (ownThreads <= maxThreads) {
                    // the task's code stays the shared kernel, installed again as the latest for its id
                    TcHook.settle(method, target, taskMeta.isStrictFloatingPoint(), kernel, false);
                    ownInstalled.invalidate();
                    installed = install(installer, kernel);
                } else {
                    var bounded = TcHook.bounded(kernel, ownThreads);
                    var boundedInstalled = bounded.isPresent() ? install(installer, bounded.get()) : null;
                    if (boundedInstalled != null && boundedInstalled.maxThreadsPerBlock() >= ownThreads) {
                        TcHook.settle(method, target, taskMeta.isStrictFloatingPoint(), kernel, false, ownThreads);
                        ownInstalled.invalidate();
                        kernel = bounded.get();
                        installed = boundedInstalled;
                    } else {
                        TcHook.settle(method, target, taskMeta.isStrictFloatingPoint(), kernel, true);
                        kernel = own.get();
                        kernel.domain().ifPresent(taskMeta::setDomain);
                        installed = ownInstalled;
                        if (boundedInstalled != null) {
                            // the specialisation installed again as the latest for its id
                            boundedInstalled.invalidate();
                            ownInstalled.invalidate();
                            installed = install(installer, kernel);
                        }
                    }
                }
            }
        }
        profiler.stop(ProfilerType.TASK_COMPILE_DRIVER_TIME, taskMeta.getId());
        profiler.sum(ProfilerType.TOTAL_DRIVER_COMPILE_TIME, profiler.getTaskTimer(ProfilerType.TASK_COMPILE_DRIVER_TIME, taskMeta.getId()));
        if (REPORT_COMPILE_TIMES) {
            System.out.printf("[compile-times] compiler=tc method=%s.%s task=%s compilerNs=%d driverNs=%d%n", method.getDeclaringClass().getSimpleName(), method.getName(), taskMeta.getId(),
                    profiler.getTaskTimer(ProfilerType.TASK_COMPILE_TC_TIME, taskMeta.getId()), profiler.getTaskTimer(ProfilerType.TASK_COMPILE_DRIVER_TIME, taskMeta.getId()));
        }
        return installed;
    }

    /** Compiles a task for a tensor accelerator; the driver finishes it for each launch grid. */
    public static TcHook.TensorKernel compileTensorKernel(CompilableTask executable, TargetCaps target) {
        final Method method = executable.getMethod();
        final var taskMeta = executable.meta();
        final Access[] access = KernelAccess.of(method, taskMeta.getArgumentsAccess().length);
        System.arraycopy(access, 0, taskMeta.getArgumentsAccess(), 0, Math.min(access.length, taskMeta.getArgumentsAccess().length));

        TornadoProfiler profiler = executable.getProfiler();
        profiler.start(ProfilerType.TASK_COMPILE_TC_TIME, taskMeta.getId());
        var kernel = TcHook.compileTensorKernel(method, executable.getArguments(), target, executable.getBatchThreads(),
                (long) executable.getBatchNumber() * executable.getBatchSize(), taskMeta.getId(), taskMeta.isStrictFloatingPoint(), taskMeta.isWorkerGridAvailable());
        profiler.stop(ProfilerType.TASK_COMPILE_TC_TIME, taskMeta.getId());
        profiler.sum(ProfilerType.TOTAL_TC_COMPILE_TIME, profiler.getTaskTimer(ProfilerType.TASK_COMPILE_TC_TIME, taskMeta.getId()));
        kernel.domain().ifPresent(taskMeta::setDomain);
        taskMeta.setCompiledGraph(method);
        return kernel;
    }

    /** Installs {@code kernel} and tells the installed code which hidden length arguments it takes. */
    private static TornadoInstalledCode install(Installer installer, TcHook.Kernel kernel) {
        var installed = installer.install(kernel.entryName(), kernel.source());
        // an installer that installs nothing returns null
        if (installed != null) {
            installed.setLengthArguments(kernel.lengthArguments().stream().mapToInt(Integer::intValue).toArray());
        }
        return installed;
    }
}
