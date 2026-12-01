/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2023, APT Group, Department of Computer Science,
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

import static uk.ac.manchester.tornado.api.enums.TornadoExecutionStatus.COMPLETE;
import static uk.ac.manchester.tornado.runtime.common.TornadoOptions.VIRTUAL_DEVICE_ENABLED;
import static uk.ac.manchester.tornado.runtime.common.TornadoOptions.VM_USE_DEPS;
import static uk.ac.manchester.tornado.runtime.interpreter.EventLists.NO_EVENT;

import java.util.Arrays;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.tile.TileContext;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.common.TornadoEvents;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoDeviceFP64NotSupported;
import uk.ac.manchester.tornado.api.exceptions.TornadoFailureException;
import uk.ac.manchester.tornado.api.exceptions.TornadoInternalError;
import uk.ac.manchester.tornado.api.exceptions.TornadoMemoryException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.profiler.TornadoProfiler;
import uk.ac.manchester.tornado.api.runtime.TaskContextInterface;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.runtime.EmptyEvent;
import uk.ac.manchester.tornado.runtime.common.BatchConfiguration;
import uk.ac.manchester.tornado.runtime.common.ColoursTerminal;
import uk.ac.manchester.tornado.runtime.common.KernelStackFrame;
import uk.ac.manchester.tornado.runtime.common.RuntimeUtilities;
import uk.ac.manchester.tornado.runtime.common.TornadoInstalledCode;
import uk.ac.manchester.tornado.runtime.common.TornadoLogger;
import uk.ac.manchester.tornado.runtime.common.TornadoOptions;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.common.XPUDeviceBufferState;
import uk.ac.manchester.tornado.runtime.graph.TornadoExecutionContext;
import uk.ac.manchester.tornado.runtime.graph.TornadoVMBytecodeResult;
import uk.ac.manchester.tornado.runtime.graph.TornadoVMBytecodes;
import uk.ac.manchester.tornado.runtime.tasks.DataObjectState;
import uk.ac.manchester.tornado.runtime.tasks.LibraryTask;
import uk.ac.manchester.tornado.runtime.tasks.LocalObjectState;
import uk.ac.manchester.tornado.runtime.tasks.PrebuiltTask;
import uk.ac.manchester.tornado.runtime.tasks.meta.TaskDataContext;

/**
 * TornadoVMInterpreter: serves as a bytecode interpreter for TornadoVM
 * bytecodes. Also, it functions as a memory manager for various devices,
 * including GPUs and multicore processors that adhere to any of the
 * supported programming models. Additionally, it features a Just-In-Time (JIT)
 * compiler that compiles Java bytecode to OpenCL and CUDA.
 *
 * <p>
 * {@link #execute(boolean)} is a {@code switch} over {@link TornadoVMBytecodes} that hands each
 * bytecode to its own {@code handleXxx} method. Operands are read positionally from the
 * bytecode buffer, so every handler must consume all of its operands, even when it decides to do
 * nothing (warm-up, transfers-only passes, captured execution graphs).
 */
public class TornadoVMInterpreter {
    private static final Event EMPTY_EVENT = new EmptyEvent();

    private boolean useDependencies;

    private final Map<Object, Access> objectAccesses;
    private final List<Object> objects;

    private final DataObjectState[] dataObjectStates;
    private final KernelStackFrame[] kernelStackFrame;
    private final EventLists eventLists;
    private final TornadoXPUDevice interpreterDevice;
    private final TornadoInstalledCode[] installedCodes;

    private final List<Object> constants;
    private final List<SchedulableTask> taskExecutionContexts;
    private final List<SchedulableTask> localTaskList;
    /** {@link #globalToLocalTaskIndex}'s answers, -1 where not yet computed. */
    private int[] globalToLocal;
    private int globalToLocalLocalSize;
    private final TornadoExecutionContext graphExecutionContext;
    private final TornadoVMBytecodeResult bytecodeResult;
    private final InterpreterProfiler profiler;
    private double totalTime;
    private long invocations;
    private boolean finishedWarmup;

    private GridScheduler gridScheduler;

    private final Map<Object, Integer> currentBatchNumberPerObject = new HashMap<>();
    private final Map<Object, Integer> totalEvenBatchesPerObject = new HashMap<>();
    private final ExecutionGraphs executionGraphs;
    private final LibraryTaskLauncher libraryTasks;

    /**
     * The bytecodes a transfers-only pass walks past: everything that runs work or brings data
     * back. Their operands are still consumed - the reads are positional - but nothing is issued.
     */
    private static final EnumSet<TornadoVMBytecodes> SKIPPED_IN_TRANSFERS_ONLY = EnumSet.of(TornadoVMBytecodes.LAUNCH, TornadoVMBytecodes.TRANSFER_DEVICE_TO_HOST_ALWAYS,
            TornadoVMBytecodes.TRANSFER_DEVICE_TO_HOST_ALWAYS_BLOCKING, TornadoVMBytecodes.BARRIER, TornadoVMBytecodes.CUDA_GRAPH_LAUNCH, TornadoVMBytecodes.CUDA_GRAPH_BEGIN_CAPTURE,
            TornadoVMBytecodes.CUDA_GRAPH_END_CAPTURE, TornadoVMBytecodes.CUDA_GRAPH_DESTROY);

    /**
     * When set, the bytecode is walked for its data transfers only: buffers are allocated and
     * inputs are uploaded, while kernels, copy-outs and deallocations are skipped. It is how
     * {@code TornadoExecutionPlan.transferToDevice()} gets a plan's inputs onto the device
     * without running it.
     */
    private boolean transfersOnly = false;

    /** Whether this interpreter's task graph has met a device view; once set, it stays set. */
    private boolean usesDeviceViews = false;

    private final TornadoLogger logger = new TornadoLogger(this.getClass());

    /** Tasks already warned about running a {@link KernelContext} kernel without a worker grid. */
    private static final Set<String> KERNEL_CONTEXT_WITHOUT_GRID = ConcurrentHashMap.newKeySet();

    /**
     * It constructs a new TornadoVMInterpreter object.
     *
     * @param graphExecutionContext
     *     The {@link TornadoExecutionContext}
     * @param bytecodeResult
     *     The {@link TornadoVMBytecodeResult}.
     * @param timeProfiler
     *     The {@link TornadoProfiler} for time measurements.
     * @param device
     *     The {@link TornadoXPUDevice} device.
     */
    public TornadoVMInterpreter(TornadoExecutionContext graphExecutionContext, TornadoVMBytecodeResult bytecodeResult, TornadoProfiler timeProfiler, TornadoXPUDevice device) {
        this.graphExecutionContext = graphExecutionContext;
        this.bytecodeResult = bytecodeResult;

        this.interpreterDevice = Objects.requireNonNull(device, "TornadoVMInterpreter needs a device");
        this.executionGraphs = new ExecutionGraphs(interpreterDevice, graphExecutionContext);
        this.profiler = new InterpreterProfiler(timeProfiler, interpreterDevice, graphExecutionContext, executionGraphs);
        this.libraryTasks = new LibraryTaskLauncher(interpreterDevice, graphExecutionContext, profiler, executionGraphs);

        // NOTE: useDependencies is (re)computed at the start of execute() rather than latched here,
        // because plan-level withIntraPlanConcurrency() is applied after this interpreter is built.
        useDependencies = VM_USE_DEPS || isIntraPlanConcurrencyActive();
        totalTime = 0;
        invocations = 0;

        logger.debug("init an instance of a TornadoVM interpreter...");

        this.bytecodeResult.getLong(); // Skips bytes not needed

        kernelStackFrame = graphExecutionContext.getKernelStackFrame();
        eventLists = new EventLists(this.bytecodeResult.getInt(), TornadoOptions.MAX_EVENTS);

        localTaskList = graphExecutionContext.getTasksForDevice(interpreterDevice.getDeviceContext());

        installedCodes = new TornadoInstalledCode[localTaskList.size()];

        logger.debug("created %d kernelStackFrame", kernelStackFrame.length);
        logger.debug("created %d event lists", eventLists.slots());
        objectAccesses = graphExecutionContext.getObjectsAccesses();
        objects = graphExecutionContext.getObjects();
        initBatchDataStructures(graphExecutionContext);
        dataObjectStates = new DataObjectState[objects.size()];
        fetchGlobalStates();

        rewindBufferToBegin();

        constants = graphExecutionContext.getConstants();
        taskExecutionContexts = graphExecutionContext.getTasks();

        logger.debug("interpreter for device %s is ready to go", device.toString());

        this.bytecodeResult.mark();
    }

