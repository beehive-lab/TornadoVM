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
package uk.ac.manchester.tornado.drivers.cuda;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.drivers.cuda.ffm.CUDADriverAPI;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * One instantiated CUDA graph and the host memory its launches read and write.
 *
 * <p>
 * A captured copy reads or writes its host address when the copy node runs on the device, at
 * every replay, not when it was captured. Two kinds of host address are therefore wrong to
 * capture:
 * <ul>
 * <li>A scratch address. A Java array goes to and from the device through a per-thread scratch
 * buffer that the next transfer reuses, and that is freed when it grows; a staged write goes
 * through a ring slot that is reused. Every capture of a Java-array copy reads from, or writes
 * to, memory owned by the graph instead. The graph keeps the array: each launch fills that memory
 * from the array, and copies a device-to-host result back into it once the launch has completed.
 * </li>
 * <li>The caller's own off-heap address, when the graph is launched with
 * {@code tornado.cuda.graph.asyncLaunch}. The launch returns before the copy node has run, and the
 * caller may already have written the next value. These copies also read from graph-owned memory,
 * filled at each launch.</li>
 * </ul>
 * Before the graph-owned memory is refilled or freed, the previous launch must be known to have
 * completed. Its completion event is created when the graph is instantiated, before any launch,
 * and the launching stream is kept as a fallback fence when that event cannot be recorded or
 * waited on. If neither confirms completion, the memory is not reused and, when the graph is
 * retired, it is left allocated rather than freed under a running copy.
 *
 * <p>
 * Whether the graph copies anything to the host is a property of the graph, not of the queue that
 * captured it: any thread may launch it, and a graph that copies to the host is always launched
 * synchronously.
 */
final class CUDAExecutionGraph {

    /** Where a captured host-to-device copy takes its bytes from at each launch. */
    private interface Source {
        void copyTo(MemorySegment staging);
    }

    /** A stable off-heap address owned by the caller. */
    private record OffHeapSource(long address) implements Source {
        @Override
        public void copyTo(MemorySegment staging) {
            MemorySegment.copy(FFMSupport.asSegment(address, staging.byteSize()), 0, staging, 0, staging.byteSize());
        }
    }

    /** A range of a Java array. */
    private record ArraySource(Object array, ValueLayout layout, int elementOffset, int elementCount) implements Source {
        @Override
        public void copyTo(MemorySegment staging) {
            MemorySegment.copy(array, elementOffset, staging, layout, 0, elementCount);
        }
    }

    private record Input(Source source, MemorySegment staging) {
    }

    /** A device-to-host copy into graph-owned memory, copied back into a Java array. */
    private record Output(MemorySegment staging, Object array, ValueLayout layout, int elementOffset, int elementCount) {
        void copyBack() {
            MemorySegment.copy(staging, layout, 0, array, elementOffset, elementCount);
        }
    }

    /**
     * What a capture open on the calling thread has recorded so far. CUDA graph capture is
     * thread-local here (CU_STREAM_CAPTURE_MODE_THREAD_LOCAL), and every stream joined to the
     * capture is driven from the capturing thread, so the state is kept per thread. One capture is
     * open per thread at most; {@code owner} is the queue whose stream began it.
     */
    static final class Capture {
        private final CUDACommandQueue owner;
        private final Arena arena = Arena.ofShared();
        private final List<Input> inputs = new ArrayList<>();
        private final List<Output> outputs = new ArrayList<>();
        private boolean copiesToHost;

        private Capture(CUDACommandQueue owner) {
            this.owner = owner;
        }

        CUDACommandQueue owner() {
            return owner;
        }

        private MemorySegment allocate(long numBytes) {
            return arena.allocate(Math.max(numBytes, 1), Long.BYTES).asSlice(0, numBytes);
        }

        private long stage(Source source, long numBytes) {
            MemorySegment staging = allocate(numBytes);
            inputs.add(new Input(source, staging));
            return staging.address();
        }

