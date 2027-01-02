/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2013-2020, 2023, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.runtime.common;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.exceptions.TornadoDeviceViewNotSupported;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoUnifiedMemoryNotSupported;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.runtime.tasks.CompilableTask;

/**
 * A Tornado accelerator device extending the {@link TornadoDevice} interface.
 */
public interface TornadoXPUDevice extends TornadoDevice {

    /**
     * Checks that this device can consume the storage of {@code object} in place. A backend that
     * supports unified memory overrides this method with its storage requirements.
     *
     * @throws TornadoUnifiedMemoryNotSupported
     *     naming the first requirement that is not met
     */
    default void checkOnUnifiedMemory(Object object) {
        throw new TornadoUnifiedMemoryNotSupported("consumeFromUnifiedMemory is not supported on " + getDeviceName());
    }

    @Override
    default boolean isOnUnifiedMemory(Object object) {
        try {
            checkOnUnifiedMemory(object);
            return true;
        } catch (TornadoUnifiedMemoryNotSupported e) {
            return false;
        }
    }

    /**
     * Checks the current binding of a device view before this device uses it. It runs on every
     * execution, because a view can be rebound between executions. A backend that implements device
     * views overrides this method.
     *
     * @param view
     *     the device view
     * @param access
     *     what the task does to the view
     * @throws TornadoDeviceViewNotSupported
     *     if this backend has not implemented device views, or the view is bound for another backend
     */
    default void checkDeviceView(TornadoNativeArray view, Access access) {
        throw new TornadoDeviceViewNotSupported("Device views are not implemented for the " + getTornadoVMBackend() + " backend. Use an ordinary array instead.");
    }

    /**
     * Returns once the work this plan launched from the calling thread has finished, on a backend that
     * promises the owner of a borrowed device buffer that {@code execute()} waits for it. Called on the
     * interpreter thread at the end of an execution that uses a device view, whether it succeeded or
     * failed. By default it does nothing: the owner synchronises with the device by itself.
     *
     * @param executionPlanId
     *     the execution plan
     */
    default void finishDeviceViewWork(long executionPlanId) {
    }

    /**
     * It returns the preferred scheduling strategy for the Tornado accelerator device.
     *
     * @return The preferred scheduling strategy.
     */
    TornadoSchedulingStrategy getPreferredSchedule();

    /**
     * It creates a call wrapper for the kernel with the specified number of
     * arguments.
     *
     * @param numArgs
     *     The number of arguments for the kernel call wrapper.
     * @return The created {@link KernelStackFrame} object.
     */
    KernelStackFrame createKernelStackFrame(long executionId, int numArgs, Access access);

    /**
     * It creates the atomics buffer of one kernel launch. The device memory behind it belongs to the execution plan that
     * writes the buffer.
     *
     * @param arr
     *     The initial values of the atomic integers.
     * @return The created {@link XPUBuffer}.
     */
    XPUBuffer createAtomicsBuffer(int[] arr, Access access);

    /**
     * It installs the Tornado code for the specified schedulable task.
     *
     * @param executionPlanId
     *     ID number for the execution plan that the task belongs to.
     * @param task
     *     The {@link SchedulableTask} to install the code for.
     * @return The {@link TornadoInstalledCode} indicating the installation status.
     */
    TornadoInstalledCode installCode(long executionPlanId, SchedulableTask task);

    /**
     * It checks if the specified schedulable task is in full Just-In-Time (JIT)
     * mode.
     *
     * @param executionPlanId
     *     ID for the execution plan to be compiled.
     * @param task
     *     The {@link SchedulableTask} to check for full JIT mode.
     * @return True if the task is in full JIT mode, false otherwise.
     */
    boolean isFullJITMode(long executionPlanId, SchedulableTask task);

    /**
     * It retrieves the Tornado installed code from the cache for the specified
     * schedulable task.
     *
     * @param executionPlanId
     *     ID for the execution plan to be obtained from the code cache
     * @param task
     *     The {@link SchedulableTask} to get the installed code from the
     *     cache.
     * @return The {@link TornadoInstalledCode} from the cache.
     */
    TornadoInstalledCode getCodeFromCache(long executionPlanId, SchedulableTask task);

    /**
     * It checks for atomic operations in the specified schedulable task and returns
     * an integer array representing them.
     *
     * @param task
     *     The {@link SchedulableTask} to check for atomic operations.
     * @return The integer array representing the atomic operations.
     */
    int[] checkAtomicsForTask(SchedulableTask task);

    /**
     * It checks for atomic operations in the specified schedulable task, array,
     * parameter index, and value.
     *
     * @param task
     *     The {@link SchedulableTask} to check for atomic operations.
     * @param array
     *     The array to check for atomic operations.
     * @param paramIndex
     *     The parameter index to check for atomic operations.
     * @param value
     *     The value to check for atomic operations.
     * @return The integer array representing the atomic operations.
     */
    int[] checkAtomicsForTask(SchedulableTask task, int[] array, int paramIndex, Object value);

