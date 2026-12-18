/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2013-2020, 2023-2024, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.runtime.tasks;

import static uk.ac.manchester.tornado.api.profiler.ProfilerType.ALLOCATION_BYTES;
import static uk.ac.manchester.tornado.api.profiler.ProfilerType.TOTAL_COPY_IN_SIZE_BYTES;
import static uk.ac.manchester.tornado.api.profiler.ProfilerType.TOTAL_COPY_OUT_SIZE_BYTES;
import static uk.ac.manchester.tornado.api.profiler.ProfilerType.TOTAL_KERNEL_TIME;

import java.lang.foreign.MemorySegment;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.internal.options.OptionRegistry;
import uk.ac.manchester.tornado.api.internal.options.OptionResolver;
import uk.ac.manchester.tornado.api.options.DebugFlags;
import uk.ac.manchester.tornado.api.options.MetalFlags;
import uk.ac.manchester.tornado.api.options.OpenCLFlags;
import uk.ac.manchester.tornado.api.options.ProfilerFlags;
import uk.ac.manchester.tornado.api.options.RuntimeFlags;
import uk.ac.manchester.tornado.api.memory.HostMemory;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.api.tile.TileContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoTaskGraphInterface;
import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor;
import uk.ac.manchester.tornado.api.common.PrebuiltTaskPackage;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.common.TaskPackage;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task1;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task10;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task11;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task12;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task13;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task14;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task15;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task16;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task17;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task18;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task19;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task2;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task20;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task3;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task4;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task5;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task6;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task7;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task8;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task9;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.ProfilerMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoTaskRuntimeException;
import uk.ac.manchester.tornado.api.profiler.ProfilerType;
import uk.ac.manchester.tornado.api.profiler.TornadoProfiler;
import uk.ac.manchester.tornado.api.runtime.ExecutorFrame;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.api.types.arrays.ShortArray;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.api.types.collections.TornadoCollectionInterface;
import uk.ac.manchester.tornado.api.types.images.TornadoImagesInterface;
import uk.ac.manchester.tornado.api.types.matrix.TornadoMatrixInterface;
import uk.ac.manchester.tornado.api.types.volumes.TornadoVolumesInterface;
import uk.ac.manchester.tornado.runtime.TornadoVM;
import uk.ac.manchester.tornado.runtime.analyzer.MetaReduceCodeAnalysis;
import uk.ac.manchester.tornado.runtime.analyzer.ReduceCodeAnalysis;
import uk.ac.manchester.tornado.runtime.analyzer.TaskUtils;
import uk.ac.manchester.tornado.runtime.common.BatchConfiguration;
import uk.ac.manchester.tornado.runtime.common.CompilerFlags;
import uk.ac.manchester.tornado.runtime.common.ProfilerActivation;
import uk.ac.manchester.tornado.runtime.library.LibraryRegistry;
import uk.ac.manchester.tornado.runtime.common.KernelAccess;
import uk.ac.manchester.tornado.runtime.common.RuntimeUtilities;
import uk.ac.manchester.tornado.runtime.common.TornadoLogger;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.common.XPUDeviceBufferState;
import uk.ac.manchester.tornado.runtime.graph.TornadoExecutionContext;
import uk.ac.manchester.tornado.runtime.graph.TornadoGraph;
import uk.ac.manchester.tornado.runtime.graph.TornadoGraphBuilder;
import uk.ac.manchester.tornado.runtime.graph.TornadoVMBytecodeBuilder;
import uk.ac.manchester.tornado.runtime.profiler.EmptyProfiler;
import uk.ac.manchester.tornado.runtime.profiler.TimeProfiler;
import uk.ac.manchester.tornado.runtime.tasks.meta.ScheduleContext;

/**
 * Implementation of the Tornado API for running on heterogeneous devices.
 */
public class TornadoTaskGraph implements TornadoTaskGraphInterface {

    public static final String GENERATED_TASK_GRAPH_PREFIX = "__GENERATED_TASK_GRAPH__";

    private static final String RESET = "\u001B[0m";
    private static final String RED = "\u001B[31m";
    private static final String WARNING_DEOPT_MESSAGE = RED + "WARNING: Code Bailout to Java sequential. Use --debug to see the reason" + RESET;
    private static final String WARNING_APPLE_OPENCL_PROFILER_MESSAGE = RED
            + "WARNING: Profiling the OpenCL backend on Apple's OpenCL platform. Apple's OpenCL driver is deprecated and "
            + "does not provide reliable event-profiling timestamps: TOTAL_KERNEL_TIME, TOTAL_DISPATCH_KERNEL_TIME, and the "
            + "copy timers can report values that are not physically possible on the underlying hardware. "
            + "TOTAL_TASK_GRAPH_TIME is unaffected and remains a reliable end-to-end measurement. "
            + "Prefer the Metal backend for absolute or cross-backend timing on Apple Silicon." + RESET;
    private static boolean appleOpenCLProfilerWarningShown = false;

    private static final Pattern SIZE_PATTERN = Pattern.compile("(\\d+)(MB|mg|gb|GB)");
    private static final String DEVICE_VIEWS_REFUSE_BATCH = "Device views do not support withBatch memory chunking: bind one view per batch instead";
    private static final String DEVICE_VIEWS_REFUSE_CUDA_GRAPH = "Device views do not support withCUDAGraph: a captured graph would ignore a rebinding, and replay it without checking the binding";
    /** Task-graph runs that left the device running for the execution plan to wait once ({@link #getDeferredWaitRunCount()}). */
    private static final AtomicLong DEFERRED_WAIT_RUNS = new AtomicLong();
    private static final CompileInfo COMPILE_ONLY = new CompileInfo(true, false);
    private static final CompileInfo COMPILE_AND_UPDATE = new CompileInfo(true, true);
    private static final CompileInfo NOT_COMPILE_UPDATE = new CompileInfo(false, false);
    private MetaReduceCodeAnalysis analysisTaskGraph;
    private TornadoExecutionContext executionContext;
    private byte[] highLevelCode = new byte[8192];
    private ByteBuffer hlBuffer;
    private TornadoVMBytecodeBuilder bytecodeBuilder;
    private long batchSizeBytes = -1;
    private long memoryLimitSizeBytes = -1;
    /**
     * One TornadoVM instance per TornadoExecutionPlan.
     */
    private TornadoVM vm;
    // HashMap to keep an instance of the TornadoVM per Device
    private Map<TornadoXPUDevice, TornadoVM> vmTable;
    private Event event;
    private String taskGraphName;
    private List<TaskPackage> taskPackages;
    /** Whether the {@code <graph>.<task>.*} keys of this task graph were checked; done once, at its first compilation. */
    private boolean taskKeysChecked;
    private List<Object> streamOutObjects;
    private List<Object> streamInObjects;
    private Map<TornadoTaskGraph, List<Object>> taskToPersistentObjectMap;
    private TornadoTaskGraphInterface lastExecutedTaskGraph;

    /** The other task-graphs of the same execution plan, used to resolve named producers. */
    private List<TornadoTaskGraphInterface> planTaskGraphs;
    /** Producers in other execution plans, from consumeFromDevice(producer, ...). */
    private List<TornadoTaskGraphInterface> externalProducers = new ArrayList<>();

    /**
     * One object bound by {@link #aliasNamedProducers()}: the producer, the device it was resolved
     * on, the producer's buffer state and this graph's buffer state for that device. The buffer
     * itself is read from {@code source} on every execution, so a producer that reallocates it is
     * followed without a new lookup.
     */
    private record NamedBinding(TornadoTaskGraph producer, TornadoXPUDevice device, XPUDeviceBufferState source, XPUDeviceBufferState destination) {
    }

    /**
     * The bindings of one full resolution of the named producers, with the inputs they were resolved
     * from, captured before the resolution: the plan's graphs, this graph's device and the
     * persisted-object map, flattened as its keys, list sizes and objects in iteration order. The
     * bindings are reused only while those inputs are identical (same references, same order).
     */
    private record NamedBindings(TornadoTaskGraphInterface[] planGraphs, TornadoXPUDevice device, Map<String, List<Object>> persistedMap, String[] persistedNames, int[] persistedSizes,
            Object[] persistedObjects, NamedBinding[] bindings) {

        /** Snapshot of the entries the map iterator actually visits: no array is sized ahead of the iteration. */
        static NamedBindings capture(List<TornadoTaskGraphInterface> planGraphs, TornadoXPUDevice device, Map<String, List<Object>> persistedMap) {
            List<String> names = new ArrayList<>();
            List<Integer> sizes = new ArrayList<>();
            List<Object> objects = new ArrayList<>();
            for (Map.Entry<String, List<Object>> entry : persistedMap.entrySet()) {
                Object[] entryObjects = entry.getValue().toArray();
                names.add(entry.getKey());
                sizes.add(entryObjects.length);
                Collections.addAll(objects, entryObjects);
            }
            int[] sizeArray = new int[sizes.size()];
            for (int i = 0; i < sizeArray.length; i++) {
                sizeArray[i] = sizes.get(i);
            }
            TornadoTaskGraphInterface[] graphs = planGraphs == null ? null : planGraphs.toArray(new TornadoTaskGraphInterface[0]);
            return new NamedBindings(graphs, device, persistedMap, names.toArray(new String[0]), sizeArray, objects.toArray(), null);
        }

        /** The captured persisted entries, as (producer name, objects) pairs in capture order. */
        List<Map.Entry<String, List<Object>>> persistedEntries() {
            List<Map.Entry<String, List<Object>>> entries = new ArrayList<>(persistedNames.length);
            List<Object> all = Arrays.asList(persistedObjects);
            int o = 0;
            for (int k = 0; k < persistedNames.length; k++) {
                entries.add(new AbstractMap.SimpleImmutableEntry<>(persistedNames[k], all.subList(o, o + persistedSizes[k])));
                o += persistedSizes[k];
            }
            return entries;
        }

        NamedBindings withBindings(List<NamedBinding> resolved) {
            return new NamedBindings(planGraphs, device, persistedMap, persistedNames, persistedSizes, persistedObjects, resolved.toArray(new NamedBinding[0]));
        }

        /** Whether the current inputs are the ones these bindings were resolved from. */
        boolean resolvedFrom(List<TornadoTaskGraphInterface> currentPlanGraphs, TornadoXPUDevice currentDevice, Map<String, List<Object>> currentPersistedMap) {
            if (currentDevice != device || currentPersistedMap != persistedMap || currentPersistedMap.size() != persistedNames.length) {
                return false;
            }
            if (currentPlanGraphs == null) {
                if (planGraphs != null) {
                    return false;
                }
            } else {
                if (planGraphs == null || currentPlanGraphs.size() != planGraphs.length) {
                    return false;
                }
                for (int i = 0; i < planGraphs.length; i++) {
                    if (currentPlanGraphs.get(i) != planGraphs[i]) {
                        return false;
                    }
                }
            }
            int k = 0;
            int o = 0;
            for (Map.Entry<String, List<Object>> entry : currentPersistedMap.entrySet()) {
                List<Object> objects = entry.getValue();
                int size = objects.size();
                // Bounds first: an entry added while iterating must not index past the snapshot.
                if (k >= persistedNames.length || entry.getKey() != persistedNames[k] || size != persistedSizes[k] || o + size > persistedObjects.length) {
                    return false;
                }
                for (int i = 0; i < size; i++) {
                    if (objects.get(i) != persistedObjects[o++]) {
                        return false;
                    }
                }
                k++;
            }
            return k == persistedNames.length && o == persistedObjects.length;
        }
    }

    /** The cached named-producer bindings, published as one immutable entry, or null. */
    private NamedBindings namedBindings;
    /**
     * Objects whose device buffers this graph shares with a graph of another execution plan: the
     * ones it consumes from an external producer, and the ones an external consumer takes from it.
     * Their device work is ordered through {@link SharedBufferFences}.
     */
    private Set<Object> crossPlanObjects = Collections.newSetFromMap(Collections.synchronizedMap(new IdentityHashMap<>()));
    /**
     * Objects whose device buffer this graph bound from a producer in another execution plan. The
     * producer owns those buffers, so releasing this graph's resources detaches them instead of
     * freeing them.
     */
    private final Set<Object> boundFromOtherPlans = Collections.newSetFromMap(Collections.synchronizedMap(new IdentityHashMap<>()));
    /**
     * Held while the graph runs or frees its buffers, and by a graph of another plan while it
     * binds this graph's buffers, so it never sees a buffer half allocated or already released.
     */
    private final Object executionLock = new Object();
    private Set<Object> argumentsLookUp;
    /** Set by consumeFromUnifiedMemory; keeps its checks off every graph that never declared it. */
    private boolean unifiedMemoryDeclared;
    private List<StreamingObject> inputModesObjects; // List of objects with its data transfer mode (IN)
    private List<StreamingObject> outputModeObjects; // List of objects with its data transfer mode (OUT)
    private StringBuilder bufferLogProfiler = new StringBuilder();

    /**
     * Options for new reductions - experimental.
     */
    private boolean reduceExpressionRewritten = false;
    private ReduceTaskGraph reduceTaskGraph;
    private boolean reduceAnalysis = false;
    private TornadoProfiler timeProfiler;
    /**
     * Reused while profiling is off: {@link EmptyProfiler} keeps no state. Created with the graph, so two threads
     * running a first execute at once cannot race on its initialisation.
     */
    private final EmptyProfiler emptyProfiler = new EmptyProfiler();
    private boolean updateData;
    private boolean isFinished;
    private GridScheduler gridScheduler;
    private ProfilerMode profilerMode;
    private boolean isConcurrentDevicesEnabled;
    private long executionPlanId;
    private boolean bailout;
    private Access[] accesses;

    /**
     * Makes room in the high-level graph description for one more task with {@code numArgs}
     * arguments (CONTEXT, ARG_LIST, one load per argument and LAUNCH), doubling the buffer when it
     * is full so that graphs with many tasks can be recorded.
     */
    private void ensureHighLevelCodeCapacity(int numArgs) {
        final int needed = 1 + 2 * Integer.BYTES + 1 + Integer.BYTES + numArgs * (1 + Integer.BYTES) + 1;
        if (hlBuffer.remaining() < needed) {
            final int position = hlBuffer.position();
            highLevelCode = Arrays.copyOf(highLevelCode, Math.max(2 * highLevelCode.length, position + needed));
            hlBuffer = ByteBuffer.wrap(highLevelCode);
            hlBuffer.order(ByteOrder.LITTLE_ENDIAN);
            hlBuffer.position(position);
        }
    }

    /**
     * Task Schedule implementation that uses GPU and multicore backends. This constructor must be public. It is invoked using the reflection API.
     *
     * @param taskScheduleName
     *     Task-Schedule name
     */
    public TornadoTaskGraph(String taskScheduleName) {
        executionContext = new TornadoExecutionContext(taskScheduleName);
        hlBuffer = ByteBuffer.wrap(highLevelCode);
        hlBuffer.order(ByteOrder.LITTLE_ENDIAN);
        hlBuffer.rewind();
        bytecodeBuilder = null;
        event = null;
        this.taskGraphName = taskScheduleName;
        vmTable = new HashMap<>();
        argumentsLookUp = new HashSet<>();
        taskPackages = new ArrayList<>();
        streamOutObjects = new ArrayList<>();
        streamInObjects = new ArrayList<>();
        inputModesObjects = new ArrayList<>();
        outputModeObjects = new ArrayList<>();
        taskToPersistentObjectMap = new HashMap<>();
    }

    static void performStreamInObject(TaskGraph task, Object inputObject, final int dataTransferMode) {
        task.transferToDevice(dataTransferMode, inputObject);
    }

