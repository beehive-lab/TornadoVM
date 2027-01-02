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
package uk.ac.manchester.tornado.runtime.interpreter;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.graph.TornadoExecutionContext;
import uk.ac.manchester.tornado.runtime.library.LibraryRegistry;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryInvocation;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;
import uk.ac.manchester.tornado.runtime.tasks.LibraryTask;

/**
 * Runs library tasks: calls into a native library (cuBLAS, cuDNN, cuDF, ...) instead of a
 * compiled kernel. There is nothing to compile; the provider's native context and per-shape
 * plans are prepared ahead of the launch.
 */
final class LibraryTaskLauncher {

    /**
     * A library call's arguments, resolved by the interpreter: the host objects, and for each
     * reference the device pointer of its first element, the backing buffer and its offset.
     */
    record Arguments(Object[] callArgs, long[] devicePointers, long[] nativeBuffers, long[] nativeOffsets, boolean[] isReference) {
        static Arguments of(int count) {
            return new Arguments(new Object[count], new long[count], new long[count], new long[count], new boolean[count]);
        }
    }

    private final TornadoXPUDevice device;
    private final TornadoExecutionContext context;
    private final InterpreterProfiler profiler;
    private final ExecutionGraphs executionGraphs;

    LibraryTaskLauncher(TornadoXPUDevice device, TornadoExecutionContext context, InterpreterProfiler profiler, ExecutionGraphs executionGraphs) {
        this.device = device;
        this.context = context;
        this.profiler = profiler;
        this.executionGraphs = executionGraphs;
    }

    /**
     * Creates the provider's native context (a cuBLAS handle and workspace, say) and lets it
     * build its per-shape plans. Both may allocate device memory, which is illegal inside a
     * CUDA-graph capture, so this runs in the compile step, which also runs in the pass before
     * a capture starts.
     */
    void prepare(LibraryTask task) {
        final var descriptor = task.getDescriptor();
        final var provider = LibraryRegistry.findProvider(descriptor.getLibraryName(), descriptor.getFunctionName(), device);
        final long planId = context.getExecutionPlanId();
        final boolean capturing = executionGraphs.isCapturing();
        final LibraryRegistry.Lease lease = LibraryRegistry.borrow(provider, device, planId, context.isExecutionGraphEnabled(), capturing);
        Throwable failed = null;
        try {
            if (lease.pooled()) {
                provider.bindStream(lease.context(), device, planId);
            }
            provider.prepare(descriptor, lease.context());
        } catch (RuntimeException | Error failure) {
            failed = failure;
            throw failure;
        } finally {
            LibraryRegistry.giveBack(lease, device, planId, capturing, failed);
        }
        profiler.registerTask(task);
    }

    /** Whether the provider only encodes the task on the device's stream, without using its arrays on the host. */
    boolean encodesOnStream(LibraryTask task) {
        final var descriptor = task.getDescriptor();
        return LibraryRegistry.findProvider(descriptor.getLibraryName(), descriptor.getFunctionName(), device).encodesOnStream(descriptor);
    }

    /**
     * Issues a library call.
     *
     * @return the event of a marker after the call, or {@link EventLists#NO_EVENT} when neither
     *     dependencies nor the profiler need one
     */
    int launch(BytecodeTrace log, LibraryTask task, Arguments arguments, int dependencySlot, long batchThreads, int[] waitList, boolean useDependencies) {
        if (batchThreads != 0) {
            throw new TornadoRuntimeException("Batch processing (withBatch) is not supported for library task %s".formatted(task.getId()));
        }
        final long planId = context.getExecutionPlanId();
        final boolean capturing = executionGraphs.isCapturing();

        if (useDependencies && waitList != null && !capturing) {
            // Ensure producer events have completed before the library call is enqueued. Work on
            // the same in-order stream is already ordered, so during a CUDA-graph capture (one
            // in-order stream) this is skipped: waiting on pre-capture events would invalidate it.
            device.enqueueMarker(planId, waitList);
        }

        final var descriptor = task.getDescriptor();
        final var provider = LibraryRegistry.findProvider(descriptor.getLibraryName(), descriptor.getFunctionName(), device);

        if (log != null) {
            log.launch(task, batchThreads, 0, dependencySlot);
        }

        // The CUDA-C backend does not expose device-event timestamps yet, so the call is timed on
        // the host, between stream markers so that the measurement covers exactly its device work.
        final boolean profileCall = profiler.isProfiling();
        long startTime = 0;
        if (profileCall) {
            profiler.awaitEvent(device.enqueueMarker(planId));
            startTime = System.nanoTime();
        }

        // An NVTX range names the call (e.g. "cutlassHgemm") on the Nsight Systems timeline,
        // next to the backend's own kernel and transfer ranges. A no-op without a profiler.
        final TornadoNativeStreamSupport nvtx = device instanceof TornadoNativeStreamSupport streamSupport ? streamSupport : null;
        // a pooled context is this call's alone from here until it is given back after the call
        final LibraryRegistry.Lease lease = LibraryRegistry.borrow(provider, device, planId, context.isExecutionGraphEnabled(), capturing);
        final LibraryContext libraryContext = lease.context();
        boolean pushed = false;
        Throwable failed = null;
        try {
            if (nvtx != null) {
                nvtx.nvtxRangePush(descriptor.getLibraryName() + "/" + descriptor.getFunctionName());
                pushed = true;
            }
            if (lease.pooled()) {
                provider.bindStream(libraryContext, device, planId);
            }
            provider.dispatch(descriptor.getFunctionName(), new LibraryInvocation(arguments.callArgs(), arguments.devicePointers(), arguments.nativeBuffers(), arguments.nativeOffsets(),
                    arguments.isReference(), device, planId, libraryContext, descriptor.getTuning(), capturing));
        } catch (RuntimeException | Error failure) {
            failed = failure;
            throw failure;
        } finally {
            try {
                LibraryRegistry.giveBack(lease, device, planId, capturing, failed);
            } finally {
                if (pushed) {
                    nvtx.nvtxRangePop();
                }
            }
        }

        final int lastEvent = ((useDependencies && !capturing) || profileCall) ? device.enqueueMarker(planId) : EventLists.NO_EVENT;
        if (profileCall) {
            profiler.awaitEvent(lastEvent);
            profiler.accountLibraryCall(task.getId(), System.nanoTime() - startTime);
        }
        return lastEvent;
    }
}