    /**
     * It updates the atomic region and object state for the specified schedulable
     * task, array, parameter index, value, and device object state.
     *
     * @param task
     *     The {@link SchedulableTask} to update the atomic region and object
     *     state.
     * @param array
     *     The array to update the atomic region and object state.
     * @param paramIndex
     *     The parameter index to update the atomic region and object state.
     * @param value
     *     The value to update the atomic region and object state.
     * @param objectState
     *     The {@link XPUDeviceBufferState} to update the atomic region and
     *     object state.
     * @return The integer array representing the updated atomic region and object
     *     state.
     */
    int[] updateAtomicRegionAndObjectState(SchedulableTask task, int[] array, int paramIndex, Object value, XPUDeviceBufferState objectState);

    /**
     * It gets the global index of atomic operations for the specified schedulable
     * task and parameter index.
     *
     * @param task
     *     The schedulable task to get the global index of atomic operations.
     * @param paramIndex
     *     The parameter index to get the global index of atomic operations.
     * @return The global index of atomic operations.
     */
    int getAtomicsGlobalIndexForTask(SchedulableTask task, int paramIndex);

    /**
     * It checks if there are atomic parameters in the specified schedulable task.
     *
     * @param task
     *     The {@link SchedulableTask} to check for atomic parameters.
     * @return True if there are atomic parameters, false otherwise.
     */
    boolean checkAtomicsParametersForTask(SchedulableTask task);

    /**
     * In CUDA, the context is not attached to the whole process, but to individual
     * threads. Therefore, in the case of new threads executing a task schedule, we
     * must make sure that the context is set for that thread.
     */
    void enableThreadSharing();

    /**
     * Whether a task's kernel writes its loop index into an output buffer (batched execution).
     * 
     * @param task
     *     {@link SchedulableTask}
     * @return
     */
    default boolean loopIndexInWrite(SchedulableTask task) {
        if (task instanceof CompilableTask executable) {
            return KernelAccess.writesLoopIndex(executable.getMethod());
        } else {
            return false;
        }
    }

    /**
     * Whether the device is ready for use: its context, queues and memory. A backend that cannot tell
     * says yes, and is then loaded as the first execution needs it.
     */
    default boolean isLoaded() {
        return true;
    }

    /**
     * Compiles {@code task} as far as it goes without the device, so that its first launch finds the
     * result. Called while the device is still loading. It reports nothing: a task that does not
     * compile fails at its launch, as without this call.
     *
     * @param task
     *     {@link SchedulableTask}
     */
    default void compileAhead(SchedulableTask task) {
        // no-op by default
    }

    /**
     * Informs the backend whether the given execution plan should run with intra-plan
     * concurrency (DAG-independent ops routed to separate role streams). Called by the
     * interpreter before issuing a plan's bytecodes. Per-plan (keyed by executionPlanId),
     * replacing any process-global flag. No-op by default; the CUDA backend overrides it.
     *
     * @param executionPlanId the execution plan
     * @param enabled whether intra-plan concurrency is enabled for this plan
     */
    default void setIntraPlanConcurrency(long executionPlanId, boolean enabled) {
        // no-op by default
    }

    /**
     * Whether this backend implements intra-plan concurrency (role streams and cross-stream
     * event dependencies). When false, a plan-level {@code withIntraPlanConcurrency()} request
     * is ignored and the plan runs on the backend's default single-queue path.
     */
    default boolean isIntraPlanConcurrencySupported() {
        return false;
    }

    /**
     * Informs the backend whether large one-shot host-to-device uploads should be routed through
     * the pinned staging ring. Called by the interpreter before issuing a plan's bytecodes, so the
     * setting is in place for the plan's allocations (which decide host pinning) and transfers.
     * No-op by default; the CUDA backend overrides it.
     *
     * @param enabled whether staged transfers are enabled
     */
    default void setStagedTransfers(boolean enabled) {
        // no-op by default
    }

    /**
     * Sets how many kernel launches from device code may be pending at once on this device, as
     * requested with {@code withCUDAPendingLaunchCount}. Called by the interpreter before issuing a
     * plan's bytecodes, so it is in place before any launch or CUDA-graph capture. No-op by
     * default; the CUDA backend overrides it.
     *
     * @param count the maximum number of pending device-side launches
     */
    default void setDevicePendingLaunchCount(int count) {
        // no-op by default
    }

    /**
     * Returns whether this device supports execution graph capture and replay.
     * When false, the graph compiler will not emit graph bytecodes for this device,
     * and the interpreter will reject them at runtime as a safety net.
     */
    default boolean supportsExecutionGraphs() {
        return false;
    }