    static void performStreamInObject(TaskGraph task, List<Object> inputObjects, final int dataTransferMode) {
        int numObjectsCopyIn = inputObjects.size();
        switch (numObjectsCopyIn) {
            case 0 -> {
            }
            case 1 -> task.transferToDevice(dataTransferMode, inputObjects.getFirst());
            case 2 -> task.transferToDevice(dataTransferMode, inputObjects.get(0), inputObjects.get(1));
            case 3 -> task.transferToDevice(dataTransferMode, inputObjects.get(0), inputObjects.get(1), inputObjects.get(2));
            case 4 -> task.transferToDevice(dataTransferMode, inputObjects.get(0), inputObjects.get(1), inputObjects.get(2), inputObjects.get(3));
            case 5 -> task.transferToDevice(dataTransferMode, inputObjects.get(0), inputObjects.get(1), inputObjects.get(2), inputObjects.get(3), inputObjects.get(4));
            case 6 -> task.transferToDevice(dataTransferMode, inputObjects.get(0), inputObjects.get(1), inputObjects.get(2), inputObjects.get(3), inputObjects.get(4), inputObjects.get(5));
            case 7 -> task.transferToDevice(dataTransferMode, inputObjects.get(0), inputObjects.get(1), inputObjects.get(2), inputObjects.get(3), inputObjects.get(4), inputObjects.get(5), inputObjects
                    .get(6));
            case 8 -> task.transferToDevice(dataTransferMode, inputObjects.get(0), inputObjects.get(1), inputObjects.get(2), inputObjects.get(3), inputObjects.get(4), inputObjects.get(5), inputObjects
                    .get(6), inputObjects.get(7));
            case 9 -> task.transferToDevice(dataTransferMode, inputObjects.get(0), inputObjects.get(1), inputObjects.get(2), inputObjects.get(3), inputObjects.get(4), inputObjects.get(5), inputObjects
                    .get(6), inputObjects.get(7), inputObjects.get(8));
            case 10 -> task.transferToDevice(dataTransferMode, inputObjects.get(0), inputObjects.get(1), inputObjects.get(2), inputObjects.get(3), inputObjects.get(4), inputObjects.get(5),
                    inputObjects.get(6), inputObjects.get(7), inputObjects.get(8), inputObjects.get(9));
            case 11 -> task.transferToDevice(dataTransferMode, inputObjects.get(0), inputObjects.get(1), inputObjects.get(2), inputObjects.get(3), inputObjects.get(4), inputObjects.get(5),
                    inputObjects.get(6), inputObjects.get(7), inputObjects.get(8), inputObjects.get(9), inputObjects.get(10));
            case 12 -> task.transferToDevice(dataTransferMode, inputObjects.get(0), inputObjects.get(1), inputObjects.get(2), inputObjects.get(3), inputObjects.get(4), inputObjects.get(5),
                    inputObjects.get(6), inputObjects.get(7), inputObjects.get(8), inputObjects.get(9), inputObjects.get(10), inputObjects.get(11));
            case 13 -> task.transferToDevice(dataTransferMode, inputObjects.get(0), inputObjects.get(1), inputObjects.get(2), inputObjects.get(3), inputObjects.get(4), inputObjects.get(5),
                    inputObjects.get(6), inputObjects.get(7), inputObjects.get(8), inputObjects.get(9), inputObjects.get(10), inputObjects.get(11), inputObjects.get(12));
            case 14 -> task.transferToDevice(dataTransferMode, inputObjects.get(0), inputObjects.get(1), inputObjects.get(2), inputObjects.get(3), inputObjects.get(4), inputObjects.get(5),
                    inputObjects.get(6), inputObjects.get(7), inputObjects.get(8), inputObjects.get(9), inputObjects.get(10), inputObjects.get(11), inputObjects.get(12), inputObjects.get(13));
            case 15 -> task.transferToDevice(dataTransferMode, inputObjects.get(0), inputObjects.get(1), inputObjects.get(2), inputObjects.get(3), inputObjects.get(4), inputObjects.get(5),
                    inputObjects.get(6), inputObjects.get(7), inputObjects.get(8), inputObjects.get(9), inputObjects.get(10), inputObjects.get(11), inputObjects.get(12), inputObjects.get(13),
                    inputObjects.get(14));
            default -> System.out.println("COPY-IN Not supported yet: " + numObjectsCopyIn);
        }
    }

    static void performStreamOutThreads(final int mode, TaskGraph task, Object outputObject) {
        task.transferToHost(mode, outputObject);
    }

    static void performStreamOutThreads(final int mode, TaskGraph task, List<Object> outputArrays) {
        int numObjectsCopyOut = outputArrays.size();
        switch (numObjectsCopyOut) {
            case 0 -> {
            }
            case 1 -> task.transferToHost(mode, outputArrays.getFirst());
            case 2 -> task.transferToHost(mode, outputArrays.get(0), outputArrays.get(1));
            case 3 -> task.transferToHost(mode, outputArrays.get(0), outputArrays.get(1), outputArrays.get(2));
            case 4 -> task.transferToHost(mode, outputArrays.get(0), outputArrays.get(1), outputArrays.get(2), outputArrays.get(3));
            case 5 -> task.transferToHost(mode, outputArrays.get(0), outputArrays.get(1), outputArrays.get(2), outputArrays.get(3), outputArrays.get(4));
            case 6 -> task.transferToHost(mode, outputArrays.get(0), outputArrays.get(1), outputArrays.get(2), outputArrays.get(3), outputArrays.get(4), outputArrays.get(5));
            case 7 -> task.transferToHost(mode, outputArrays.get(0), outputArrays.get(1), outputArrays.get(2), outputArrays.get(3), outputArrays.get(4), outputArrays.get(5), outputArrays.get(6));
            case 8 -> task.transferToHost(mode, outputArrays.get(0), outputArrays.get(1), outputArrays.get(2), outputArrays.get(3), outputArrays.get(4), outputArrays.get(5), outputArrays.get(6),
                    outputArrays.get(7));
            case 9 -> task.transferToHost(mode, outputArrays.get(0), outputArrays.get(1), outputArrays.get(2), outputArrays.get(3), outputArrays.get(4), outputArrays.get(5), outputArrays.get(6),
                    outputArrays.get(7), outputArrays.get(8));
            case 10 -> task.transferToHost(mode, outputArrays.get(0), outputArrays.get(1), outputArrays.get(2), outputArrays.get(3), outputArrays.get(4), outputArrays.get(5), outputArrays.get(6),
                    outputArrays.get(7), outputArrays.get(8), outputArrays.get(9));
            case 11 -> task.transferToHost(mode, outputArrays.get(0), outputArrays.get(1), outputArrays.get(2), outputArrays.get(3), outputArrays.get(4), outputArrays.get(5), outputArrays.get(6),
                    outputArrays.get(7), outputArrays.get(8), outputArrays.get(9), outputArrays.get(10));
            case 12 -> task.transferToHost(mode, outputArrays.get(0), outputArrays.get(1), outputArrays.get(2), outputArrays.get(3), outputArrays.get(4), outputArrays.get(5), outputArrays.get(6),
                    outputArrays.get(7), outputArrays.get(8), outputArrays.get(9), outputArrays.get(10), outputArrays.get(11));
            case 13 -> task.transferToHost(mode, outputArrays.get(0), outputArrays.get(1), outputArrays.get(2), outputArrays.get(3), outputArrays.get(4), outputArrays.get(5), outputArrays.get(6),
                    outputArrays.get(7), outputArrays.get(8), outputArrays.get(9), outputArrays.get(10), outputArrays.get(11), outputArrays.get(12));
            case 14 -> task.transferToHost(mode, outputArrays.get(0), outputArrays.get(1), outputArrays.get(2), outputArrays.get(3), outputArrays.get(4), outputArrays.get(5), outputArrays.get(6),
                    outputArrays.get(7), outputArrays.get(8), outputArrays.get(9), outputArrays.get(10), outputArrays.get(11), outputArrays.get(12), outputArrays.get(13));
            case 15 -> task.transferToHost(mode, outputArrays.get(0), outputArrays.get(1), outputArrays.get(2), outputArrays.get(3), outputArrays.get(4), outputArrays.get(5), outputArrays.get(6),
                    outputArrays.get(7), outputArrays.get(8), outputArrays.get(9), outputArrays.get(10), outputArrays.get(11), outputArrays.get(12), outputArrays.get(13), outputArrays.get(14));
            default -> System.out.println("COPY-OUT Not supported yet: " + numObjectsCopyOut);
        }
    }

    @Override
    public String getTaskGraphName() {
        return taskGraphName;
    }

    @Override
    public void useDefaultThreadScheduler(boolean use) {
        executionContext.setDefaultThreadScheduler(use);
    }

    @Override
    public boolean isFinished() {
        return this.isFinished;
    }

    @Override
    public Set<Object> getArgumentsLookup() {
        return argumentsLookUp;
    }

    public TornadoTaskGraph createImmutableTaskGraph() {

        TornadoTaskGraph newTaskGraph = new TornadoTaskGraph(this.taskGraphName);

        newTaskGraph.accesses = this.accesses;
        newTaskGraph.inputModesObjects = Collections.unmodifiableList(this.inputModesObjects);
        newTaskGraph.streamInObjects = Collections.unmodifiableList(this.streamInObjects);
        newTaskGraph.outputModeObjects = Collections.unmodifiableList(this.outputModeObjects);
        newTaskGraph.taskToPersistentObjectMap = Collections.unmodifiableMap(this.taskToPersistentObjectMap);

        newTaskGraph.lastExecutedTaskGraph = this.lastExecutedTaskGraph;
        newTaskGraph.externalProducers = List.copyOf(this.externalProducers);
        newTaskGraph.crossPlanObjects.addAll(this.crossPlanObjects);

        newTaskGraph.streamOutObjects = Collections.unmodifiableList(this.streamOutObjects);
        newTaskGraph.hlBuffer = this.hlBuffer;

        newTaskGraph.executionContext = this.executionContext.clone();

        newTaskGraph.taskPackages = Collections.unmodifiableList(this.taskPackages);
        newTaskGraph.argumentsLookUp = Collections.unmodifiableSet(this.argumentsLookUp);
        newTaskGraph.unifiedMemoryDeclared = this.unifiedMemoryDeclared;

        newTaskGraph.reduceTaskGraph = this.reduceTaskGraph;
        newTaskGraph.analysisTaskGraph = this.analysisTaskGraph;
        newTaskGraph.highLevelCode = this.highLevelCode;

        newTaskGraph.timeProfiler = this.timeProfiler;
        newTaskGraph.gridScheduler = this.gridScheduler;

        // Pass the profiler to the execution context
        newTaskGraph.executionContext.withProfiler(timeProfiler);

        // The graph object is used when rewriting task-graphs (e.g., reductions)

        return newTaskGraph;
    }

    @Override
    public void enableProfiler(ProfilerMode profilerMode) {
        this.profilerMode = profilerMode;
        ProfilerActivation.enableFromApi(profilerMode == ProfilerMode.SILENT);
    }

    /**
     * Apple's OpenCL implementation on macOS is deprecated and its event-profiling timestamps are not
     * reliable (kernel/dispatch/copy timers can report values that are not physically possible on the
     * underlying hardware). Warn the user once per JVM run so profiler-based conclusions on this
     * platform are not taken at face value.
     */
    private void warnIfAppleOpenCLProfiler() {
        if (appleOpenCLProfilerWarningShown) {
            return;
        }
        try {
            TornadoDevice device = executionContext.getDeviceOfFirstTask();
            if (device == null || device.getTornadoVMBackend() != TornadoVMBackendType.OPENCL) {
                return;
            }
            String platformName = device.getPlatformName();
            if (platformName != null && platformName.toLowerCase().contains("apple")) {
                appleOpenCLProfilerWarningShown = true;
                System.out.println(WARNING_APPLE_OPENCL_PROFILER_MESSAGE);
            }
        } catch (Exception e) {
            // Best-effort diagnostic only; never let it interfere with execution.
        }
    }

    @Override
    public Collection<?> getOutputs() {
        return streamOutObjects;
    }

    @Override
    public void disableProfiler() {
        ProfilerActivation.disableFromApi();
        this.timeProfiler = null;
        this.profilerMode = null;
    }

    @Override
    public void withConcurrentDevices() {
        this.isConcurrentDevicesEnabled = true;
    }

    @Override
    public void withoutConcurrentDevices() {
        this.isConcurrentDevicesEnabled = false;
    }

    @Override
    public void withIntraPlanConcurrency() {
        executionContext.setIntraPlanConcurrencyEnabled(true);
    }

    @Override
    public void withoutIntraPlanConcurrency() {
        executionContext.setIntraPlanConcurrencyEnabled(false);
    }

    @Override
    public void withStagedTransfers() {
        executionContext.setStagedTransfersEnabled(true);
    }

    @Override
    public void withoutStagedTransfers() {
        executionContext.setStagedTransfersEnabled(false);
    }

    @Override
    public void withCUDAPendingLaunchCount(int count) {
        executionContext.setCUDAPendingLaunchCount(count);
    }

    @Override
    public void withThreadInfo() {
        meta().enableThreadInfo();
    }

    @Override
    public void withoutThreadInfo() {
        meta().disableThreadInfo();
    }

    @Override
    public void withPrintKernel() {
        meta().enablePrintKernel();
    }

    @Override
    public void withoutPrintKernel() {
        meta().disablePrintKernel();
    }

    @Override
    public void withGridScheduler(GridScheduler gridScheduler) {
        this.gridScheduler = gridScheduler;
    }

    /** The grid scheduler set on this graph, or null: the reduction rewrite carries it over. */
    GridScheduler getGridScheduler() {
        return gridScheduler;
    }

    @Override
    public long getCurrentDeviceMemoryUsage() {
        return executionContext.getCurrentDeviceMemoryUsage();
    }

    @Override
    public Map<String, List<Object>> getPersistedTaskToObjectsMap() {
        return executionContext.getPersistedTaskToObjectsMap();
    }

    @Override
    /**
     * Both halves of it, together, which is the reason this exists as one call.
     *
     * <p>
     * The meta flag suppresses the compiler's fusion phase for this task; the NVRTC option stops
     * the backend compiler contracting the separated multiply and add back together. Either alone
     * leaves the device fusing, so a caller must not be able to ask for one of them.
     */
    public void withDynamicShapes() {
        executionContext.meta().setDynamicShapes(true);
    }

    public void withStrictFloatingPoint() {
        executionContext.meta().setStrictFloatingPoint(true);
        String existing = executionContext.meta().getCompilerFlags(TornadoVMBackendType.CUDA);
        if (existing == null || !existing.contains("-fmad")) {
            String combined = (existing == null || existing.isBlank()) ? "--fmad=false" : existing + " --fmad=false";
            executionContext.meta().setCompilerFlags(TornadoVMBackendType.CUDA, combined);
        }
        String hip = executionContext.meta().getCompilerFlags(TornadoVMBackendType.HIP);
        if (hip == null || !hip.contains("-ffp-contract")) {
            executionContext.meta().setCompilerFlags(TornadoVMBackendType.HIP, (hip == null || hip.isBlank()) ? "-ffp-contract=off" : hip + " -ffp-contract=off");
        }
        // OpenCL: the default options relax IEEE semantics (-cl-fast-relaxed-math lets the compiler
        // reassociate, so (2^52 + x) - 2^52 folds to x) and fuse (-cl-mad-enable). Strict drops both and
        // asks for correctly rounded float division and sqrt (OpenCL allows 2.5 and 3 ulp: x / x is then
        // not always 1).
        String opencl = executionContext.meta().getCompilerFlags(TornadoVMBackendType.OPENCL);
        if (opencl != null) {
            executionContext.meta().setCompilerFlags(TornadoVMBackendType.OPENCL, strictOpenCLFlags(opencl));
        }
    }

    /** OpenCL build options without the IEEE relaxations, with correctly rounded float division and sqrt. */
    public static String strictOpenCLFlags(String flags) {
        String strict = flags.replace("-cl-fast-relaxed-math", "").replace("-cl-mad-enable", "").replaceAll("\\s+", " ").trim();
        if (!strict.contains("-cl-fp32-correctly-rounded-divide-sqrt")) {
            strict = (strict + " -cl-fp32-correctly-rounded-divide-sqrt").trim();
        }
        return strict;
    }

