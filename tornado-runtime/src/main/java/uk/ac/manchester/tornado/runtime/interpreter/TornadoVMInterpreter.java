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

import java.util.Arrays;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.tile.TileContext;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor;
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
import uk.ac.manchester.tornado.api.profiler.ProfilerType;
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
import uk.ac.manchester.tornado.runtime.library.LibraryRegistry;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryInvocation;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;
import uk.ac.manchester.tornado.runtime.profiler.TimeProfiler;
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
 */
public class TornadoVMInterpreter {
    private static final Event EMPTY_EVENT = new EmptyEvent();

    private static final int MAX_EVENTS = TornadoOptions.MAX_EVENTS;
    private boolean useDependencies;

    private final HashMap<Object, Access> objectAccesses;
    private final List<Object> objects;

    private final DataObjectState[] dataObjectStates;
    private final KernelStackFrame[] kernelStackFrame;
    private final int[][] events;
    private final int[] eventsIndexes;
    /**
     * Number of leading entries of each wait-list row that have been written since the row was
     * last cleared. Everything past this mark is still -1, so only the prefix has to be cleared
     * between executions.
     */
    private final int[] eventsWrittenPrefix;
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
    private TornadoProfiler timeProfiler;
    private double totalTime;
    private long invocations;
    private boolean finishedWarmup;

    private GridScheduler gridScheduler;

    private HashMap<Object, Integer> currentBatchNumberPerObject = new HashMap<>();
    private HashMap<Object, Integer> totalEvenBatchesPerObject = new HashMap<>();
    private final HashMap<Integer, Long> executionGraphHandles = new HashMap<>();
    private boolean insideCaptureRegion = false;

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
    private boolean executionGraphEnabled = true;

    private TornadoLogger logger = new TornadoLogger(this.getClass());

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
        this.timeProfiler = timeProfiler;
        this.bytecodeResult = bytecodeResult;

        assert device != null;
        this.interpreterDevice = device;

        // NOTE: useDependencies is (re)computed at the start of execute() rather than latched here,
        // because plan-level withIntraPlanConcurrency() is applied after this interpreter is built.
        useDependencies = VM_USE_DEPS || isIntraPlanConcurrencyActive();
        totalTime = 0;
        invocations = 0;

        logger.debug("init an instance of a TornadoVM interpreter...");

        this.bytecodeResult.getLong(); // Skips bytes not needed

        kernelStackFrame = graphExecutionContext.getKernelStackFrame();
        // Rows are allocated on first use: MAX_EVENTS defaults to 32768, so an eager matrix costs
        // 131KB per dependency list even when a graph only ever fills a handful of entries.
        events = new int[this.bytecodeResult.getInt()][];
        eventsIndexes = new int[events.length];
        eventsWrittenPrefix = new int[events.length];

        localTaskList = graphExecutionContext.getTasksForDevice(interpreterDevice.getDeviceContext());

        installedCodes = new TornadoInstalledCode[localTaskList.size()];

        // Wait-list rows are created on first use (already filled with -1) and eventsIndexes starts
        // zeroed, so there is nothing to initialise here.