    /**
     * Begin capturing device operations into an execution graph.
     * After this call, all device operations submitted through the normal
     * transfer and launch paths are recorded rather than executed,
     * until  is called.
     *
     * @param executionPlanId the execution plan that owns the device stream
     */
    default void beginExecutionGraphCapture(long executionPlanId) {
        throw new TornadoRuntimeException("Execution graph capture is not supported on " + getDeviceName());
    }

    /**
     * End capture and instantiate the recorded graph into a replayable form.
     * Returns an opaque handle that can be passed to {@link #launchExecutionGraph}.
     *
     * @param executionPlanId the execution plan that owns the device stream
     * @return an opaque long handle to the instantiated execution graph
     */
    default long endExecutionGraphCaptureAndInstantiate(long executionPlanId) {
        throw new TornadoRuntimeException("Execution graph capture is not supported on " + getDeviceName());
    }

    /**
     * Replay a previously captured execution graph.
     *
     * @param executionPlanId the execution plan that owns the device stream
     * @param executionGraphHandle the handle returned by {@link #endExecutionGraphCaptureAndInstantiate}
     * @return an event ID for the graph launch, or -1
     */
    default int launchExecutionGraph(long executionPlanId, long executionGraphHandle) {
        throw new TornadoRuntimeException("Execution graph launch is not supported on " + getDeviceName());
    }

    /**
     * Replay a previously captured execution graph, optionally without waiting for it. A device
     * that cannot launch without waiting waits, as {@link #launchExecutionGraph(long, long)} does.
     *
     * @param executionPlanId the execution plan that owns the device stream
     * @param executionGraphHandle the handle returned by {@link #endExecutionGraphCaptureAndInstantiate}
     * @param waitForCompletion whether to wait for the graph before returning. A graph that copies to
     *     the host is always waited for. Otherwise the next {@link #sync} waits for it.
     * @return an event ID for the graph launch, or -1
     */
    default int launchExecutionGraph(long executionPlanId, long executionGraphHandle, boolean waitForCompletion) {
        return launchExecutionGraph(executionPlanId, executionGraphHandle);
    }

    /**
     * Destroy a previously instantiated execution graph and free its resources.
     *
     * @param executionGraphHandle the handle to destroy
     */
    default void destroyExecutionGraph(long executionGraphHandle) {
        // no-op by default
    }

    /**
     * Abandon the capture of an execution graph after the execution failed inside the capture
     * region: the device stream stops capturing and nothing recorded for the failed capture is
     * kept, so later captures on this device are not affected.
     *
     * @param executionPlanId the execution plan that owns the device stream
     */
    default void abortExecutionGraphCapture(long executionPlanId) {
        // no-op by default
    }

    /**
     * Marks the end of the work the calling thread has enqueued so far for the execution plan, and
     * returns a fence that another execution plan can wait on with {@link #waitFence}. Used to order
     * the work of two plans that share device buffers ({@code consumeFromDevice(producer, ...)}).
     *
     * <p>
     * The default waits on the host for the plan's work and returns {@code null}, which every
     * other fence method treats as already complete.
     * </p>
     *
     * @param executionPlanId
     *     the execution plan whose work the fence marks
     * @return an opaque fence, or {@code null} when the work has already completed
     */
    default Object recordFence(long executionPlanId) {
        sync(executionPlanId);
        return null;
    }

    /**
     * Makes the work the calling thread enqueues next for the execution plan start only after the
     * fence has completed. Backends wait on the device where they can, so the host does not block.
     *
     * @param executionPlanId
     *     the execution plan that has to wait
     * @param fence
     *     a fence returned by {@link #recordFence}, possibly for another execution plan
     */
    default void waitFence(long executionPlanId, Object fence) {
        // the default fence is complete when it is recorded
    }

    /**
     * Blocks the calling thread until the fence has completed.
     *
     * @param fence
     *     a fence returned by {@link #recordFence}
     */
    default void awaitFence(Object fence) {
        // the default fence is complete when it is recorded
    }

    /**
     * Whether the fence has completed, without blocking. A backend that cannot ask answers true only
     * for the {@code null} fence (already complete when it was recorded), so a caller that would
     * otherwise reuse a resource the fence guards takes another one instead.
     *
     * @param fence
     *     a fence returned by {@link #recordFence}
     */
    default boolean isFenceComplete(Object fence) {
        return fence == null;
    }

    /**
     * Releases the backend resources of a fence that nothing will wait on any more. Waits already
     * enqueued with {@link #waitFence} are not affected.
     *
     * @param fence
     *     a fence returned by {@link #recordFence}
     */
    default void releaseFence(Object fence) {
        // the default fence holds no resources
    }

}