    /**
     * The flags are added to the backend's JVM-wide defaults -- for CUDA the
     * {@code tornado.cuda.compile.profile} options, {@code tornado.cuda.compiler.flags}, and the
     * {@code --fmad=false} that {@code tornado.enable.fma=false} and {@link #withStrictFloatingPoint()}
     * imply; for OpenCL {@code tornado.opencl.compiler.flags} -- with an option given here replacing
     * a default of the same name (see {@link CompilerFlags}). Replacing the defaults outright
     * silently dropped them, and repeating one is an NVRTC error. Each call starts again from the
     * defaults, so a second call replaces the first.
     */
    public void withCompilerFlags(TornadoVMBackendType backendType, String compilerFlags) {
        boolean strict = executionContext.meta().isStrictFloatingPoint();
        String merged = CompilerFlags.forPlan(backendType, defaultCompilerFlags(backendType), compilerFlags, strict);
        if (strict && backendType == TornadoVMBackendType.OPENCL) {
            // The merge brings the relaxed OpenCL defaults back; a strict plan builds without them.
            merged = strictOpenCLFlags(merged);
        }
        executionContext.meta().setCompilerFlags(backendType, merged);
    }

    private static String defaultCompilerFlags(TornadoVMBackendType backendType) {
        return switch (backendType) {
            case OPENCL -> OpenCLFlags.COMPILER_FLAGS.get();
            case CUDA -> CompilerFlags.cudaDefaults();
            case HIP -> CompilerFlags.hipDefaults();
            case METAL -> MetalFlags.COMPILER_FLAGS.get();
            default -> "";
        };
    }

    @Override
    public void mapOnDeviceMemoryRegion(Object destArray, Object srcArray, long offset, TornadoTaskGraphInterface taskGraphSrc) {
        checkNotUnifiedMemory(destArray);
        ((TornadoTaskGraph) taskGraphSrc).checkNotUnifiedMemory(srcArray);

        TornadoTaskGraph graphSrc = (TornadoTaskGraph) taskGraphSrc;
        Access objectAccessSrc = graphSrc.getObjectAccess(srcArray);
        final LocalObjectState localStateSrc = graphSrc.executionContext.getLocalStateObject(srcArray, objectAccessSrc);
        final DataObjectState dataObjectStateSrc = localStateSrc.getDataObjectState();

        // The device is the same for both task-graphs
        final TornadoXPUDevice device = graphSrc.meta().getXPUDevice();

        final XPUDeviceBufferState deviceStateSrc = dataObjectStateSrc.getDeviceBufferState(device);

        Access objectAccessDest = getObjectAccess(destArray);
        final LocalObjectState localStateDest = executionContext.getLocalStateObject(destArray, objectAccessDest);
        final DataObjectState dataObjectStateDest = localStateDest.getDataObjectState();
        final XPUDeviceBufferState deviceStateDest = dataObjectStateDest.getDeviceBufferState(device);

        // We need to alloc if needed
        if (!deviceStateDest.hasObjectBuffer()) {
            device.allocate(destArray, 0, deviceStateDest, objectAccessDest);
        }

        final TornadoXPUDevice deviceDest = meta().getXPUDevice();
        // destDevice and device must be the same

        // Then we need to copy the pointers
        deviceDest.mapDeviceRegion(executionPlanId, destArray, srcArray, deviceStateSrc, deviceStateDest, offset);
    }

    @Override
    public void updateObjectAccess() {
        // iterate over stream-in and stream-out objects and, if the mode is UNDER_DEMAND, update their Access to READ-WRITE
        HashMap<Object, Access> objectAccesses = executionContext.getObjectsAccesses();

        for (StreamingObject inputStreamObject : inputModesObjects) {
            if (inputStreamObject.getMode() == DataTransferMode.UNDER_DEMAND) {
                Object streamInObject = inputStreamObject.getObject();
                Access currentAccess = objectAccesses.get(streamInObject);
                if (currentAccess != Access.READ_WRITE) {
                    objectAccesses.replace(streamInObject, currentAccess, Access.READ_WRITE);
                }
            }
        }

        for (StreamingObject outputStreamObject : outputModeObjects) {
            if (outputStreamObject.getMode() == DataTransferMode.UNDER_DEMAND) {
                Object streamOutObject = outputStreamObject.getObject();
                Access currentAccess = objectAccesses.get(streamOutObject);
                if (currentAccess != Access.READ_WRITE) {
                    objectAccesses.replace(streamOutObject, currentAccess, Access.READ_WRITE);
                }
            }
        }

        for (StreamingObject outputStreamObject : outputModeObjects) {
            if (outputStreamObject.getMode() == DataTransferMode.UNDER_DEMAND) {
                Object streamOutObject = outputStreamObject.getObject();
                Access currentAccess = objectAccesses.get(streamOutObject);
                if (currentAccess != Access.READ_WRITE) {
                    objectAccesses.replace(streamOutObject, currentAccess, Access.READ_WRITE);
                }
            }
        }
    }

    @Override
    public boolean isGridRegistered() {
        return checkGridSchedulerNames();
    }

    @Override
    public void setLastExecutedTaskGraph(TornadoTaskGraphInterface lastExecutedTaskGraph) {
        this.lastExecutedTaskGraph = lastExecutedTaskGraph;
    }

    @Override
    public void setPlanTaskGraphs(List<TornadoTaskGraphInterface> planTaskGraphs) {
        this.planTaskGraphs = planTaskGraphs;
    }

    @Override
    public long getTotalBytesTransferred() {
        return getProfilerValue(ProfilerType.TOTAL_COPY_IN_SIZE_BYTES) + getProfilerValue(TOTAL_COPY_OUT_SIZE_BYTES);
    }

    @Override
    public long getTotalDeviceMemoryUsage() {
        return getProfilerValue(ALLOCATION_BYTES);
    }

    @Override
    public SchedulableTask getTask(String id) {
        return executionContext.getTask(id);
    }

    /**
     * Returns the device attached to any of the tasks. Currently, TornadoVM executes all tasks that belong to the same task-schedule on the same device. Therefore, this call returns the device
     * attached to the first task or the first task is planning to be executed.
     *
     * @return {@link TornadoDevice}
     */
    @Override
    public TornadoDevice getDevice() {
        return executionContext.getDeviceOfFirstTask();
    }

    @Override
    public void setDevice(TornadoDevice device) {

        Optional<TornadoDevice> oldDevice = currentDeviceHolding(device);

        // prevent to set again the same device as it invalidates its state
        if (oldDevice.filter(device::equals).isPresent()) {
            reuseDeviceBuffersForSameDevice(device);
            return;
        }

        meta().setDevice(device);

        // Recompile for the new device unless its code is cached.
        for (int i = 0; i < executionContext.getTaskCount(); i++) {
            SchedulableTask task = executionContext.getTask(i);
            task.meta().setDevice(device);
            if (task instanceof CompilableTask compilableTask) {
                if (!meta().getXPUDevice().getDeviceContext().isCached(executionPlanId, compilableTask.getMethod().getName(), compilableTask)) {
                    updateInner(i, executionContext.getTask(i));
                }
            }
        }

        oldDevice.ifPresent(old -> {
            if (hasUnifiedMemory()) {
                old.sync(executionPlanId);
            }
            moveLockedBuffers(old, device);
        });

        // Set Thread-Schedulers to Default Value
        for (int i = 0; i < executionContext.getTaskCount(); i++) {
            SchedulableTask task = executionContext.getTask(i);
            task.meta().resetThreadBlocks();
        }

    }

    /**
     * The graph's current device, or empty when it can hold nothing of the graph: a device the graph
     * has never resolved, on another backend than {@code target}. Resolving it only to compare would
     * create its backend (OpenCL's platforms and contexts, say, for a graph moved to a CUDA device
     * before it first runs); on {@code target}'s backend, which exists, resolving it costs nothing.
     */
    private Optional<TornadoDevice> currentDeviceHolding(TornadoDevice target) {
        return meta().isXPUDeviceResolved() || meta().getBackendIndex() == target.getBackendIndex() ? Optional.of(meta().getXPUDevice()) : Optional.empty();
    }

    /** Releases the buffers locked on {@code from} and locks them on {@code to}. */
    private void moveLockedBuffers(TornadoDevice from, TornadoDevice to) {
        for (LocalObjectState localState : executionContext.getObjectStates()) {
            final XPUDeviceBufferState deviceState = localState.getDataObjectState().getDeviceBufferState(from);
            if (deviceState.isLockedBuffer()) {
                releaseObjectFromDeviceMemory(localState, from);
                reuseDeviceBufferObject(localState, to);
            }
        }
    }

    private void reuseDeviceBuffersForSameDevice(TornadoDevice device) {
        for (LocalObjectState localState : executionContext.getObjectStates()) {
            reuseDeviceBufferObject(localState, device);
        }
    }

    @Override
    public void updatePersistedObjectState() {
        // Objects declared with consumeFromDevice(producerName, ...) are resolved against the named
        // producer directly. Relying on the producer being the *previously executed* graph (the old
        // behaviour) breaks for any plan that revisits graphs, e.g. an iterative solver that runs
        // producer -> consumerA -> consumerA -> consumerB: by the time consumerB runs, the previously
        // executed graph is consumerA and the aliasing was silently skipped, so the consumer read a
        // separate (stale) device buffer.
        boolean aliasedByName = aliasNamedProducers();

        if (this.lastExecutedTaskGraph == null) {
            //this indicates that this is the first task-graph executed
            return;
        }

        TornadoTaskGraph graphSrc = (TornadoTaskGraph) this.lastExecutedTaskGraph;
        if (graphSrc == this) {
            // re-executing the same graph: nothing to import
            return;
        }
        List<Object> objectsToSync = executionContext.getPersistedTaskToObjectsMap().get(graphSrc.taskGraphName);

        if (objectsToSync == null) {
            if (aliasedByName) {
                // The objects consumed by name are resolved; the ones consumed without a producer
                // name (registered under this graph's own name) still come from the previously
                // executed graph, as they do in a graph that names no producer at all.
                List<Object> unnamed = executionContext.getPersistedTaskToObjectsMap().get(taskGraphName);
                if (unnamed == null) {
                    return;
                }
                objectsToSync = new ArrayList<>(unnamed);
            } else {
                // Empty consumeFromDevice (no explicit source task-graph name): the objects to
                // synchronise from the previously executed task-graph are exactly the ones marked
                // as consumed/on-device. The graph's own persisted *outputs* must NOT be included:
                // they are produced by this graph, so flagging them as persisted (see
                // TornadoVMInterpreter#isPersistentObject) would make the interpreter skip their
                // allocation and dereference a null device buffer. Each consumed object is also
                // registered individually (not as a nested list) so that a reused task-graph does
                // not end up with an ArrayList among its device objects.
                objectsToSync = new ArrayList<>();
                for (LocalObjectState localState : executionContext.getObjectStates()) {
                    if (localState.isOnDevice()) {
                        Object consumedObject = localState.getObject();
                        objectsToSync.add(consumedObject);
                        executionContext.addPersistedObject(graphSrc.taskGraphName, consumedObject);
                    }
                }
            }
        }

        for (Object objectToSync : objectsToSync) {
            importDeviceBuffer(graphSrc, objectToSync);
        }
    }

    /**
     * Points this graph's device buffers at the buffers of the named producing graphs, for every
     * object registered through {@code consumeFromDevice(producerName, ...)}.
     *
     * @return whether at least one object was resolved this way.
     */
    private boolean aliasNamedProducers() {
        if (planTaskGraphs == null && externalProducers.isEmpty()) {
            return false;
        }
        if (externalProducers.isEmpty()) {
            // Producers of another plan always take the locked, checked path below.
            Boolean rebound = rebindNamedProducers();
            if (rebound != null) {
                return rebound;
            }
        }
        return resolveNamedProducers();
    }

    /**
     * Applies the cached named-producer bindings again, without looking the objects up. Each
     * producer buffer is read once, as the full resolution reads it.
     *
     * @return whether an object was bound, or null when there are no valid cached bindings.
     */
    private Boolean rebindNamedProducers() {
        NamedBindings cached = namedBindings;
        if (cached == null || !cached.resolvedFrom(planTaskGraphs, meta().getXPUDevice(), executionContext.getPersistedTaskToObjectsMap())) {
            return null;
        }
        for (NamedBinding binding : cached.bindings()) {
            XPUBuffer buffer = binding.source().getXPUBuffer();
            if (buffer == null || binding.producer().meta().getXPUDevice() != binding.device()) {
                // A producer released its buffer or moved to another device: resolve everything again.
                return null;
            }
            binding.destination().setXPUBuffer(buffer);
        }
        return cached.bindings().length > 0;
    }

    /** Looks up every object consumed from a named producer and binds it; caches the result when all of them bind. */
    private boolean resolveNamedProducers() {
        namedBindings = null;
        // Captured before the lookups: inputs that change during them make the entry stale, not wrong.
        NamedBindings inputs = externalProducers.isEmpty() ? NamedBindings.capture(planTaskGraphs, meta().getXPUDevice(), executionContext.getPersistedTaskToObjectsMap()) : null;
        List<NamedBinding> bindings = inputs != null ? new ArrayList<>() : null;
        List<TornadoTaskGraphInterface> candidates = new ArrayList<>(externalProducers);
        if (inputs != null) {
            // Resolve from the snapshot, so the cached bindings match the inputs recorded with them.
            if (inputs.planGraphs() != null) {
                Collections.addAll(candidates, inputs.planGraphs());
            }
        } else if (planTaskGraphs != null) {
            candidates.addAll(planTaskGraphs);
        }
        Iterable<Map.Entry<String, List<Object>>> persistedEntries = inputs != null ? inputs.persistedEntries() : executionContext.getPersistedTaskToObjectsMap().entrySet();
        boolean aliased = false;
        for (Map.Entry<String, List<Object>> entry : persistedEntries) {
            final String producerName = entry.getKey();
            if (producerName == null || producerName.equals(taskGraphName)) {
                continue;
            }
            TornadoTaskGraph producer = null;
            for (TornadoTaskGraphInterface candidate : candidates) {
                if (candidate instanceof TornadoTaskGraph taskGraph && producerName.equals(taskGraph.taskGraphName)) {
                    producer = taskGraph;
                    break;
                }
            }
            if (producer == null || producer == this) {
                continue;
            }
            if (externalProducers.contains(producer)) {
                aliased |= importFromExternalProducer(producer, entry.getValue());
                continue;
            }
            for (Object objectToSync : entry.getValue()) {
                NamedBinding binding = bindDeviceBuffer(producer, objectToSync);
                if (binding == null) {
                    // Not bound (the producer has not run yet): nothing to cache this time.
                    bindings = null;
                } else {
                    aliased = true;
                    if (bindings != null) {
                        bindings.add(binding);
                    }
                }
            }
        }
        if (bindings != null) {
            namedBindings = inputs.withBindings(bindings);
        }
        return aliased;
    }

    /**
     * Binds the buffers of a producer from another execution plan. The producer's lock keeps its
     * thread from allocating or releasing those buffers meanwhile. Without a buffer to bind, the
     * graph would silently run on a buffer of its own, so that is an error.
     */
    private boolean importFromExternalProducer(TornadoTaskGraph producer, List<Object> objects) {
        synchronized (producer.executionLock) {
            for (Object object : objects) {
                if (!importDeviceBuffer(producer, object)) {
                    throw new TornadoRuntimeException("[ERROR] Task-graph " + taskGraphName + " consumes " + object + " from task-graph " + producer.taskGraphName
                            + " of another execution plan, which has no device buffer for it: the producer has to persist it, run at least once before, and stay open.");
                }
                boundFromOtherPlans.add(object);
            }
        }
        return !objects.isEmpty();
    }

    /**
     * Makes {@code objectToSync} in this graph refer to the device buffer that {@code graphSrc}
     * allocated for it. Returns false when the producer has no buffer yet (it has not run).
     */
    private boolean importDeviceBuffer(TornadoTaskGraph graphSrc, Object objectToSync) {
        return bindDeviceBuffer(graphSrc, objectToSync) != null;
    }