    private void initBatchDataStructures(TornadoExecutionContext context) {
        long batchSize = context.getBatchSize();
        if (batchSize != -1) {
            BatchConfiguration batchConfiguration = BatchConfiguration.computeChunkSizes(context, batchSize);
            int totalChunks = batchConfiguration.getTotalChunks();
            for (Object object : objects) {
                // Deliberately counts only the EVEN chunks: the DEALLOC after the last even chunk must
                // fire so the remainder chunk (if any) gets a fresh buffer sized to the remainder -
                // transfers use the buffer's allocated size, so reusing the even-chunk buffer would
                // overrun the host segment.
                totalEvenBatchesPerObject.put(object, totalChunks);
                currentBatchNumberPerObject.put(object, 0);
            }
        }
    }

    public void setTimeProfiler(TornadoProfiler tornadoProfiler) {
        profiler.setProfiler(tornadoProfiler);
    }

    public void fetchGlobalStates() {
        for (int i = 0; i < objects.size(); i++) {
            final Object object = objects.get(i);
            final Access access = objectAccesses.get(object);
            TornadoInternalError.guarantee(object != null, "object %d of the task-graph is null", i);
            dataObjectStates[i] = graphExecutionContext.getLocalStateObject(object, access).getDataObjectState();
        }
    }

    private void rewindBufferToBegin() {
        byte op = bytecodeResult.get();
        while (op != TornadoVMBytecodes.BEGIN.value()) {
            TornadoInternalError.guarantee(op == TornadoVMBytecodes.CONTEXT.value(), "malformed bytecode header: expected CONTEXT (0x%02x) or BEGIN (0x%02x), found 0x%02x", //
                    TornadoVMBytecodes.CONTEXT.value(), TornadoVMBytecodes.BEGIN.value(), op);
            // Each device runs its own bytecode, which opens a single context: slot 0. It is not
            // the device's index in its backend, which is non-zero for every device but the first.
            final int contextIndex = bytecodeResult.getInt();
            assert contextIndex == 0 : "context slot " + contextIndex + " in a single-context bytecode";
            logger.debug("loading context %s", interpreterDevice.toString());
            final long t0 = System.nanoTime();
            interpreterDevice.ensureLoaded(planId());
            final long t1 = System.nanoTime();
            logger.debug("loaded in %.9f s", (t1 - t0) * 1e-9);
            op = bytecodeResult.get();
        }
    }

    public void setGridScheduler(GridScheduler gridScheduler) {
        this.gridScheduler = gridScheduler;
    }

    public void printTimes() {
        System.out.printf("bc: complete %d iterations - %.9f s mean and %.9f s total%n", invocations, (totalTime / invocations), totalTime);
    }

    public void clearProfiles() {
        for (final SchedulableTask task : taskExecutionContexts) {
            task.meta().getProfiles(planId()).clear();
        }
    }

    public void dumpEvents() {
        if (!TornadoOptions.TORNADO_PROFILER) {
            logger.info("profiling and/or event dumping is not enabled");
            return;
        }

        interpreterDevice.dumpEvents(planId());
    }

    private void dumpEventProfiled(TornadoEvents eventSet, TaskDataContext meta) {
        final BitSet profiles = eventSet.getProfiles();
        for (int i = profiles.nextSetBit(0); i != -1; i = profiles.nextSetBit(i + 1)) {
            if (eventSet.getDevice() instanceof TornadoXPUDevice device) {
                final Event profile = device.resolveEvent(planId(), i);
                if (profile.getStatus() == COMPLETE) {
                    System.out.printf("task: %s %s %9d %9d %9d %9d %9d%n", device.getDeviceName(), meta.getId(), profile.getElapsedTime(), profile.getQueuedTime(), profile.getSubmitTime(), profile
                            .getStartTime(), profile.getEndTime());
                }
            } else {
                throw new TornadoRuntimeException("Cannot dump the profiled events of task %s: its device %s is not a TornadoXPUDevice".formatted(meta.getId(), eventSet.getDevice()));
            }
        }
    }

    public void dumpProfiles() {
        for (final SchedulableTask task : taskExecutionContexts) {
            final TaskDataContext meta = (TaskDataContext) task.meta();
            meta.getProfiles(planId()).forEach(eventSet -> dumpEventProfiled(eventSet, meta));
        }
    }

    public void withPreCompilation() {
        execute(true);
        finishedWarmup = true;
    }

    private boolean isMemoryLimitEnabled() {
        return graphExecutionContext.isMemoryLimited();
    }

    /**
     * Three conditions should be satisfied to allow intra-plan concurrency.
     * <ol>
     * <li> withIntraPlanConcurrency() API call</li>
     * <li>supported by backend</li>
     * <li>TaskGraph can indeed be parallelized</li>
     * </ol>
     */
    private boolean isIntraPlanConcurrencyActive() {
        return graphExecutionContext.isIntraPlanConcurrencyEnabled()
                && interpreterDevice.isIntraPlanConcurrencySupported()
                && !bytecodeResult.isSerialTaskGraph();
    }

