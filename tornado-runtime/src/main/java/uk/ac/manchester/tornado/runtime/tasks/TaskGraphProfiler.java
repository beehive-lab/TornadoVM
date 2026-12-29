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
package uk.ac.manchester.tornado.runtime.tasks;

import java.util.Locale;

import uk.ac.manchester.tornado.api.TornadoProfilerResult;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.ProfilerMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.options.ProfilerFlags;
import uk.ac.manchester.tornado.api.profiler.ProfilerType;
import uk.ac.manchester.tornado.api.profiler.TornadoProfiler;
import uk.ac.manchester.tornado.runtime.common.ProfilerActivation;
import uk.ac.manchester.tornado.runtime.common.RuntimeUtilities;
import uk.ac.manchester.tornado.runtime.graph.TornadoExecutionContext;
import uk.ac.manchester.tornado.runtime.profiler.EmptyProfiler;
import uk.ac.manchester.tornado.runtime.profiler.TimeProfiler;

/**
 * The profiler of one task-graph: chooses it for each execution, reports what it measured, and answers queries.
 */
final class TaskGraphProfiler {

    private static final String RESET = "\u001B[0m";
    private static final String RED = "\u001B[31m";
    private static final String WARNING_APPLE_OPENCL_PROFILER_MESSAGE = RED
            + "WARNING: Profiling the OpenCL backend on Apple's OpenCL platform. Apple's OpenCL driver is deprecated and "
            + "does not provide reliable event-profiling timestamps: TOTAL_KERNEL_TIME, TOTAL_DISPATCH_KERNEL_TIME, and the "
            + "copy timers can report values that are not physically possible on the underlying hardware. "
            + "TOTAL_TASK_GRAPH_TIME is unaffected and remains a reliable end-to-end measurement. "
            + "Prefer the Metal backend for absolute or cross-backend timing on Apple Silicon." + RESET;
    private static boolean appleOpenCLProfilerWarningShown = false;

    /**
     * Reused while profiling is off: {@link EmptyProfiler} keeps no state. Created with the graph, so two threads
     * running a first execute at once cannot race on its initialisation.
     */
    private final EmptyProfiler emptyProfiler = new EmptyProfiler();
    private final StringBuilder log = new StringBuilder();
    private TornadoProfiler current;
    private ProfilerMode mode;

    void enable(ProfilerMode profilerMode) {
        this.mode = profilerMode;
        ProfilerActivation.enableFromApi(profilerMode == ProfilerMode.SILENT);
    }

    void disable() {
        ProfilerActivation.disableFromApi();
        this.current = null;
        this.mode = null;
    }

    boolean isEnabled() {
        return mode != null || ProfilerActivation.isEnabled();
    }

    ProfilerMode mode() {
        return mode;
    }

    /** The profiler of the current or last execution; null before the first one. */
    TornadoProfiler current() {
        return current;
    }

    /** Uses the profiler that {@code other} has installed, until {@link #install} chooses one. */
    void continueWith(TaskGraphProfiler other) {
        this.current = other.current;
    }

    /** Chooses the profiler for the next execution and gives it to the execution context. */
    void install(TornadoExecutionContext executionContext) {
        if (!isEnabled()) {
            // EmptyProfiler ignores every call: reuse one per graph and skip the task-name registration.
            this.current = emptyProfiler;
            executionContext.withProfiler(current);
            return;
        }
        this.current = new TimeProfiler();
        executionContext.withProfiler(current);
        for (SchedulableTask task : executionContext.getTasks()) {
            logTaskMethodHandle(task);
        }
    }

    private void logTaskMethodHandle(SchedulableTask task) {
        if ((task.getTaskName() != null) && (task.getId() != null)) {
            String methodName;
            if (task instanceof PrebuiltTask prebuiltTask) {
                methodName = prebuiltTask.getFilename();
            } else if (task instanceof LibraryTask libraryTask) {
                methodName = libraryTask.getDescriptor().getFunctionName();
            } else {
                methodName = ((CompilableTask) task).getMethod().getDeclaringClass().getSimpleName() + "." + task.getTaskName();
            }
            current.registerMethodHandle(ProfilerType.METHOD, task.getId(), methodName);
        }

    }

    /** Prints, keeps or writes to a file what the current profiler measured, as the options ask. */
    void report(TornadoExecutionContext executionContext) {
        if (!ProfilerActivation.isEnabled()) {
            return;
        }

        warnIfAppleOpenCLProfiler(executionContext);

        String id = executionContext.meta().getId();
        if (!ProfilerActivation.keepsReport()) {
            current.dumpJson(new StringBuilder(), id);
        } else {
            log.append(current.createJson(new StringBuilder(), id));
        }

        if (!ProfilerFlags.PROFILER_DUMP_DIR.get().isEmpty()) {
            String jsonFile = current.createJson(new StringBuilder(), id);
            RuntimeUtilities.profilerFileWriter(jsonFile);
        }
    }

    /**
     * Apple's OpenCL implementation on macOS is deprecated and its event-profiling timestamps are not
     * reliable (kernel/dispatch/copy timers can report values that are not physically possible on the
     * underlying hardware). Warn the user once per JVM run so profiler-based conclusions on this
     * platform are not taken at face value.
     */
    private static void warnIfAppleOpenCLProfiler(TornadoExecutionContext executionContext) {
        if (appleOpenCLProfilerWarningShown) {
            return;
        }
        try {
            TornadoDevice device = executionContext.getDeviceOfFirstTask();
            if (device == null || device.getTornadoVMBackend() != TornadoVMBackendType.OPENCL) {
                return;
            }
            String platformName = device.getPlatformName();
            if (platformName != null && platformName.toLowerCase(Locale.ROOT).contains("apple")) {
                appleOpenCLProfilerWarningShown = true;
                System.out.println(WARNING_APPLE_OPENCL_PROFILER_MESSAGE);
            }
        } catch (Exception e) {
            // Best-effort diagnostic only; never let it interfere with execution.
        }
    }

    /** Everything {@link #report} kept so far, as JSON. */
    String log() {
        return log.toString();
    }

    long value(ProfilerType profilerType) {
        return switch (profilerType) {
            case TOTAL_COPY_IN_SIZE_BYTES, TOTAL_COPY_OUT_SIZE_BYTES, ALLOCATION_BYTES -> current.getSize(profilerType);
            default -> current.getTimer(profilerType);
        };
    }

    /** The same value, from the result of the graph that a reduction was rewritten to. */
    static long value(TornadoProfilerResult result, ProfilerType profilerType) {
        return switch (profilerType) {
            case TOTAL_KERNEL_TIME -> result.getDeviceKernelTime();
            case TOTAL_DISPATCH_KERNEL_TIME -> result.getKernelDispatchTime();
            case TOTAL_DISPATCH_DATA_TRANSFERS_TIME -> result.getDataTransferDispatchTime();
            case COPY_OUT_TIME -> result.getDeviceReadTime();
            case COPY_IN_TIME -> result.getDeviceWriteTime();
            case TOTAL_DRIVER_COMPILE_TIME -> result.getDriverInstallTime();
            case TOTAL_GRAAL_COMPILE_TIME -> result.getTornadoCompilerTime();
            case TOTAL_TASK_GRAPH_TIME -> result.getTotalTime();
            case TOTAL_COPY_IN_SIZE_BYTES -> result.getTotalBytesCopyIn();
            case TOTAL_COPY_OUT_SIZE_BYTES -> result.getTotalBytesCopyOut();
            case ALLOCATION_BYTES -> result.getTotalDeviceMemoryUsage();
            default -> 0L;
        };
    }
}
