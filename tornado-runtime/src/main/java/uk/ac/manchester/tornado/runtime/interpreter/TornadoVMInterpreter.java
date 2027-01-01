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
import static uk.ac.manchester.tornado.runtime.interpreter.EventLists.NO_EVENT;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.exceptions.TornadoErrorCode;
import uk.ac.manchester.tornado.api.exceptions.TornadoErrorContext;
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
import uk.ac.manchester.tornado.runtime.common.MappedDeviceMemory;
import uk.ac.manchester.tornado.runtime.common.BatchConfiguration;
import uk.ac.manchester.tornado.runtime.common.ColoursTerminal;
import uk.ac.manchester.tornado.runtime.common.KernelArrayLength;
import uk.ac.manchester.tornado.runtime.common.KernelStackFrame;
import uk.ac.manchester.tornado.runtime.common.RuntimeUtilities;
import uk.ac.manchester.tornado.runtime.common.TornadoInstalledCode;
import uk.ac.manchester.tornado.runtime.common.TornadoLogger;
import uk.ac.manchester.tornado.api.options.DebugFlags;
import uk.ac.manchester.tornado.api.options.RuntimeFlags;
import uk.ac.manchester.tornado.runtime.common.ProfilerActivation;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.common.XPUDeviceBufferState;
import uk.ac.manchester.tornado.runtime.graph.TornadoExecutionContext;
import uk.ac.manchester.tornado.runtime.graph.TornadoVMBytecodeResult;
import uk.ac.manchester.tornado.runtime.graph.TornadoVMBytecodes;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.AddDependency;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.Alloc;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.Barrier;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.BeginCapture;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.CopyInAlways;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.CopyInOnce;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.CopyOut;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.CopyOutBlocking;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.Dealloc;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.DestroyGraph;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.End;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.EndCapture;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.Launch;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.LaunchGraph;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.OnDevice;
import uk.ac.manchester.tornado.runtime.interpreter.Instruction.Persist;
import uk.ac.manchester.tornado.runtime.tasks.CompilableTask;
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
 * The task-graph's bytecode is decoded once, when the interpreter is built, into an array of
 * {@link Instruction}s ({@link BytecodeDecoder}). {@link #execute(boolean)} walks that array
 * with a pattern-matching {@code switch} that hands each instruction to its own {@code runXxx}
 * method; the switch is exhaustive over the sealed {@link Instruction} hierarchy. Each execution
 * starts at the first instruction, whatever happened to the previous one.
 */
public class TornadoVMInterpreter {

    private static final TornadoVMBackendType[] BACKENDS = TornadoVMBackendType.values();
    private static final Event EMPTY_EVENT = new EmptyEvent();
    /** Events the interpreter keeps alive per device for a task graph, to wait on. */
    private static final int MAX_EVENTS = 32768;

    private boolean useDependencies;

    private final Map<Object, Access> objectAccesses;
    private final List<Object> objects;

    private final DataObjectState[] dataObjectStates;
    private final KernelStackFrame[] kernelStackFrame;
    private final EventLists eventLists;
    private final TornadoXPUDevice interpreterDevice;
    private final TornadoInstalledCode[] installedCodes;
    /** The {@link MappedDeviceMemory#version} each task was last checked against. */
    private final int[] mappingVersions;

    private final List<Object> constants;
    private final List<SchedulableTask> taskExecutionContexts;
    private final List<SchedulableTask> localTaskList;
    /** The tasks the program launches, in program order: the bytecode table names their task graphs. */
    private final List<SchedulableTask> programTasks;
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

    private final Map<Object, Integer> currentBatchNumberPerObject = new IdentityHashMap<>();
    private final Map<Object, Integer> totalEvenBatchesPerObject = new IdentityHashMap<>();
    private final ExecutionGraphs executionGraphs;
    private final LibraryTaskLauncher libraryTasks;

    /** The task-graph's bytecode, decoded once by {@link BytecodeDecoder}; the last instruction is END. */
    private final Instruction[] program;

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
        useDependencies = isIntraPlanConcurrencyActive();
        totalTime = 0;
        invocations = 0;

        logger.debug("init an instance of a TornadoVM interpreter...");

        this.bytecodeResult.getLong(); // Skips bytes not needed

        kernelStackFrame = graphExecutionContext.getKernelStackFrame();
        eventLists = new EventLists(this.bytecodeResult.getInt(), MAX_EVENTS);

        localTaskList = graphExecutionContext.getTasksForDevice(interpreterDevice.getDeviceContext());

        installedCodes = new TornadoInstalledCode[localTaskList.size()];
        mappingVersions = new int[localTaskList.size()];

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

        program = BytecodeDecoder.decode(bytecodeResult, "device %s, plan %d".formatted(interpreterDevice, planId()));
        final List<SchedulableTask> launched = new ArrayList<>();
        for (Instruction instruction : program) {
            if (instruction instanceof Launch launch) {
                launched.add(taskExecutionContexts.get(launch.task()));
            }
        }
        programTasks = List.copyOf(launched);
        logger.debug("interpreter for device %s is ready to go: %d instructions", device, program.length);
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
        if (!ProfilerActivation.isEnabledFromApi()) {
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
        useDependencies = isIntraPlanConcurrencyActive();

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

        BytecodeTrace trace = null;
        if (InterpreterUtilities.logBytecodes() && !isWarmup) {
            trace = new BytecodeTrace(interpreterDevice, Thread.currentThread().getName(), planId(), objects, programTasks);
        }

        final ExecutionState state = new ExecutionState(isWarmup, trace);
        walk: for (int pc = 0; pc < program.length; pc++) {
            final Instruction instruction = program[pc];
            if (transfersOnly && isSkippedInTransfersOnly(instruction)) {
                continue;
            }
            if (trace != null) {
                trace.at(pc);
            }
            switch (instruction) {
                case Alloc alloc -> runAlloc(alloc, state);
                case Dealloc dealloc -> runDealloc(dealloc, state);
                case CopyInOnce copy -> runCopyInOnce(copy, state);
                case CopyInAlways copy -> runCopyInAlways(copy, state);
                case CopyOut copy -> runCopyOut(copy, state);
                case CopyOutBlocking copy -> runCopyOutBlocking(copy, state);
                case Launch launch -> runLaunch(launch, state);
                case AddDependency dependency -> runAddDependency(dependency, state);
                case OnDevice onDevice -> runOnDevice(onDevice, state);
                case Persist persist -> runPersist(persist, state);
                case Barrier barrier -> runBarrier(barrier, state);
                case LaunchGraph launch -> runLaunchGraph(launch, state);
                case BeginCapture begin -> pc = runBeginCapture(begin, pc, state);
                case EndCapture end -> runEndCapture(end, state);
                case DestroyGraph destroy -> runDestroyGraph(destroy, state);
                case End end -> {
                    if (state.log != null) {
                        state.log.end();
                    }
                    break walk;
                }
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
            } else if (!graphExecutionContext.isDeviceWaitDeferred()) {
                // A deferred wait leaves the device running; the plan waits for it once at the end.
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

        if (trace != null) {
            printBytecodes(trace);
        }

        return barrier;
    }

    /**
     * Prints the bytecodes of an execution ({@code tornado.print.bytecodes}) and appends them to the
     * dump file ({@code tornado.dump.bytecodes.dir}), in the style {@code tornado.print.bytecodes.style}
     * selects.
     */
    private void printBytecodes(BytecodeTrace trace) {
        final BytecodeStyle style = BytecodeStyle.selected();
        final TerminalText text = new TerminalText(DebugFlags.PRINT_BYTECODES_COLOR.get());
        final int width = TerminalText.terminalWidth();
        final StringBuilder out = new StringBuilder();
        out.append(style == BytecodeStyle.LEGACY ? LegacyBytecodeRenderer.render(trace) : PrettyBytecodeRenderer.render(trace, text, width) + "\n");
        if (DebugFlags.PRINT_BYTECODES.get()) {
            System.out.println(out);
        }
        if (!DebugFlags.DUMP_BYTECODES_DIR.get().isBlank()) {
            RuntimeUtilities.writeBytecodeToFile(out);
        }
    }

    public void destroyExecutionGraphs() {
        executionGraphs.destroyAll();
    }

    /**
     * The instructions a transfers-only pass walks past: everything that runs work or brings data
     * back. ALLOC, the uploads and DEALLOC still run. DEALLOC runs because it is a no-op for the
     * locked buffers that hold the uploaded data, and skipping it would let every task-graph of a
     * plan hold its buffers at once: enough to exhaust the device on a plan of many graphs.
     */
    private static boolean isSkippedInTransfersOnly(Instruction instruction) {
        return switch (instruction) {
            case Launch _launch -> true;
            case CopyOut _copy -> true;
            case CopyOutBlocking _copy -> true;
            case Barrier _barrier -> true;
            case LaunchGraph _launch -> true;
            case BeginCapture _begin -> true;
            case EndCapture _end -> true;
            case DestroyGraph _destroy -> true;
            case Alloc _alloc -> false;
            case Dealloc _dealloc -> false;
            case CopyInOnce _copy -> false;
            case CopyInAlways _copy -> false;
            case AddDependency _dependency -> false;
            case OnDevice _onDevice -> false;
            case Persist _persist -> false;
            case End _end -> false;
        };
    }

    // One method per instruction. A warm-up pass compiles the tasks (runLaunch) and issues nothing.

    private void runAlloc(Alloc alloc, ExecutionState state) {
        if (state.warmup || executionGraphs.hasGraphs()) {
            return;
        }
        state.lastEvent = executeAlloc(state.log, alloc.objects(), alloc.batchSize());
    }

    private void runDealloc(Dealloc dealloc, ExecutionState state) {
        if (state.warmup) {
            return;
        }
        if (executionGraphs.hasGraphs()) {
            if (state.log != null) {
                state.log.deallocSkipped(objects.get(dealloc.object()));
            }
            return;
        }
        state.lastEvent = executeDeAlloc(state.log, dealloc.object());
    }

    private void runCopyInOnce(CopyInOnce copy, ExecutionState state) {
        if (!state.warmup) {
            state.lastEvent = transferHostToDeviceOnce(state.log, copy.object(), copy.offset(), copy.slot(), copy.batchSize(), readWaitList(copy.slot()));
        }
    }

    private void runCopyInAlways(CopyInAlways copy, ExecutionState state) {
        if (!state.warmup) {
            state.lastEvent = transferHostToDeviceAlways(state.log, copy.object(), copy.offset(), copy.slot(), copy.batchSize(), readWaitList(copy.slot()));
        }
    }

    private void runCopyOut(CopyOut copy, ExecutionState state) {
        if (!state.warmup) {
            state.lastEvent = transferDeviceToHost(state.log, copy.object(), copy.offset(), copy.slot(), copy.batchSize(), readWaitList(copy.slot()));
        }
    }

    private void runCopyOutBlocking(CopyOutBlocking copy, ExecutionState state) {
        if (!state.warmup) {
            transferDeviceToHostBlocking(state.log, copy.object(), copy.offset(), copy.slot(), copy.batchSize(), readWaitList(copy.slot()));
        }
    }

    private void runLaunch(Launch launch, ExecutionState state) {
        final XPUExecutionFrame executionFrame = compileTask(launch);
        if (!state.warmup) {
            state.lastEvent = executeLaunch(state.log, launch, executionFrame);
        }
    }

    private void runAddDependency(AddDependency dependency, ExecutionState state) {
        if (!state.warmup) {
            executeDependency(state.log, state.lastEvent, dependency.slot());
        }
    }

    private void runOnDevice(OnDevice onDevice, ExecutionState state) {
        if (!state.warmup) {
            state.lastEvent = executeOnDevice(state.log, onDevice.object(), onDevice.slot());
        }
    }

    private void runPersist(Persist persist, ExecutionState state) {
        if (!state.warmup) {
            state.lastEvent = executePersist(state.log, persist.object(), persist.slot());
        }
    }

    private void runBarrier(Barrier barrier, ExecutionState state) {
        if (!state.warmup) {
            state.lastEvent = executeBarrier(state.log, barrier.slot());
        }
    }

    private void runLaunchGraph(LaunchGraph launch, ExecutionState state) {
        if (!state.warmup && executionGraphs.isCaptured(launch.graphId())) {
            state.lastEvent = executionGraphs.launch(state.log, launch.graphId());
        }
    }

    /**
     * Opens the capture of an execution graph, or, once the graph exists, skips the captured
     * region.
     *
     * @return the index of the last instruction handled: {@code pc} itself, or the region's end
     */
    private int runBeginCapture(BeginCapture begin, int pc, ExecutionState state) {
        if (state.warmup) {
            return pc;
        }
        if (executionGraphs.isCaptured(begin.graphId())) {
            return begin.end();
        }
        // First execution: compile the region's tasks before the capture starts, because
        // compiling allocates (lazily created buffers, library handles), which a capture forbids.
        for (int i = pc + 1; i < begin.end(); i++) {
            if (program[i] instanceof Launch launch) {
                compileTask(launch);
            }
        }
        executionGraphs.beginCapture(state.log, begin.graphId());
        return pc;
    }

    private void runEndCapture(EndCapture end, ExecutionState state) {
        if (!state.warmup) {
            executionGraphs.endCapture(state.log, end.graphId());
        }
    }

    private void runDestroyGraph(DestroyGraph destroy, ExecutionState state) {
        if (!state.warmup) {
            executionGraphs.destroy(state.log, destroy.graphId());
        }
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

    private int executeAlloc(BytecodeTrace logBuilder, int[] args, long sizeBatch) {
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
                if (sizeBatch != 0) {
                    // The buffer is kept from the previous batch, which can be larger than this one
                    state.getXPUBuffer().setSizeSubRegion(sizeBatch);
                }
                preAllocatedSizes += state.getXPUBuffer().getAllocatedSize();
            }
        }

        // total size of objects pre-allocated and current allocation
        XPUBuffer[] previousBuffers = new XPUBuffer[objectStates.length];
        boolean[] previousLocks = new boolean[objectStates.length];
        boolean[] previousContents = new boolean[objectStates.length];
        long allocationSize;
        // allocateObjects is synchronized on the device. Keep the snapshot and rollback under the
        // same monitor: plans can share object states, and a rollback must not free a buffer another
        // plan has just installed into one of them.
        synchronized (interpreterDevice) {
            for (int i = 0; i < objectStates.length; i++) {
                XPUDeviceBufferState state = objectStates[i];
                previousBuffers[i] = state.getXPUBuffer();
                previousLocks[i] = state.isLockedBuffer();
                previousContents[i] = state.hasContent();
            }
            try {
                allocationSize = interpreterDevice.allocateObjects(objects, sizeBatch, objectStates, accesses);
            } catch (RuntimeException e) {
                // Typically out of device memory part-way through the objects. Return any replacement
                // buffers to the provider and restore the states this allocation call received.
                releaseAllocationsOfFailedAlloc(
                        objectStates, previousBuffers, previousLocks, previousContents, e);
                throw e;
            }
        }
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
        if (RuntimeFlags.REUSE_DEVICE_BUFFERS.get()) {
            for (XPUDeviceBufferState objectState : objectStates) {
                objectState.setLockBuffer(true);
            }
        }

        // Dump printing after object allocation, so the XPU-Buffer is created,
        // and we can query the size without having to use Java type analysis
        // to obtain the size at this point. 
        if (logBuilder != null) {
            int objIndex = 0;
            for (XPUDeviceBufferState state : objectStates) {
                if (!state.isBufferReused()) {
                    logBuilder.alloc(objects[objIndex], state.getXPUBuffer().size(), sizeBatch);
                }
                objIndex++;
            }
        }

        graphExecutionContext.setCurrentDeviceMemoryUsage(allocationsTotalSize);

        profiler.accountAllocations(objectStates, allocationSize);
        return NO_EVENT;
    }

    /** Releases buffers replaced by a failed {@link #executeAlloc}, restoring each prior state. */
    private void releaseAllocationsOfFailedAlloc(
            XPUDeviceBufferState[] objectStates,
            XPUBuffer[] previousBuffers,
            boolean[] previousLocks,
            boolean[] previousContents,
            RuntimeException allocationFailure) {
        for (int i = 0; i < objectStates.length; i++) {
            XPUDeviceBufferState state = objectStates[i];
            XPUBuffer previous = previousBuffers[i];
            XPUBuffer current = state.getXPUBuffer();
            if (current == null || current == previous || state.isUnifiedMemory()) {
                continue;
            }
            state.setLockBuffer(false); // deallocate() never frees a locked buffer
            try {
                interpreterDevice.deallocate(state);
            } catch (RuntimeException cleanupFailure) {
                allocationFailure.addSuppressed(cleanupFailure);
            } finally {
                state.setXPUBuffer(previous);
                state.setContents(previousContents[i]);
                state.setLockBuffer(previousLocks[i]);
            }
        }
    }

    private void increaseBatchNumber(long sizeBatch) {
        if (sizeBatch != 0) {
            for (Object object : objects) {
                int previousBatch = currentBatchNumberPerObject.get(object);
                currentBatchNumberPerObject.replace(object, previousBatch, ++previousBatch);
            }
        }
    }

    private int executeDeAlloc(BytecodeTrace tornadoVMBytecodeList, final int objectIndex) {
        Object object = objects.get(objectIndex);

        // Fast path for buffer reuse (the default): a locked buffer is never freed, so there is nothing
        // to do here. Taking it early skips the batch bookkeeping and the synchronized device call, both
        // of which are paid once per object per execution - dominant for plans made of many small graphs.
        if (resolveObjectState(objectIndex).isLockedBuffer()) {
            if (tornadoVMBytecodeList != null && isNotObjectAtomic(object)) {
                tornadoVMBytecodeList.dealloc(object, false);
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
        if (tornadoVMBytecodeList != null && isNotObjectAtomic(object)) {
            tornadoVMBytecodeList.dealloc(object, spaceDeallocated != 0);
        }
        graphExecutionContext.setCurrentDeviceMemoryUsage(graphExecutionContext.getCurrentDeviceMemoryUsage() - spaceDeallocated);
        return NO_EVENT;
    }

    private int executeOnDevice(BytecodeTrace logBuilder, final int objectIndex, final int eventId) {
        Object object = objects.get(objectIndex);
        if (logBuilder != null) {
            logBuilder.onDevice(object, eventId);
        }
        eventLists.rewind(eventId);
        return NO_EVENT;
    }

    private int executePersist(BytecodeTrace logBuilder, final int objectIndex, final int eventId) {
        Object object = objects.get(objectIndex);
        if (logBuilder != null) {
            logBuilder.persist(object, eventId);
        }
        eventLists.rewind(eventId);
        return NO_EVENT;
    }

    private int transferHostToDeviceOnce(BytecodeTrace logBuilder, final int objectIndex, final long offset, final int eventId, final long sizeBatch, final int[] eventWaitList) {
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

        if (logBuilder != null && isNotObjectAtomic(object)) {
            logBuilder.copyInOnce(object, objectState.getXPUBuffer().size(), sizeBatch, offset, eventId, allEvents != null);
        }

        profiler.accountCopyIn(allEvents, objectState);
        return lastEventOf(allEvents);
    }

    private int transferHostToDeviceAlways(BytecodeTrace logBuilder, final int objectIndex, final long offset, final int eventId, final long sizeBatch, final int[] eventWaitList) {
        Object object = objects.get(objectIndex);

        if (isHostOnlyContext(object)) {
            return NO_EVENT;
        }

        final XPUDeviceBufferState objectState = resolveObjectState(objectIndex);
        List<Integer> allEvents = interpreterDevice.streamIn(planId(), object, sizeBatch, offset, objectState, eventWaitList);

        eventLists.rewind(eventId);

        if (logBuilder != null && isNotObjectAtomic(object)) {
            logBuilder.copyInAlways(object, objectState.getXPUBuffer().size(), sizeBatch, offset, eventId);
        }

        profiler.accountCopyIn(allEvents, objectState);
        return lastEventOf(allEvents);
    }

    private int transferDeviceToHost(BytecodeTrace logBuilder, final int objectIndex, final long offset, final int eventId, final long sizeBatch, final int[] eventWaitList) {
        Object object = objects.get(objectIndex);

        if (isHostOnlyContext(object)) {
            return NO_EVENT;
        }

        final XPUDeviceBufferState objectState = resolveObjectState(objectIndex);
        if (logBuilder != null) {
            logBuilder.copyOut(object, objectState.getXPUBuffer().size(), sizeBatch, offset, eventId);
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

    private void transferDeviceToHostBlocking(BytecodeTrace logBuilder, final int objectIndex, final long offset, final int eventId, final long sizeBatch, final int[] eventWaitList) {

        Object object = objects.get(objectIndex);

        if (isHostOnlyContext(object)) {
            return;
        }

        final XPUDeviceBufferState objectState = resolveObjectState(objectIndex);
        if (logBuilder != null) {
            logBuilder.copyOutBlocking(object, objectState.getXPUBuffer().size(), sizeBatch, offset, eventId);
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
        for (TornadoVMBackendType backendType : BACKENDS) {
            String compilerFlags = graphExecutionContext.meta().getCompilerFlags(backendType);
            if (compilerFlags != null) {
                meta.setCompilerFlags(backendType, compilerFlags);
            }
        }
    }

    /** The compile step of a LAUNCH: compiles the task if it has no valid code yet, and prepares its stack frame. */
    private XPUExecutionFrame compileTask(Launch launch) {
        final int taskIndex = launch.task();
        final long batchThreads = launch.batchThreads();

        if (interpreterDevice.getDeviceContext().wasReset(planId()) && finishedWarmup) {
            throw new TornadoFailureException("reset() was called after warmup() on device %s (plan %d): warm the plan up again after resetting the device".formatted(interpreterDevice, planId()));
        }

        boolean redeployOnDevice = graphExecutionContext.redeployOnDevice();

        final int[] waitList = readWaitList(launch.slot());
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

        final KernelStackFrame kernelStackFrame = resolveCallWrapper(launch.stackFrame(), launch.argumentCount(), this.kernelStackFrame, interpreterDevice, redeployOnDevice);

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

        recompileIfMapped(taskIndex, task);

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
                throw new TornadoBailoutRuntimeException("Unable to compile task %s for %s: %s".formatted(task.getFullName(), interpreterDevice, e.getMessage()), e, //
                        TornadoErrorCode.COMPILATION_FAILED.code(), new TornadoErrorContext(interpreterDevice.toString(), task.getId(), planId()));
            } catch (TornadoDeviceFP64NotSupported e) {
                throw e;
            } catch (InternalError e) {
                throw new TornadoBailoutRuntimeException("Internal error while compiling task %s for %s: %s".formatted(task.getFullName(), interpreterDevice, e), e, //
                        TornadoErrorCode.COMPILATION_FAILED.code(), new TornadoErrorContext(interpreterDevice.toString(), task.getId(), planId()));
            }
        }
        return new XPUExecutionFrame(kernelStackFrame, waitList);
    }

    private int executeLaunch(BytecodeTrace logBuilder, Launch launch, XPUExecutionFrame executionFrame) {
        final int taskIndex = launch.task();
        final int eventId = launch.slot();
        final long batchThreads = launch.batchThreads();
        final SchedulableTask task = taskExecutionContexts.get(taskIndex);

        if (task instanceof LibraryTask libraryTask) {
            return executeLibraryLaunch(logBuilder, libraryTask, launch, executionFrame.waitList());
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

        final WorkerGrid workerGrid = gridScheduler == null ? null : gridScheduler.get(task.getId());
        stackFrame.reset();
        stackFrame.setKernelContext(workerGrid == null ? null : workerGrid.getGlobalWork());

        XPUBuffer bufferAtomics = null;

        for (int i = 0; i < launch.argumentCount(); i++) {
            final int argIndex = launch.arguments()[i];

            if (!launch.references()[i]) {
                // Add a constant argument
                stackFrame.addCallArgument(constants.get(argIndex), false);
            } else {

                if (isHostOnlyContext(objects.get(argIndex))) {
                    if (objects.get(argIndex) instanceof KernelContext && workerGrid == null && launchesOneThread(task)) {
                        warnKernelContextWithoutGrid(task.getId());
                    }
                    // Mark a kernel context
                    stackFrame.addCallArgument(KernelStackFrame.KernelContextArgument.INSTANCE, false);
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
            }
        }

        // The array lengths the compiler could not fold: hidden long arguments after the task's own.
        for (int position : installedCode.getLengthArguments()) {
            stackFrame.addCallArgument(KernelArrayLength.of(objects.get(launch.arguments()[position]), batchThreads), false);
        }

        if (atomicsArray != null) {
            bufferAtomics = interpreterDevice.createAtomicsBuffer(atomicsArray, Access.READ_WRITE);
            List<Integer> allEvents = bufferAtomics.enqueueWrite(planId(), null, 0, 0, null, false);
            profiler.accountAtomicsUpload(allEvents);
            if (logBuilder != null) {
                logBuilder.streamInAtomic(bufferAtomics, eventId);
            }
        }

        if (logBuilder != null) {
            logBuilder.launch(task, batchThreads, launch.offset(), eventId);
            logBuilder.deviceLaunches(installedCode.getDeviceLaunchTree());
        }

        if (task.meta() instanceof TaskDataContext dataContext) {
            // We attach the profiler information, grid information and global threads
            dataContext.attachProfiler(profiler.profiler());
            dataContext.setGridScheduler(gridScheduler);
            dataContext.setThreadInfoEnabled(graphExecutionContext.meta().isThreadInfoEnabled());

            int launched;
            try {
                int lastEvent = useDependencies
                        ? installedCode.launchWithDependencies(planId(), stackFrame, bufferAtomics, dataContext, batchThreads, waitList)
                        : installedCode.launchWithoutDependencies(planId(), stackFrame, bufferAtomics, dataContext, batchThreads);

                eventLists.rewind(eventId);
                launched = lastEvent;

            } catch (Exception e) {
                throw new TornadoBailoutRuntimeException("Kernel launch failed for task %s on %s: %s".formatted(task.getId(), interpreterDevice, e), e, //
                        TornadoErrorCode.KERNEL_LAUNCH_FAILED.code(), new TornadoErrorContext(interpreterDevice.toString(), task.getId(), planId()));
            }
            // Outside the launch's try: an out-of-bounds access is the task's exception, not a failed launch.
            checkBounds(task, bufferAtomics);
            return launched;
        } else {
            throw new TornadoRuntimeException("Cannot launch task %s: its metadata is a %s, not a TaskDataContext".formatted(task.getId(), task.meta().getClass().getName()));
        }
    }

    /**
     * A kernel compiled with bounds checks ({@code tornado.tc.bounds.check}): reads its atomics region back
     * once the launch has finished and throws Java's exception for the first out-of-bounds access. Not while a
     * CUDA graph is captured or replayed: nothing may synchronise then, so the kernel still skips the
     * out-of-bounds access but the failure is not reported.
     */
    private void checkBounds(SchedulableTask task, XPUBuffer bufferAtomics) {
        var sites = uk.ac.manchester.tornado.runtime.common.KernelBoundsChecks.of(task.meta().getCompiledResolvedJavaMethod());
        if (sites == null || bufferAtomics == null || executionGraphs.isCapturing() || executionGraphs.hasGraphs()) {
            return;
        }
        interpreterDevice.sync(planId());
        bufferAtomics.enqueueRead(planId(), null, 0, null, false);
        interpreterDevice.sync(planId());
        var failure = uk.ac.manchester.tornado.runtime.common.KernelBoundsChecks.failure(sites, bufferAtomics.getIntBuffer(), task.getId());
        if (failure != null) {
            throw failure;
        }
    }

    private int executeLibraryLaunch(BytecodeTrace logBuilder, LibraryTask task, Launch launch, int[] waitList) {
        final LibraryTaskLauncher.Arguments arguments = LibraryTaskLauncher.Arguments.of(launch.argumentCount());
        for (int i = 0; i < launch.argumentCount(); i++) {
            final int argIndex = launch.arguments()[i];
            if (!launch.references()[i]) {
                arguments.callArgs()[i] = constants.get(argIndex);
            } else {
                arguments.callArgs()[i] = objects.get(argIndex);
                // The array's element 0, as the backend exposes it to native libraries
                final XPUBuffer buffer = resolveObjectState(argIndex).getXPUBuffer();
                arguments.devicePointers()[i] = buffer.libraryAddress();
                arguments.nativeBuffers()[i] = buffer.toBuffer();
                arguments.nativeOffsets()[i] = buffer.libraryOffset();
                arguments.isReference()[i] = true;
            }
        }
        final int lastEvent = libraryTasks.launch(logBuilder, task, arguments, launch.slot(), launch.batchThreads(), waitList, useDependencies);
        eventLists.rewind(launch.slot());
        return lastEvent;
    }

    /**
     * ADD_DEPENDENCY: appends the event of the operation just issued to the wait-list of
     * dependency slot {@code eventId}, which the next operation naming the slot waits on. Skipped
     * when dependencies are not tracked, or when the operation issued no event.
     */
    private void executeDependency(BytecodeTrace logBuilder, int lastEvent, int eventId) {
        if (useDependencies && lastEvent != NO_EVENT) {
            if (logBuilder != null) {
                logBuilder.addDependency(lastEvent, eventId);
            }
            eventLists.append(eventId, lastEvent);
        }
    }

    private int executeBarrier(BytecodeTrace logBuilder, int eventId) {
        if (logBuilder != null) {
            logBuilder.barrier(eventId);
        }

        // A marker without a wait-list: events created during a CUDA-graph capture are invalid
        // for host synchronisation, and cuStreamSynchronize after cuGraphLaunch already waits
        // for the graph to complete. The wait-list is still decoded by handleBarrier.
        final int lastEvent = interpreterDevice.enqueueMarker(planId());
        eventLists.rewind(eventId);
        return lastEvent;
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
     * Waits for the work launched before the failure, so that the caller can free a borrowed
     * buffer as soon as the failure reaches it. A failure of the wait is attached to the
     * execution's failure as a suppressed exception, so the execution's failure is the one
     * reported. The plan can run again once the view is rebound: every execution starts at the
     * first instruction.
     */
    private void finishDeviceViewsAfterFailure(Throwable failure) {
        if (!usesDeviceViews) {
            return;
        }
        try {
            interpreterDevice.finishDeviceViewWork(planId());
        } catch (RuntimeException | Error cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
    }

    /**
     * Waits until the work this interpreter launched on its device has finished. Call it on the
     * thread that ran {@link #execute()}.
     */
    public void waitForDevice() {
        interpreterDevice.sync(planId());
    }

    /**
     * Allocates this interpreter's buffers and uploads the task-graph's inputs, without running
     * any task. The transfers are complete when this returns.
     */
    public void transferDataToDevice() {
        transfersOnly = true;
        try {
            execute(false);
        } finally {
            transfersOnly = false;
        }
    }

    /**
     * Compiles a task again after one of its arrays has been mapped onto another on the device: its
     * kernel may have been compiled as if they did not overlap.
     */
    private void recompileIfMapped(int taskIndex, SchedulableTask task) {
        int local = globalToLocalTaskIndex(taskIndex);
        int version = MappedDeviceMemory.version();
        int seen = mappingVersions[local];
        if (seen == version) {
            return;
        }
        mappingVersions[local] = version;
        var backend = interpreterDevice.getTornadoVMBackend();
        // Only these backends declare arrays restrict, and only in the kernels TornadoVM generates.
        if (!(task instanceof CompilableTask) || backend != TornadoVMBackendType.CUDA && backend != TornadoVMBackendType.HIP) {
            return;
        }
        if (Arrays.stream(task.getArguments()).anyMatch(a -> MappedDeviceMemory.mappedSince(a, seen))) {
            task.forceCompilation();
            // A captured execution graph still launches the old kernel, so it stays loaded.
            if (installedCodes[local] != null && !executionGraphs.hasGraphs()) {
                installedCodes[local].invalidate();
            }
            installedCodes[local] = null;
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
        final BytecodeTrace log;
        /**
         * The event of the last operation issued, or {@link EventLists#NO_EVENT}. The ADD_DEPENDENCY that
         * follows an operation appends it to a dependency slot's wait-list, which is handed to
         * the next operation that waits on that slot. It is a CUDAEventPool index in
         * single-stream mode, and a global event-registry id in multi-stream mode.
         */
        int lastEvent = NO_EVENT;

        ExecutionState(boolean warmup, BytecodeTrace log) {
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