    private Event execute(boolean isWarmup) {
        isWarmup = isWarmup || VIRTUAL_DEVICE_ENABLED;
        interpreterDevice.enableThreadSharing();

        // Push the per-plan intra-plan-concurrency setting to the backend before issuing any
        // bytecode, so transfer/launch routing (single- vs multi-stream) is decided per plan.
        interpreterDevice.setIntraPlanConcurrency(planId(), isIntraPlanConcurrencyActive());

        // Push the staged-transfer setting before the plan's ALLOCs: it also decides whether a
        // staged buffer skips the whole-segment host pin, which is settled at allocation time.
        interpreterDevice.setStagedTransfers(graphExecutionContext.isStagedTransfersEnabled());

        // The pending-launch limit for kernels launched from the device: set before any bytecode,
        // and so before a CUDA-graph capture, during which the context limit cannot be changed.
        if (graphExecutionContext.getCUDAPendingLaunchCount() > 0) {
            interpreterDevice.setDevicePendingLaunchCount(graphExecutionContext.getCUDAPendingLaunchCount());
        }

        // Recompute here (not just in the constructor): plan-level withIntraPlanConcurrency() is
        // applied after this interpreter is built, so latching it at construction misses it and the
        // dependency DAG (waitList -> cross-stream events) would never engage for concurrent plans.
        useDependencies = VM_USE_DEPS || isIntraPlanConcurrencyActive();

        // Batched plans: reset the per-object chunk counters so every execution behaves like the
        // first (per-chunk DEALLOCs stay no-ops until the last even chunk). Without this reset the
        // counters keep growing across execute() calls, so on re-execution every per-chunk DEALLOC
        // frees for real and the buffers are deallocated and reallocated on every chunk.
        if (graphExecutionContext.getBatchSize() != -1 && !isWarmup) {
            currentBatchNumberPerObject.replaceAll((object, count) -> 0);
        }

        if (isMemoryLimitEnabled() && graphExecutionContext.doesExceedExecutionPlanLimit()) {
            throw new TornadoMemoryException("""
                    The data of this execution plan does not fit in its memory limit of %s, set with \
                    TornadoExecutionPlan.withMemoryLimit(). Raise the limit, or split the data with withBatch().""" //
                    .formatted(RuntimeUtilities.humanReadableByteCount(graphExecutionContext.getExecutionPlanMemoryLimit(), false)));
        }

        final long t0 = System.nanoTime();

        eventLists.clear();

        StringBuilder logBuilder = null;
        if (TornadoOptions.LOG_BYTECODES() && !isWarmup) {
            logBuilder = new StringBuilder();
            logBuilder.append(InterpreterUtilities.debugHighLightHelper("Interpreter instance running bytecodes for: ")).append(interpreterDevice).append(InterpreterUtilities.debugHighLightHelper(
                    " Running in thread: ")).append(Thread.currentThread().getName()).append("\n");
        }

        final ExecutionState state = new ExecutionState(isWarmup, logBuilder);
        bytecodeLoop: while (bytecodeResult.hasRemaining()) {
            final byte op = bytecodeResult.get();
            final TornadoVMBytecodes bytecode = TornadoVMBytecodes.fromValue(op);
            if (transfersOnly && SKIPPED_IN_TRANSFERS_ONLY.contains(bytecode)) {
                InterpreterUtilities.skipOperands(bytecodeResult, bytecode);
                continue;
            }
            switch (bytecode) {
                case ALLOC -> handleAlloc(state);
                case DEALLOC -> handleDealloc(state);
                case TRANSFER_HOST_TO_DEVICE_ONCE -> handleTransferHostToDeviceOnce(state);
                case TRANSFER_HOST_TO_DEVICE_ALWAYS -> handleTransferHostToDeviceAlways(state);
                case TRANSFER_DEVICE_TO_HOST_ALWAYS -> handleTransferDeviceToHostAlways(state);
                case TRANSFER_DEVICE_TO_HOST_ALWAYS_BLOCKING -> handleTransferDeviceToHostAlwaysBlocking(state);
                case LAUNCH -> handleLaunch(state);
                case ADD_DEPENDENCY -> handleAddDependency(state);
                case ON_DEVICE -> handleOnDevice(state);
                case PERSIST -> handlePersist(state);
                case BARRIER -> handleBarrier(state);
                case CUDA_GRAPH_LAUNCH -> handleCudaGraphLaunch(state);
                case CUDA_GRAPH_BEGIN_CAPTURE -> handleCudaGraphBeginCapture(state);
                case CUDA_GRAPH_END_CAPTURE -> handleCudaGraphEndCapture(state);
                case CUDA_GRAPH_DESTROY -> handleCudaGraphDestroy(state);
                case END -> {
                    if (!isWarmup && TornadoOptions.LOG_BYTECODES()) {
                        logBuilder.append("bc: ").append(InterpreterUtilities.debugHighLightBC("END\n")).append("\n");
                    }
                    break bytecodeLoop;
                }
                case null, default -> throw invalidBytecode(op);
            }
        }

        Event barrier = EMPTY_EVENT;
        if (!isWarmup) {
            if (useDependencies) {
                final int event = interpreterDevice.enqueueMarker(planId());
                barrier = interpreterDevice.resolveEvent(planId(), event);
            }

            if (transfersOnly) {
                // The uploads are the whole point of this pass, so wait for them: the caller is
                // entitled to assume the data is on the device once the call returns.
                interpreterDevice.sync(planId());
            } else if (TornadoOptions.USE_VM_FLUSH) {
                interpreterDevice.flush(planId());
            }
        }

        final long t1 = System.nanoTime();
        final double elapsed = (t1 - t0) * 1e-9;
        if (!isWarmup) {
            totalTime += elapsed;
            invocations++;
        }

        if (graphExecutionContext.meta().isDebug()) {
            logger.debug("bc: complete elapsed=%.9f s (%d iterations, %.9f s mean)", elapsed, invocations, (totalTime / invocations));
        }

        bytecodeResult.reset();

        if (TornadoOptions.PRINT_BYTECODES && logBuilder != null) {
            System.out.println(logBuilder);
        }

        if (!TornadoOptions.DUMP_BYTECODES.isBlank()) {
            RuntimeUtilities.writeBytecodeToFile(logBuilder);
        }

        return barrier;
    }

    private void preCompileLaunchesInCaptureRegion() {
        int savedPosition = bytecodeResult.position();

        captureRegion: while (bytecodeResult.hasRemaining()) {
            final byte op = bytecodeResult.get();
            final TornadoVMBytecodes bytecode = TornadoVMBytecodes.fromValue(op);
            switch (bytecode) {
                case CUDA_GRAPH_END_CAPTURE -> {
                    bytecodeResult.getInt(); // graphId
                    break captureRegion;
                }
                case LAUNCH -> {
                    final int callWrapperIndex = bytecodeResult.getInt();
                    final int taskIndex = bytecodeResult.getInt();
                    final int numArgs = bytecodeResult.getInt();
                    final int eventId = bytecodeResult.getInt();
                    bytecodeResult.getLong(); // offset
                    final long batchThreads = bytecodeResult.getLong();
                    compileTaskFromBytecodeToBinary(callWrapperIndex, numArgs, eventId, taskIndex, batchThreads);
                    popArgumentsFromCall(numArgs);
                }
                case null -> throw invalidBytecode(op);
                default -> InterpreterUtilities.skipOperands(bytecodeResult, bytecode);
            }
        }

        bytecodeResult.position(savedPosition);
    }

    private void skipToAfterEndCapture(int graphId) {
        while (bytecodeResult.hasRemaining()) {
            final byte op = bytecodeResult.get();
            final TornadoVMBytecodes bytecode = TornadoVMBytecodes.fromValue(op);
            switch (bytecode) {
                case CUDA_GRAPH_END_CAPTURE -> {
                    if (bytecodeResult.getInt() == graphId) {
                        return;
                    }
                }
                case null -> throw invalidBytecode(op);
                default -> InterpreterUtilities.skipOperands(bytecodeResult, bytecode);
            }
        }
    }

    public void destroyExecutionGraphs() {
        executionGraphs.destroyAll();
    }

    private void handleAlloc(ExecutionState state) {
        final long sizeBatch = bytecodeResult.getLong();
        final int argSize = bytecodeResult.getInt();
        final int[] args = new int[argSize];
        for (int i = 0; i < argSize; i++) {
            args[i] = bytecodeResult.getInt();
        }
        if (state.warmup || executionGraphs.hasGraphs()) {
            return;
        }
        state.lastEvent = executeAlloc(state.log, args, sizeBatch);
    }

    // DEALLOC runs in a transfers-only pass too: it is a no-op for the locked buffers that hold the
    // uploaded data, and skipping it would let every task-graph of a plan hold its buffers at once -
    // enough to exhaust the device on a plan of many graphs.
    private void handleDealloc(ExecutionState state) {
        final int objectIndex = bytecodeResult.getInt();
        if (state.warmup) {
            return;
        }
        if (executionGraphs.hasGraphs()) {
            if (TornadoOptions.LOG_BYTECODES()) {
                Object object = objects.get(objectIndex);
                state.log.append("bc: ").append(InterpreterUtilities.debugHighLightNonExecBC(
                                "DEALLOC")).append(" [SKIPPED - execution graph active] ")
                        .append(object).append("\n");
            }
            return;
        }
        state.lastEvent = executeDeAlloc(state.log, objectIndex);
    }

    private void handleTransferHostToDeviceOnce(ExecutionState state) {
        final int objectIndex = bytecodeResult.getInt();
        final int eventId = bytecodeResult.getInt();
        final long offset = bytecodeResult.getLong();
        final long sizeBatch = bytecodeResult.getLong();
        final int[] waitList = readWaitList(eventId);
        if (state.warmup) {
            return;
        }
        state.lastEvent = transferHostToDeviceOnce(state.log, objectIndex, offset, eventId, sizeBatch, waitList);
    }

    private void handleTransferHostToDeviceAlways(ExecutionState state) {
        final int objectIndex = bytecodeResult.getInt();
        final int eventId = bytecodeResult.getInt();
        final long offset = bytecodeResult.getLong();
        final long sizeBatch = bytecodeResult.getLong();
        final int[] waitList = readWaitList(eventId);
        if (state.warmup) {
            return;
        }
        state.lastEvent = transferHostToDeviceAlways(state.log, objectIndex, offset, eventId, sizeBatch, waitList);
    }

    private void handleTransferDeviceToHostAlways(ExecutionState state) {
        final int objectIndex = bytecodeResult.getInt();
        final int eventId = bytecodeResult.getInt();
        final long offset = bytecodeResult.getLong();
        final long sizeBatch = bytecodeResult.getLong();
        final int[] waitList = readWaitList(eventId);
        if (state.warmup) {
            return;
        }
        state.lastEvent = transferDeviceToHost(state.log, objectIndex, offset, eventId, sizeBatch, waitList);
    }