    /** {@link #importDeviceBuffer}, returning the binding it made, or null when it made none. */
    private NamedBinding bindDeviceBuffer(TornadoTaskGraph graphSrc, Object objectToSync) {
        Access objectAccessSrc = graphSrc.getObjectAccess(objectToSync);
        if (objectAccessSrc == null) {
            return null;
        }
        LocalObjectState localStateSrc = graphSrc.executionContext.getLocalStateObject(objectToSync, objectAccessSrc);
        if (localStateSrc == null) {
            return null;
        }
        DataObjectState dataObjectStateSrc = localStateSrc.getDataObjectState();

        // The device is the same for both task-graphs
        TornadoXPUDevice device = graphSrc.meta().getXPUDevice();
        XPUDeviceBufferState deviceStateSrc = dataObjectStateSrc.getDeviceBufferState(device);

        Access objectAccessDest = Access.READ_WRITE;
        LocalObjectState localStateDest = executionContext.getLocalStateObject(objectToSync, objectAccessDest);
        if (localStateDest == null) {
            return null;
        }
        if (!graphSrc.meta().getXPUDevice().equals(executionContext.meta().getXPUDevice())) {
            throw new TornadoRuntimeException("[ERROR] Object " + objectToSync + " is not on the same device persisted and consumed: " + graphSrc.meta()
                    .getXPUDevice() + " " + " vs " + executionContext.meta().getXPUDevice());
        }

        if (deviceStateSrc.getXPUBuffer() == null) {
            // the producer has not executed yet, so there is no device buffer to alias
            return null;
        }

        DataObjectState dataObjectStateDest = localStateDest.getDataObjectState();
        XPUDeviceBufferState deviceStateDest = dataObjectStateDest.getDeviceBufferState(device);

        deviceStateDest.setXPUBuffer(deviceStateSrc.getXPUBuffer());
        return new NamedBinding(graphSrc, device, deviceStateSrc, deviceStateDest);
    }

    @Override
    public void setDevice(String taskName, TornadoDevice device) {
        if (hasUnifiedMemory()) {
            throw new TornadoRuntimeException("consumeFromUnifiedMemory requires one device per task graph; use withDevice(device)");
        }

        Optional<TornadoDevice> oldDevice = currentDeviceHolding(device);

        // Recompile for the new device unless its code is cached.
        for (int i = 0; i < executionContext.getTaskCount(); i++) {
            SchedulableTask task = executionContext.getTask(i);
            String name = task.getId();
            if (name.equals(taskName)) {
                task.meta().setDevice(device);
                if (task instanceof CompilableTask) {
                    if (!task.getDevice().getDeviceContext().isCached(executionPlanId, ((CompilableTask) task).getMethod().getName(), task)) {
                        updateInner(i, task);
                    }
                }
            }
        }

        oldDevice.ifPresent(old -> moveLockedBuffers(old, device));

        // Set Thread-Schedulers to Default Value
        for (int i = 0; i < executionContext.getTaskCount(); i++) {
            SchedulableTask task = executionContext.getTask(i);
            task.meta().resetThreadBlocks();
        }

    }

    @Override
    public TornadoXPUDevice getDeviceForTask(String id) {
        return executionContext.getDeviceForTask(id);
    }

    private void updateInner(int index, SchedulableTask task) {
        executionContext.setTask(index, task);
    }