        /** Graph-owned address a captured copy of the caller's off-heap {@code address} reads. */
        long stageOffHeapInput(long address, long numBytes) {
            return stage(new OffHeapSource(address), numBytes);
        }

        /** Graph-owned address a captured copy of a Java-array range reads. */
        long stageArrayInput(Object array, ValueLayout layout, int elementOffset, int elementCount, long numBytes) {
            return stage(new ArraySource(array, layout, elementOffset, elementCount), numBytes);
        }

        /** Graph-owned address a captured copy into a Java-array range writes. */
        long stageArrayOutput(Object array, ValueLayout layout, int elementOffset, int elementCount, long numBytes) {
            MemorySegment staging = allocate(numBytes);
            outputs.add(new Output(staging, array, layout, elementOffset, elementCount));
            copiesToHost = true;
            return staging.address();
        }

        void markCopiesToHost() {
            copiesToHost = true;
        }

        private void free() {
            arena.close();
        }
    }

    private static final ThreadLocal<Capture> CAPTURE = new ThreadLocal<>();

    /**
     * New capture state for a capture {@code owner} is about to begin. It is not yet the thread's:
     * {@link #install} makes it so once the driver has begun the capture, and {@link #release}
     * frees it if the driver refused.
     */
    static Capture newCapture(CUDACommandQueue owner) {
        return new Capture(owner);
    }

    /**
     * Makes {@code capture} the capture state of the calling thread. Any state already there was
     * left by a capture that is no longer open (the caller has checked), and is freed.
     */
    static void install(Capture capture) {
        discardCapture();
        CAPTURE.set(capture);
    }

    /** The capture state of the calling thread, or {@code null} when no capture is open on it. */
    static Capture openOnThisThread() {
        return CAPTURE.get();
    }

    /** Releases the capture state of the calling thread, if any. Idempotent. */
    private static void discardCapture() {
        Capture capture = CAPTURE.get();
        CAPTURE.remove();
        if (capture != null) {
            capture.free();
        }
    }

    /** Frees capture state that was taken from the thread but not handed to a graph. */
    static void release(Capture capture) {
        capture.free();
    }

    /** Releases the capture state of the calling thread if {@code owner} began it. */
    static void discardCapture(CUDACommandQueue owner) {
        Capture capture = CAPTURE.get();
        if (capture != null && capture.owner == owner) {
            discardCapture();
        }
    }

    /**
     * Removes the capture state of the calling thread and hands it to the caller, if
     * {@code owner} began it; otherwise leaves it in place and returns {@code null}.
     */
    static Capture takeCapture(CUDACommandQueue owner) {
        Capture capture = CAPTURE.get();
        if (capture == null || capture.owner != owner) {
            return null;
        }
        CAPTURE.remove();
        return capture;
    }

    private static final int CU_EVENT_DISABLE_TIMING = 0x2;
    private static final int CUDA_ERROR_INVALID_VALUE = 1;

    private final long exec;
    private final long context;
    private final boolean copiesToHost;
    private final Capture memory;
    private long completion;

    /** The stream of a launch not yet known to have completed; 0 when there is none. */
    private long pendingStream;
    private boolean completionRecorded;
    /** Set when retirement starts: no further launch is accepted. */
    private boolean released;
    /** Set when retirement has completed: the graph, its event and its memory are gone. */
    private boolean retired;
    private boolean memoryFreed;

    private CUDAExecutionGraph(long exec, long context, boolean copiesToHost, Capture memory, long completion) {
        this.exec = exec;
        this.context = context;
        this.copiesToHost = copiesToHost;
        this.memory = memory;
        this.completion = completion;
    }