    private void handleTransferDeviceToHostAlwaysBlocking(ExecutionState state) {
        final int objectIndex = bytecodeResult.getInt();
        final int eventId = bytecodeResult.getInt();
        final long offset = bytecodeResult.getLong();
        final long sizeBatch = bytecodeResult.getLong();
        final int[] waitList = readWaitList(eventId);
        if (state.warmup) {
            return;
        }
        transferDeviceToHostBlocking(state.log, objectIndex, offset, eventId, sizeBatch, waitList);
    }

    private void handleLaunch(ExecutionState state) {
        final int callWrapperIndex = bytecodeResult.getInt();
        final int taskIndex = bytecodeResult.getInt();
        final int numArgs = bytecodeResult.getInt();
        final int eventId = bytecodeResult.getInt();
        final long offset = bytecodeResult.getLong();
        final long batchThreads = bytecodeResult.getLong();
        XPUExecutionFrame executionFrame = compileTaskFromBytecodeToBinary(callWrapperIndex, numArgs, eventId, taskIndex, batchThreads);
        if (state.warmup) {
            popArgumentsFromCall(numArgs);
            return;
        }
        state.lastEvent = executeLaunch(state.log, numArgs, eventId, taskIndex, batchThreads, offset, executionFrame);
    }

    private void handleAddDependency(ExecutionState state) {
        final int eventList = bytecodeResult.getInt();
        if (state.warmup) {
            return;
        }
        executeDependency(state.log, state.lastEvent, eventList);
    }

    private void handleOnDevice(ExecutionState state) {
        final int objectIndex = bytecodeResult.getInt();
        final int eventId = bytecodeResult.getInt();
        if (state.warmup) {
            return;
        }
        state.lastEvent = executeOnDevice(state.log, objectIndex, eventId);
    }

    private void handlePersist(ExecutionState state) {
        final int objectIndex = bytecodeResult.getInt();
        final int eventId = bytecodeResult.getInt();
        if (state.warmup) {
            return;
        }
        state.lastEvent = executePersist(state.log, objectIndex, eventId);
    }

    private void handleBarrier(ExecutionState state) {
        final int eventId = bytecodeResult.getInt();
        if (state.warmup) {
            return;
        }
        state.lastEvent = executeBarrier(state.log, eventId);
    }

    private void handleCudaGraphLaunch(ExecutionState state) {
        final int graphId = bytecodeResult.getInt();
        if (state.warmup) {
            return;
        }
        if (executionGraphs.isCaptured(graphId)) {
            state.lastEvent = executionGraphs.launch(state.log, graphId);
        }
    }

    private void handleCudaGraphBeginCapture(ExecutionState state) {
        final int graphId = bytecodeResult.getInt();
        if (state.warmup) {
            return;
        }
        if (executionGraphs.isCaptured(graphId)) {
            // Graph already captured: skip entire capture region
            skipToAfterEndCapture(graphId);
        } else {
            // First execution: force all lazy allocations, then capture
            preCompileLaunchesInCaptureRegion();
            executionGraphs.beginCapture(state.log, graphId);
        }
    }

    private void handleCudaGraphEndCapture(ExecutionState state) {
        final int graphId = bytecodeResult.getInt();
        if (state.warmup) {
            return;
        }
        executionGraphs.endCapture(state.log, graphId);
    }

    private void handleCudaGraphDestroy(ExecutionState state) {
        final int graphId = bytecodeResult.getInt();
        if (state.warmup) {
            return;
        }
        executionGraphs.destroy(state.log, graphId);
    }

    /** The event of the last transfer in a list, or {@link EventLists#NO_EVENT} when there is none. */
    private static int lastEventOf(List<Integer> transferEvents) {
        return (transferEvents == null || transferEvents.isEmpty()) ? NO_EVENT : transferEvents.getLast();
    }

    private long planId() {
        return graphExecutionContext.getExecutionPlanId();
    }

    /** The wait-list of a dependency slot when dependencies are tracked, or {@code null}: nothing to wait on. */
    private int[] readWaitList(int eventId) {
        return useDependencies ? eventLists.waitList(eventId) : null;
    }

    /** Whether the object already has a device buffer in this interpreter's object state. */
    private boolean hasDeviceBuffer(int arg) {
        XPUDeviceBufferState state = resolveObjectState(arg);
        return state != null && state.getXPUBuffer() != null;
    }