    @Override
    public void addInner(SchedulableTask task) {
        int index = executionContext.addTask(task);

        if (task instanceof CompilableTask compilableTask) {
            checkForMemorySegmentAsTaskParameter(compilableTask);
            // How the kernel reads and writes its parameters, from TC (KernelAccess).
            this.accesses = KernelAccess.of(compilableTask.getMethod(), compilableTask.meta().getArgumentsAccess().length);
        } else {
            // Pre-built and library tasks carry explicit accesses
            this.accesses = task.getArgumentsAccess();
        }

        // Prepare Initial Graph before the TornadoVM bytecode generation
        ensureHighLevelCodeCapacity(task.getArguments().length);
        hlBuffer.put(TornadoGraphBitcodes.CONTEXT.index());
        int globalTaskId = executionContext.getTaskCountAndIncrement();
        hlBuffer.putInt(globalTaskId);
        hlBuffer.putInt(index);

        // create parameter list
        final Object[] args = task.getArguments();
        hlBuffer.put(TornadoGraphBitcodes.ARG_LIST.index());
        hlBuffer.putInt(args.length);
        int i = 0;

        for (final Object arg : args) {
            // A library task's text argument -- a path or a pattern, often a mutable holder such as
            // a StringBuilder so one plan can name a different file every execution -- is read by
            // the provider on the host and never by the device. It is passed like a constant, by
            // reference to the Java object, instead of being serialised into a device buffer:
            // that serialisation is sized when first done, so a holder that later grows overflows
            // it, and it cannot represent the holder's byte[] at all.
            final boolean hostOnly = task instanceof LibraryTask && arg instanceof CharSequence;
            index = hostOnly ? executionContext.insertConstant(arg) : executionContext.insertVariable(arg, accesses[i]);
            if (hostOnly || arg.getClass().isPrimitive() || RuntimeUtilities.isBoxedPrimitiveClass(arg.getClass())) {
                hlBuffer.put(TornadoGraphBitcodes.LOAD_PRIM.index());
            } else {
                hlBuffer.put(TornadoGraphBitcodes.LOAD_REF.index());
            }
            hlBuffer.putInt(index);
            i++;
        }

        // launch code
        hlBuffer.put(TornadoGraphBitcodes.LAUNCH.index());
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
            timeProfiler.registerMethodHandle(ProfilerType.METHOD, task.getId(), methodName);
        }

    }

    private void updateDeviceContext() {
        executionContext.setDevice(meta().getXPUDevice());
    }

    /**
     * Warns about {@code -D<graph>.<task>.<suffix>} keys that no per-task option has, or that name a task the graph
     * does not have, and fails on a value the option does not accept.
     */
    private void checkTaskKeys() {
        if (taskKeysChecked) {
            return;
        }
        taskKeysChecked = true;
        OptionResolver resolver = OptionResolver.global();
        List<String> tasks = taskPackages.stream().map(TaskPackage::getId).toList();
        OptionRegistry.catalog().diagnoseTaskGraph(resolver.source(), taskGraphName, tasks).forEach(diagnostic -> resolver.reportOnce(diagnostic.key(), diagnostic.message()));
    }

    /**
     * Compile a {@link TaskGraph} into TornadoVM byte-code.
     *
     * @param setNewDevice:
     *     boolean that specifies if set a new device or not.
     */
    private TornadoVM compileGraphAndBuildVM(boolean setNewDevice) {
        checkTaskKeys();
        final ByteBuffer buffer = ByteBuffer.wrap(highLevelCode);
        buffer.order(ByteOrder.LITTLE_ENDIAN);
        buffer.limit(hlBuffer.position());

        final TornadoGraph tornadoGraph = TornadoGraphBuilder.buildGraph(executionContext, buffer);
        validateUnifiedMemory();
        validateDeviceViews();

        if (setNewDevice) {
            // setNewDevice does not need to propagate any further as executionContext is
            // updated. So, all the required state is set properly in the executionContext
            updateDeviceContext();
        }

        // TornadoVM byte-code generation
        TornadoVM tornadoVM = new TornadoVM(executionContext, tornadoGraph, timeProfiler);

        if (meta().isDebug()) {
            executionContext.dumpExecutionContextMeta();
            tornadoGraph.dumpTornadoGraph();
        }

        return tornadoVM;
    }

    private boolean compareDevices(Set<TornadoXPUDevice> lastDevices, TornadoXPUDevice device2) {
        return lastDevices.contains(device2);
    }

    @Override
    public boolean isLastDeviceListEmpty() {
        return executionContext.getLastDevices().isEmpty();
    }

    /**
     * It queries if the task has to be recompiled. It returns two values:
     * <p>
     * <li>compile: This indicates if it has to be re-compiled</li>
     * <li>updateDevice:This indicates if there is a new device for the same
     * task</li>
     * </p>
     *
     * @return {@link CompileInfo}
     */
    private CompileInfo extractCompileInfo() {
        if (bytecodeBuilder == null && isLastDeviceListEmpty()) {
            return COMPILE_ONLY;
        }

        if (bytecodeBuilder != null && !isLastDeviceListEmpty() && !(compareDevices(executionContext.getLastDevices(), meta().getXPUDevice()))) {
            return COMPILE_AND_UPDATE;
        }

        if (updateData && (gridScheduler == null || !hasWorkerGridForAllTasks())) {
            return COMPILE_ONLY;
        }

        if (!compareDevices(executionContext.getLastDevices(), meta().getXPUDevice())) {
            return COMPILE_AND_UPDATE;
        }

        return NOT_COMPILE_UPDATE;
    }

    /*
     * TornadoVM should not recompile if there is a worker grid for each task.
     * Otherwise, there is a combination of the
     *
     * @Parallel API and the Grid Task. The @Parallel task might need the loop bound
     * updated. TODO This check will no longer be needed once we pass the loop
     * bounds via the call wrapper instead of constant folding.
     */
    private boolean hasWorkerGridForAllTasks() {
        for (TaskPackage taskPackage : taskPackages) {
            if (!gridScheduler.contains(taskGraphName, taskPackage.getId())) {
                return false;
            }
        }
        return true;
    }

    private boolean compileComputeGraphToTornadoVMBytecode() {
        CompileInfo compileInfo = extractCompileInfo();
        if (compileInfo.compile) {
            timeProfiler.start(ProfilerType.TOTAL_BYTE_CODE_GENERATION);
            executionContext.scheduleTaskToDevices();
            TornadoVM tornadoVM = compileGraphAndBuildVM(compileInfo.updateDevice);
            vmTable.put(meta().getXPUDevice(), tornadoVM);
            timeProfiler.stop(ProfilerType.TOTAL_BYTE_CODE_GENERATION);
        }
        executionContext.addLastDevice(meta().getXPUDevice());

        vm = vmTable.get(meta().getXPUDevice());

        /*
         * Set the grid scheduler outside the constructor of the {@link
         * uk.ac.manchester.tornado.runtime.TornadoVM} object. The same TornadoVM object
         * will be used for different grid scheduler objects, if the
         * TornadoTaskSchedule::compile method is not called in different runs of the
         * same TaskSchedule.
         */
        vm.setGridScheduler(gridScheduler);

        if (updateData) {
            executionContext.newCallWrapper(true);
        } else {
            executionContext.newCallWrapper(compileInfo.updateDevice);
        }
        return compileInfo.compile;
    }

    private void updateProfiler() {
        if (!ProfilerActivation.isEnabled()) {
            return;
        }

        warnIfAppleOpenCLProfiler();

        if (!ProfilerActivation.keepsReport()) {
            timeProfiler.dumpJson(new StringBuilder(), this.getId());
        } else {
            bufferLogProfiler.append(timeProfiler.createJson(new StringBuilder(), this.getId()));
        }

        if (!ProfilerFlags.PROFILER_DUMP_DIR.get().isEmpty()) {
            String jsonFile = timeProfiler.createJson(new StringBuilder(), this.getId());
            RuntimeUtilities.profilerFileWriter(jsonFile);
        }
    }

    private void dumpDeoptimisationReason(TornadoBailoutRuntimeException e) {
        if (!DebugFlags.DEBUG.get()) {
            System.err.println(RED + "[Bailout] Running the sequential implementation. Enable --debug to see the reason." + RESET);
        } else {
            System.err.println(e.getMessage());
            for (StackTraceElement s : e.getStackTrace()) {
                System.err.println("\t" + s);
            }
        }
    }

    private void deoptimiseToSequentialJava(TornadoBailoutRuntimeException e) {
        if (hasUnifiedMemory() || hasDeviceViews()) {
            throw e;
        }
        dumpDeoptimisationReason(e);
        runAllTasksJavaSequential();
    }

    /**
     * Uploads the current host contents of the given objects, without running anything. Objects
     * this task-graph does not know are left to the other graphs of the plan.
     */
    @Override
    public void transferDataToDevice(ExecutorFrame executionPackage, Object... objects) {
        for (Object object : objects) {
            checkNotUnifiedMemory(object);
        }
        // A plan of many task-graphs asks every one of them to upload, and most of them do not
        // know the object. Answering that question first keeps the whole preparation - profiler,
        // bytecode check, device reset - off the graphs with nothing to do, which is what makes a
        // targeted upload cheap enough to sit in a per-iteration loop.
        if (!ownsAnyOf(objects)) {
            return;
        }
        prepareForDataTransfers(executionPackage);

        final TornadoXPUDevice device = meta().getXPUDevice();
        boolean uploaded = false;
        for (Object object : objects) {
            if (object == null || !argumentsLookUp.contains(object)) {
                continue;
            }
            final Access access = getObjectAccess(object);
            final LocalObjectState localState = executionContext.getLocalStateObject(object, access);
            final XPUDeviceBufferState deviceState = localState.getDataObjectState().getDeviceBufferState(device);
            if (!deviceState.hasObjectBuffer()) {
                // The plan may not have run yet, in which case nothing has allocated for this object.
                device.allocateObjects(new Object[] { object }, 0L, new XPUDeviceBufferState[] { deviceState }, new Access[] { access });
                if (RuntimeFlags.REUSE_DEVICE_BUFFERS.get()) {
                    deviceState.setLockBuffer(true);
                }
            }
            device.streamIn(executionPlanId, object, 0L, 0L, deviceState, null);
            uploaded = true;
        }

        if (uploaded) {
            device.sync(executionPlanId);
        }
    }

    private boolean ownsAnyOf(Object... objects) {
        for (Object object : objects) {
            if (object != null && argumentsLookUp.contains(object)) {
                return true;
            }
        }
        return false;
    }

    private void prepareForDataTransfers(ExecutorFrame executionPackage) {
        setupProfiler();
        getDevice().getDeviceContext().setResetToFalse(executionPackage.getExecutionPlanId());
        timeProfiler.clean();

        compileComputeGraphToTornadoVMBytecode();
        executionPlanId = executionPackage.getExecutionPlanId();
        executionContext.setExecutionPlanId(executionPlanId);
    }

    @Override
    public void transferDataToDevice(ExecutorFrame executionPackage) {
        prepareForDataTransfers(executionPackage);
        vm.transferDataToDevice();
    }

    @Override
    public void scheduleInner() {
        compileComputeGraphToTornadoVMBytecode();

        try {
            event = vm.execute(isConcurrentDevicesEnabled, timeProfiler);
            timeProfiler.stop(ProfilerType.TOTAL_TASK_GRAPH_TIME);
            updateProfiler();
        } catch (TornadoBailoutRuntimeException e) {
            if (RuntimeFlags.RECOVER_BAILOUT.get()) {
                deoptimiseToSequentialJava(e);
            } else {
                if (DebugFlags.DEBUG.get()) {
                    e.printStackTrace();
                }
                throw new TornadoBailoutRuntimeException("Bailout is disabled. \nReason: " + e.getMessage());
            }
        }

    }

    @Override
    public void apply(Consumer<SchedulableTask> consumer) {
        executionContext.apply(consumer);
    }

    @Override
    public void mapAllToInner(TornadoDevice device) {
        executionContext.mapAllTasksToSingleDevice(device);
    }

    @Override
    public void dumpTimes() {
        vm.printTimes();
    }

    @Override
    public void dumpProfiles() {
        vm.dumpProfiles();
    }

    @Override
    public void dumpEvents() {
        vm.dumpEvents();
    }

    @Override
    public void clearProfiles() {
        vm.clearProfiles();
    }

    @Override
    public void waitOn() {
        if (executionContext.isIntraPlanConcurrencyEnabled() && event != null) {
            event.waitOn();
        } else {
            for (TornadoXPUDevice tornadoXPUDevice : executionContext.getDevices()) {
                if (tornadoXPUDevice != null) {
                    tornadoXPUDevice.sync(executionPlanId);
                }
            }
        }
    }

    @Override
    public void consumeFromUnifiedMemory(Object... objects) {
        if (objects == null) {
            throw new TornadoRuntimeException("consumeFromUnifiedMemory requires native arrays");
        }
        for (Object object : objects) {
            if (!(object instanceof TornadoNativeArray)) {
                throw new TornadoRuntimeException("consumeFromUnifiedMemory only supports TornadoNativeArray inputs");
            }
            boolean transferred = inputModesObjects.stream().anyMatch(input -> input.object == object)
                    || outputModeObjects.stream().anyMatch(output -> output.object == object);
            LocalObjectState state = executionContext.getLocalStateObject(object, Access.READ_ONLY);
            if (transferred || state.isOnDevice() || executionContext.getPersistedObjects().contains(object)) {
                throw new TornadoRuntimeException("consumeFromUnifiedMemory conflicts with transfers and device-buffer sharing");
            }
            state.setUnifiedMemory(true);
            state.getDataObjectState().lockOnEveryDevice();
            argumentsLookUp.add(object);
            unifiedMemoryDeclared = true;
        }
    }

    private void checkNotUnifiedMemory(Object object) {
        if (!unifiedMemoryDeclared) {
            return;
        }
        for (LocalObjectState state : executionContext.getObjectStates()) {
            if (state.getObject() == object && state.isUnifiedMemory()) {
                throw new TornadoRuntimeException("Transfers and device-buffer sharing are not supported for consumeFromUnifiedMemory inputs");
            }
        }
    }

    private boolean hasUnifiedMemory() {
        return unifiedMemoryDeclared;
    }

    @Override
    public boolean hasDeviceViews() {
        for (Object object : executionContext.getObjects()) {
            if (object instanceof TornadoNativeArray array && array.isDeviceView()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Refuses the execution modes that cannot honour a device view's binding, before any bytecode for
     * them exists. A batch splits an allocation TornadoVM does not own. A captured CUDA graph keeps the
     * address it was captured with and replays without allocating, so a rebinding would be ignored and
     * its binding would not be checked again. {@link #withBatch} and {@link #withCUDAGraph} refuse a
     * graph that has its views by then; this covers views the graph got afterwards.
     */
    private void validateDeviceViews() {
        if (!hasDeviceViews()) {
            return;
        }
        if (executionContext.getBatchSize() != TornadoExecutionContext.INIT_VALUE) {
            throw new TornadoRuntimeException(DEVICE_VIEWS_REFUSE_BATCH);
        }
        if (executionContext.isExecutionGraphEnabled()) {
            throw new TornadoRuntimeException(DEVICE_VIEWS_REFUSE_CUDA_GRAPH);
        }
    }

    private void validateUnifiedMemory() {
        for (LocalObjectState state : executionContext.getObjectStates()) {
            if (!state.isUnifiedMemory()) {
                continue;
            }
            if (executionContext.getBatchSize() != TornadoExecutionContext.INIT_VALUE) {
                throw new TornadoRuntimeException("consumeFromUnifiedMemory does not support withBatch memory chunking");
            }
            if (executionContext.isExecutionGraphEnabled()) {
                throw new TornadoRuntimeException("consumeFromUnifiedMemory does not support execution-graph capture");
            }
            if (executionContext.isIntraPlanConcurrencyEnabled()) {
                throw new TornadoRuntimeException("consumeFromUnifiedMemory does not support intra-plan concurrency");
            }
            for (TornadoXPUDevice device : executionContext.getDevices()) {
                if (device != null && !device.equals(meta().getXPUDevice())) {
                    throw new TornadoRuntimeException("consumeFromUnifiedMemory requires one device per task graph");
                }
            }
            meta().getXPUDevice().checkOnUnifiedMemory(state.getObject());
            MemorySegment segment = ((TornadoNativeArray) state.getObject()).getSegment();
            if (planTaskGraphs == null) {
                validateUnifiedMemoryAliases(segment);
            } else {
                for (TornadoTaskGraphInterface graph : planTaskGraphs) {
                    ((TornadoTaskGraph) graph).validateUnifiedMemoryAliases(segment);
                }
            }
        }
    }

    private void validateUnifiedMemoryAliases(MemorySegment imported) {
        for (LocalObjectState state : executionContext.getObjectStates()) {
            if (!state.isUnifiedMemory()) {
                MemorySegment other = switch (state.getObject()) {
                    // A device view has no host segment to compare. This proves nothing about the
                    // buffer bound to it, whose overlap with an import is the caller's to rule out.
                    case TornadoNativeArray array when array.isDeviceView() -> null;
                    case TornadoNativeArray array -> array.getSegment();
                    case TornadoCollectionInterface<?> collection -> collection.getSegment();
                    case TornadoImagesInterface<?> image -> image.getSegment();
                    case TornadoMatrixInterface<?> matrix -> matrix.getSegment();
                    case TornadoVolumesInterface<?> volume -> volume.getSegment();
                    case MemorySegment segment -> segment;
                    default -> null;
                };
                if (other != null && other.isNative() && imported.address() < Math.addExact(other.address(), other.byteSize())
                        && other.address() < Math.addExact(imported.address(), imported.byteSize())) {
                    throw new TornadoRuntimeException("consumeFromUnifiedMemory input overlaps an ordinary buffer in task graph " + taskGraphName);
                }
            }
        }
    }

    @Override
    public void transferToDevice(final int mode, Object... objects) {
        for (Object parameter : objects) {
            checkNotUnifiedMemory(parameter);
            if (parameter == null) {
                throw new TornadoRuntimeException("[ERROR] null object passed into streamIn() in schedule " + executionContext.getId());
            }

            // If the parameter is a number, then we do not need to copy
            // since the TornadoVM JIT compiler inlines all values
            if (parameter instanceof Number) {
                continue;
            }

            // Only add the object is the streamIn list if the data transfer mode is set to
            // EVERY_EXECUTION
            boolean isObjectForStreaming = false;
            if (mode == DataTransferMode.EVERY_EXECUTION) {
                streamInObjects.add(parameter);
                isObjectForStreaming = true;
            }

            // The access will be updated later on by the TornadoDataflowAnalysis if necessary
            executionContext.getLocalStateObject(parameter, Access.READ_ONLY).setStreamIn(isObjectForStreaming);

            if (mode == DataTransferMode.UNDER_DEMAND) {
                executionContext.getLocalStateObject(parameter, Access.READ_ONLY).enableUnderDemand();
            }

            // List of input objects in the processing list for the dynamic reconfiguration
            inputModesObjects.add(new StreamingObject(mode, parameter));

            if (RuntimeFlags.REUSE_DEVICE_BUFFERS.get()) {
                if (!argumentsLookUp.contains(parameter)) {
                    lockObjectsInMemory(parameter);
                }
            }

            // Add in the list for fast arguments lookup
            argumentsLookUp.add(parameter);
        }
    }

    @Override
    public void consumeFromDevice(String sourceTaskGraphName, Object... objects) {
        for (Object parameter : objects) {
            checkNotUnifiedMemory(parameter);
            if (parameter == null) {
                throw new TornadoRuntimeException("[ERROR] null object passed into streamIn() in task-graph " + executionContext.getId());
            } else if (parameter instanceof Number) {
                throw new TornadoRuntimeException("[ERROR] Invalid object type (Number) passed into streamIn() in task-graph " + executionContext.getId());
            }

            // the accessor is set to READ_WRITE because the object is UNDER_DEMAND
            executionContext.getLocalStateObject(parameter, Access.READ_WRITE).setOnDevice(true);
            executionContext.addPersistedObject(sourceTaskGraphName, parameter);
            executionContext.addPersistedObject(parameter);

            if (RuntimeFlags.REUSE_DEVICE_BUFFERS.get()) {
                if (!argumentsLookUp.contains(parameter)) {
                    lockObjectsInMemory(parameter);
                }
            }

            argumentsLookUp.add(parameter);
        }
    }

    @Override
    public void consumeFromDevice(TornadoTaskGraphInterface producer, Object... objects) {
        if (producer == null) {
            throw new TornadoRuntimeException("[ERROR] null producer task-graph passed into consumeFromDevice() in task-graph " + executionContext.getId());
        }
        consumeFromDevice(producer.getTaskGraphName(), objects);
        if (!externalProducers.contains(producer)) {
            externalProducers.add(producer);
        }
        // Both sides order their device work on these buffers from now on. The producer learns it
        // here, before its next run, so that run already leaves a fence for this graph to wait on.
        Collections.addAll(crossPlanObjects, objects);
        if (producer instanceof TornadoTaskGraph producerGraph) {
            Collections.addAll(producerGraph.crossPlanObjects, objects);
        }
    }

    /**
     * The device buffers this graph shares with graphs of other execution plans, as currently bound.
     */
    private List<XPUBuffer> crossPlanBuffers(TornadoXPUDevice device) {
        if (crossPlanObjects.isEmpty()) {
            return List.of();
        }
        Object[] objects;
        synchronized (crossPlanObjects) {
            objects = crossPlanObjects.toArray();
        }
        List<XPUBuffer> buffers = new ArrayList<>(objects.length);
        for (Object object : objects) {
            Access access = getObjectAccess(object);
            if (access == null) {
                continue;
            }
            LocalObjectState state = executionContext.getLocalStateObject(object, access);
            if (state == null) {
                continue;
            }
            XPUBuffer buffer = state.getDataObjectState().getDeviceBufferState(device).getXPUBuffer();
            if (buffer != null) {
                buffers.add(buffer);
            }
        }
        return buffers;
    }

    @Override
    public void consumeFromDevice(Object... objects) {
        for (Object parameter : objects) {
            checkNotUnifiedMemory(parameter);
            if (parameter == null) {
                throw new TornadoRuntimeException("[ERROR] null object passed into streamIn() in task-graph " + executionContext.getId());
            } else if (parameter instanceof Number) {
                throw new TornadoRuntimeException("[ERROR] Invalid object type (Number) passed into streamIn() in task-graph " + executionContext.getId());
            }

            // the accessor is set to READ_WRITE because the object is UNDER_DEMAND
            executionContext.getLocalStateObject(parameter, Access.READ_WRITE).setOnDevice(true);
            executionContext.addPersistedObject(parameter);

            if (RuntimeFlags.REUSE_DEVICE_BUFFERS.get()) {
                if (!argumentsLookUp.contains(parameter)) {
                    lockObjectsInMemory(parameter);
                }
            }

            argumentsLookUp.add(parameter);
        }
    }

    private boolean isANumber(Object parameter) {
        return parameter instanceof Number;
    }

    private boolean isAtomic(Object parameter) {
        return parameter instanceof AtomicInteger;
    }

    @Override
    public void transferToHost(final int mode, Object... objects) {
        for (Object functionParameter : objects) {
            checkNotUnifiedMemory(functionParameter);
            if (functionParameter == null) {
                new TornadoLogger().warn("null object passed into streamIn() in schedule %s", executionContext.getId());
                continue;
            }

            if (isANumber(functionParameter) && !isAtomic(functionParameter)) {
                throw new TornadoRuntimeException("[ERROR] Scalar value used as output. Use an array or a vector-type instead");
            }
            HostMemory.checkWritable(functionParameter);

            if (mode != DataTransferMode.UNDER_DEMAND) {
                streamOutObjects.add(functionParameter);
                // the access will be updated later on by the TornadoDataflowAnalysis if necessary
                executionContext.getLocalStateObject(functionParameter, Access.WRITE_ONLY).setStreamOut(true);
            }

            if (mode == DataTransferMode.UNDER_DEMAND) {
                executionContext.addPersistedObject(functionParameter);
            }

            // List of output objects for the dynamic reconfiguration
            outputModeObjects.add(new StreamingObject(mode, functionParameter));

            if (RuntimeFlags.REUSE_DEVICE_BUFFERS.get() || mode == DataTransferMode.UNDER_DEMAND) {
                if (!argumentsLookUp.contains(functionParameter)) {
                    // We already set function parameter in transferToDevice
                    lockObjectsInMemory(functionParameter);
                }
            }

            argumentsLookUp.add(functionParameter);
        }
    }

    @Override
    public void dump() {
        final int width = 16;
        System.out.printf("code  : capacity = %s, in use = %s %n", RuntimeUtilities.humanReadableByteCount(hlBuffer.capacity(), true), RuntimeUtilities.humanReadableByteCount(hlBuffer.position(),
                true));
        for (int i = 0; i < hlBuffer.position(); i += width) {
            System.out.printf("[0x%04x]: ", i);
            for (int j = 0; j < Math.min(hlBuffer.capacity() - i, width); j++) {
                if (j % 2 == 0) {
                    System.out.print(" ");
                }
                if (j < hlBuffer.position() - i) {
                    System.out.printf("%02x", hlBuffer.get(i + j));
                } else {
                    System.out.print("..");
                }
            }
            System.out.println();
        }
    }

    @Override
    public void withPreCompilation(ExecutorFrame executionPackage) {
        setupProfiler();
        getDevice().getDeviceContext().setResetToFalse(executionPackage.getExecutionPlanId());
        timeProfiler.clean();

        compileComputeGraphToTornadoVMBytecode();
        executionPlanId = executionPackage.getExecutionPlanId();
        executionContext.setExecutionPlanId(executionPlanId);
        vm.withPreCompilation();

        if (ProfilerActivation.isEnabled() && !ProfilerActivation.keepsReport()) {
            timeProfiler.dumpJson(new StringBuilder(), this.getId());
        }
    }

    /**
     * The access of every object this graph streams in or out, keyed by identity. A consumer graph
     * looks up each object it consumes in its producer's lists on every execution, and a linear
     * scan of those lists costs a plan with many shared buffers milliseconds per execution. Rebuilt
     * when either list has changed size; the lists are unmodifiable once the graph is snapshotted.
     */
    private IdentityHashMap<Object, Access> objectAccessByIdentity;
    private int objectAccessInputs = -1;
    private int objectAccessOutputs = -1;

    private Access getObjectAccess(Object object) {
        if (objectAccessByIdentity == null || objectAccessInputs != inputModesObjects.size() || objectAccessOutputs != outputModeObjects.size()) {
            IdentityHashMap<Object, Access> map = new IdentityHashMap<>();
            for (StreamingObject inputStreamObject : inputModesObjects) {
                map.put(inputStreamObject.object, Access.READ_ONLY);
            }
            for (StreamingObject outputStreamObject : outputModeObjects) {
                map.merge(outputStreamObject.object, Access.WRITE_ONLY, (previous, write) -> previous == Access.READ_ONLY ? Access.READ_WRITE : previous);
            }
            objectAccessByIdentity = map;
            objectAccessInputs = inputModesObjects.size();
            objectAccessOutputs = outputModeObjects.size();
        }
        Access access = objectAccessByIdentity.get(object);
        if (access != null) {
            return access;
        }
        return getObjectAccessByEquality(object);
    }

    /** The original lookup by {@code equals}, for an object that is not the same instance. */
    private Access getObjectAccessByEquality(Object object) {
        boolean isRead = false;
        boolean isWrite = false;
        for (StreamingObject inputStreamObject : inputModesObjects) {
            if (inputStreamObject.object.equals(object)) {
                isRead = true;
            }
        }

        for (StreamingObject outputStreamObject : outputModeObjects) {
            if (outputStreamObject.object.equals(object)) {
                isWrite = true;
            }
        }

        if (isRead && isWrite) {
            return Access.READ_WRITE;
        } else if (isRead) {
            return Access.READ_ONLY;
        } else if (isWrite) {
            return Access.WRITE_ONLY;
        } else {
            return Access.NONE;
        }
    }

    private void reuseDeviceBufferObject(Object object) {
        // Since we do not know upfront the device to use, the buffer is locked on every device. This
        // does not allocate any buffer, just annotates a Java object as pinned, so the TornadoVM runtime
        // is free to reuse the space. It needs no list of devices, so it creates no backend.
        executionContext.getLocalStateObject(object, getObjectAccess(object)).getDataObjectState().lockOnEveryDevice();
    }

    private void reuseDeviceBufferObject(final LocalObjectState localState, final TornadoDevice device) {
        final DataObjectState dataObjectState = localState.getDataObjectState();
        final XPUDeviceBufferState deviceState = dataObjectState.getDeviceBufferState(device);
        deviceState.setLockBuffer(true);
    }

    void lockObjectsInMemory(Object... objects) {
        Arrays.stream(objects).forEach(this::reuseDeviceBufferObject);
    }

    @Override
    public void freeDeviceMemory() {
        free();
    }

    private void freeIOObjects() {
        if (hasUnifiedMemory()) {
            // The caller may close its backing storage immediately after plan closure.
            meta().getXPUDevice().sync(executionPlanId);
        }
        for (LocalObjectState state : executionContext.getObjectStates()) {
            if (state.isUnifiedMemory()) {
                releaseObjectFromDeviceMemory(state, meta().getXPUDevice());
            }
        }
        for (StreamingObject inputStreamObject : inputModesObjects) {
            if (streamOutObjects.contains(inputStreamObject.object)) {
                // READ-WRITE
                freeDeviceMemoryObject(inputStreamObject.object, Access.READ_WRITE);
            } else {
                freeDeviceMemoryObject(inputStreamObject.object, Access.READ_ONLY);
            }
        }

        for (StreamingObject outputStreamObject : outputModeObjects) {
            if (streamInObjects.contains(outputStreamObject.object)) {
                // READ-WRITE
                freeDeviceMemoryObject(outputStreamObject.object, Access.READ_WRITE);
            } else {
                freeDeviceMemoryObject(outputStreamObject.object, Access.WRITE_ONLY);
            }
        }
    }

    private void free() {
        // Serialised with execute(): an execution in flight on another thread finishes before its
        // buffers and queues are released (#1373).
        synchronized (executionLock) {
            if (vm == null) {
                return;
            }
            if (!crossPlanObjects.isEmpty()) {
                // Another plan may still read or write these buffers on the device: wait for its
                // last use before releasing anything. A later run of that plan finds no buffer to
                // bind and reports it.
                SharedBufferFences.retire(crossPlanBuffers(meta().getXPUDevice()));
            }
            freeResources();
        }
    }

    private void freeResources() {
        vm.destroyExecutionGraphs();
        LibraryRegistry.destroyContexts(executionPlanId);
        freeIOObjects();
        freeIntermediateObjects();
        meta().getXPUDevice().getDeviceContext().reset(executionPlanId);
    }

    /**
     * Releases the device buffers of the objects the tasks use that were never declared to cross
     * to or from the host: an intermediate one task writes and another reads, on the device only.
     * {@link #freeIOObjects()} only knows the declared ones, so these used to stay allocated -- in
     * device memory and against {@code tornado.device.memory} -- after the plan was closed.
     * Objects shared with another graph through {@code persistOnDevice}/{@code consumeFromDevice}
     * are declared, and so are left to that mechanism.
     */
    private void freeIntermediateObjects() {
        List<Object> persisted = executionContext.getPersistedObjects();
        for (Object object : new ArrayList<>(executionContext.getObjects())) {
            if (object == null || argumentsLookUp.contains(object) || persisted.contains(object)) {
                continue;
            }
            Access access = executionContext.getObjectsAccesses().getOrDefault(object, Access.READ_WRITE);
            freeDeviceMemoryObject(object, access);
        }
    }

    private void freeDeviceMemoryObject(Object object, Access access) {
        final LocalObjectState localState = executionContext.getLocalStateObject(object, access);
        if (boundFromOtherPlans.contains(object)) {
            // The producer's plan owns this buffer and may still use it: only drop the binding.
            XPUDeviceBufferState deviceBufferState = localState.getDataObjectState().getDeviceBufferState(meta().getXPUDevice());
            deviceBufferState.setLockBuffer(false);
            deviceBufferState.setXPUBuffer(null);
            return;
        }
        releaseObjectFromDeviceMemory(localState, meta().getXPUDevice());
    }

    private void releaseObjectFromDeviceMemory(final LocalObjectState localState, final TornadoDevice device) {
        final DataObjectState dataObjectState = localState.getDataObjectState();
        final XPUDeviceBufferState deviceBufferState = dataObjectState.getDeviceBufferState(device);
        deviceBufferState.setLockBuffer(false);
        if (deviceBufferState.hasObjectBuffer()) {
            device.deallocate(deviceBufferState);
        }
    }

    private void syncField(Object object) {
        // Clean the profiler: it avoids the possibility of reporting
        // the `execute` profiling information twice.
        timeProfiler.clean();

        // sync all objects from the context
        executionContext.sync();

        // update the profiler if needed
        updateProfiler();
    }

    /**
     * The device holding {@code state}'s buffer: the graph's device, or else the device of a task that
     * ran elsewhere ({@code -D<graph>.<task>.device}). Copies back must come from where the data is.
     */
    private TornadoXPUDevice deviceHolding(DataObjectState state) {
        final TornadoXPUDevice graphDevice = meta().getXPUDevice();
        if (state.getDeviceBufferState(graphDevice).hasObjectBuffer()) {
            return graphDevice;
        }
        for (TornadoXPUDevice device : executionContext.getDevices()) {
            if (device != null && state.getDeviceBufferState(device).hasObjectBuffer()) {
                return device;
            }
        }
        return graphDevice;
    }

    private Event syncObjectInner(Object object) {
        Access objectAccess = getObjectAccess(object);
        final LocalObjectState localState = executionContext.getLocalStateObject(object, objectAccess);
        final DataObjectState dataObjectState = localState.getDataObjectState();
        final TornadoXPUDevice device = deviceHolding(dataObjectState);
        final XPUDeviceBufferState deviceState = dataObjectState.getDeviceBufferState(device);
        if (deviceState.isLockedBuffer()) {
            return device.resolveEvent(executionPlanId, device.streamOutBlocking(executionPlanId, object, 0, deviceState, null));
        }
        return null;
    }

    private Event syncObjectInner(Object object, long offset, long partialCopySize) {
        Access objectAccess = getObjectAccess(object);
        final LocalObjectState localState = executionContext.getLocalStateObject(object, objectAccess);
        final DataObjectState dataObjectState = localState.getDataObjectState();
        final TornadoXPUDevice device = deviceHolding(dataObjectState);
        final XPUDeviceBufferState deviceState = dataObjectState.getDeviceBufferState(device);
        if (!deviceState.isLockedBuffer()) {
            return null;
        }
        deviceState.setPartialCopySize(partialCopySize);
        try {
            return device.resolveEvent(executionPlanId, device.streamOutBlocking(executionPlanId, object, offset, deviceState, null));
        } finally {
            // The size is for this copy only: left behind, it turned every later copy of the object,
            // whole ones included, into this partial one.
            deviceState.setPartialCopySize(0);
        }
    }

    private Event syncObjectInnerLazy(Object object, long hostOffset, long bufferSize) {
        checkNotUnifiedMemory(object);
        Access objectAccess = getObjectAccess(object);
        final LocalObjectState localState = executionContext.getLocalStateObject(object, objectAccess);
        final DataObjectState dataObjectState = localState.getDataObjectState();
        final TornadoXPUDevice device = meta().getXPUDevice();
        final XPUDeviceBufferState deviceBufferState = dataObjectState.getDeviceBufferState(device);
        if (deviceBufferState.isLockedBuffer()) {
            deviceBufferState.getXPUBuffer().setSizeSubRegion(bufferSize);
            return device.resolveEvent(executionPlanId, device.streamOutBlocking(executionPlanId, object, hostOffset, deviceBufferState, null));
        }
        return null;
    }

    private Event syncParameter(Object object) {
        Event eventParameter = null;
        if (batchSizeBytes != TornadoExecutionContext.INIT_VALUE) {
            BatchConfiguration batchConfiguration = BatchConfiguration.computeChunkSizes(executionContext, batchSizeBytes);
            long hostOffset = 0;
            for (int i = 0; i < batchConfiguration.getTotalChunks(); i++) {
                hostOffset = (batchSizeBytes * i);
                eventParameter = syncObjectInnerLazy(object, hostOffset, batchSizeBytes);
            }
            // Last chunk
            if (batchConfiguration.getRemainingChunkSize() != 0) {
                hostOffset += batchSizeBytes;
                eventParameter = syncObjectInnerLazy(object, hostOffset, batchConfiguration.getRemainingChunkSize());
            }
        } else {
            eventParameter = syncObjectInner(object);
        }
        if (eventParameter != null) {
            eventParameter.waitOn();
        }
        return eventParameter;
    }

    private Event syncParameter(Object object, long offset, long partialCopySize) {
        Event eventParameter = syncObjectInner(object, offset, partialCopySize);
        if (eventParameter != null) {
            eventParameter.waitOn();
        }
        return eventParameter;
    }

    private boolean copyUnderDemand(Object object) {
        for (StreamingObject outputObject : outputModeObjects) {
            if (outputObject.getObject().equals(object) && outputObject.getMode() == DataTransferMode.UNDER_DEMAND) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void syncRuntimeTransferToHost(Object... objects) {
        if (vm == null) {
            return;
        }

        List<Event> events = new ArrayList<>();
        for (Object object : objects) {
            if (DebugFlags.DEBUG.get()) {
                if (copyUnderDemand(object)) {
                    new TornadoLogger().debug("Object " + object + " to be copied UNDER_DEMAND");
                }
            }
            // Check if it is an argument captured by the scope (not in the parameter list).
            if (!argumentsLookUp.contains(object)) {
                syncField(object);
            } else {
                Event eventParameter = syncParameter(object);
                events.add(eventParameter);
            }
        }

        if (ProfilerActivation.isEnabled()) {

            /*
             * Clean the profiler. It avoids the possibility of reporting the `execute`
             * profiling information twice.
             */
            timeProfiler.clean();
            for (int i = 0; i < events.size(); i++) {
                Event eventParameter = events.get(i);
                if (eventParameter == null) {
                    continue;
                }
                long value = timeProfiler.getTimer(ProfilerType.COPY_OUT_TIME_SYNC);
                eventParameter.waitForEvents(executionPlanId);
                value += eventParameter.getElapsedTime();
                timeProfiler.setTimer(ProfilerType.COPY_OUT_TIME_SYNC, value);
                Access objectAccess = getObjectAccess(objects[i]);
                LocalObjectState localState = executionContext.getLocalStateObject(objects[i], objectAccess);
                XPUDeviceBufferState deviceObjectState = localState.getDataObjectState().getDeviceBufferState(meta().getXPUDevice());
                timeProfiler.addValueToMetric(ProfilerType.COPY_OUT_SIZE_BYTES_SYNC, TimeProfiler.NO_TASK_NAME, deviceObjectState.getXPUBuffer().size());
            }
            updateProfiler();
        }
    }

    @Override
    public void syncRuntimeTransferToHost(Object object, long offset, long partialCopySize) {

        if (vm == null) {
            return;
        }

        Event event = null;
        if (DebugFlags.DEBUG.get()) {
            if (copyUnderDemand(object)) {
                new TornadoLogger().debug(partialCopySize + " bytes of the object " + object + " to be copied UNDER_DEMAND from offset " + offset);
            }
        }

        // Check if it is an argument captured by the scope (not in the parameter list).
        if (!argumentsLookUp.contains(object)) {
            syncField(object);
        } else {
            event = syncParameter(object, offset, partialCopySize);
        }

        if (ProfilerActivation.isEnabled()) {
            timeProfiler.clean();
            if (event != null) {
                long value = timeProfiler.getTimer(ProfilerType.COPY_OUT_TIME_SYNC);
                event.waitForEvents(executionPlanId);
                value += event.getElapsedTime();
                timeProfiler.setTimer(ProfilerType.COPY_OUT_TIME_SYNC, value);
                Access objectAccess = getObjectAccess(object);
                LocalObjectState localState = executionContext.getLocalStateObject(object, objectAccess);
                XPUDeviceBufferState deviceObjectState = localState.getDataObjectState().getDeviceBufferState(meta().getXPUDevice());
                timeProfiler.addValueToMetric(ProfilerType.COPY_OUT_SIZE_BYTES_SYNC, TimeProfiler.NO_TASK_NAME, deviceObjectState.getXPUBuffer().size());
                updateProfiler();
            }
        }
    }

    @Override
    public String getId() {
        return meta().getId();
    }

    @Override
    public ScheduleContext meta() {
        return executionContext.meta();
    }

    private void runReduceTaskGraph() {
        this.reduceTaskGraph.executeExpression();
    }

    private void rewriteTaskForReduceSkeleton(MetaReduceCodeAnalysis analysisTaskSchedule) {
        reduceTaskGraph = new ReduceTaskGraph(this.getId(), taskPackages, streamInObjects, inputModesObjects, streamOutObjects, outputModeObjects, this);
        reduceTaskGraph.scheduleWithReduction(analysisTaskSchedule);
        reduceExpressionRewritten = true;
    }

    private TornadoTaskGraphInterface reduceAnalysis() {
        TornadoTaskGraphInterface abstractTaskGraph = null;
        if (analysisTaskGraph == null && !reduceAnalysis) {
            analysisTaskGraph = ReduceCodeAnalysis.analyzeTaskGraph(taskPackages);
            reduceAnalysis = true;
            if (analysisTaskGraph != null && analysisTaskGraph.isValid()) {
                if (hasUnifiedMemory()) {
                    throw new TornadoRuntimeException("consumeFromUnifiedMemory does not support reduction rewriting");
                }
                if (hasDeviceViews()) {
                    // The rewrite can run tasks on host threads and on other devices, which a view cannot follow.
                    throw new TornadoRuntimeException("Task graphs with device views do not support reduction rewriting");
                }
                rewriteTaskForReduceSkeleton(analysisTaskGraph);
                abstractTaskGraph = this;
            }
        }
        return abstractTaskGraph;
    }

    private TornadoTaskGraphInterface analyzeSkeletonAndRun() {
        TornadoTaskGraphInterface abstractTaskGraph;
        if (!reduceExpressionRewritten) {
            abstractTaskGraph = reduceAnalysis();
        } else {
            runReduceTaskGraph();
            abstractTaskGraph = this;
        }
        return abstractTaskGraph;
    }

    private void cleanUp() {
        updateData = false;
        isFinished = true;
    }

    /**
     * Whether the argument check leaves {@code parameter} alone: scalars, the intrinsified contexts,
     * and native arrays, which may be intermediates of the graph that are never transferred.
     */
    static boolean isArgumentIgnorable(Object parameter) {
        // TileContext, like KernelContext, exists to be intrinsified by the backend: it has no
        // device representation, so it is never transferred and must not be demanded here.
        return parameter instanceof Number || parameter instanceof Boolean || parameter instanceof KernelContext || //
                parameter instanceof TileContext || //
                parameter instanceof IntArray || parameter instanceof FloatArray || //
                parameter instanceof DoubleArray || parameter instanceof LongArray || //
                parameter instanceof ShortArray || parameter instanceof HalfFloatArray || //
                parameter instanceof ByteArray;
    }

    private void checkAllArgumentsPerTask() {

        for (TaskPackage task : taskPackages) {
            Object[] taskParameters = task.getTaskParameters();
            // A lambda task's first element is the lambda (the computation); a method task has none.
            for (int i = task.isMethodTask() ? 0 : 1; i < (taskParameters.length - 1); i++) {
                Object parameter = taskParameters[i];
                if (isArgumentIgnorable(parameter)) {
                    continue;
                }
                if (!argumentsLookUp.contains(parameter)) {
                    throw new TornadoTaskRuntimeException("Parameter #" + i + " <" + parameter + "> from task <" + task
                            .getId() + "> not specified either in transferToDevice or transferToHost functions");
                }
            }
        }
    }

    private boolean checkForMemorySegmentAsTaskParameter(CompilableTask task) {
        for (Object parameter : task.getArguments()) {
            if (parameter instanceof MemorySegment) {
                String parameterClassName = parameter.getClass().getSimpleName();
                throw new TornadoRuntimeException("Parameter " + parameterClassName + " is not a valid task argument because it is an instance of a TornadoNativeArray.");
            }
        }
        return true;
    }

    private void lockInPendingFieldsObjects() {
        // All Fields are set to reuse buffers by default
        final int taskCount = executionContext.getTaskCount();
        for (int i = 0; i < taskCount; i++) {
            SchedulableTask task = executionContext.getTask(i);
            Object[] arguments = task.getArguments();
            for (Object arg : arguments) {
                if (isArgumentIgnorable(arg)) {
                    continue;
                }
                if (!argumentsLookUp.contains(arg)) {
                    lockObjectsInMemory(arg);
                }
            }
        }
    }

    private void setupProfiler() {
        if (!isProfilerEnabled()) {
            // EmptyProfiler ignores every call: reuse one per graph and skip the task-name registration.
            this.timeProfiler = emptyProfiler;
            executionContext.withProfiler(timeProfiler);
            return;
        }
        this.timeProfiler = new TimeProfiler();
        executionContext.withProfiler(timeProfiler);
        for (SchedulableTask task : executionContext.getTasks()) {
            logTaskMethodHandle(task);
        }
    }

    /**
     * Test probe, package-private: runs the per-execute profiler setup alone, without executing, and returns the
     * profiler it installed.
     */
    TornadoProfiler setupProfilerForTest() {
        setupProfiler();
        return timeProfiler;
    }

    /**
     * Test probe, package-private: adds a task to the execution context only, without building bytecode.
     */
    void addTaskForTest(SchedulableTask task) {
        executionContext.addTask(task);
    }

    private void bailout() {
        bailout(null);
    }

    /**
     * Falls back to sequential Java, or reports that it was not allowed to.
     *
     * <p>
     * {@code cause} is the exception that forced this, where there was one, and it is attached
     * rather than dropped. Without it every failure inside {@code scheduleInner} -- a compilation
     * bailout, a device allocation that could not be met, a library task rejecting its own
     * arguments -- arrives at the caller as the same sentence with nothing behind it, and the
     * only way to find out which had happened was to re-run with {@code
     * -Dtornado.recover.bailout=False} and read the log. The message is unchanged; the cause is
     * new.
     */
    private void bailout(Exception cause) {
        if (hasUnifiedMemory()) {
            if (cause instanceof RuntimeException error) {
                throw error;
            }
            throw new TornadoRuntimeException("consumeFromUnifiedMemory does not support sequential fallback");
        }
        if (!RuntimeFlags.RECOVER_BAILOUT.get()) {
            throw new TornadoBailoutRuntimeException("[TornadoVM] Error - Recover option disabled", cause);
        } else if (hasDeviceViews()) {
            // A view has no host storage for sequential Java to run on.
            if (cause instanceof RuntimeException error) {
                throw error;
            }
            throw new TornadoRuntimeException("Device views do not support sequential fallback");
        } else {
            runAllTasksJavaSequential();
        }
    }

    private TornadoTaskGraphInterface execute() {

        // check if bailout due to task-rewriting
        if (bailout) {
            bailout();
        }

        isFinished = false;
        setupProfiler();
        timeProfiler.clean();
        timeProfiler.start(ProfilerType.TOTAL_TASK_GRAPH_TIME);

        // Single context ID per execution plan.
        // This is used to create/obtain low-level command queues from the driver
        // and other backend resources.
        executionContext.setExecutionPlanId(executionPlanId);

        updatePersistedObjectState();

        // free() takes the same lock. Without it, a plan closed on one thread while it executes on
        // another releases the device buffers and queues the running execution is still issuing
        // transfers to: a released buffer's address is the -1 sentinel, which reaches
        // cuMemcpyHtoDAsync as its destination and crashes the JVM inside libcuda (#1373).
        synchronized (executionLock) {
            if (crossPlanObjects.isEmpty()) {
                return executeBoundGraph();
            }
            // Buffers shared with another execution plan: wait for that plan's last use of them, run,
            // then leave a fence that plan's next use waits for. The device does not order two queues.
            TornadoXPUDevice device = meta().getXPUDevice();
            SharedBufferFences.acquire(crossPlanBuffers(device), device, executionPlanId, executionContext.isIntraPlanConcurrencyEnabled());
            TornadoTaskGraphInterface result = executeBoundGraph();
            // collected again: the first run allocates the buffers it shares
            SharedBufferFences.publish(crossPlanBuffers(device), device, executionPlanId);
            return result;
        }
    }

    /** Runs the graph once its device buffers are bound. */
    private TornadoTaskGraphInterface executeBoundGraph() {
        TornadoTaskGraphInterface reduceTaskGraph = null;
        if (!getId().startsWith(GENERATED_TASK_GRAPH_PREFIX)) {
            reduceTaskGraph = analyzeSkeletonAndRun();
        }

        if (reduceTaskGraph != null) {
            return reduceTaskGraph;
        }

        checkAllArgumentsPerTask();

        lockInPendingFieldsObjects();
        analysisTaskGraph = null;

        try {
            scheduleInner();
            cleanUp();
        } catch (TornadoRuntimeException e) {
            bailout(e);
        }
        return this;
    }

    private void checkProfilerOn(ExecutorFrame executorFrame) {
        if (executorFrame.getProfilerMode() != null) {
            enableProfiler(executorFrame.getProfilerMode());
        } else {
            disableProfiler();
        }
    }

    @Override
    public TornadoTaskGraphInterface execute(ExecutorFrame executorFrame) {
        executionPlanId = executorFrame.getExecutionPlanId();
        checkProfilerOn(executorFrame);
        return execute();

    }

    /**
     * Leaves the device running only for a task-graph replayed as a CUDA graph on one CUDA device,
     * with the profiler off (neither {@code withProfiler} on the plan nor {@code -Dtornado.profiler}):
     * its single stream orders the next task-graph of the plan after it, and the profiler's totals
     * need the device to have finished. The first execution, which compiles and captures the graph,
     * still waits: its device contexts are only known once it has compiled. Any other task-graph (intra-plan concurrency,
     * {@code tornado.vm.deps}, several device contexts, another backend) waits for the device before
     * returning, so that the next task-graph of the plan starts only once its queues and contexts have
     * finished, as when the plan waited after every task-graph.
     */
    /**
     * Number of task-graph runs in this process that returned with the device still running, for the
     * execution plan to wait once after its last task-graph. For tests and diagnostics: it shows
     * whether a plan took that path.
     */
    public static long getDeferredWaitRunCount() {
        return DEFERRED_WAIT_RUNS.get();
    }

    @Override
    public TornadoTaskGraphInterface executeDeferringWait(ExecutorFrame executorFrame) {
        boolean defer = executorFrame.getProfilerMode() == null //
                && !ProfilerActivation.isEnabled() //
                && executionContext.isExecutionGraphEnabled() //
                && !executionContext.isIntraPlanConcurrencyEnabled() //
                && executionContext.getValidContextSize() == 1 //
                && getDevice().getTornadoVMBackend() == TornadoVMBackendType.CUDA;
        if (!defer) {
            TornadoTaskGraphInterface graph = execute(executorFrame);
            graph.waitOn();
            return graph;
        }
        DEFERRED_WAIT_RUNS.incrementAndGet();
        executionContext.setDeviceWaitDeferred(true);
        try {
            return execute(executorFrame);
        } finally {
            executionContext.setDeviceWaitDeferred(false);
        }
    }

    private boolean isTaskNamePresent(String qualifiedTaskName) {
        // Compare in place instead of building "<graph>.<task>" for every task on every call.
        final int prefixLength = taskGraphName.length();
        if (qualifiedTaskName.length() <= prefixLength + 1 //
                || qualifiedTaskName.charAt(prefixLength) != '.' //
                || !qualifiedTaskName.startsWith(taskGraphName)) {
            return false;
        }
        final int idLength = qualifiedTaskName.length() - prefixLength - 1;
        for (TaskPackage taskPackage : taskPackages) {
            final String id = taskPackage.getId();
            if (id.length() == idLength && qualifiedTaskName.regionMatches(prefixLength + 1, id, 0, idLength)) {
                return true;
            }
        }
        return false;
    }

    private boolean checkGridSchedulerNames() {
        Set<String> gridTaskNames = gridScheduler.keySet();
        return gridTaskNames.stream().anyMatch(this::isTaskNamePresent);
    }

    @SuppressWarnings("unchecked")
    private void runSequentialCodeInThread(TaskPackage taskPackage) {
        int type = taskPackage.getTaskType();
        if (taskPackage.isMethodTask()) {
            // A method task carries no lambda, so there is no TaskN to apply and the arity switch
            // below cannot dispatch it. Without this branch a bailout -- which is how a kernel that
            // fails to launch is reported -- turns into "Sequential Runner not supported yet.
            // Number of parameters: -1" instead of running the kernel on the host.
            Method method = taskPackage.getMethod();
            try {
                method.invoke(null, taskPackage.getTaskParameters());
            } catch (IllegalAccessException e) {
                TornadoRuntimeException failure = new TornadoRuntimeException("Method task " + method + " is not accessible");
                failure.initCause(e);
                throw failure;
            } catch (InvocationTargetException e) {
                // The kernel itself threw. Unwrap so the message names the real fault rather than
                // the reflection wrapper; TornadoRuntimeException takes no cause, hence initCause.
                Throwable cause = e.getCause() == null ? e : e.getCause();
                TornadoRuntimeException failure = new TornadoRuntimeException("Method task " + method + " threw " + cause);
                failure.initCause(cause);
                throw failure;
            }
            return;
        }
        switch (type) {
            case 0 -> {
                @SuppressWarnings("rawtypes") Task task = (Task) taskPackage.getTaskParameters()[0];
                task.apply();
            }
            case 1 -> {
                @SuppressWarnings("rawtypes") Task1 task1 = (Task1) taskPackage.getTaskParameters()[0];
                task1.apply(taskPackage.getTaskParameters()[1]);
            }
            case 2 -> {
                @SuppressWarnings("rawtypes") Task2 task2 = (Task2) taskPackage.getTaskParameters()[0];
                task2.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2]);
            }
            case 3 -> {
                @SuppressWarnings("rawtypes") Task3 task3 = (Task3) taskPackage.getTaskParameters()[0];
                task3.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3]);
            }
            case 4 -> {
                @SuppressWarnings("rawtypes") Task4 task4 = (Task4) taskPackage.getTaskParameters()[0];
                task4.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4]);
            }
            case 5 -> {
                @SuppressWarnings("rawtypes") Task5 task5 = (Task5) taskPackage.getTaskParameters()[0];
                task5.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5]);
            }
            case 6 -> {
                @SuppressWarnings("rawtypes") Task6 task6 = (Task6) taskPackage.getTaskParameters()[0];
                task6.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5], taskPackage.getTaskParameters()[6]);
            }
            case 7 -> {
                @SuppressWarnings("rawtypes") Task7 task7 = (Task7) taskPackage.getTaskParameters()[0];
                task7.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5], taskPackage.getTaskParameters()[6], taskPackage.getTaskParameters()[7]);
            }
            case 8 -> {
                @SuppressWarnings("rawtypes") Task8 task8 = (Task8) taskPackage.getTaskParameters()[0];
                task8.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5], taskPackage.getTaskParameters()[6], taskPackage.getTaskParameters()[7], taskPackage.getTaskParameters()[8]);
            }
            case 9 -> {
                @SuppressWarnings("rawtypes") Task9 task9 = (Task9) taskPackage.getTaskParameters()[0];
                task9.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5], taskPackage.getTaskParameters()[6], taskPackage.getTaskParameters()[7], taskPackage.getTaskParameters()[8], taskPackage.getTaskParameters()[9]);
            }
            case 10 -> {
                @SuppressWarnings("rawtypes") Task10 task10 = (Task10) taskPackage.getTaskParameters()[0];
                task10.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5], taskPackage.getTaskParameters()[6], taskPackage.getTaskParameters()[7], taskPackage.getTaskParameters()[8], taskPackage.getTaskParameters()[9],
                        taskPackage.getTaskParameters()[10]);
            }
            case 11 -> {
                @SuppressWarnings("rawtypes") Task11 task11 = (Task11) taskPackage.getTaskParameters()[0];
                task11.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5], taskPackage.getTaskParameters()[6], taskPackage.getTaskParameters()[7], taskPackage.getTaskParameters()[8], taskPackage.getTaskParameters()[9],
                        taskPackage.getTaskParameters()[10], taskPackage.getTaskParameters()[11]);
            }
            case 12 -> {
                @SuppressWarnings("rawtypes") Task12 task12 = (Task12) taskPackage.getTaskParameters()[0];
                task12.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5], taskPackage.getTaskParameters()[6], taskPackage.getTaskParameters()[7], taskPackage.getTaskParameters()[8], taskPackage.getTaskParameters()[9],
                        taskPackage.getTaskParameters()[10], taskPackage.getTaskParameters()[11], taskPackage.getTaskParameters()[12]);
            }
            case 13 -> {
                @SuppressWarnings("rawtypes") Task13 task13 = (Task13) taskPackage.getTaskParameters()[0];
                task13.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5], taskPackage.getTaskParameters()[6], taskPackage.getTaskParameters()[7], taskPackage.getTaskParameters()[8], taskPackage.getTaskParameters()[9],
                        taskPackage.getTaskParameters()[10], taskPackage.getTaskParameters()[11], taskPackage.getTaskParameters()[12], taskPackage.getTaskParameters()[13]);
            }
            case 14 -> {
                @SuppressWarnings("rawtypes") Task14 task14 = (Task14) taskPackage.getTaskParameters()[0];
                task14.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5], taskPackage.getTaskParameters()[6], taskPackage.getTaskParameters()[7], taskPackage.getTaskParameters()[8], taskPackage.getTaskParameters()[9],
                        taskPackage.getTaskParameters()[10], taskPackage.getTaskParameters()[11], taskPackage.getTaskParameters()[12], taskPackage.getTaskParameters()[13], taskPackage
                                .getTaskParameters()[14]);
            }
            case 15 -> {
                @SuppressWarnings("rawtypes") Task15 task15 = (Task15) taskPackage.getTaskParameters()[0];
                task15.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5], taskPackage.getTaskParameters()[6], taskPackage.getTaskParameters()[7], taskPackage.getTaskParameters()[8], taskPackage.getTaskParameters()[9],
                        taskPackage.getTaskParameters()[10], taskPackage.getTaskParameters()[11], taskPackage.getTaskParameters()[12], taskPackage.getTaskParameters()[13], taskPackage
                                .getTaskParameters()[14], taskPackage.getTaskParameters()[15]);
            }
            case 16 -> {
                @SuppressWarnings("rawtypes") Task16 task16 = (Task16) taskPackage.getTaskParameters()[0];
                task16.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5], taskPackage.getTaskParameters()[6], taskPackage.getTaskParameters()[7], taskPackage.getTaskParameters()[8], taskPackage.getTaskParameters()[9],
                        taskPackage.getTaskParameters()[10], taskPackage.getTaskParameters()[11], taskPackage.getTaskParameters()[12], taskPackage.getTaskParameters()[13], taskPackage
                                .getTaskParameters()[14], taskPackage.getTaskParameters()[15], taskPackage.getTaskParameters()[16]);
            }
            case 17 -> {
                @SuppressWarnings("rawtypes") Task17 task17 = (Task17) taskPackage.getTaskParameters()[0];
                task17.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5], taskPackage.getTaskParameters()[6], taskPackage.getTaskParameters()[7], taskPackage.getTaskParameters()[8], taskPackage.getTaskParameters()[9],
                        taskPackage.getTaskParameters()[10], taskPackage.getTaskParameters()[11], taskPackage.getTaskParameters()[12], taskPackage.getTaskParameters()[13], taskPackage
                                .getTaskParameters()[14], taskPackage.getTaskParameters()[15], taskPackage.getTaskParameters()[16], taskPackage.getTaskParameters()[17]);
            }
            case 18 -> {
                @SuppressWarnings("rawtypes") Task18 task18 = (Task18) taskPackage.getTaskParameters()[0];
                task18.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5], taskPackage.getTaskParameters()[6], taskPackage.getTaskParameters()[7], taskPackage.getTaskParameters()[8], taskPackage.getTaskParameters()[9],
                        taskPackage.getTaskParameters()[10], taskPackage.getTaskParameters()[11], taskPackage.getTaskParameters()[12], taskPackage.getTaskParameters()[13], taskPackage
                                .getTaskParameters()[14], taskPackage.getTaskParameters()[15], taskPackage.getTaskParameters()[16], taskPackage.getTaskParameters()[17], taskPackage
                                        .getTaskParameters()[18]);
            }
            case 19 -> {
                @SuppressWarnings("rawtypes") Task19 task19 = (Task19) taskPackage.getTaskParameters()[0];
                task19.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5], taskPackage.getTaskParameters()[6], taskPackage.getTaskParameters()[7], taskPackage.getTaskParameters()[8], taskPackage.getTaskParameters()[9],
                        taskPackage.getTaskParameters()[10], taskPackage.getTaskParameters()[11], taskPackage.getTaskParameters()[12], taskPackage.getTaskParameters()[13], taskPackage
                                .getTaskParameters()[14], taskPackage.getTaskParameters()[15], taskPackage.getTaskParameters()[16], taskPackage.getTaskParameters()[17], taskPackage
                                        .getTaskParameters()[18], taskPackage.getTaskParameters()[19]);
            }
            case 20 -> {
                @SuppressWarnings("rawtypes") Task20 task20 = (Task20) taskPackage.getTaskParameters()[0];
                task20.apply(taskPackage.getTaskParameters()[1], taskPackage.getTaskParameters()[2], taskPackage.getTaskParameters()[3], taskPackage.getTaskParameters()[4], taskPackage
                        .getTaskParameters()[5], taskPackage.getTaskParameters()[6], taskPackage.getTaskParameters()[7], taskPackage.getTaskParameters()[8], taskPackage.getTaskParameters()[9],
                        taskPackage.getTaskParameters()[10], taskPackage.getTaskParameters()[11], taskPackage.getTaskParameters()[12], taskPackage.getTaskParameters()[13], taskPackage
                                .getTaskParameters()[14], taskPackage.getTaskParameters()[15], taskPackage.getTaskParameters()[16], taskPackage.getTaskParameters()[17], taskPackage
                                        .getTaskParameters()[18], taskPackage.getTaskParameters()[19], taskPackage.getTaskParameters()[20]);
            }
            default -> throw new TornadoRuntimeException("Sequential Runner not supported yet. Number of parameters: " + type);
        }
    }

    private void runAllTasksJavaSequential() {
        for (TaskPackage taskPackage : taskPackages) {
            runSequentialCodeInThread(taskPackage);
        }
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })
    private void addInner(int type, Method method, ScheduleContext meta, String id, Object[] parameters) {
        switch (type) {
            case 0 -> addInner(TaskUtils.createTask(method, meta, id, (Task) parameters[0]));
            case 1 -> addInner(TaskUtils.createTask(method, meta, id, (Task1) parameters[0], parameters[1]));
            case 2 -> addInner(TaskUtils.createTask(method, meta, id, (Task2) parameters[0], parameters[1], parameters[2]));
            case 3 -> addInner(TaskUtils.createTask(method, meta, id, (Task3) parameters[0], parameters[1], parameters[2], parameters[3]));
            case 4 -> addInner(TaskUtils.createTask(method, meta, id, (Task4) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4]));
            case 5 -> addInner(TaskUtils.createTask(method, meta, id, (Task5) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5]));
            case 6 -> addInner(TaskUtils.createTask(method, meta, id, (Task6) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5], parameters[6]));
            case 7 -> addInner(TaskUtils.createTask(method, meta, id, (Task7) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5], parameters[6], parameters[7]));
            case 8 -> addInner(TaskUtils.createTask(method, meta, id, (Task8) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5], parameters[6], parameters[7],
                    parameters[8]));
            case 9 -> addInner(TaskUtils.createTask(method, meta, id, (Task9) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5], parameters[6], parameters[7],
                    parameters[8], parameters[9]));
            case 10 -> addInner(TaskUtils.createTask(method, meta, id, (Task10) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5], parameters[6], parameters[7],
                    parameters[8], parameters[9], parameters[10]));
            case 11 -> addInner(TaskUtils.createTask(method, meta, id, (Task11) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5], parameters[6], parameters[7],
                    parameters[8], parameters[9], parameters[10], parameters[11]));
            case 12 -> addInner(TaskUtils.createTask(method, meta, id, (Task12) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5], parameters[6], parameters[7],
                    parameters[8], parameters[9], parameters[10], parameters[11], parameters[12]));
            case 13 -> addInner(TaskUtils.createTask(method, meta, id, (Task13) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5], parameters[6], parameters[7],
                    parameters[8], parameters[9], parameters[10], parameters[11], parameters[12], parameters[13]));
            case 14 -> addInner(TaskUtils.createTask(method, meta, id, (Task14) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5], parameters[6], parameters[7],
                    parameters[8], parameters[9], parameters[10], parameters[11], parameters[12], parameters[13], parameters[14]));
            case 15 -> addInner(TaskUtils.createTask(method, meta, id, (Task15) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5], parameters[6], parameters[7],
                    parameters[8], parameters[9], parameters[10], parameters[11], parameters[12], parameters[13], parameters[14], parameters[15]));
            case 16 -> addInner(TaskUtils.createTask(method, meta, id, (Task16) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5], parameters[6], parameters[7],
                    parameters[8], parameters[9], parameters[10], parameters[11], parameters[12], parameters[13], parameters[14], parameters[15], parameters[16]));
            case 17 -> addInner(TaskUtils.createTask(method, meta, id, (Task17) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5], parameters[6], parameters[7],
                    parameters[8], parameters[9], parameters[10], parameters[11], parameters[12], parameters[13], parameters[14], parameters[15], parameters[16], parameters[17]));
            case 18 -> addInner(TaskUtils.createTask(method, meta, id, (Task18) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5], parameters[6], parameters[7],
                    parameters[8], parameters[9], parameters[10], parameters[11], parameters[12], parameters[13], parameters[14], parameters[15], parameters[16], parameters[17], parameters[18]));
            case 19 -> addInner(TaskUtils.createTask(method, meta, id, (Task19) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5], parameters[6], parameters[7],
                    parameters[8], parameters[9], parameters[10], parameters[11], parameters[12], parameters[13], parameters[14], parameters[15], parameters[16], parameters[17], parameters[18],
                    parameters[19]));
            case 20 -> addInner(TaskUtils.createTask(method, meta, id, (Task20) parameters[0], parameters[1], parameters[2], parameters[3], parameters[4], parameters[5], parameters[6], parameters[7],
                    parameters[8], parameters[9], parameters[10], parameters[11], parameters[12], parameters[13], parameters[14], parameters[15], parameters[16], parameters[17], parameters[18],
                    parameters[19], parameters[20]));
            default -> throw new TornadoRuntimeException("Task not supported yet. Type: " + type);
        }
    }

    @Override
    public void addTask(TaskPackage taskPackage) {
        taskPackages.add(taskPackage);
        String id = taskPackage.getId();
        int type = taskPackage.getTaskType();
        Object[] parameters = taskPackage.getTaskParameters();

        // A method task names its kernel directly, so there is no lambda to unpick and the
        // arity switch below does not apply: the parameters are already the kernel's arguments.
        Method method = taskPackage.isMethodTask()
                ? taskPackage.getMethod()
                : TaskUtils.resolveMethodHandle(parameters[0]);
        ScheduleContext meta = meta();

        // Set the number of threads to run. If 0, it will execute as many
        // threads as input size (after Tornado analyses the right block-size).
        // Otherwise, we force the number of threads to run. This is the case,
        // for example, when executing reductions in which the input size is not
        // power of two.
        meta.setNumThreads(taskPackage.getNumThreadsToRun());

        try {
            if (taskPackage.isMethodTask()) {
                addInner(TaskUtils.createMethodTask(meta, id, method, parameters));
            } else {
                addInner(type, method, meta, id, parameters);
            }
        } catch (TornadoBailoutRuntimeException e) {
            this.bailout = true;
            if (!DebugFlags.DEBUG.get()) {
                System.out.println(WARNING_DEOPT_MESSAGE);
            }
            throw e; // Rethrow the same exception
        }
    }

    @Override
    public void addPrebuiltTask(TaskPackage taskPackage) {
        taskPackages.add(taskPackage);
        PrebuiltTaskPackage prebuiltTaskPackage = (PrebuiltTaskPackage) taskPackage;
        addInner(TaskUtils.createTask(meta(), prebuiltTaskPackage));
    }

    @Override
    public void addLibraryTask(String id, LibraryTaskDescriptor libraryTaskDescriptor) {
        addInner(new LibraryTask(meta(), id, libraryTaskDescriptor));
    }

    @Override
    public void withBatch(String batchSize) {
        // A plan that has run does not compile again for this, so validateDeviceViews would be too late.
        if (hasDeviceViews()) {
            throw new TornadoRuntimeException(DEVICE_VIEWS_REFUSE_BATCH);
        }
        this.batchSizeBytes = parseSizeToBytes(batchSize);
        executionContext.setBatchSize(this.batchSizeBytes);
    }

    @Override
    public void withCUDAGraph() {
        // A plan that has run does not compile again for this, so validateDeviceViews would be too late.
        if (hasDeviceViews()) {
            throw new TornadoRuntimeException(DEVICE_VIEWS_REFUSE_CUDA_GRAPH);
        }
        executionContext.setExecutionGraphEnabled(true);
    }

    @Override
    public void withMemoryLimit(String memoryLimit) {
        this.memoryLimitSizeBytes = parseSizeToBytes(memoryLimit);
        executionContext.setExecutionPlanMemoryLimit(this.memoryLimitSizeBytes);
    }

    @Override
    public void withoutMemoryLimit() {
        executionContext.setExecutionPlanMemoryLimit(TornadoExecutionContext.INIT_VALUE);
    }

    private long parseSizeToBytes(String sizeStr) {
        Matcher matcher = SIZE_PATTERN.matcher(sizeStr);
        if (!matcher.find()) {
            throw new IllegalArgumentException("Invalid size format");
        }

        long value = Long.parseLong(matcher.group(1));
        String units = matcher.group(2).toUpperCase();

        return switch (Objects.requireNonNull(units)) {
            case "MB" -> value * 1_000_000;
            case "GB" -> value * 1_000_000_000;
            default -> throw new TornadoRuntimeException("Units not supported: " + units);
        };
    }

    @Override
    public long getTotalTime() {
        return getProfilerValue(ProfilerType.TOTAL_TASK_GRAPH_TIME);
    }

    @Override
    public long getCompileTime() {
        return getTornadoCompilerTime() + getProfilerValue(ProfilerType.TOTAL_DRIVER_COMPILE_TIME);
    }

    @Override
    public long getTornadoCompilerTime() {
        // TOTAL_GRAAL_COMPILE_TIME is kept for the profiler's output format; only TC records compile time now.
        return getProfilerValue(ProfilerType.TOTAL_GRAAL_COMPILE_TIME) + getProfilerValue(ProfilerType.TOTAL_TC_COMPILE_TIME);
    }

    @Override
    public long getDriverInstallTime() {
        return getProfilerValue(ProfilerType.TOTAL_DRIVER_COMPILE_TIME);
    }

    @Override
    public long getDataTransfersTime() {
        return getProfilerValue(ProfilerType.COPY_IN_TIME) + getProfilerValue(ProfilerType.COPY_OUT_TIME);
    }

    @Override
    public long getDeviceWriteTime() {
        return getProfilerValue(ProfilerType.COPY_IN_TIME);
    }

    @Override
    public long getDeviceReadTime() {
        return getProfilerValue(ProfilerType.COPY_OUT_TIME);
    }

    @Override
    public long getDataTransferDispatchTime() {
        return getProfilerValue(ProfilerType.TOTAL_DISPATCH_DATA_TRANSFERS_TIME);
    }

    @Override
    public long getKernelDispatchTime() {
        return getProfilerValue(ProfilerType.TOTAL_DISPATCH_KERNEL_TIME);
    }

    @Override
    public long getDeviceKernelTime() {
        return getProfilerValue(TOTAL_KERNEL_TIME);
    }

    private long getProfilerValueFromReduceTaskGraph(ProfilerType profilerType) {
        return switch (profilerType) {
            case TOTAL_KERNEL_TIME -> reduceTaskGraph.getExecutionResult().getProfilerResult().getDeviceKernelTime();
            case TOTAL_DISPATCH_KERNEL_TIME -> reduceTaskGraph.getExecutionResult().getProfilerResult().getKernelDispatchTime();
            case TOTAL_DISPATCH_DATA_TRANSFERS_TIME -> reduceTaskGraph.getExecutionResult().getProfilerResult().getDataTransferDispatchTime();
            case COPY_OUT_TIME -> reduceTaskGraph.getExecutionResult().getProfilerResult().getDeviceReadTime();
            case COPY_IN_TIME -> reduceTaskGraph.getExecutionResult().getProfilerResult().getDeviceWriteTime();
            case TOTAL_DRIVER_COMPILE_TIME -> reduceTaskGraph.getExecutionResult().getProfilerResult().getDriverInstallTime();
            case TOTAL_GRAAL_COMPILE_TIME -> reduceTaskGraph.getExecutionResult().getProfilerResult().getTornadoCompilerTime();
            case TOTAL_TASK_GRAPH_TIME -> reduceTaskGraph.getExecutionResult().getProfilerResult().getTotalTime();
            case TOTAL_COPY_IN_SIZE_BYTES -> reduceTaskGraph.getExecutionResult().getProfilerResult().getTotalBytesCopyIn();
            case TOTAL_COPY_OUT_SIZE_BYTES -> reduceTaskGraph.getExecutionResult().getProfilerResult().getTotalBytesCopyOut();
            case ALLOCATION_BYTES -> reduceTaskGraph.getExecutionResult().getProfilerResult().getTotalDeviceMemoryUsage();
            default -> 0L;
        };
    }

    private long __getProfilerValue(ProfilerType profilerType) {
        return switch (profilerType) {
            case TOTAL_KERNEL_TIME -> timeProfiler.getTimer(TOTAL_KERNEL_TIME);
            case TOTAL_DISPATCH_KERNEL_TIME -> timeProfiler.getTimer(ProfilerType.TOTAL_DISPATCH_KERNEL_TIME);
            case TOTAL_DISPATCH_DATA_TRANSFERS_TIME -> timeProfiler.getTimer(ProfilerType.TOTAL_DISPATCH_DATA_TRANSFERS_TIME);
            case COPY_OUT_TIME -> timeProfiler.getTimer(ProfilerType.COPY_OUT_TIME);
            case COPY_IN_TIME -> timeProfiler.getTimer(ProfilerType.COPY_IN_TIME);
            case TOTAL_DRIVER_COMPILE_TIME -> timeProfiler.getTimer(ProfilerType.TOTAL_DRIVER_COMPILE_TIME);
            case TOTAL_GRAAL_COMPILE_TIME -> timeProfiler.getTimer(ProfilerType.TOTAL_GRAAL_COMPILE_TIME);
            case TOTAL_TC_COMPILE_TIME -> timeProfiler.getTimer(ProfilerType.TOTAL_TC_COMPILE_TIME);
            case TOTAL_TASK_GRAPH_TIME -> timeProfiler.getTimer(ProfilerType.TOTAL_TASK_GRAPH_TIME);
            case TOTAL_COPY_IN_SIZE_BYTES -> timeProfiler.getSize(ProfilerType.TOTAL_COPY_IN_SIZE_BYTES);
            case TOTAL_COPY_OUT_SIZE_BYTES -> timeProfiler.getSize(ProfilerType.TOTAL_COPY_OUT_SIZE_BYTES);
            case ALLOCATION_BYTES -> timeProfiler.getSize(ProfilerType.ALLOCATION_BYTES);
            default -> 0L;
        };
    }

    private long getProfilerValue(ProfilerType profilerType) {
        if (reduceTaskGraph != null) {
            return getProfilerValueFromReduceTaskGraph(profilerType);
        } else {
            return __getProfilerValue(profilerType);
        }
    }

    @Override
    public String getProfileLog() {
        return bufferLogProfiler.toString();
    }

    @Override
    public long getTotalBytesCopyIn() {
        return getProfilerValue(TOTAL_COPY_IN_SIZE_BYTES);
    }

    @Override
    public long getTotalBytesCopyOut() {
        return getProfilerValue(TOTAL_COPY_OUT_SIZE_BYTES);
    }

    boolean isProfilerEnabled() {
        return (getProfilerMode() != null || ProfilerActivation.isEnabled());
    }

    ProfilerMode getProfilerMode() {
        return profilerMode;
    }

    private record CompileInfo(boolean compile, boolean updateDevice) {
    }

}