        logger.debug("created %d kernelStackFrame", kernelStackFrame.length);
        logger.debug("created %d event lists", events.length);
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
        this.timeProfiler = tornadoProfiler;
    }

    public void fetchGlobalStates() {
        for (int i = 0; i < objects.size(); i++) {
            final Object object = objects.get(i);
            final Access access = objectAccesses.get(object);
            TornadoInternalError.guarantee(object != null, "null object found in TornadoVM");
            dataObjectStates[i] = graphExecutionContext.getLocalStateObject(object, access).getDataObjectState();
        }
    }

    private void rewindBufferToBegin() {
        byte op = bytecodeResult.get();
        while (op != TornadoVMBytecodes.BEGIN.value()) {
            TornadoInternalError.guarantee(op == TornadoVMBytecodes.CONTEXT.value(), "invalid code: 0x%x", op);
            // Each device runs its own bytecode, which opens a single context: slot 0. It is not
            // the device's index in its backend, which is non-zero for every device but the first.
            final int contextIndex = bytecodeResult.getInt();
            assert contextIndex == 0 : "context slot " + contextIndex + " in a single-context bytecode";
            logger.debug("loading context %s", interpreterDevice.toString());
            final long t0 = System.nanoTime();
            interpreterDevice.ensureLoaded(graphExecutionContext.getExecutionPlanId());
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
            task.meta().getProfiles(graphExecutionContext.getExecutionPlanId()).clear();
        }
    }

    public void dumpEvents() {
        if (!TornadoOptions.TORNADO_PROFILER) {
            logger.info("profiling and/or event dumping is not enabled");
            return;
        }

        interpreterDevice.dumpEvents(graphExecutionContext.getExecutionPlanId());
    }

    private void dumpEventProfiled(TornadoEvents eventSet, TaskDataContext meta) {
        final BitSet profiles = eventSet.getProfiles();
        for (int i = profiles.nextSetBit(0); i != -1; i = profiles.nextSetBit(i + 1)) {
            if (eventSet.getDevice() instanceof TornadoXPUDevice device) {
                final Event profile = device.resolveEvent(graphExecutionContext.getExecutionPlanId(), i);
                if (profile.getStatus() == COMPLETE) {
                    System.out.printf("task: %s %s %9d %9d %9d %9d %9d%n", device.getDeviceName(), meta.getId(), profile.getElapsedTime(), profile.getQueuedTime(), profile.getSubmitTime(), profile
                            .getStartTime(), profile.getEndTime());
                }
            } else {
                throw new TornadoRuntimeException("TornadoDevice not found");
            }
        }
    }

    public void dumpProfiles() {
        for (final SchedulableTask task : taskExecutionContexts) {
            final TaskDataContext meta = (TaskDataContext) task.meta();
            meta.getProfiles(graphExecutionContext.getExecutionPlanId()).forEach(eventSet -> dumpEventProfiled(eventSet, meta));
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
        interpreterDevice.setIntraPlanConcurrency(graphExecutionContext.getExecutionPlanId(), isIntraPlanConcurrencyActive());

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
            throw new TornadoMemoryException("OutofMemoryException due to executionPlan.withMemoryLimit of " + graphExecutionContext.getExecutionPlanMemoryLimit());
        }

        final long t0 = System.nanoTime();

        // lastEvent: event ID produced by the most recently executed bytecode operation
        // (H2D, D2H, LAUNCH, ALLOC, etc.). The immediately following ADD_DEPENDENCY
        // bytecode stores it into events[slot], building the wait-list that is passed
        // as waitList to the next dependent operation.
        // In single-stream mode: a local CUDAEventPool index.
        // In multi-stream mode: a global event-registry ID resolved via
        // resolveAndWaitCrossStream into cuStreamWaitEvent calls on the target stream.
        // Initialised to -1; ADD_DEPENDENCY skips it when -1 (no-op or warmup).
        int lastEvent = -1;
        initWaitEventList();

        StringBuilder logBuilder = null;
        if (TornadoOptions.LOG_BYTECODES() && !isWarmup) {
            logBuilder = new StringBuilder();
            logBuilder.append(InterpreterUtilities.debugHighLightHelper("Interpreter instance running bytecodes for: ")).append(interpreterDevice).append(InterpreterUtilities.debugHighLightHelper(
                    " Running in thread: ")).append(Thread.currentThread().getName()).append("\n");
        }

        bytecodeLoop: while (bytecodeResult.hasRemaining()) {
            final byte op = bytecodeResult.get();
            final TornadoVMBytecodes bytecode = TornadoVMBytecodes.fromValue(op);
            if (bytecode == null) {
                throwErrorInterpreter(op);
            }
            if (transfersOnly && SKIPPED_IN_TRANSFERS_ONLY.contains(bytecode)) {
                skipBytecodeOperands(op);
                continue;
            }
            switch (bytecode) {
                case ALLOC -> lastEvent = handleAlloc(logBuilder, lastEvent, isWarmup);
                case DEALLOC -> lastEvent = handleDealloc(logBuilder, lastEvent, isWarmup);
                case TRANSFER_HOST_TO_DEVICE_ONCE -> lastEvent = handleTransferHostToDeviceOnce(logBuilder, lastEvent, isWarmup);
                case TRANSFER_HOST_TO_DEVICE_ALWAYS -> lastEvent = handleTransferHostToDeviceAlways(logBuilder, lastEvent, isWarmup);
                case TRANSFER_DEVICE_TO_HOST_ALWAYS -> lastEvent = handleTransferDeviceToHostAlways(logBuilder, lastEvent, isWarmup);
                case TRANSFER_DEVICE_TO_HOST_ALWAYS_BLOCKING -> lastEvent = handleTransferDeviceToHostAlwaysBlocking(logBuilder, lastEvent, isWarmup);
                case LAUNCH -> lastEvent = handleLaunch(logBuilder, lastEvent, isWarmup);
                case ADD_DEPENDENCY -> lastEvent = handleAddDependency(logBuilder, lastEvent, isWarmup);
                case ON_DEVICE -> lastEvent = handleOnDevice(logBuilder, lastEvent, isWarmup);
                case PERSIST -> lastEvent = handlePersist(logBuilder, lastEvent, isWarmup);
                case BARRIER -> lastEvent = handleBarrier(logBuilder, lastEvent, isWarmup);
                case CUDA_GRAPH_LAUNCH -> lastEvent = handleCudaGraphLaunch(logBuilder, lastEvent, isWarmup);
                case CUDA_GRAPH_BEGIN_CAPTURE -> lastEvent = handleCudaGraphBeginCapture(logBuilder, lastEvent, isWarmup);
                case CUDA_GRAPH_END_CAPTURE -> lastEvent = handleCudaGraphEndCapture(logBuilder, lastEvent, isWarmup);
                case CUDA_GRAPH_DESTROY -> lastEvent = handleCudaGraphDestroy(logBuilder, lastEvent, isWarmup);
                case END -> {
                    if (!isWarmup && TornadoOptions.LOG_BYTECODES()) {
                        logBuilder.append("bc: ").append(InterpreterUtilities.debugHighLightBC("END\n")).append("\n");
                    }
                    break bytecodeLoop;
                }
                default -> throwErrorInterpreter(op);
            }
        }

        Event barrier = EMPTY_EVENT;
        if (!isWarmup) {
            if (useDependencies) {
                final int event = interpreterDevice.enqueueMarker(graphExecutionContext.getExecutionPlanId());
                barrier = interpreterDevice.resolveEvent(graphExecutionContext.getExecutionPlanId(), event);
            }

            if (transfersOnly) {
                // The uploads are the whole point of this pass, so wait for them: the caller is
                // entitled to assume the data is on the device once the call returns.
                interpreterDevice.sync(graphExecutionContext.getExecutionPlanId());
            } else if (TornadoOptions.USE_VM_FLUSH) {
                interpreterDevice.flush(graphExecutionContext.getExecutionPlanId());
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

        if (TornadoOptions.PRINT_BYTECODES) {
            System.out.println(logBuilder);
        }

        if (!TornadoOptions.DUMP_BYTECODES.isBlank()) {
            RuntimeUtilities.writeBytecodeToFile(logBuilder);
        }

        return barrier;
    }

    private void preCompileLaunchesInCaptureRegion() {
        int savedPosition = bytecodeResult.position();

        while (bytecodeResult.hasRemaining()) {
            final byte op = bytecodeResult.get();

            if (op == TornadoVMBytecodes.CUDA_GRAPH_END_CAPTURE.value()) {
                bytecodeResult.getInt();
                break;
            } else if (op == TornadoVMBytecodes.LAUNCH.value()) {
                final int callWrapperIndex = bytecodeResult.getInt();
                final int taskIndex = bytecodeResult.getInt();
                final int numArgs = bytecodeResult.getInt();
                final int eventId = bytecodeResult.getInt();
                final long offset = bytecodeResult.getLong();
                final long batchThreads = bytecodeResult.getLong();

                compileTaskFromBytecodeToBinary(callWrapperIndex, numArgs,
                        eventId, taskIndex, batchThreads);

                for (int i = 0; i < numArgs; i++) {
                    bytecodeResult.get();
                    bytecodeResult.getInt();
                }
            } else {
                skipBytecodeOperands(op);
            }
        }

        bytecodeResult.position(savedPosition);
    }

    private void skipToAfterEndCapture(int graphId) {
        while (bytecodeResult.hasRemaining()) {
            final byte op = bytecodeResult.get();
            if (op == TornadoVMBytecodes.CUDA_GRAPH_END_CAPTURE.value()) {
                int endGraphId = bytecodeResult.getInt();
                if (endGraphId == graphId) {
                    return;
                }
            } else {
                skipBytecodeOperands(op);
            }
        }
    }

    public void destroyExecutionGraphs() {
        for (Map.Entry<Integer, Long> entry : executionGraphHandles.entrySet()) {
            interpreterDevice.destroyExecutionGraph(entry.getValue());
        }
        executionGraphHandles.clear();
    }

    private void skipBytecodeOperands(byte op) {
        if (op == TornadoVMBytecodes.ALLOC.value()) {
            bytecodeResult.getLong();  // sizeBatch
            int argSize = bytecodeResult.getInt();
            for (int i = 0; i < argSize; i++) {
                bytecodeResult.getInt();
            }
        } else if (op == TornadoVMBytecodes.DEALLOC.value()) {
            bytecodeResult.getInt();  // objectIndex
        } else if (op == TornadoVMBytecodes.TRANSFER_HOST_TO_DEVICE_ONCE.value()
                || op == TornadoVMBytecodes.TRANSFER_HOST_TO_DEVICE_ALWAYS.value()
                || op == TornadoVMBytecodes.TRANSFER_DEVICE_TO_HOST_ALWAYS.value()
                || op == TornadoVMBytecodes.TRANSFER_DEVICE_TO_HOST_ALWAYS_BLOCKING.value()) {
            bytecodeResult.getInt();   // objectIndex
            bytecodeResult.getInt();   // eventId
            bytecodeResult.getLong();  // offset
            bytecodeResult.getLong();  // sizeBatch
        } else if (op == TornadoVMBytecodes.LAUNCH.value()) {
            bytecodeResult.getInt();   // callWrapperIndex
            bytecodeResult.getInt();   // taskIndex
            int numArgs = bytecodeResult.getInt();
            bytecodeResult.getInt();   // eventId
            bytecodeResult.getLong();  // offset
            bytecodeResult.getLong();  // batchThreads
            for (int i = 0; i < numArgs; i++) {
                bytecodeResult.get();      // PUSH_CONSTANT or PUSH_REFERENCE opcode
                bytecodeResult.getInt();   // argIndex
            }
        } else if (op == TornadoVMBytecodes.ADD_DEPENDENCY.value()
                || op == TornadoVMBytecodes.BARRIER.value()
                || op == TornadoVMBytecodes.CONTEXT.value()) {
            bytecodeResult.getInt();
        } else if (op == TornadoVMBytecodes.ON_DEVICE.value()
                || op == TornadoVMBytecodes.PERSIST.value()) {
            bytecodeResult.getInt();
            bytecodeResult.getInt();
        } else if (op == TornadoVMBytecodes.CUDA_GRAPH_BEGIN_CAPTURE.value()
                || op == TornadoVMBytecodes.CUDA_GRAPH_END_CAPTURE.value()
                || op == TornadoVMBytecodes.CUDA_GRAPH_LAUNCH.value()
                || op == TornadoVMBytecodes.CUDA_GRAPH_DESTROY.value()) {
            bytecodeResult.getInt();  // graphId
        } else if (op == TornadoVMBytecodes.BEGIN.value()
                || op == TornadoVMBytecodes.END.value()) {
            // no operands
        } else if (op == TornadoVMBytecodes.PUSH_CONSTANT_ARGUMENT.value()
                || op == TornadoVMBytecodes.PUSH_REFERENCE_ARGUMENT.value()) {
            bytecodeResult.getInt();
        }
    }

    private void executeGraphBeginCapture(StringBuilder logBuilder, int graphId) {
        if (!interpreterDevice.supportsExecutionGraphs()) {
            throw new TornadoBailoutRuntimeException(
                    "EXECUTION_GRAPH_BEGIN_CAPTURE bytecode reached a device that does not support " +
                            "execution graphs: " + interpreterDevice.getDeviceName());
        }
        if (TornadoOptions.LOG_BYTECODES()) {
            logBuilder.append("bc: ").append(InterpreterUtilities.debugHighLightBC(
                    "EXECUTION_GRAPH_BEGIN_CAPTURE")).append(" graphId=").append(graphId).append("\n");
        }
        interpreterDevice.beginExecutionGraphCapture(graphExecutionContext.getExecutionPlanId());
    }

    private void executeGraphEndCapture(StringBuilder logBuilder, int graphId) {
        if (TornadoOptions.LOG_BYTECODES()) {
            logBuilder.append("bc: ").append(InterpreterUtilities.debugHighLightBC(
                    "EXECUTION_GRAPH_END_CAPTURE")).append(" graphId=").append(graphId).append("\n");
        }
        long handle = interpreterDevice.endExecutionGraphCaptureAndInstantiate(
                graphExecutionContext.getExecutionPlanId());
        executionGraphHandles.put(graphId, handle);
    }

    private int executeGraphLaunch(StringBuilder logBuilder, int graphId) {
        if (TornadoOptions.LOG_BYTECODES()) {
            logBuilder.append("bc: ").append(InterpreterUtilities.debugHighLightBC(
                    "EXECUTION_GRAPH_LAUNCH")).append(" graphId=").append(graphId).append("\n");
        }
        int event = interpreterDevice.launchExecutionGraph(
                graphExecutionContext.getExecutionPlanId(),
                executionGraphHandles.get(graphId));

        return event;
    }

    // One method per bytecode. The dispatch used to be a 24-arm if/else chain inside a 245-line
    // execute(): every arm decoded its own operands and repeated the skip conditions, so adding an
    // execution mode meant editing every one of them. The operand decoding stays inside each
    // handler - it has to, the reads are positional - but the dispatch is now a switch over the
    // opcode enum and each behaviour is a named method.

    private int handleAlloc(StringBuilder logBuilder, int lastEvent, boolean isWarmup) {
            final long sizeBatch = bytecodeResult.getLong();
            final int argSize = bytecodeResult.getInt();
            final int[] args = new int[argSize];
            for (int i = 0; i < argSize; i++) {
                args[i] = bytecodeResult.getInt();
            }
            if (isWarmup || !executionGraphHandles.isEmpty()) {
                return lastEvent;
            }
            return executeAlloc(logBuilder, args, sizeBatch);
    }

    // DEALLOC runs in a transfers-only pass too: it is a no-op for the locked buffers that hold the
    // uploaded data, and skipping it would let every task-graph of a plan hold its buffers at once -
    // enough to exhaust the device on a plan of many graphs.
    private int handleDealloc(StringBuilder logBuilder, int lastEvent, boolean isWarmup) {
            final int objectIndex = bytecodeResult.getInt();
            if (isWarmup) {
                return lastEvent;
            }
            if (!executionGraphHandles.isEmpty()) {
                if (TornadoOptions.LOG_BYTECODES()) {
                    Object object = objects.get(objectIndex);
                    logBuilder.append("bc: ").append(InterpreterUtilities.debugHighLightNonExecBC(
                                    "DEALLOC")).append(" [SKIPPED - execution graph active] ")
                            .append(object).append("\n");
                }
                return lastEvent;
            }
            return executeDeAlloc(logBuilder, objectIndex);
    }

    private int handleTransferHostToDeviceOnce(StringBuilder logBuilder, int lastEvent, boolean isWarmup) {
            final int objectIndex = bytecodeResult.getInt();
            final int eventId = bytecodeResult.getInt();
            final long offset = bytecodeResult.getLong();
            final long sizeBatch = bytecodeResult.getLong();
            final int[] waitList = (useDependencies && eventId != -1) ? waitListFor(eventId) : null;
            if (isWarmup) {
                return lastEvent;
            }
            return transferHostToDeviceOnce(logBuilder, objectIndex, offset, eventId, sizeBatch, waitList);
    }

    private int handleTransferHostToDeviceAlways(StringBuilder logBuilder, int lastEvent, boolean isWarmup) {
            final int objectIndex = bytecodeResult.getInt();
            final int eventId = bytecodeResult.getInt();
            final long offset = bytecodeResult.getLong();
            final long sizeBatch = bytecodeResult.getLong();
            final int[] waitList = (useDependencies && eventId != -1) ? waitListFor(eventId) : null;
            if (isWarmup) {
                return lastEvent;
            }
            return transferHostToDeviceAlways(logBuilder, objectIndex, offset, eventId, sizeBatch, waitList);
    }

    private int handleTransferDeviceToHostAlways(StringBuilder logBuilder, int lastEvent, boolean isWarmup) {
            final int objectIndex = bytecodeResult.getInt();
            final int eventId = bytecodeResult.getInt();
            final long offset = bytecodeResult.getLong();
            final long sizeBatch = bytecodeResult.getLong();
            final int[] waitList = (useDependencies) ? waitListFor(eventId) : null;
            if (isWarmup) {
                return lastEvent;
            }
            return transferDeviceToHost(logBuilder, objectIndex, offset, eventId, sizeBatch, waitList);
    }

    private int handleTransferDeviceToHostAlwaysBlocking(StringBuilder logBuilder, int lastEvent, boolean isWarmup) {
            final int objectIndex = bytecodeResult.getInt();
            final int eventId = bytecodeResult.getInt();
            final long offset = bytecodeResult.getLong();
            final long sizeBatch = bytecodeResult.getLong();
            final int[] waitList = (useDependencies) ? waitListFor(eventId) : null;
            if (isWarmup) {
                return lastEvent;
            }
            transferDeviceToHostBlocking(logBuilder, objectIndex, offset, eventId, sizeBatch, waitList);
        return lastEvent;
    }

    private int handleLaunch(StringBuilder logBuilder, int lastEvent, boolean isWarmup) {
            final int callWrapperIndex = bytecodeResult.getInt();
            final int taskIndex = bytecodeResult.getInt();
            final int numArgs = bytecodeResult.getInt();
            final int eventId = bytecodeResult.getInt();
            final long offset = bytecodeResult.getLong();
            final long batchThreads = bytecodeResult.getLong();
            XPUExecutionFrame executionFrame = compileTaskFromBytecodeToBinary(callWrapperIndex, numArgs, eventId, taskIndex, batchThreads);
            if (isWarmup) {
                popArgumentsFromCall(numArgs);
                return lastEvent;
            }
            return executeLaunch(logBuilder, numArgs, eventId, taskIndex, batchThreads, offset, executionFrame);
    }

    private int handleAddDependency(StringBuilder logBuilder, int lastEvent, boolean isWarmup) {
            final int eventList = bytecodeResult.getInt();
            if (isWarmup) {
                return lastEvent;
            }
            executeDependency(logBuilder, lastEvent, eventList);
        return lastEvent;
    }

    private int handleOnDevice(StringBuilder logBuilder, int lastEvent, boolean isWarmup) {
            final int objectIndex = bytecodeResult.getInt();
            final int eventId = bytecodeResult.getInt();
            if (isWarmup) {
                return lastEvent;
            }
            return executeOnDevice(logBuilder, objectIndex, eventId);
    }

    private int handlePersist(StringBuilder logBuilder, int lastEvent, boolean isWarmup) {
            final int objectIndex = bytecodeResult.getInt();
            final int eventId = bytecodeResult.getInt();
            if (isWarmup) {
                return lastEvent;
            }
            return executePersist(logBuilder, objectIndex, eventId);
    }

    private int handleBarrier(StringBuilder logBuilder, int lastEvent, boolean isWarmup) {
            final int eventId = bytecodeResult.getInt();
            final int[] waitList = (useDependencies && eventId != -1) ? waitListFor(eventId) : null;
            if (isWarmup) {
                return lastEvent;
            }
            return executeBarrier(logBuilder, eventId, waitList);
    }

    private int handleCudaGraphLaunch(StringBuilder logBuilder, int lastEvent, boolean isWarmup) {
            final int graphId = bytecodeResult.getInt();
            if (isWarmup) {
                return lastEvent;
            }
            if (executionGraphHandles.containsKey(graphId)) {
                return executeGraphLaunch(logBuilder, graphId);
            }
        return lastEvent;
    }

    private int handleCudaGraphBeginCapture(StringBuilder logBuilder, int lastEvent, boolean isWarmup) {
            final int graphId = bytecodeResult.getInt();
            if (isWarmup) {
                return lastEvent;
            }
            if (executionGraphHandles.containsKey(graphId)) {
                // Graph already captured: skip entire capture region
                skipToAfterEndCapture(graphId);
            } else {
                // First execution: force all lazy allocations, then capture
                preCompileLaunchesInCaptureRegion();
                executeGraphBeginCapture(logBuilder, graphId);
                insideCaptureRegion = true;
            }

        return lastEvent;
    }

    private int handleCudaGraphEndCapture(StringBuilder logBuilder, int lastEvent, boolean isWarmup) {
            final int graphId = bytecodeResult.getInt();
            if (isWarmup) {
                return lastEvent;
            }
            // Still inside the region until the graph is instantiated: if that fails, the failure
            // handler abandons the capture and drops its deferred writes.
            executeGraphEndCapture(logBuilder, graphId);
            insideCaptureRegion = false;
        return lastEvent;
    }

    private int handleCudaGraphDestroy(StringBuilder logBuilder, int lastEvent, boolean isWarmup) {
            final int graphId = bytecodeResult.getInt();
            if (isWarmup) {
                return lastEvent;
            }
            Long handle = executionGraphHandles.remove(graphId);
            if (handle != null) {
                interpreterDevice.destroyExecutionGraph(handle);
                if (TornadoOptions.LOG_BYTECODES()) {
                    logBuilder.append("bc: ").append(InterpreterUtilities.debugHighLightBC(
                            "EXECUTION_GRAPH_DESTROY")).append(" graphId=").append(graphId).append("\n");
                }
            }
        return lastEvent;
    }

    private void initWaitEventList() {
        // Clearing whole rows is not an option performance-wise: a row is MAX_EVENTS entries (32768 by
        // default) and this runs at the top of every execute(), so per-token workloads spend most of
        // their host time here. eventsIndexes cannot bound the clear either, because resetEventIndexes()
        // rewinds an event list in the middle of an execution and entries can live beyond the current
        // index. eventsWrittenPrefix is that bound: it is the high-water mark of every write since the
        // last clear, and everything past it is still -1. Rows never used stay null and cost nothing.
        for (int i = 0; i < events.length; i++) {
            final int writtenPrefix = eventsWrittenPrefix[i];
            if (writtenPrefix > 0) {
                Arrays.fill(events[i], 0, writtenPrefix, -1);
                eventsWrittenPrefix[i] = 0;
            }
        }
        Arrays.fill(eventsIndexes, 0);
    }

    /**
     * Wait-list for a dependency list. A row that was never written stays null, which the drivers treat
     * exactly like a list of -1 entries: no events to wait on.
     */
    private int[] waitListFor(int eventId) {
        return (eventId >= 0 && eventId < events.length) ? events[eventId] : null;
    }

    private int[] waitListForWrite(int eventId) {
        int[] waitList = events[eventId];
        if (waitList == null) {
            waitList = new int[MAX_EVENTS];
            Arrays.fill(waitList, -1);
            events[eventId] = waitList;
        }
        return waitList;
    }

    /**
     * Checks if the given object exists in the persistent task objects map in
     * order to prevent excess allocations.
     *
     * @param object
     *     The object to search for in the persistent tasks
     * @return true if the object is found in any persistent task, otherwise false
     */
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

        Object[] objects = new Object[allocationInfo.objectsToAlloc];
        Access[] accesses = new Access[allocationInfo.objectsToAlloc];
        XPUDeviceBufferState[] objectStates = new XPUDeviceBufferState[allocationInfo.objectsToAlloc];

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
                    logBuilder.append(captureIndent());
                    DebugInterpreter.logAllocObject(objects[objIndex], interpreterDevice, size, sizeBatch, logBuilder);
                }
                objIndex++;
            }
        }

        graphExecutionContext.setCurrentDeviceMemoryUsage(allocationsTotalSize);

        // Register allocations values in the profiler only if the profiler is enabled
        if (TornadoOptions.isProfilerEnabled() && allocationSize > 0) {
            for (XPUDeviceBufferState objectState : objectStates) {
                timeProfiler.addValueToMetric(ProfilerType.ALLOCATION_BYTES, TimeProfiler.NO_TASK_NAME, objectState.getXPUBuffer().getAllocatedSize());
            }
        }
        return -1;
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
            return -1;
        }

        if (!currentBatchNumberPerObject.isEmpty() && !currentBatchNumberPerObject.isEmpty()) {
            int currentBatchNumber = currentBatchNumberPerObject.get(object);
            int totalNumberOfBatches = totalEvenBatchesPerObject.get(object);

            if (currentBatchNumber < totalNumberOfBatches) {
                return -1;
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
        return -1;
    }

    private int executeOnDevice(StringBuilder logBuilder, final int objectIndex, final int eventId) {
        Object object = objects.get(objectIndex);
        if (TornadoOptions.LOG_BYTECODES()) {
            DebugInterpreter.logOnDeviceObject(object, interpreterDevice, logBuilder);
        }
        resetEventIndexes(eventId);
        return -1;
    }

    private int executePersist(StringBuilder logBuilder, final int objectIndex, final int eventId) {
        Object object = objects.get(objectIndex);
        if (TornadoOptions.PRINT_BYTECODES) {
            DebugInterpreter.logPersistedObject(object, interpreterDevice, logBuilder);
        }
        resetEventIndexes(eventId);
        return -1;
    }

    private int transferHostToDeviceOnce(StringBuilder logBuilder, final int objectIndex, final long offset, final int eventId, final long sizeBatch, final int[] eventWaitList) {
        Object object = objects.get(objectIndex);

        if (isHostOnlyContext(object)) {
            return -1;
        }

        final XPUDeviceBufferState objectState = resolveObjectState(objectIndex);

        // We need to stream-in when using batches, because the whole data is not copied
        List<Integer> allEvents;
        if (sizeBatch > 0) {
            allEvents = interpreterDevice.streamIn(graphExecutionContext.getExecutionPlanId(), object, sizeBatch, offset, objectState, eventWaitList);
        } else {
            allEvents = interpreterDevice.ensurePresent(graphExecutionContext.getExecutionPlanId(), object, objectState, eventWaitList, sizeBatch, offset);
        }
        resetEventIndexes(eventId);

        if (TornadoOptions.LOG_BYTECODES() && isNotObjectAtomic(object)) {
            long sizeObject = objectState.getXPUBuffer().size();
            logBuilder.append(captureIndent());
            DebugInterpreter.logTransferToDeviceOnce(allEvents, object, interpreterDevice, sizeObject, sizeBatch, offset, eventId, logBuilder);
        }

        if (TornadoOptions.isProfilerEnabled() && !insideCaptureRegion && allEvents != null) {
            for (Integer e : allEvents) {
                Event event = interpreterDevice.resolveEvent(graphExecutionContext.getExecutionPlanId(), e);
                event.waitForEvents(graphExecutionContext.getExecutionPlanId());
                long copyInTimer = timeProfiler.getTimer(ProfilerType.COPY_IN_TIME);
                copyInTimer += event.getElapsedTime();
                timeProfiler.setTimer(ProfilerType.COPY_IN_TIME, copyInTimer);
                timeProfiler.addValueToMetric(ProfilerType.TOTAL_COPY_IN_SIZE_BYTES, TimeProfiler.NO_TASK_NAME, objectState.getXPUBuffer().size());
                long dispatchValue = timeProfiler.getTimer(ProfilerType.TOTAL_DISPATCH_DATA_TRANSFERS_TIME);
                dispatchValue += event.getDriverDispatchTime();
                timeProfiler.setTimer(ProfilerType.TOTAL_DISPATCH_DATA_TRANSFERS_TIME, dispatchValue);
            }
        }

        // return the eventId of the transfer event
        if (allEvents != null && !allEvents.isEmpty()) {
            return allEvents.getLast();
        }
        return -1;
    }

    private int transferHostToDeviceAlways(StringBuilder logBuilder, final int objectIndex, final long offset, final int eventId, final long sizeBatch, final int[] eventWaitList) {
        Object object = objects.get(objectIndex);

        if (isHostOnlyContext(object)) {
            return -1;
        }

        final XPUDeviceBufferState objectState = resolveObjectState(objectIndex);
        List<Integer> allEvents = interpreterDevice.streamIn(graphExecutionContext.getExecutionPlanId(), object, sizeBatch, offset, objectState, eventWaitList);

        resetEventIndexes(eventId);

        if (TornadoOptions.LOG_BYTECODES() && isNotObjectAtomic(object)) {
            long sizeObject = objectState.getXPUBuffer().size();
            logBuilder.append(captureIndent());
            DebugInterpreter.logTransferToDeviceAlways(object, interpreterDevice, sizeObject, sizeBatch, offset, eventId, logBuilder);
        }

        if (TornadoOptions.isProfilerEnabled() && !insideCaptureRegion && allEvents != null) {
            for (Integer e : allEvents) {
                Event event = interpreterDevice.resolveEvent(graphExecutionContext.getExecutionPlanId(), e);
                event.waitForEvents(graphExecutionContext.getExecutionPlanId());
                long copyInTimer = timeProfiler.getTimer(ProfilerType.COPY_IN_TIME);
                copyInTimer += event.getElapsedTime();
                timeProfiler.setTimer(ProfilerType.COPY_IN_TIME, copyInTimer);

                timeProfiler.addValueToMetric(ProfilerType.TOTAL_COPY_IN_SIZE_BYTES, TimeProfiler.NO_TASK_NAME, objectState.getXPUBuffer().size());

                long dispatchValue = timeProfiler.getTimer(ProfilerType.TOTAL_DISPATCH_DATA_TRANSFERS_TIME);
                dispatchValue += event.getDriverDispatchTime();
                timeProfiler.setTimer(ProfilerType.TOTAL_DISPATCH_DATA_TRANSFERS_TIME, dispatchValue);
            }
        }

        // return the eventId of the transfer event
        if (allEvents != null && !allEvents.isEmpty()) {
            return allEvents.getLast();
        }
        return -1;
    }

    private int transferDeviceToHost(StringBuilder logBuilder, final int objectIndex, final long offset, final int eventId, final long sizeBatch, final int[] eventWaitList) {
        Object object = objects.get(objectIndex);

        if (isHostOnlyContext(object)) {
            return 0;
        }

        final XPUDeviceBufferState objectState = resolveObjectState(objectIndex);
        if (TornadoOptions.LOG_BYTECODES()) {
            long sizeObject = objectState.getXPUBuffer().size();
            logBuilder.append(captureIndent());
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
                ? interpreterDevice.streamOut(graphExecutionContext.getExecutionPlanId(), object, offset, objectState, eventWaitList)
                : interpreterDevice.streamOutBlocking(graphExecutionContext.getExecutionPlanId(), object, offset, objectState, eventWaitList);

        resetEventIndexes(eventId);

        if (TornadoOptions.isProfilerEnabled() && !insideCaptureRegion) {
            // The size is known whether or not the copy produced an event to time: a copy-out
            // issued without dependency tracking returns -1 (XPUBuffer.read ends in
            // `useDeps ? returnEvent : -1`), which used to skip this accounting entirely and left
            // getTotalBytesCopyOut() reporting 0 for transfers that demonstrably happened.
            timeProfiler.addValueToMetric(ProfilerType.TOTAL_COPY_OUT_SIZE_BYTES, TimeProfiler.NO_TASK_NAME, objectState.getXPUBuffer().size());
        }

        if (TornadoOptions.isProfilerEnabled() && !insideCaptureRegion && readEvent != -1) {
            Event event = interpreterDevice.resolveEvent(graphExecutionContext.getExecutionPlanId(), readEvent);
            event.waitForEvents(graphExecutionContext.getExecutionPlanId());
            long value = timeProfiler.getTimer(ProfilerType.COPY_OUT_TIME);
            value += event.getElapsedTime();
            timeProfiler.setTimer(ProfilerType.COPY_OUT_TIME, value);

            long dispatchValue = timeProfiler.getTimer(ProfilerType.TOTAL_DISPATCH_DATA_TRANSFERS_TIME);
            dispatchValue += event.getDriverDispatchTime();
            timeProfiler.setTimer(ProfilerType.TOTAL_DISPATCH_DATA_TRANSFERS_TIME, dispatchValue);
        }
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
            logBuilder.append(captureIndent());
            DebugInterpreter.logTransferToHostAlwaysBlocking(object, interpreterDevice, logBuilder, sizeOfObject, sizeBatch, offset, eventId);
        }
        final int readEvent = interpreterDevice.streamOutBlocking(graphExecutionContext.getExecutionPlanId(), object, offset, objectState, eventWaitList);

        if (TornadoOptions.isProfilerEnabled() && !insideCaptureRegion) {
            // The size is known whether or not the copy produced an event to time: a copy-out
            // issued without dependency tracking returns -1 (XPUBuffer.read ends in
            // `useDeps ? returnEvent : -1`), which used to skip this accounting entirely and left
            // getTotalBytesCopyOut() reporting 0 for transfers that demonstrably happened.
            timeProfiler.addValueToMetric(ProfilerType.TOTAL_COPY_OUT_SIZE_BYTES, TimeProfiler.NO_TASK_NAME, objectState.getXPUBuffer().size());
        }

        if (TornadoOptions.isProfilerEnabled() && !insideCaptureRegion && readEvent != -1) {
            Event event = interpreterDevice.resolveEvent(graphExecutionContext.getExecutionPlanId(), readEvent);
            event.waitForEvents(graphExecutionContext.getExecutionPlanId());
            long value = timeProfiler.getTimer(ProfilerType.COPY_OUT_TIME);
            value += event.getElapsedTime();
            timeProfiler.setTimer(ProfilerType.COPY_OUT_TIME, value);

            long dispatchValue = timeProfiler.getTimer(ProfilerType.TOTAL_DISPATCH_DATA_TRANSFERS_TIME);
            dispatchValue += event.getDriverDispatchTime();
            timeProfiler.setTimer(ProfilerType.TOTAL_DISPATCH_DATA_TRANSFERS_TIME, dispatchValue);
        }
        resetEventIndexes(eventId);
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

        if (interpreterDevice.getDeviceContext().wasReset(graphExecutionContext.getExecutionPlanId()) && finishedWarmup) {
            throw new TornadoFailureException("[ERROR] reset() was called after warmup() on device: " + interpreterDevice + "!");
        }

        boolean redeployOnDevice = graphExecutionContext.redeployOnDevice();

        final int[] waitList = (useDependencies && eventId != -1) ? waitListFor(eventId) : null;
        final SchedulableTask task = taskExecutionContexts.get(taskIndex);

        if (task instanceof LibraryTask libraryTask) {
            // Library tasks are dispatched to a native library at launch time;
            // there is nothing to compile and no kernel stack frame is needed.
            // The native context (e.g., cuBLAS handle + workspace) is created
            // eagerly here: this method also runs in the pre-compile pass before
            // CUDA graph capture starts, and native handle creation allocates
            // device memory, which is illegal inside a capture region.
            final LibraryTaskDescriptor descriptor = libraryTask.getDescriptor();
            final TornadoLibraryProvider provider = LibraryRegistry.findProvider(descriptor.getLibraryName(), descriptor.getFunctionName(), interpreterDevice);
            LibraryContext preparedContext = LibraryRegistry.getOrCreateContext(provider, interpreterDevice, graphExecutionContext.getExecutionPlanId());
            // Let the provider create per-shape native plans (which may allocate
            // device memory) before any CUDA graph capture starts
            provider.prepare(descriptor, preparedContext);
            if (timeProfiler instanceof TimeProfiler) {
                timeProfiler.registerBackend(task.getId(), task.getDevice().getTornadoVMBackend().name());
                timeProfiler.registerDeviceID(task.getId(), task.meta().getBackendIndex() + ":" + task.meta().getDeviceIndex());
                timeProfiler.registerDeviceName(task.getId(), task.getDevice().getPhysicalDevice().getDeviceName());
            }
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

        if (timeProfiler instanceof TimeProfiler) {
            // Register the backends only when the profiler is enabled
            timeProfiler.registerBackend(task.getId(), task.getDevice().getTornadoVMBackend().name());
            timeProfiler.registerDeviceID(task.getId(), task.meta().getBackendIndex() + ":" + task.meta().getDeviceIndex());
            timeProfiler.registerDeviceName(task.getId(), task.getDevice().getPhysicalDevice().getDeviceName());
        }

        if (shouldCompile(installedCodes[globalToLocalTaskIndex(taskIndex)])) {
            task.setDevice(interpreterDevice);
            try {
                task.attachProfiler(timeProfiler);
                if (taskIndex == (taskExecutionContexts.size() - 1)) {
                    // If it is the last task within the task-schedule or doUpdate is true -> we
                    // force compilation.
                    task.forceCompilation();
                }

                installedCodes[globalToLocalTaskIndex(taskIndex)] = interpreterDevice.installCode(graphExecutionContext.getExecutionPlanId(), task);
                profilerUpdateForPreCompiledTask(task);
                // After the compilation has been completed, increment
                // the batch number of the task and update it.
                if (indexInWrite && batchThreads != 0) {
                    task.setBatchNumber(++currentBatch);
                }
            } catch (TornadoBailoutRuntimeException e) {
                throw new TornadoBailoutRuntimeException("Unable to compile " + task.getFullName() + "\n" + "The internal error is: " + e.getMessage() + "\n" + "Stacktrace: " + Arrays.toString(e
                        .getStackTrace()), e);
            } catch (TornadoDeviceFP64NotSupported e) {
                throw e;
            } catch (InternalError e) {
                throw new TornadoBailoutRuntimeException("[Internal Error] Unable to compile " + task.getFullName() + "\n" + Arrays.toString(e.getStackTrace()));
            }
        }
        return new XPUExecutionFrame(kernelStackFrame, waitList);
    }

    private void popArgumentsFromCall(int numArgs) {
        for (int i = 0; i < numArgs; i++) {
            bytecodeResult.get();
            bytecodeResult.getInt();
        }
    }

    private int executeLaunch(StringBuilder logBuilder, final int numArgs, final int eventId, final int taskIndex, final long batchThreads, final long offset, XPUExecutionFrame executionFrame) {

        final SchedulableTask task = taskExecutionContexts.get(taskIndex);

        if (task instanceof LibraryTask libraryTask) {
            return executeLibraryLaunch(logBuilder, libraryTask, numArgs, eventId, batchThreads, executionFrame.waitList);
        }

        KernelStackFrame stackFrame = executionFrame.stackFrame;
        int[] waitList = executionFrame.waitList;

        if (installedCodes[globalToLocalTaskIndex(taskIndex)] == null) {
            // After warming-up, it is possible to get a null pointer in the task-cache due
            // to lazy compilation. In that case, we check again the code cache.
            installedCodes[globalToLocalTaskIndex(taskIndex)] = interpreterDevice.getCodeFromCache(graphExecutionContext.getExecutionPlanId(), task);
        }

        final TornadoInstalledCode installedCode = installedCodes[globalToLocalTaskIndex(taskIndex)];

        if (installedCode == null) {
            throw new TornadoBailoutRuntimeException("Code generator Failed");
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
                TornadoInternalError.shouldNotReachHere();
            }
        }

        if (atomicsArray != null) {
            bufferAtomics = interpreterDevice.createOrReuseAtomicsBuffer(atomicsArray, Access.READ_WRITE);
            List<Integer> allEvents = bufferAtomics.enqueueWrite(graphExecutionContext.getExecutionPlanId(), null, 0, 0, null, false);
            if (TornadoOptions.isProfilerEnabled() && !insideCaptureRegion) {
                for (Integer e : allEvents) {
                    Event event = interpreterDevice.resolveEvent(graphExecutionContext.getExecutionPlanId(), e);
                    event.waitForEvents(graphExecutionContext.getExecutionPlanId());
                    long value = timeProfiler.getTimer(ProfilerType.COPY_IN_TIME);
                    value += event.getElapsedTime();
                    timeProfiler.setTimer(ProfilerType.COPY_IN_TIME, value);
                }
            }
            if (TornadoOptions.LOG_BYTECODES()) {
                logBuilder.append(captureIndent());
                DebugInterpreter.logStreamInAtomic(bufferAtomics, interpreterDevice, eventId, logBuilder);

            }
        }

        if (TornadoOptions.LOG_BYTECODES()) {
            logBuilder.append(captureIndent());
            DebugInterpreter.logLaunchTask(task, interpreterDevice, batchThreads, offset, eventId, logBuilder);
            DebugInterpreter.logDeviceLaunches(installedCode.getDeviceLaunchTree(), captureIndent(), logBuilder);
        }

        if (task.meta() instanceof TaskDataContext dataContext) {
            // We attach the profiler information, grid information and global threads
            dataContext.attachProfiler(timeProfiler);
            dataContext.setGridScheduler(gridScheduler);
            dataContext.setThreadInfoEnabled(graphExecutionContext.meta().isThreadInfoEnabled());

            try {
                int lastEvent = useDependencies
                        ? installedCode.launchWithDependencies(graphExecutionContext.getExecutionPlanId(), stackFrame, bufferAtomics, dataContext, batchThreads, waitList)
                        : installedCode.launchWithoutDependencies(graphExecutionContext.getExecutionPlanId(), stackFrame, bufferAtomics, dataContext, batchThreads);

                resetEventIndexes(eventId);
                return lastEvent;

            } catch (Exception e) {
                if (TornadoOptions.DEBUG) {
                    e.printStackTrace();
                }
                throw new TornadoBailoutRuntimeException("Bailout from LAUNCH Bytecode: \nReason: " + e, e);
            }
        } else {
            throw new TornadoRuntimeException("task.meta is not instanceof TaskDataContext");
        }
    }

    private int executeLibraryLaunch(StringBuilder logBuilder, LibraryTask task, final int numArgs, final int eventId, final long batchThreads, int[] waitList) {

        if (batchThreads != 0) {
            throw new TornadoRuntimeException("[ERROR] Batch processing is not supported for library tasks (task: " + task.getId() + ")");
        }

        final Object[] callArgs = new Object[numArgs];
        final long[] devicePointers = new long[numArgs];
        final long[] nativeBuffers = new long[numArgs];
        final long[] nativeOffsets = new long[numArgs];
        final boolean[] isReference = new boolean[numArgs];

        for (int i = 0; i < numArgs; i++) {
            final byte argType = bytecodeResult.get();
            final int argIndex = bytecodeResult.getInt();
            if (argType == TornadoVMBytecodes.PUSH_CONSTANT_ARGUMENT.value()) {
                callArgs[i] = constants.get(argIndex);
            } else if (argType == TornadoVMBytecodes.PUSH_REFERENCE_ARGUMENT.value()) {
                final DataObjectState globalState = resolveGlobalObjectState(argIndex);
                final XPUDeviceBufferState objectState = globalState.getDeviceBufferState(interpreterDevice);
                callArgs[i] = objects.get(argIndex);
                // First data element past the array header, as the backend exposes it to native libraries
                final XPUBuffer buffer = objectState.getXPUBuffer();
                devicePointers[i] = buffer.libraryAddress();
                nativeBuffers[i] = buffer.toBuffer();
                nativeOffsets[i] = buffer.libraryOffset();
                isReference[i] = true;
            } else {
                TornadoInternalError.shouldNotReachHere();
            }
        }

        if (useDependencies && waitList != null && !insideCaptureRegion) {
            // Ensure producer events have completed before the library call is
            // enqueued. Work on the same in-order stream is already ordered, so
            // during CUDA graph capture (single in-order stream) this is skipped
            // - waiting on pre-capture events would invalidate the capture.
            interpreterDevice.enqueueMarker(graphExecutionContext.getExecutionPlanId(), waitList);
        }

        final LibraryTaskDescriptor descriptor = task.getDescriptor();
        final TornadoLibraryProvider provider = LibraryRegistry.findProvider(descriptor.getLibraryName(), descriptor.getFunctionName(), interpreterDevice);
        final LibraryContext libraryContext = LibraryRegistry.getOrCreateContext(provider, interpreterDevice, graphExecutionContext.getExecutionPlanId());

        if (TornadoOptions.LOG_BYTECODES()) {
            logBuilder.append(captureIndent());
            DebugInterpreter.logLaunchTask(task, interpreterDevice, batchThreads, 0, eventId, logBuilder);
        }

        // The CUDA-C backend does not expose device-event timestamps yet, so the
        // library call is timed on the host, bounded by stream markers so the
        // measurement covers exactly this call's device work. Disabled while
        // capturing into a CUDA graph: synchronising invalidates the capture.
        final boolean profileCall = TornadoOptions.isProfilerEnabled() && !insideCaptureRegion;
        long profilerStartTime = 0;
        if (profileCall) {
            int preEvent = interpreterDevice.enqueueMarker(graphExecutionContext.getExecutionPlanId());
            interpreterDevice.resolveEvent(graphExecutionContext.getExecutionPlanId(), preEvent).waitForEvents(graphExecutionContext.getExecutionPlanId());
            profilerStartTime = System.nanoTime();
        }

        // Wrap the native library call in an NVTX range so it shows up as a named
        // span (e.g. "cutlassHgemm") on the Nsight Systems timeline, alongside the
        // backend's own kernel/transfer ranges. No-op without a profiler attached.
        TornadoNativeStreamSupport nvtxDevice = (interpreterDevice instanceof TornadoNativeStreamSupport) ? (TornadoNativeStreamSupport) interpreterDevice : null;
        if (nvtxDevice != null) {
            nvtxDevice.nvtxRangePush(descriptor.getLibraryName() + "/" + descriptor.getFunctionName());
        }
        try {
            provider.dispatch(descriptor.getFunctionName(), new LibraryInvocation(callArgs, devicePointers, nativeBuffers, nativeOffsets, isReference, interpreterDevice,
                    graphExecutionContext.getExecutionPlanId(), libraryContext, descriptor.getTuning(), insideCaptureRegion));
        } finally {
            if (nvtxDevice != null) {
                nvtxDevice.nvtxRangePop();
            }
        }

        int lastEvent = ((useDependencies && !insideCaptureRegion) || profileCall) ? interpreterDevice.enqueueMarker(graphExecutionContext.getExecutionPlanId()) : -1;

        if (profileCall) {
            interpreterDevice.resolveEvent(graphExecutionContext.getExecutionPlanId(), lastEvent).waitForEvents(graphExecutionContext.getExecutionPlanId());
            long elapsed = System.nanoTime() - profilerStartTime;
            timeProfiler.setTaskTimer(ProfilerType.TASK_KERNEL_TIME, task.getId(), elapsed);
            timeProfiler.setTimer(ProfilerType.TOTAL_KERNEL_TIME, timeProfiler.getTimer(ProfilerType.TOTAL_KERNEL_TIME) + elapsed);
        }

        resetEventIndexes(eventId);
        return lastEvent;
    }


    /**
     * Records {@code lastEvent} as a dependency for the operation associated with
     * {@code eventId}.
     *
     * <p>Appends {@code lastEvent} to {@code events[eventId]}, which is the wait-list
     * later passed as {@code waitList} to the operation that holds dependency slot
     * {@code eventId}. In multi-stream mode the stored value is a global
     * event-registry ID; in single-stream mode it is a local
     * {@code CUDAEventPool} index. Skipped when {@code lastEvent == -1} (the preceding
     * operation produced no event) or when {@code useDependencies} is false.
     *
     * @param lastEvent event ID of the most recently executed bytecode operation
     * @param eventId   dependency slot index into the {@code events} array
     */
    private void executeDependency(StringBuilder logBuilder, int lastEvent, int eventId) {
        if (useDependencies && lastEvent != -1) {
            if (TornadoOptions.LOG_BYTECODES()) {
                DebugInterpreter.logAddDependency(lastEvent, eventId, logBuilder);
            }
            final int[] waitList = waitListForWrite(eventId);
            final int index = eventsIndexes[eventId];
            TornadoInternalError.guarantee(index < waitList.length, "event list is too small");
            waitList[index] = lastEvent;
            eventsIndexes[eventId] = index + 1;
            if (index >= eventsWrittenPrefix[eventId]) {
                eventsWrittenPrefix[eventId] = index + 1;
            }
        }
    }

    private int executeBarrier(StringBuilder logBuilder, int eventId, int[] waitList) {
        if (TornadoOptions.LOG_BYTECODES()) {
            DebugInterpreter.logBarrier(eventId, logBuilder);
        }

        int lastEvent;
        if (executionGraphEnabled) {
            // Events created during graph capture are invalid for host sync.
            // cuStreamSynchronize after cuGraphLaunch waits for graph completion.
            lastEvent = interpreterDevice.enqueueMarker(graphExecutionContext.getExecutionPlanId());
        } else {
            lastEvent = interpreterDevice.enqueueMarker(graphExecutionContext.getExecutionPlanId(), waitList);
        }

        resetEventIndexes(eventId);
        return lastEvent;
    }

    private void throwErrorInterpreter(byte op) {
        if (graphExecutionContext.meta().isDebug()) {
            logger.debug("bc: invalid op 0x%x(%d)", op, op);
        }
        throw new TornadoRuntimeException("[ERROR] TornadoVM Bytecode not recognized");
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

    private void resetEventIndexes(int eventList) {
        if (eventList != -1) {
            eventsIndexes[eventList] = 0;
        }
    }

    private KernelStackFrame resolveCallWrapper(int index, int numArgs, KernelStackFrame[] kernelStackFrame, TornadoXPUDevice device, boolean redeployOnDevice) {
        if (graphExecutionContext.meta().isDebug() && redeployOnDevice) {
            logger.debug("Recompiling task on device " + device);
        }
        if (kernelStackFrame[index] == null || !kernelStackFrame[index].isValid() || redeployOnDevice) {
            kernelStackFrame[index] = device.createKernelStackFrame(graphExecutionContext.getExecutionPlanId(), numArgs, Access.NONE);
        }
        return kernelStackFrame[index];
    }

    private boolean shouldCompile(TornadoInstalledCode installedCode) {
        return installedCode == null || !installedCode.isValid();
    }

    /**
     * Converts a global task index to a corresponding local task index within the local task list. This is inorder to preserve the original task list.
     *
     * @param taskIndex
     *     The global task index to convert.
     * @return The corresponding local task index, or 0 if the task is not found in the local task list.
     */
    /**
     * Maps a task's index in the graph to its index among this device's tasks. Called several times per launch, so
     * the linear {@code indexOf} runs once per task: with hundreds of tasks it was quadratic in the plan size.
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

    private void profilerUpdateForPreCompiledTask(SchedulableTask task) {
        if (task instanceof PrebuiltTask prebuiltTask && timeProfiler instanceof TimeProfiler) {
            timeProfiler.registerDeviceID(task.getId(), prebuiltTask.meta().getXPUDevice().getBackendIndex() + ":" + prebuiltTask.meta().getDeviceIndex());
            timeProfiler.registerDeviceName(task.getId(), prebuiltTask.meta().getXPUDevice().getPhysicalDevice().getDeviceName());
        }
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
            abortCaptureAfterFailure(e);
            finishDeviceViewsAfterFailure(e);
            throw e;
        }
        if (usesDeviceViews) {
            // Here rather than in flush() or sync(): those depend on options and on batching, and the
            // device's queues are per thread, so this has to run on the thread that launched the work.
            interpreterDevice.finishDeviceViewWork(graphExecutionContext.getExecutionPlanId());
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
            interpreterDevice.finishDeviceViewWork(graphExecutionContext.getExecutionPlanId());
        } catch (RuntimeException | Error cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
    }

    /**
     * Called when an execution fails inside a CUDA-graph capture region. The capture is abandoned,
     * so the device stream is not left capturing and nothing from the failed capture is flushed
     * into the next one on the same device. A failure of the clean-up itself is attached to the
     * execution's failure as a suppressed exception, so the execution's failure is the one reported.
     */
    private void abortCaptureAfterFailure(Throwable failure) {
        if (!insideCaptureRegion) {
            return;
        }
        insideCaptureRegion = false;
        try {
            interpreterDevice.abortExecutionGraphCapture(graphExecutionContext.getExecutionPlanId());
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

    private String captureIndent() {
        return insideCaptureRegion ? "\t" : "";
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
    public record ObjectAllocationInfo(int persistentObjectCount, int objectsToAlloc) {
    }

    private static class XPUExecutionFrame {
        private KernelStackFrame stackFrame;
        private int[] waitList;

        XPUExecutionFrame(KernelStackFrame callWrapper, int[] waitList) {
            this.stackFrame = callWrapper;
            this.waitList = waitList;
        }
    }
}