    /**
     * Takes ownership of {@code exec} and of {@code capture} only if it returns normally. When it
     * throws, both still belong to the caller.
     */
    static CUDAExecutionGraph create(long exec, long context, Capture capture) {
        boolean copiesToHost = capture != null && capture.copiesToHost;
        boolean ownsMemory = capture != null && (!capture.inputs.isEmpty() || !capture.outputs.isEmpty());
        long completion = 0;
        if (ownsMemory) {
            CUDADriverAPI.cuCtxSetCurrent(context);
            MemorySegment event = FFMSupport.scratchPointer();
            int result = CUDADriverAPI.cuEventCreate(event, CU_EVENT_DISABLE_TIMING);
            if (result != CUDADriverAPI.CUDA_SUCCESS) {
                throw new TornadoBailoutRuntimeException(CUDADriverAPI.describe("cuEventCreate(graph completion)", result));
            }
            completion = event.get(FFMSupport.C_POINTER, 0).address();
        } else if (capture != null) {
            capture.free();
        }
        return new CUDAExecutionGraph(exec, context, copiesToHost, ownsMemory ? capture : null, completion);
    }

    long exec() {
        return exec;
    }

    boolean copiesToHost() {
        return copiesToHost;
    }

    void checkLive() {
        if (released) {
            throw new TornadoBailoutRuntimeException("CUDA graph launched after it was released");
        }
    }

    /** Waits until the previous launch is done with the graph-owned memory, then refills it. */
    void beforeLaunch() {
        if (memory == null) {
            return;
        }
        awaitCompletion();
        for (Input input : memory.inputs) {
            input.source().copyTo(input.staging());
        }
    }

    /**
     * Called once the driver has accepted a launch on {@code stream}. From here the graph-owned
     * memory is in use until completion is confirmed, by the event or, if it could not be
     * recorded, by the stream.
     */
    void launched(long stream) {
        if (memory == null) {
            return;
        }
        pendingStream = stream;
        completionRecorded = CUDADriverAPI.cuEventRecord(completion, stream) == CUDADriverAPI.CUDA_SUCCESS;
    }

    /** Called after a synchronous launch has been waited for: copies results into Java arrays. */
    void completed() {
        if (memory == null) {
            return;
        }
        awaitCompletion();
        for (Output output : memory.outputs) {
            output.copyBack();
        }
    }

    private void awaitCompletion() {
        if (pendingStream == 0) {
            return;
        }
        CUDADriverAPI.cuCtxSetCurrent(context);
        int result = completionRecorded ? CUDADriverAPI.cuEventSynchronize(completion) : CUDA_ERROR_INVALID_VALUE;
        if (result != CUDADriverAPI.CUDA_SUCCESS) {
            result = CUDADriverAPI.cuStreamSynchronize(pendingStream);
        }
        if (result != CUDADriverAPI.CUDA_SUCCESS) {
            throw new TornadoBailoutRuntimeException(CUDADriverAPI.describe("completion of the previous CUDA graph launch", result));
        }
        pendingStream = 0;
    }

    /**
     * Destroys the graph and frees its memory once its last launch has completed. From the first
     * call on, no further launch is accepted. If completion cannot be confirmed, the failure is
     * thrown and the graph keeps its event, its memory and its CUgraphExec: the owner keeps the
     * graph and a later call retries. Idempotent once it has succeeded.
     */
    synchronized void retire() {
        if (retired) {
            return;
        }
        released = true;
        if (memory != null && !memoryFreed) {
            if (CUDAGraphTestHooks.take(CUDAGraphTestHooks.FAIL_RETIRE_WAITS)) {
                throw new TornadoBailoutRuntimeException("completion of the previous CUDA graph launch: injected test failure");
            }
            awaitCompletion();
            if (completion != 0) {
                CUDADriverAPI.cuEventDestroy(completion);
                completion = 0;
            }
            memory.free();
            memoryFreed = true;
        }
        CUDADriverAPI.cuGraphExecDestroy(exec);
        retired = true;
        CUDAGraphTestHooks.count(CUDAGraphTestHooks.RETIRED);
    }
}