    private boolean isPersistentObject(Object object) {
        if (graphExecutionContext == null || object == null) {
            return false;
        }
        // Plain loops: this runs for every object of every ALLOC bytecode, and a stream pipeline per
        // object allocated hundreds of MiB over a run.
        for (List<Object> taskObjects : graphExecutionContext.getPersistedTaskToObjectsMap().values()) {
            if (taskObjects != null && taskObjects.contains(object)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Counts and classifies objects in the args array by determining which objects are persistent
     * and which need to be allocated.
     *
     * @param args
     *     Array of object indices to process from the object store
     * @return Information about objects to allocate including counts of persistent and non-persistent objects
     */
    private ObjectAllocationInfo countAndClassifyObjects(int[] args) {
        // Count only persistent objects that are actually in the current args array. An object that is
        // persistent but has no device buffer yet (its producing task-graph has not executed - e.g. the
        // first frames of a pipeline that raycasts only once a model exists) still has to be allocated
        // here, otherwise the pre-allocated size lookup dereferences a null buffer.
        int persistentObjectsInArgs = 0;
        for (int arg : args) {
            Object dataObject = this.objects.get(arg);
            if (isPersistentObject(dataObject) && hasDeviceBuffer(arg)) {
                persistentObjectsInArgs++;
            }
        }

        // Calculate allocation based on non-persistent objects in args
        int objectsToAlloc = args.length - persistentObjectsInArgs;

        return new ObjectAllocationInfo(persistentObjectsInArgs, objectsToAlloc);
    }

    private int executeAlloc(StringBuilder logBuilder, int[] args, long sizeBatch) {
        // Extract the counting and classification of objects into a separate method
        ObjectAllocationInfo allocationInfo = countAndClassifyObjects(args);

        Object[] objects = new Object[allocationInfo.objectsToAlloc()];
        Access[] accesses = new Access[allocationInfo.objectsToAlloc()];
        XPUDeviceBufferState[] objectStates = new XPUDeviceBufferState[allocationInfo.objectsToAlloc()];

        int allocCounter = 0;
        long preAllocatedSizes = 0L;

        for (int arg : args) {
            Object dataObject = this.objects.get(arg);
            if (dataObject instanceof TornadoNativeArray view && view.isDeviceView()) {
                // Set before the checks: an execution they refuse still has to be rewound. These run
                // for persisted views and on backends without device views too, and they run before
                // anything is allocated. A backend's allocate() checks again for its direct callers.
                usesDeviceViews = true;
                if (sizeBatch != 0) {
                    throw new TornadoRuntimeException("A device view cannot be used in a batched task-graph: its device memory is a fixed allocation somebody else owns, "
                            + "so TornadoVM cannot split it into chunks. Bind one view per batch instead.");
                }
                interpreterDevice.checkDeviceView(view, this.objectAccesses.get(dataObject));
            }
            if (!isPersistentObject(dataObject) || !hasDeviceBuffer(arg)) {
                objects[allocCounter] = this.objects.get(arg);
                objectStates[allocCounter] = resolveObjectState(arg);
                accesses[allocCounter] = this.objectAccesses.get(objects[allocCounter]);
                LocalObjectState localState = graphExecutionContext.getLocalStateObject(objects[allocCounter], accesses[allocCounter]);
                objectStates[allocCounter].setTransferredEveryExecution(localState.isStreamIn() || localState.isStreamOut());
                objectStates[allocCounter].setUnifiedMemory(localState.isUnifiedMemory());
                if (localState.isUnifiedMemory()) {
                    if (sizeBatch != 0) {
                        throw new TornadoRuntimeException("consumeFromUnifiedMemory does not support memory chunking");
                    }
                    if (!objectStates[allocCounter].hasObjectBuffer()) {
                        interpreterDevice.checkOnUnifiedMemory(dataObject);
                    }
                }
                allocCounter++;
            } else {
                XPUDeviceBufferState state = resolveObjectState(arg);
                preAllocatedSizes += state.getXPUBuffer().getAllocatedSize();
            }
        }

        // total size of objects pre-allocated and current allocation
        long allocationSize = interpreterDevice.allocateObjects(objects, sizeBatch, objectStates, accesses);
        long allocationsTotalSize = allocationSize + preAllocatedSizes;
        for (XPUDeviceBufferState state : objectStates) {
            if (state.isUnifiedMemory()) {
                state.setLockBuffer(true);
            }
        }
        increaseBatchNumber(sizeBatch);

        // Re-establish the buffer-reuse lock on (re)allocation. Locking otherwise happens only
        // once, when the task graph is built - so a SECOND execution plan created from the same
        // ImmutableTaskGraph (the first plan's close() unlocked the shared object states) would
        // run with unlocked buffers: every per-execution DEALLOC frees for real, resetting the
        // buffer contents, and every TRANSFER_HOST_TO_DEVICE_ONCE re-uploads on each execution.
        if (TornadoOptions.isReusedBuffersEnabled()) {
            for (XPUDeviceBufferState objectState : objectStates) {
                objectState.setLockBuffer(true);
            }
        }

        // Dump printing after object allocation, so the XPU-Buffer is created,
        // and we can query the size without having to use Java type analysis
        // to obtain the size at this point. 
        if (TornadoOptions.LOG_BYTECODES()) {
            int objIndex = 0;
            for (XPUDeviceBufferState state : objectStates) {
                long size = state.getXPUBuffer().size();
                if (!state.isBufferReused()) {
                    logBuilder.append(executionGraphs.logIndent());
                    DebugInterpreter.logAllocObject(objects[objIndex], interpreterDevice, size, sizeBatch, logBuilder);
                }
                objIndex++;
            }
        }

        graphExecutionContext.setCurrentDeviceMemoryUsage(allocationsTotalSize);

        profiler.accountAllocations(objectStates, allocationSize);
        return NO_EVENT;
    }

    private void increaseBatchNumber(long sizeBatch) {
        if (sizeBatch != 0) {
            for (Object object : objects) {
                int previousBatch = currentBatchNumberPerObject.get(object);
                currentBatchNumberPerObject.replace(object, previousBatch, ++previousBatch);
            }
        }
    }

    private int executeDeAlloc(StringBuilder tornadoVMBytecodeList, final int objectIndex) {
        Object object = objects.get(objectIndex);

        // Fast path for buffer reuse (the default): a locked buffer is never freed, so there is nothing
        // to do here. Taking it early skips the batch bookkeeping and the synchronized device call, both
        // of which are paid once per object per execution - dominant for plans made of many small graphs.
        if (resolveObjectState(objectIndex).isLockedBuffer()) {
            if (TornadoOptions.LOG_BYTECODES() && isNotObjectAtomic(object)) {
                DebugInterpreter.logDeallocObject(object, interpreterDevice, tornadoVMBytecodeList, false);
            }
            return NO_EVENT;
        }

        if (!currentBatchNumberPerObject.isEmpty() && !totalEvenBatchesPerObject.isEmpty()) {
            int currentBatchNumber = currentBatchNumberPerObject.get(object);
            int totalNumberOfBatches = totalEvenBatchesPerObject.get(object);

            if (currentBatchNumber < totalNumberOfBatches) {
                return NO_EVENT;
            }
        }

        final XPUDeviceBufferState objectState = resolveObjectState(objectIndex);
        long spaceDeallocated = interpreterDevice.deallocate(objectState);
        // Update current device area use
        if (TornadoOptions.LOG_BYTECODES() && isNotObjectAtomic(object)) {
            boolean materializeDealloc = spaceDeallocated != 0;
            DebugInterpreter.logDeallocObject(object, interpreterDevice, tornadoVMBytecodeList, materializeDealloc);
        }
        graphExecutionContext.setCurrentDeviceMemoryUsage(graphExecutionContext.getCurrentDeviceMemoryUsage() - spaceDeallocated);
        return NO_EVENT;
    }

    private int executeOnDevice(StringBuilder logBuilder, final int objectIndex, final int eventId) {
        Object object = objects.get(objectIndex);
        if (TornadoOptions.LOG_BYTECODES()) {
            DebugInterpreter.logOnDeviceObject(object, interpreterDevice, logBuilder);
        }
        eventLists.rewind(eventId);
        return NO_EVENT;
    }

    private int executePersist(StringBuilder logBuilder, final int objectIndex, final int eventId) {
        Object object = objects.get(objectIndex);
        if (TornadoOptions.LOG_BYTECODES()) {
            DebugInterpreter.logPersistedObject(object, interpreterDevice, logBuilder);
        }
        eventLists.rewind(eventId);
        return NO_EVENT;
    }

    private int transferHostToDeviceOnce(StringBuilder logBuilder, final int objectIndex, final long offset, final int eventId, final long sizeBatch, final int[] eventWaitList) {
        Object object = objects.get(objectIndex);

        if (isHostOnlyContext(object)) {
            return NO_EVENT;
        }

        final XPUDeviceBufferState objectState = resolveObjectState(objectIndex);

        // We need to stream-in when using batches, because the whole data is not copied
        List<Integer> allEvents;
        if (sizeBatch > 0) {
            allEvents = interpreterDevice.streamIn(planId(), object, sizeBatch, offset, objectState, eventWaitList);
        } else {
            allEvents = interpreterDevice.ensurePresent(planId(), object, objectState, eventWaitList, sizeBatch, offset);
        }
        eventLists.rewind(eventId);

        if (TornadoOptions.LOG_BYTECODES() && isNotObjectAtomic(object)) {
            long sizeObject = objectState.getXPUBuffer().size();
            logBuilder.append(executionGraphs.logIndent());
            DebugInterpreter.logTransferToDeviceOnce(allEvents, object, interpreterDevice, sizeObject, sizeBatch, offset, eventId, logBuilder);
        }

        profiler.accountCopyIn(allEvents, objectState);
        return lastEventOf(allEvents);
    }

    private int transferHostToDeviceAlways(StringBuilder logBuilder, final int objectIndex, final long offset, final int eventId, final long sizeBatch, final int[] eventWaitList) {
        Object object = objects.get(objectIndex);

        if (isHostOnlyContext(object)) {
            return NO_EVENT;
        }

        final XPUDeviceBufferState objectState = resolveObjectState(objectIndex);
        List<Integer> allEvents = interpreterDevice.streamIn(planId(), object, sizeBatch, offset, objectState, eventWaitList);

        eventLists.rewind(eventId);

        if (TornadoOptions.LOG_BYTECODES() && isNotObjectAtomic(object)) {
            long sizeObject = objectState.getXPUBuffer().size();
            logBuilder.append(executionGraphs.logIndent());
            DebugInterpreter.logTransferToDeviceAlways(object, interpreterDevice, sizeObject, sizeBatch, offset, eventId, logBuilder);
        }

        profiler.accountCopyIn(allEvents, objectState);
        return lastEventOf(allEvents);
    }

    private int transferDeviceToHost(StringBuilder logBuilder, final int objectIndex, final long offset, final int eventId, final long sizeBatch, final int[] eventWaitList) {
        Object object = objects.get(objectIndex);

        if (isHostOnlyContext(object)) {
            return NO_EVENT;
        }

        final XPUDeviceBufferState objectState = resolveObjectState(objectIndex);
        if (TornadoOptions.LOG_BYTECODES()) {
            long sizeObject = objectState.getXPUBuffer().size();
            logBuilder.append(executionGraphs.logIndent());
            DebugInterpreter.logTransferToHostAlways(object, interpreterDevice, sizeObject, sizeBatch, offset, eventId, logBuilder);
        }

        // TRANSFER_DEVICE_TO_HOST_ALWAYS is the non-terminal copy-out: the graph compiler patches
        // only the last one into TRANSFER_DEVICE_TO_HOST_ALWAYS_BLOCKING, which - together with the
        // sync in TornadoTaskGraph.waitOn() - is what makes the outputs visible when execute()
        // returns. Reading synchronously here as well makes every intermediate copy-out its own
        // host wait for no benefit, so this takes the asynchronous read whenever the blocking
        // variant is not doing something extra: it also covers atomics, under-demand partial
        // copies and batch chunks, none of which enqueueRead supports.
        final boolean canReadAsync = objectState.getXPUBuffer().supportsAsyncRead() //
                && !objectState.isAtomicRegionPresent() //
                && objectState.getPartialCopySize() == 0 //
                && sizeBatch <= 0;

        int readEvent = canReadAsync
                ? interpreterDevice.streamOut(planId(), object, offset, objectState, eventWaitList)
                : interpreterDevice.streamOutBlocking(planId(), object, offset, objectState, eventWaitList);

        eventLists.rewind(eventId);
        profiler.accountCopyOut(readEvent, objectState);
        return readEvent;
    }

    private void transferDeviceToHostBlocking(StringBuilder logBuilder, final int objectIndex, final long offset, final int eventId, final long sizeBatch, final int[] eventWaitList) {

        Object object = objects.get(objectIndex);

        if (isHostOnlyContext(object)) {
            return;
        }

        final XPUDeviceBufferState objectState = resolveObjectState(objectIndex);
        if (TornadoOptions.LOG_BYTECODES()) {
            long sizeOfObject = objectState.getXPUBuffer().size();
            logBuilder.append(executionGraphs.logIndent());
            DebugInterpreter.logTransferToHostAlwaysBlocking(object, interpreterDevice, logBuilder, sizeOfObject, sizeBatch, offset, eventId);
        }
        final int readEvent = interpreterDevice.streamOutBlocking(planId(), object, offset, objectState, eventWaitList);
        profiler.accountCopyOut(readEvent, objectState);
        eventLists.rewind(eventId);
    }

    private boolean isRecompilationNeededForLastBatch(int taskIndex, SchedulableTask task, long batchThreads) {
        return (!shouldCompile(installedCodes[globalToLocalTaskIndex(taskIndex)]) && task.getBatchThreads() != 0 && task.getBatchThreads() != batchThreads);
    }

    private boolean currentBatchUsesThreadId(int currentBatch, boolean indexInWrite) {
        return (currentBatch > 0 && indexInWrite);
    }

    private void updateBatchThreads(SchedulableTask task, long batchThreads, boolean indexInWrite, int currentBatch) {
        // Set the batch size in the task information
        task.setBatchThreads(batchThreads);

        // The batch size is only set once. This is because, for the calculations of the
        // offset to be correct, we need to propagate the initial batch size, not the size
        // of the remaining chunk, if the batches are uneven.
        if (task.getBatchSize() == 0 && indexInWrite) {
            task.setBatchSize(batchThreads);
        }

        if (batchThreads != 0) {
            task.setBatchNumber(currentBatch);
        }
    }

    private void updateMeta(TaskContextInterface meta) {
        meta.setPrintKernelFlag(graphExecutionContext.meta().isPrintKernelEnabled());
        meta.setStrictFloatingPoint(graphExecutionContext.meta().isStrictFloatingPoint());
        meta.setDynamicShapes(graphExecutionContext.meta().isDynamicShapes());
        // Every backend, not just OpenCL. withCompilerFlags() writes into the execution
        // context's meta, and each backend's code cache reads the *task's* meta -- so a flag
        // that is not copied down here never reaches the compiler. OCLCodeCache was the only
        // one being served; CUDACodeCache and MetalCodeCache read the same way and got nothing,
        // which made withCompilerFlags(CUDA, ...) and withCompilerFlags(METAL, ...) silently
        // do nothing at all. Looping over the backends keeps that from recurring when one is
        // added.
        for (TornadoVMBackendType backendType : TornadoVMBackendType.values()) {
            String compilerFlags = graphExecutionContext.meta().getCompilerFlags(backendType);
            if (compilerFlags != null) {
                meta.setCompilerFlags(backendType, compilerFlags);
            }
        }
    }

    private XPUExecutionFrame compileTaskFromBytecodeToBinary(final int callWrapperIndex, final int numArgs, final int eventId, final int taskIndex, final long batchThreads) {

        if (interpreterDevice.getDeviceContext().wasReset(planId()) && finishedWarmup) {
            throw new TornadoFailureException("reset() was called after warmup() on device %s (plan %d): warm the plan up again after resetting the device".formatted(interpreterDevice, planId()));
        }

        boolean redeployOnDevice = graphExecutionContext.redeployOnDevice();

        final int[] waitList = readWaitList(eventId);
        final SchedulableTask task = taskExecutionContexts.get(taskIndex);

        if (task instanceof LibraryTask libraryTask) {
            // Library tasks are dispatched to a native library at launch time;
            // there is nothing to compile and no kernel stack frame is needed.
            // The native context (e.g., cuBLAS handle + workspace) is created
            // eagerly here: this method also runs in the pre-compile pass before
            // CUDA graph capture starts, and native handle creation allocates
            // device memory, which is illegal inside a capture region.
            libraryTasks.prepare(libraryTask);
            return new XPUExecutionFrame(null, waitList);
        }

        final KernelStackFrame kernelStackFrame = resolveCallWrapper(callWrapperIndex, numArgs, this.kernelStackFrame, interpreterDevice, redeployOnDevice);

        int currentBatch = task.getBatchNumber();
        TaskContextInterface meta = task.meta();
        updateMeta(meta);

        boolean indexInWrite = interpreterDevice.loopIndexInWrite(task);
        // Check if a different batch size was used for the same kernel or
        // if the loop index is written in the output buffer, and we are not in the first batch.
        // If any is true, then the kernel needs to be recompiled.
        if (isRecompilationNeededForLastBatch(taskIndex, task, batchThreads) || currentBatchUsesThreadId(currentBatch, indexInWrite)) {
            task.forceCompilation();
            installedCodes[globalToLocalTaskIndex(taskIndex)].invalidate();
        }

        updateBatchThreads(task, batchThreads, indexInWrite, currentBatch);

        task.enableDefaultThreadScheduler(graphExecutionContext.useDefaultThreadScheduler());

        if (gridScheduler != null && gridScheduler.get(task.getId()) != null) {
            task.setUseGridScheduler(true);
            task.setGridScheduler(gridScheduler);
        }

        profiler.registerTask(task);

        if (shouldCompile(installedCodes[globalToLocalTaskIndex(taskIndex)])) {
            task.setDevice(interpreterDevice);
            try {
                task.attachProfiler(profiler.profiler());
                if (taskIndex == (taskExecutionContexts.size() - 1)) {
                    // If it is the last task within the task-schedule or doUpdate is true -> we
                    // force compilation.
                    task.forceCompilation();
                }

                installedCodes[globalToLocalTaskIndex(taskIndex)] = interpreterDevice.installCode(planId(), task);
                profiler.registerPrebuiltTask(task);
                // After the compilation has been completed, increment
                // the batch number of the task and update it.
                if (indexInWrite && batchThreads != 0) {
                    task.setBatchNumber(++currentBatch);
                }
            } catch (TornadoBailoutRuntimeException e) {
                throw new TornadoBailoutRuntimeException("Unable to compile task %s for %s: %s".formatted(task.getFullName(), interpreterDevice, e.getMessage()), e);
            } catch (TornadoDeviceFP64NotSupported e) {
                throw e;
            } catch (InternalError e) {
                // The bailout's constructor takes an Exception: attach the Error with initCause.
                final TornadoBailoutRuntimeException bailout = new TornadoBailoutRuntimeException("Internal error while compiling task %s for %s: %s".formatted(task.getFullName(),
                        interpreterDevice, e));
                bailout.initCause(e);
                throw bailout;
            }
        }
        return new XPUExecutionFrame(kernelStackFrame, waitList);
    }

    /** Skips the arguments of a LAUNCH: one (PUSH_*_ARGUMENT opcode, index) pair each. */
    private void popArgumentsFromCall(int numArgs) {
        bytecodeResult.position(bytecodeResult.position() + numArgs * InterpreterUtilities.ARGUMENT_BYTES);
    }

    private int executeLaunch(StringBuilder logBuilder, final int numArgs, final int eventId, final int taskIndex, final long batchThreads, final long offset, XPUExecutionFrame executionFrame) {

        final SchedulableTask task = taskExecutionContexts.get(taskIndex);

        if (task instanceof LibraryTask libraryTask) {
            return executeLibraryLaunch(logBuilder, libraryTask, numArgs, eventId, batchThreads, executionFrame.waitList());
        }

        final KernelStackFrame stackFrame = executionFrame.stackFrame();
        final int[] waitList = executionFrame.waitList();

        if (installedCodes[globalToLocalTaskIndex(taskIndex)] == null) {
            // After warming-up, it is possible to get a null pointer in the task-cache due
            // to lazy compilation. In that case, we check again the code cache.
            installedCodes[globalToLocalTaskIndex(taskIndex)] = interpreterDevice.getCodeFromCache(planId(), task);
        }

        final TornadoInstalledCode installedCode = installedCodes[globalToLocalTaskIndex(taskIndex)];

        if (installedCode == null) {
            throw new TornadoBailoutRuntimeException("""
                    No compiled code for task %s on %s: the code generator produced none and the code cache has no entry \
                    for it. Run with --debug to see why the compilation produced nothing.""".formatted(task.getId(), interpreterDevice));
        }

        int[] atomicsArray;

        atomicsArray = (task instanceof PrebuiltTask prebuiltTask) ? prebuiltTask.getAtomics() : interpreterDevice.checkAtomicsForTask(task);

        HashMap<Integer, Integer> threadDeploy = new HashMap<>();
        if (gridScheduler != null && gridScheduler.get(task.getId()) != null) {
            WorkerGrid workerGrid = gridScheduler.get(task.getId());
            long[] global = workerGrid.getGlobalWork();
            int i = 0;
            for (long maxThread : global) {
                threadDeploy.put(i++, (int) maxThread);
            }
        }
        stackFrame.reset();
        stackFrame.setKernelContext(threadDeploy);

        XPUBuffer bufferAtomics = null;

        for (int i = 0; i < numArgs; i++) {
            final byte argType = bytecodeResult.get();
            final int argIndex = bytecodeResult.getInt();

            if (argType == TornadoVMBytecodes.PUSH_CONSTANT_ARGUMENT.value()) {
                // Add a constant argument
                stackFrame.addCallArgument(constants.get(argIndex), false);
            } else if (argType == TornadoVMBytecodes.PUSH_REFERENCE_ARGUMENT.value()) {

                if (isHostOnlyContext(objects.get(argIndex))) {
                    if (objects.get(argIndex) instanceof KernelContext && threadDeploy.isEmpty() && launchesOneThread(task)) {
                        warnKernelContextWithoutGrid(task.getId());
                    }
                    // Mark a kernel context
                    stackFrame.addCallArgument(new KernelStackFrame.KernelContextArgument(), false);
                    continue;
                }

                final DataObjectState globalState = resolveGlobalObjectState(argIndex);
                final XPUDeviceBufferState objectState = globalState.getDeviceBufferState(interpreterDevice);
                if (!isObjectInAtomicRegion(objectState, interpreterDevice, task)) {
                    // Add a reference (arrays, vector types, panama regions)
                    stackFrame.addCallArgument(objectState.getXPUBuffer().kernelArgument(), true);
                } else {
                    // Add the atomic buffer
                    atomicsArray = interpreterDevice.updateAtomicRegionAndObjectState(task, atomicsArray, i, objects.get(argIndex), objectState);
                }

            } else {
                throw invalidArgument(task, i, argType);
            }
        }

        if (atomicsArray != null) {
            bufferAtomics = interpreterDevice.createOrReuseAtomicsBuffer(atomicsArray, Access.READ_WRITE);
            List<Integer> allEvents = bufferAtomics.enqueueWrite(planId(), null, 0, 0, null, false);
            profiler.accountAtomicsUpload(allEvents);
            if (TornadoOptions.LOG_BYTECODES()) {
                logBuilder.append(executionGraphs.logIndent());
                DebugInterpreter.logStreamInAtomic(bufferAtomics, interpreterDevice, eventId, logBuilder);

            }
        }

        if (TornadoOptions.LOG_BYTECODES()) {
            logBuilder.append(executionGraphs.logIndent());
            DebugInterpreter.logLaunchTask(task, interpreterDevice, batchThreads, offset, eventId, logBuilder);
            DebugInterpreter.logDeviceLaunches(installedCode.getDeviceLaunchTree(), executionGraphs.logIndent(), logBuilder);
        }

        if (task.meta() instanceof TaskDataContext dataContext) {
            // We attach the profiler information, grid information and global threads
            dataContext.attachProfiler(profiler.profiler());
            dataContext.setGridScheduler(gridScheduler);
            dataContext.setThreadInfoEnabled(graphExecutionContext.meta().isThreadInfoEnabled());

            try {
                int lastEvent = useDependencies
                        ? installedCode.launchWithDependencies(planId(), stackFrame, bufferAtomics, dataContext, batchThreads, waitList)
                        : installedCode.launchWithoutDependencies(planId(), stackFrame, bufferAtomics, dataContext, batchThreads);

                eventLists.rewind(eventId);
                return lastEvent;

            } catch (Exception e) {
                if (TornadoOptions.DEBUG) {
                    e.printStackTrace();
                }
                throw new TornadoBailoutRuntimeException("Kernel launch failed for task %s on %s: %s".formatted(task.getId(), interpreterDevice, e), e);
            }
        } else {
            throw new TornadoRuntimeException("Cannot launch task %s: its metadata is a %s, not a TaskDataContext".formatted(task.getId(), task.meta().getClass().getName()));
        }
    }

    private int executeLibraryLaunch(StringBuilder logBuilder, LibraryTask task, final int numArgs, final int eventId, final long batchThreads, int[] waitList) {
        final LibraryTaskLauncher.Arguments arguments = LibraryTaskLauncher.Arguments.of(numArgs);
        for (int i = 0; i < numArgs; i++) {
            final byte argType = bytecodeResult.get();
            final int argIndex = bytecodeResult.getInt();
            if (argType == TornadoVMBytecodes.PUSH_CONSTANT_ARGUMENT.value()) {
                arguments.callArgs()[i] = constants.get(argIndex);
            } else if (argType == TornadoVMBytecodes.PUSH_REFERENCE_ARGUMENT.value()) {
                arguments.callArgs()[i] = objects.get(argIndex);
                // First data element past the array header, as the backend exposes it to native libraries
                final XPUBuffer buffer = resolveObjectState(argIndex).getXPUBuffer();
                arguments.devicePointers()[i] = buffer.libraryAddress();
                arguments.nativeBuffers()[i] = buffer.toBuffer();
                arguments.nativeOffsets()[i] = buffer.libraryOffset();
                arguments.isReference()[i] = true;
            } else {
                throw invalidArgument(task, i, argType);
            }
        }
        final int lastEvent = libraryTasks.launch(logBuilder, task, arguments, eventId, batchThreads, waitList, useDependencies);
        eventLists.rewind(eventId);
        return lastEvent;
    }

    /**
     * ADD_DEPENDENCY: appends the event of the operation just issued to the wait-list of
     * dependency slot {@code eventId}, which the next operation naming the slot waits on. Skipped
     * when dependencies are not tracked, or when the operation issued no event.
     */
    private void executeDependency(StringBuilder logBuilder, int lastEvent, int eventId) {
        if (useDependencies && lastEvent != NO_EVENT) {
            if (TornadoOptions.LOG_BYTECODES()) {
                DebugInterpreter.logAddDependency(lastEvent, eventId, logBuilder);
            }
            eventLists.append(eventId, lastEvent);
        }
    }

    private int executeBarrier(StringBuilder logBuilder, int eventId) {
        if (TornadoOptions.LOG_BYTECODES()) {
            DebugInterpreter.logBarrier(eventId, logBuilder);
        }

        // A marker without a wait-list: events created during a CUDA-graph capture are invalid
        // for host synchronisation, and cuStreamSynchronize after cuGraphLaunch already waits
        // for the graph to complete. The wait-list is still decoded by handleBarrier.
        final int lastEvent = interpreterDevice.enqueueMarker(planId());
        eventLists.rewind(eventId);
        return lastEvent;
    }

    /**
     * The failure for an opcode the interpreter cannot run where it stands: not a
     * {@link TornadoVMBytecodes} value at all (corrupt bytecode, or written by a different
     * version of the graph compiler), or a known one that only appears elsewhere, such as an
     * argument opcode outside a LAUNCH. Returned rather than thrown, so that call sites read
     * {@code throw invalidBytecode(op)}.
     */
    private TornadoRuntimeException invalidBytecode(byte op) {
        // The opcode has already been read.
        final int offset = bytecodeResult.position() - 1;
        final TornadoVMBytecodes known = TornadoVMBytecodes.fromValue(op);
        final String what = known == null ? "Unknown TornadoVM bytecode 0x%02x".formatted(op) : "Unexpected TornadoVM bytecode %s (0x%02x)".formatted(known, op);
        return new TornadoRuntimeException("%s at offset %d (device %s, plan %d)".formatted(what, offset, interpreterDevice, planId()));
    }

    /** The failure for a LAUNCH argument that is neither a constant nor a reference. */
    private static RuntimeException invalidArgument(SchedulableTask task, int position, byte argType) {
        return TornadoInternalError.shouldNotReachHere("argument %d of task %s has opcode 0x%02x; expected PUSH_CONSTANT_ARGUMENT (0x%02x) or PUSH_REFERENCE_ARGUMENT (0x%02x)", position, task
                .getId(), argType, TornadoVMBytecodes.PUSH_CONSTANT_ARGUMENT.value(), TornadoVMBytecodes.PUSH_REFERENCE_ARGUMENT.value());
    }

    private XPUDeviceBufferState resolveObjectState(int index) {
        return dataObjectStates[index].getDeviceBufferState(interpreterDevice);
    }

    /**
     * Whether the task launches on a single thread: compiled as a sequential task, with no global
     * work size set for it (the {@code <task>.global.dims} option sets one).
     */
    private static boolean launchesOneThread(SchedulableTask task) {
        if (task.meta() instanceof TaskDataContext meta) {
            long[] global = meta.getGlobalWork();
            return !meta.isParallel() && (global == null || global.length == 0);
        }
        return false;
    }

    /**
     * A {@link KernelContext} kernel launched on a single thread without a worker grid: every
     * thread index it reads is 0, so a kernel written for one thread a row or element processes one
     * of them and leaves the rest of its output untouched, with no error. This is almost always a
     * grid missing from the execution plan's {@link GridScheduler}, often a task added or renamed
     * after the grids were set up, so it is reported once a task.
     *
     * <p>
     * Printed rather than sent to {@link TornadoLogger}: the logger is silent unless the debug
     * mode is on ({@code --debug}), and this warning is the only sign of results that are wrong.
     */
    private static void warnKernelContextWithoutGrid(String taskId) {
        if (KERNEL_CONTEXT_WITHOUT_GRID.add(taskId)) {
            System.out.println(ColoursTerminal.RED + "WARNING: task " + taskId + " takes a KernelContext but the execution plan has no WorkerGrid for it, so it runs on one thread. "
                    + "Add one with GridScheduler.addWorkerGrid(\"" + taskId + "\", ...) and TornadoExecutionPlan.withGridScheduler." + ColoursTerminal.RESET);
        }
    }

    /**
     * Contexts that exist only on the host: they are intrinsified by the backend and have no
     * device representation, so they must neither be allocated a device buffer nor consume a
     * kernel argument slot. A TileContext is host-only for exactly the same reason a
     * KernelContext is, and missing it here is silent: the generated kernel drops the parameter
     * while the launch still pushes one, so every later argument shifts by a slot and the kernel
     * reads the wrong pointers.
     */
    private boolean isHostOnlyContext(Object object) {
        return (object instanceof KernelContext) || (object instanceof TileContext);
    }

    private boolean isNotObjectAtomic(Object object) {
        return !(object instanceof AtomicInteger);
    }

    private KernelStackFrame resolveCallWrapper(int index, int numArgs, KernelStackFrame[] kernelStackFrame, TornadoXPUDevice device, boolean redeployOnDevice) {
        if (graphExecutionContext.meta().isDebug() && redeployOnDevice) {
            logger.debug("Recompiling task on device " + device);
        }
        if (kernelStackFrame[index] == null || !kernelStackFrame[index].isValid() || redeployOnDevice) {
            kernelStackFrame[index] = device.createKernelStackFrame(planId(), numArgs, Access.NONE);
        }
        return kernelStackFrame[index];
    }

    private boolean shouldCompile(TornadoInstalledCode installedCode) {
        return installedCode == null || !installedCode.isValid();
    }

    /**
     * Maps a task's index in the graph to its index among this device's tasks, or 0 when the task
     * is not one of them. Called several times per launch, so the linear {@code indexOf} runs once
     * per task: with hundreds of tasks it was quadratic in the plan size.
     */
    private int globalToLocalTaskIndex(int taskIndex) {
        int[] map = globalToLocal;
        if (map == null || map.length != taskExecutionContexts.size() || globalToLocalLocalSize != localTaskList.size()) {
            map = new int[taskExecutionContexts.size()];
            Arrays.fill(map, -1);
            globalToLocal = map;
            globalToLocalLocalSize = localTaskList.size();
        }
        if (map[taskIndex] < 0) {
            int local = localTaskList.indexOf(taskExecutionContexts.get(taskIndex));
            map[taskIndex] = local == -1 ? 0 : local;
        }
        return map[taskIndex];
    }

    private DataObjectState resolveGlobalObjectState(int index) {
        return dataObjectStates[index];
    }

    private boolean isObjectInAtomicRegion(XPUDeviceBufferState objectState, TornadoXPUDevice device, SchedulableTask task) {
        return objectState.isAtomicRegionPresent() && device.checkAtomicsParametersForTask(task);
    }

    public void compile() {
        execute(true);
    }

    public Event execute() {
        final Event barrier;
        try {
            barrier = execute(false);
        } catch (RuntimeException | Error e) {
            executionGraphs.abortAfterFailure(e);
            finishDeviceViewsAfterFailure(e);
            throw e;
        }
        if (usesDeviceViews) {
            // Here rather than in flush() or sync(): those depend on options and on batching, and the
            // device's queues are per thread, so this has to run on the thread that launched the work.
            interpreterDevice.finishDeviceViewWork(planId());
        }
        return barrier;
    }

    /**
     * Rewinds the bytecodes, so that the plan can run again once the view is rebound, and waits for
     * the work launched before the failure, so that the caller can free a borrowed buffer as soon as
     * the failure reaches it. A failure of the wait is attached to the execution's failure as a
     * suppressed exception, so the execution's failure is the one reported.
     */
    private void finishDeviceViewsAfterFailure(Throwable failure) {
        if (!usesDeviceViews) {
            return;
        }
        bytecodeResult.reset();
        try {
            interpreterDevice.finishDeviceViewWork(planId());
        } catch (RuntimeException | Error cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
    }

    /**
     * Allocates this interpreter's buffers and uploads the task-graph's inputs, without running
     * any task. The transfers are complete when this returns.
     */
    public void transferDataToDevice() {
        transfersOnly = true;
        try {
            execute(false);
        } catch (RuntimeException | Error e) {
            if (usesDeviceViews) {
                bytecodeResult.reset();
            }
            throw e;
        } finally {
            transfersOnly = false;
        }
    }

    public void clearInstalledCode() {
        Arrays.fill(installedCodes, null);
    }

    /**
     * Container class that holds information about object allocation counts.
     * Used to track the number of persistent objects and the number of objects
     * that need to be allocated.
     *
     * @param persistentObjectCount
     *     Number of persistent objects that don't need allocation
     * @param objectsToAlloc
     *     Number of objects that need to be allocated
     */
    private record ObjectAllocationInfo(int persistentObjectCount, int objectsToAlloc) {
    }

    /** What one walk over the bytecode carries from one bytecode to the next. */
    private static final class ExecutionState {
        /** A warm-up pass compiles the tasks and issues nothing to the device. */
        final boolean warmup;
        /** The bytecode log; {@code null} when bytecodes are not logged and in a warm-up pass. */
        final StringBuilder log;
        /**
         * The event of the last operation issued, or {@link EventLists#NO_EVENT}. The ADD_DEPENDENCY that
         * follows an operation appends it to a dependency slot's wait-list, which is handed to
         * the next operation that waits on that slot. It is a CUDAEventPool index in
         * single-stream mode, and a global event-registry id in multi-stream mode.
         */
        int lastEvent = NO_EVENT;

        ExecutionState(boolean warmup, StringBuilder log) {
            this.warmup = warmup;
            this.log = log;
        }
    }

    /**
     * What a LAUNCH needs from its compile step: the kernel's stack frame ({@code null} for a
     * library task) and the wait-list of its dependency slot.
     */
    private record XPUExecutionFrame(KernelStackFrame stackFrame, int[] waitList) {
    }
}
