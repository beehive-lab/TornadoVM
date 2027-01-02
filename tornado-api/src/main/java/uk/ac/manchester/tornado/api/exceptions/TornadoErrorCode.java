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
package uk.ac.manchester.tornado.api.exceptions;

/**
 * The stable codes of TornadoVM's exceptions. A code keeps its meaning across releases: add new
 * codes, never reuse or renumber one. {@code docs/source/error-codes.rst} lists them.
 */
public enum TornadoErrorCode {
    /** The TornadoVM runtime cannot do what was asked. The message says why. */
    RUNTIME_ERROR("TVM-1000", "The TornadoVM runtime cannot do what was asked. The message says why."),
    /** The TornadoVM API was called in a way it does not support. */
    INVALID_API_USE("TVM-1001", "The TornadoVM API was called in a way it does not support."),
    /** A task of the task graph is not valid, e.g. a parameter that is never transferred. */
    INVALID_TASK("TVM-1002", "A task of the task graph is not valid, e.g. a parameter that is never transferred."),
    /** The execution plan cannot be created, run or closed. */
    EXECUTION_PLAN_ERROR("TVM-1003", "The execution plan cannot be created, run or closed."),
    /** The execution plan or device is in a state that does not allow the operation. */
    INVALID_PLAN_STATE("TVM-1004", "The execution plan or device is in a state that does not allow the operation."),
    /** An internal check of TornadoVM failed. Report it, with the stack trace. */
    INTERNAL_ERROR("TVM-1005", "An internal check of TornadoVM failed. Report it, with the stack trace."),
    /** The backend is not in this TornadoVM installation. Run tornado --devices to list the installed ones. */
    BACKEND_NOT_FOUND("TVM-2001", "The backend is not in this TornadoVM installation. Run tornado --devices to list the installed ones."),
    /** The device does not exist. Run tornado --devices to list the available ones. */
    DEVICE_NOT_FOUND("TVM-2002", "The device does not exist. Run tornado --devices to list the available ones."),
    /** No OpenCL platform was found, or its version is too old. */
    NO_OPENCL_PLATFORM("TVM-2003", "No OpenCL platform was found, or its version is too old."),
    /** No Metal device was found. */
    NO_METAL_PLATFORM("TVM-2004", "No Metal device was found."),
    /** The device has no 8-bit floating point. */
    FP8_NOT_SUPPORTED("TVM-2101", "The device has no 8-bit floating point."),
    /** The device has no 16-bit floating point. */
    FP16_NOT_SUPPORTED("TVM-2102", "The device has no 16-bit floating point."),
    /** The device has no 64-bit floating point. Use float. */
    FP64_NOT_SUPPORTED("TVM-2103", "The device has no 64-bit floating point. Use float."),
    /** The device has no matrix multiply-accumulate instructions. */
    MMA_NOT_SUPPORTED("TVM-2104", "The device has no matrix multiply-accumulate instructions."),
    /** The device or backend does not support the tile API. */
    TILE_NOT_SUPPORTED("TVM-2105", "The device or backend does not support the tile API."),
    /** Kernels cannot launch kernels on the device. */
    DYNAMIC_PARALLELISM_NOT_SUPPORTED("TVM-2106", "Kernels cannot launch kernels on the device."),
    /** The backend does not support device views. */
    DEVICE_VIEW_NOT_SUPPORTED("TVM-2107", "The backend does not support device views."),
    /** The native library of a library task is not available on the device. */
    LIBRARY_TASK_NOT_SUPPORTED("TVM-2108", "The native library of a library task is not available on the device."),
    /** The device cannot use the memory as unified memory. */
    UNIFIED_MEMORY_NOT_SUPPORTED("TVM-2109", "The device cannot use the memory as unified memory."),
    /** The device has no atomic operations on 64-bit values. */
    ATOMIC64_NOT_SUPPORTED("TVM-2110", "The device has no atomic operations on 64-bit values."),
    /** A task could not be compiled. Errors of the TC compiler carry their own TC-E code instead. */
    COMPILATION_FAILED("TVM-3001", "A task could not be compiled. Errors of the TC compiler carry their own TC-E code instead."),
    /** A method called by a kernel could not be inlined. */
    INLINING_FAILED("TVM-3002", "A method called by a kernel could not be inlined."),
    /** The task graph cannot run on the device. The cause says why. */
    BAILOUT("TVM-4000", "The task graph cannot run on the device. The cause says why."),
    /** The driver refused a kernel launch, or the launch failed. The cause has the driver error. */
    KERNEL_LAUNCH_FAILED("TVM-4001", "The driver refused a kernel launch, or the launch failed. The cause has the driver error."),
    /** A buffer cannot be allocated or used, e.g. because of the plan's memory limit. */
    MEMORY_ERROR("TVM-5001", "A buffer cannot be allocated or used, e.g. because of the plan's memory limit."),
    /** The device is out of memory. Free other plans, use withBatch, or raise -Dtornado.device.memory. */
    OUT_OF_MEMORY("TVM-5002", "The device is out of memory. Free other plans, use withBatch, or raise -Dtornado.device.memory.");

    private final String code;
    private final String description;

    TornadoErrorCode(String code, String description) {
        this.code = code;
        this.description = description;
    }

    /** The code itself, e.g. {@code TVM-5002}. */
    public String code() {
        return code;
    }

    /** What the code means and, where there is one, the usual remedy. */
    public String description() {
        return description;
    }
}
