/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2020, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
 * Copyright (c) 2013-2020, APT Group, Department of Computer Science,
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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.options.RuntimeFlags;
import uk.ac.manchester.tornado.api.options.TaskFlags;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.common.TaskPackage;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoDeviceType;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoTaskRuntimeException;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.runtime.TornadoCoreRuntime;
import uk.ac.manchester.tornado.runtime.analyzer.MetaReduceCodeAnalysis;
import uk.ac.manchester.tornado.runtime.analyzer.MetaReduceTasks;
import uk.ac.manchester.tornado.runtime.analyzer.ReduceCodeAnalysis.REDUCE_OPERATION;
import uk.ac.manchester.tornado.runtime.analyzer.TaskUtils;
import uk.ac.manchester.tornado.runtime.tasks.meta.MetaDataUtils;
import uk.ac.manchester.tornado.runtime.tasks.meta.MetaDataUtils.BackendSelectionContainer;

class ReduceTaskGraph {

    private static final String EXCEPTION_MESSAGE_ERROR = "[ERROR] reduce type not supported yet: ";
    private static final String OPERATION_NOT_SUPPORTED_MESSAGE = "Operation not supported";
    private static final String SEQUENTIAL_TASK_REDUCE_NAME = "reduce_seq";

    private static final int DEFAULT_GPU_WORK_GROUP = 256;
    // The device a task runs on when nothing names one (tornado.backend / tornado.device): the
    // generated reduction tasks must follow the same default as the tasks they finish.
    private static final int DEFAULT_BACKEND_INDEX = RuntimeFlags.BACKEND_INDEX.get();
    private static final int DEFAULT_DEVICE_INDEX = RuntimeFlags.DEVICE_INDEX.get();
    private static AtomicInteger counterName = new AtomicInteger(0);
    private static AtomicInteger counterSeqName = new AtomicInteger(0);
    private final List<StreamingObject> inputModeObjects;
    private final List<StreamingObject> outputModeObjects;
    private final TornadoTaskGraph originalTaskGraph;
    private String idTaskGraph;
    private List<TaskPackage> taskPackages;
    private List<Object> streamOutObjects;
    private List<Object> streamInObjects;
    private Map<Object, Object> originalReduceVariables;
    private Map<Object, Object> hostHybridVariables;
    private List<SequentialExecutionThread> threadSequentialExecution;
    private List<HybridThreadMeta> hybridThreadMetas;
    private Map<Object, Object> neutralElementsNew = new HashMap<>();
    private Map<Object, Object> neutralElementsOriginal = new HashMap<>();
    private TaskGraph rewrittenTaskGraph;
    private Map<Object, List<Integer>> reduceOperandTable;
    private boolean hybridMode;
    private Map<Object, REDUCE_OPERATION> hybridMergeTable;
    private boolean hybridInitialized;
    private TornadoExecutionPlan executionPlan;

    private TornadoExecutionResult executionResult;

    ReduceTaskGraph(String taskScheduleID, List<TaskPackage> taskPackages, List<Object> streamInObjects, List<StreamingObject> streamingObjects, List<Object> streamOutObjects,
            List<StreamingObject> outputModeObjects, TornadoTaskGraph originalTaskGraph) {
        this.idTaskGraph = taskScheduleID;
        this.originalTaskGraph = originalTaskGraph;

        // We need to make all lists mutable again in order to re-write the expressions
        // and the data IN/OUT the tasks. Task-Graph rewriting is the mechanism of
        // TornadoVM for performing full parallel reductions from Java sequential code.
        this.taskPackages = new ArrayList<>(taskPackages);
        this.streamInObjects = new ArrayList<>(streamInObjects);
        this.inputModeObjects = new ArrayList<>(streamingObjects);
        this.streamOutObjects = new ArrayList<>(streamOutObjects);
        this.outputModeObjects = new ArrayList<>(outputModeObjects);
    }

    /**
     * @param driverIndex
     *     Index within the Tornado drivers' index
     * @param device
     *     Index of the device within the Tornado's device list.
     * @param inputSize
     *     Input size
     * @return Output array size
     */
    private static int obtainSizeArrayResult(int driverIndex, int device, int inputSize) {
        TornadoDeviceType deviceType = TornadoCoreRuntime.getTornadoRuntime().getBackend(driverIndex).getDevice(device).getDeviceType();
        TornadoDevice deviceToRun = TornadoCoreRuntime.getTornadoRuntime().getBackend(driverIndex).getDevice(device);
        return switch (deviceType) {
            case CPU -> deviceToRun.getAvailableProcessors() + 1;
            case GPU, ACCELERATOR -> inputSize > calculateAcceleratorGroupSize(deviceToRun, inputSize) ? (inputSize / calculateAcceleratorGroupSize(deviceToRun, inputSize)) + 1 : 2;
            default -> 0;
        };
    }

    /**
     * It computes the right local work group size for GPUs.
     *
     * @param device
     *     Input device.
     * @param globalWorkSize
     *     Number of global threads to run.
     * @return Local Work Threads.
     */
    private static int calculateAcceleratorGroupSize(TornadoDevice device, long globalWorkSize) {

        if (device.getPlatformName().contains("AMD")) {
            return DEFAULT_GPU_WORK_GROUP;
        }

        int maxBlockSize = (int) device.getDeviceMaxWorkgroupDimensions()[0];

        if (maxBlockSize <= 0) {
            // On some platforms this value can be -1. In that case, we
            // setup the block size to the default value.
            return DEFAULT_GPU_WORK_GROUP;
        }

        if (maxBlockSize == globalWorkSize) {
            maxBlockSize /= 4;
        }

        int value = (int) Math.min(maxBlockSize, globalWorkSize);
        while (globalWorkSize % value != 0) {
            value--;
        }
        return value;
    }

    private BackendSelectionContainer changeDriverAndDeviceIfNeeded(String taskScheduleName, String graphName, String taskName) {
        String idTaskGraph = graphName + "." + taskName;
        Optional<String> device = TaskFlags.DEVICE.lookup(idTaskGraph);

        if (device.isPresent()) {
            BackendSelectionContainer info = MetaDataUtils.resolveDriverDeviceIndexes(device.get());
            int backendIndex = info.backendIndex();
            int deviceNumber = info.deviceIndex();
            TornadoRuntimeProvider.setProperty(TaskFlags.DEVICE.taskKey(taskScheduleName + "." + taskName), backendIndex + ":" + deviceNumber);
            return info;
        }
        return null;
    }

    private void fillOutputArrayWithNeutral(Object reduceArray, Object neutral) {
        switch (reduceArray) {
            case int[] ints -> Arrays.fill(ints, (int) neutral);
            case float[] floats -> Arrays.fill(floats, (float) neutral);
            case double[] doubles -> Arrays.fill(doubles, (double) neutral);
            case long[] longs -> Arrays.fill(longs, (long) neutral);
            case IntArray intArray -> intArray.init((int) neutral);
            case FloatArray floatArray -> floatArray.init((float) neutral);
            case DoubleArray doubleArray -> doubleArray.init((double) neutral);
            case LongArray longArray -> longArray.init((long) neutral);
            case null, default -> throw new TornadoRuntimeException(EXCEPTION_MESSAGE_ERROR + reduceArray.getClass());
        }
    }

    private Object createNewReduceArray(Object reduceVariable, int size) {
        if (size == 1) {
            return reduceVariable;
        }
        return switch (reduceVariable) {
            case int[] ints -> new int[size];
            case float[] floats -> new float[size];
            case double[] doubles -> new double[size];
            case long[] longs -> new long[size];
            case IntArray intArray -> new IntArray(size);
            case FloatArray floatArray -> new FloatArray(size);
            case DoubleArray doubleArray -> new DoubleArray(size);
            case LongArray longArray -> new LongArray(size);
            case null, default -> throw new TornadoRuntimeException(EXCEPTION_MESSAGE_ERROR + reduceVariable.getClass());
        };
    }

    private Object createNewReduceArray(Object reduceVariable) {
        return switch (reduceVariable) {
            case int[] ints -> new int[1];
            case float[] floats -> new float[1];
            case double[] doubles -> new double[1];
            case long[] longs -> new long[1];
            case IntArray intArray -> new IntArray(1);
            case FloatArray floatArray -> new FloatArray(1);
            case DoubleArray doubleArray -> new DoubleArray(1);
            case LongArray longArray -> new LongArray(1);
            case null, default -> throw new TornadoRuntimeException(EXCEPTION_MESSAGE_ERROR + reduceVariable.getClass());
        };
    }

    private Object getNeutralElement(Object originalArray) {
        return switch (originalArray) {
            case int[] ints -> ints[0];
            case float[] floats -> floats[0];
            case double[] doubles -> doubles[0];
            case long[] longs -> longs[0];
            case IntArray intArray -> intArray.get(0);
            case FloatArray floatArray -> floatArray.get(0);
            case DoubleArray doubleArray -> doubleArray.get(0);
            case LongArray longArray -> longArray.get(0);
            case null, default -> throw new TornadoRuntimeException(EXCEPTION_MESSAGE_ERROR + originalArray.getClass());
        };
    }

    /**
     * Where a task's kernel arguments start in {@link TaskPackage#getTaskParameters()}: after the lambda
     * for a lambda task, at 0 for a method task ({@code TaskGraph.task(id, Method, args)}).
     */
    private static int argOffset(TaskPackage taskPackage) {
        return taskPackage.isMethodTask() ? 0 : 1;
    }

    private static int argCount(TaskPackage taskPackage) {
        return taskPackage.getTaskParameters().length - argOffset(taskPackage);
    }

    private static Method kernelOf(TaskPackage taskPackage) {
        return taskPackage.isMethodTask() ? taskPackage.getMethod() : TaskUtils.resolveMethodHandle(taskPackage.getTaskParameters()[0]);
    }

    private static int nextPowerOfTwo(int value) {
        return value <= 1 ? 1 : Integer.highestOneBit(value - 1) << 1;
    }

    private static boolean isGpuOrAccelerator(int backendIndex, int deviceIndex) {
        TornadoDeviceType deviceType = TornadoCoreRuntime.getTornadoRuntime().getBackend(backendIndex).getDevice(deviceIndex).getDeviceType();
        return deviceType == TornadoDeviceType.GPU || deviceType == TornadoDeviceType.ACCELERATOR;
    }

    private boolean isPowerOfTwo(final long number) {
        return ((number & (number - 1)) == 0);
    }

    /**
     * Returns true if the input size is not power of 2 and the target device is
     * either the GPU or an accelerator.
     *
     * @param targetDeviceToRun
     *     index of the target device within the Tornado device list.
     * @return boolean
     */
    private boolean isTaskEligibleSplitHostAndDevice(final int targetDeviceToRun, final long elementsReductionLeftOver) {
        if (elementsReductionLeftOver > 0) {
            TornadoDeviceType deviceType = TornadoCoreRuntime.getTornadoRuntime().getBackend(0).getDevice(targetDeviceToRun).getDeviceType();
            return (deviceType == TornadoDeviceType.GPU || deviceType == TornadoDeviceType.ACCELERATOR);
        }
        return false;
    }

    private void joinHostThreads() {
        if (threadSequentialExecution == null || threadSequentialExecution.isEmpty()) {
            return;
        }
        Throwable failure = null;
        for (SequentialExecutionThread thread : threadSequentialExecution) {
            try {
                thread.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new TornadoRuntimeException("Interrupted while waiting for the host part of a reduction", e);
            }
            if (failure == null) {
                failure = thread.failure;
            }
        }
        hybridInitialized = false;
        if (failure != null) {
            throw new TornadoRuntimeException("The host part of a reduction failed: " + failure, failure);
        }
    }

    private void updateStreamInOutVariables(Map<Integer, MetaReduceTasks> tableReduce) {
        // Update Stream IN and Stream OUT
        for (int taskNumber = 0; taskNumber < taskPackages.size(); taskNumber++) {

            // Update streamIn if needed (substitute if output appears as
            // stream-in with the new created array).
            for (int i = 0; i < streamInObjects.size(); i++) {

                // Update table that consistency between input variables and reduce tasks.
                // This part is used to STREAM_IN data when performing multiple reductions in
                // the same task-schedule
                if (tableReduce.containsKey(taskNumber) && (!reduceOperandTable.containsKey(streamInObjects.get(i)))) {
                    LinkedList<Integer> taskList = new LinkedList<>();
                    taskList.add(taskNumber);
                    reduceOperandTable.put(streamInObjects.get(i), taskList);
                }

                if (originalReduceVariables.containsKey(streamInObjects.get(i))) {
                    streamInObjects.set(i, originalReduceVariables.get(streamInObjects.get(i)));
                }
            }

            // Add the rest of the variables
            for (Entry<Object, Object> reduceArray : originalReduceVariables.entrySet()) {
                streamInObjects.add(reduceArray.getValue());
            }

            TornadoTaskGraph.performStreamInObject(rewrittenTaskGraph, streamInObjects, DataTransferMode.EVERY_EXECUTION);

            for (StreamingObject so : inputModeObjects) {
                if (so.getMode() == DataTransferMode.FIRST_EXECUTION) {
                    TornadoTaskGraph.performStreamInObject(rewrittenTaskGraph, so.getObject(), DataTransferMode.FIRST_EXECUTION);
                }
            }

            for (int i = 0; i < streamOutObjects.size(); i++) {
                if (originalReduceVariables.containsKey(streamOutObjects.get(i))) {
                    Object newArray = originalReduceVariables.get(streamOutObjects.get(i));
                    streamOutObjects.set(i, newArray);
                }
            }
        }
    }

    private Object createHostArrayForHybridMode(Object originalReduceArray, TaskPackage taskPackage, int sizeTargetDevice) {
        hybridMode = true;
        if (hostHybridVariables == null) {
            hostHybridVariables = new HashMap<>();
        }
        Object hybridArray = createNewReduceArray(originalReduceArray);
        Object neutralElement = getNeutralElement(originalReduceArray);
        fillOutputArrayWithNeutral(hybridArray, neutralElement);
        taskPackage.setNumThreadsToRun(sizeTargetDevice);
        return hybridArray;
    }

    /**
     * Compose and execute the new reduction. It dynamically creates a new
     * task-schedule expression that contains: a) the parallel reduction; b) the
     * final sequential reduction.
     * <p>
     * It also creates a new thread in the case the input size for the reduction is
     * not power of two and the target device is either an accelerator or the GPU. In this
     * case, the new thread will compile the host part with the corresponding
     * sub-range that does not fit into the power-of-two part.
     *
     * @param metaReduceTable
     *     Metadata to create all new tasks for the reductions dynamically.
     * @return {@link TaskGraph} with the new reduction
     */
    TaskGraph scheduleWithReduction(MetaReduceCodeAnalysis metaReduceTable) {

        assert metaReduceTable != null;

        Map<Integer, MetaReduceTasks> tableReduce = metaReduceTable.getTable();

        String taskScheduleReduceName = TornadoTaskGraph.GENERATED_TASK_GRAPH_PREFIX + counterName.get();
        String graphName = idTaskGraph;

        HashMap<Integer, List<Object>> streamReduceTable = new HashMap<>();
        ArrayList<Integer> sizesReductionArray = new ArrayList<>();
        if (originalReduceVariables == null) {
            originalReduceVariables = new HashMap<>();
        }

        if (reduceOperandTable == null) {
            reduceOperandTable = new HashMap<>();
        }

        int backendToRun = DEFAULT_BACKEND_INDEX;
        int deviceToRun = DEFAULT_DEVICE_INDEX;

        // Create new buffer variables and update the corresponding streamIn and
        // streamOut
        for (int taskNumber = 0; taskNumber < taskPackages.size(); taskNumber++) {

            List<Integer> listOfReduceIndexParameters;
            TaskPackage taskPackage = taskPackages.get(taskNumber);

            List<Object> streamReduceList = new ArrayList<>();

            BackendSelectionContainer selectionContainer = changeDriverAndDeviceIfNeeded(taskScheduleReduceName, graphName, taskPackage.getId());
            if (selectionContainer != null) {
                backendToRun = selectionContainer.backendIndex();
                deviceToRun = selectionContainer.deviceIndex();
            }

            if (tableReduce.containsKey(taskNumber)) {

                MetaReduceTasks metaReduceTasks = tableReduce.get(taskNumber);
                listOfReduceIndexParameters = metaReduceTasks.getListOfReduceParameters(taskNumber);

                int inputSize = 0;
                for (Integer paramIndex : listOfReduceIndexParameters) {

                    Object originalReduceArray = taskPackage.getTaskParameters()[paramIndex + argOffset(taskPackage)];

                    // If the array has been already created, we don't have to create another one,
                    // just obtain the already created reference from the cache-table.
                    if (originalReduceVariables.containsKey(originalReduceArray)) {
                        continue;
                    }

                    inputSize = metaReduceTasks.getInputSize(taskNumber);
                    final int iterations = inputSize - metaReduceTasks.getLoopStart();

                    Object hostHybridModeArray = null;
                    if (iterations > 0 && isGpuOrAccelerator(backendToRun, deviceToRun)) {
                        // The next power of two at or above the iteration count: each thread accumulates
                        // its iterations from the neutral element and every thread reaches the work-group
                        // reduction after the loop, so threads with no iteration are harmless and nothing
                        // runs on the host.
                        inputSize = nextPowerOfTwo(iterations);
                        taskPackage.setNumThreadsToRun(inputSize);
                    } else if (!isPowerOfTwo(inputSize)) {
                        // Analyse Input Size - if not power of 2 -> split host and device executions
                        int exp = (int) (Math.log(inputSize) / Math.log(2));
                        double closestPowerOf2 = Math.pow(2, exp);
                        int elementsReductionLeftOver = (int) (inputSize - closestPowerOf2);
                        inputSize -= elementsReductionLeftOver;
                        final int sizeTargetDevice = inputSize;
                        if (isTaskEligibleSplitHostAndDevice(deviceToRun, elementsReductionLeftOver)) {
                            hostHybridModeArray = createHostArrayForHybridMode(originalReduceArray, taskPackage, sizeTargetDevice);
                        }
                    }

                    // Set the new array size
                    int sizeReductionArray = obtainSizeArrayResult(backendToRun, deviceToRun, inputSize);
                    Object newDeviceArray = createNewReduceArray(originalReduceArray, sizeReductionArray);
                    Object neutralElement = getNeutralElement(originalReduceArray);
                    fillOutputArrayWithNeutral(newDeviceArray, neutralElement);

                    neutralElementsNew.put(newDeviceArray, neutralElement);
                    neutralElementsOriginal.put(originalReduceArray, neutralElement);

                    // Store metadata
                    streamReduceList.add(newDeviceArray);
                    sizesReductionArray.add(sizeReductionArray);
                    originalReduceVariables.put(originalReduceArray, newDeviceArray);

                    if (hybridMode) {
                        hostHybridVariables.put(newDeviceArray, hostHybridModeArray);
                    }
                }

                streamReduceTable.put(taskNumber, streamReduceList);

                if (hybridMode) {
                    if (threadSequentialExecution == null) {
                        threadSequentialExecution = new ArrayList<>();
                    }
                    if (hybridThreadMetas == null) {
                        hybridThreadMetas = new ArrayList<>();
                    }
                    // The host reduction is a fast reflective invoke; it must not run before
                    // setNeutralElement() or its result is wiped by the neutral refill. The host thread is
                    // therefore created and started only at the post-setNeutralElement site (leaving
                    // hybridInitialized false here). inputSize is the power-of-two size reduced on the GPU.
                    hybridThreadMetas.add(new HybridThreadMeta(taskPackage, inputSize));
                }
            }
        }

        rewrittenTaskGraph = new TaskGraph(taskScheduleReduceName);
        updateStreamInOutVariables(metaReduceTable.getTable());

        // Compose Task Schedule
        for (int taskNumber = 0; taskNumber < taskPackages.size(); taskNumber++) {

            TaskPackage taskPackage = taskPackages.get(taskNumber);

            // Update the reference for the new tasks if there is a data
            // dependency with the new variables created by the TornadoVM
            int offset = argOffset(taskPackage);
            for (int i = 0; i < argCount(taskPackage); i++) {
                Object key = taskPackage.getTaskParameters()[i + offset];
                if (originalReduceVariables.containsKey(key)) {
                    Object value = originalReduceVariables.get(key);
                    taskPackage.getTaskParameters()[i + offset] = value;
                }
            }

            // Analyze of we have multiple reduce tasks in the same task-schedule. In the
            // case we reuse same input data, we need to stream in the input the rest of the
            // reduce parallel tasks
            if (tableReduce.containsKey(taskNumber)) {
                // We only analyze for parallel tasks
                for (int i = 0; i < argCount(taskPackage); i++) {
                    Object parameterToMethod = taskPackage.getTaskParameters()[i + offset];
                    if (reduceOperandTable.containsKey(parameterToMethod) && (reduceOperandTable.get(parameterToMethod).size() > 1)) {
                        rewrittenTaskGraph.transferToDevice(DataTransferMode.FIRST_EXECUTION, parameterToMethod);
                    }
                }
            }

            rewrittenTaskGraph.addTask(taskPackages.get(taskNumber));

            // Add extra task with the final reduction
            if (tableReduce.containsKey(taskNumber)) {

                MetaReduceTasks metaReduceTasks = tableReduce.get(taskNumber);
                List<Integer> listOfReduceParameters = metaReduceTasks.getListOfReduceParameters(taskNumber);
                List<REDUCE_OPERATION> operations = metaReduceTasks.getOperations();

                List<Object> streamUpdateList = streamReduceTable.get(taskNumber);

                for (int i = 0; i < streamUpdateList.size(); i++) {
                    Object newArray = streamUpdateList.get(i);
                    int sizeReduceArray = sizesReductionArray.get(i);
                    for (REDUCE_OPERATION operation : operations) {
                        final String newTaskSequentialName = SEQUENTIAL_TASK_REDUCE_NAME + counterSeqName.get();
                        String fullName = rewrittenTaskGraph.getTaskGraphName() + "." + newTaskSequentialName;
                        TornadoRuntimeProvider.setProperty(TaskFlags.DEVICE.taskKey(fullName), backendToRun + ":" + deviceToRun);

                        switch (operation) {
                            case SUM -> ReduceFactory.handleAdd(newArray, rewrittenTaskGraph, sizeReduceArray, newTaskSequentialName);
                            case MUL -> ReduceFactory.handleMul(newArray, rewrittenTaskGraph, sizeReduceArray, newTaskSequentialName);
                            case MAX -> ReduceFactory.handleMax(newArray, rewrittenTaskGraph, sizeReduceArray, newTaskSequentialName);
                            case MIN -> ReduceFactory.handleMin(newArray, rewrittenTaskGraph, sizeReduceArray, newTaskSequentialName);
                            default -> throw new TornadoRuntimeException("[ERROR] Reduce operation not supported yet.");
                        }

                        if (hybridMode) {
                            if (hybridMergeTable == null) {
                                hybridMergeTable = new HashMap<>();
                            }
                            hybridMergeTable.put(newArray, operation);
                        }
                        counterSeqName.incrementAndGet();
                    }
                }
            }
        }

        // Copy-OUT Rewritten Rule for Reductions sets the outputs to EVERY_EXECUTION
        // mode.
        TornadoTaskGraph.performStreamOutThreads(DataTransferMode.EVERY_EXECUTION, rewrittenTaskGraph, streamOutObjects);
        ImmutableTaskGraph immutableTaskGraph = rewrittenTaskGraph.snapshot();
        this.executionPlan = new TornadoExecutionPlan(immutableTaskGraph);
        // The rewritten graph has a generated name, so the worker grids the user set for this graph's
        // tasks (graph.task) are re-keyed to it; without them a KernelContext task falls back to a
        // default launch domain.
        GridScheduler grids = renamedGridScheduler(originalTaskGraph.getGridScheduler(), graphName, taskScheduleReduceName);
        if (grids != null) {
            executionPlan.withGridScheduler(grids);
        }

        executeExpression();
        counterName.incrementAndGet();
        return rewrittenTaskGraph;
    }

    /** {@code original}'s worker grids for tasks of graph {@code from}, keyed for graph {@code to}; null if there are none. */
    static GridScheduler renamedGridScheduler(GridScheduler original, String from, String to) {
        if (original == null) {
            return null;
        }
        GridScheduler renamed = new GridScheduler();
        String prefix = from + ".";
        for (String key : original.keySet()) {
            if (key.startsWith(prefix)) {
                renamed.addWorkerGrid(to + "." + key.substring(prefix.length()), original.get(key));
            }
        }
        return renamed.keySet().isEmpty() ? null : renamed;
    }

    private boolean checkAllArgumentsPerTask() {
        for (TaskPackage task : taskPackages) {
            Object[] taskParameters = task.getTaskParameters();
            // A lambda task's first element is the lambda (the computation); a method task has none.
            for (int i = argOffset(task); i < (taskParameters.length - 1); i++) {
                Object parameter = taskParameters[i];
                // The same exemptions as TornadoTaskGraph's check: a graph with a reduction reaches
                // this one instead, and an intermediate array between its tasks need not be transferred.
                if (TornadoTaskGraph.isArgumentIgnorable(parameter)) {
                    continue;
                }
                if (!rewrittenTaskGraph.getArgumentsLookup().contains(parameter)) {
                    throw new TornadoTaskRuntimeException("Parameter #" + i + " <" + parameter + "> from task <" + task
                            .getId() + "> not specified either in `transferToDevice` or `transferToHost` functions");
                }
            }
        }
        return true;
    }

    TornadoExecutionResult getExecutionResult() {
        return this.executionResult;
    }

    void executeExpression() {

        if (originalTaskGraph.isProfilerEnabled()) {
            executionPlan.withProfiler(originalTaskGraph.getProfilerMode());
        } else {
            executionPlan.withoutProfiler();
        }

        if (originalTaskGraph.meta().isPrintKernelEnabled()) {
            executionPlan.withPrintKernel();
        } else {
            executionPlan.withoutPrintKernel();
        }

        if (originalTaskGraph.meta().isThreadInfoEnabled()) {
            executionPlan.withThreadInfo();
        } else {
            executionPlan.withoutThreadInfo();
        }

        checkAllArgumentsPerTask();

        setNeutralElement();
        if (hybridMode && !hybridInitialized) {
            hybridInitialized = true;
            threadSequentialExecution.clear();
            for (HybridThreadMeta meta : hybridThreadMetas) {
                threadSequentialExecution.add(new SequentialExecutionThread(meta.taskPackage, hostHybridVariables, meta.sizeTargetDevice));
            }
            threadSequentialExecution.forEach(Thread::start);
        }

        executionResult = executionPlan.execute();

        updateOutputArrays();
    }

    private void setNeutralElement() {
        for (Entry<Object, Object> pair : neutralElementsNew.entrySet()) {
            Object newArray = pair.getKey();
            Object neutralElement = pair.getValue();
            fillOutputArrayWithNeutral(newArray, neutralElement);

            // Hybrid Execution
            if (hostHybridVariables != null && hostHybridVariables.containsKey(newArray)) {
                Object arrayCPU = hostHybridVariables.get(newArray);
                fillOutputArrayWithNeutral(arrayCPU, neutralElement);
            }

        }

        for (Entry<Object, Object> pair : neutralElementsOriginal.entrySet()) {
            Object originalArray = pair.getKey();
            Object neutralElement = pair.getValue();
            fillOutputArrayWithNeutral(originalArray, neutralElement);
        }
    }

    private int operateFinalReduction(int a, int b, REDUCE_OPERATION operation) {
        return switch (operation) {
            case SUM -> a + b;
            case MUL -> a * b;
            case MAX -> Math.max(a, b);
            case MIN -> Math.min(a, b);
            default -> throw new TornadoRuntimeException(OPERATION_NOT_SUPPORTED_MESSAGE);
        };
    }

    private float operateFinalReduction(float a, float b, REDUCE_OPERATION operation) {
        return switch (operation) {
            case SUM -> a + b;
            case MUL -> a * b;
            case MAX -> Math.max(a, b);
            case MIN -> Math.min(a, b);
            default -> throw new TornadoRuntimeException(OPERATION_NOT_SUPPORTED_MESSAGE);
        };
    }

    private double operateFinalReduction(double a, double b, REDUCE_OPERATION operation) {
        return switch (operation) {
            case SUM -> a + b;
            case MUL -> a * b;
            case MAX -> Math.max(a, b);
            case MIN -> Math.min(a, b);
            default -> throw new TornadoRuntimeException(OPERATION_NOT_SUPPORTED_MESSAGE);
        };
    }

    private long operateFinalReduction(long a, long b, REDUCE_OPERATION operation) {
        return switch (operation) {
            case SUM -> a + b;
            case MUL -> a * b;
            case MAX -> Math.max(a, b);
            case MIN -> Math.min(a, b);
            default -> throw new TornadoRuntimeException(OPERATION_NOT_SUPPORTED_MESSAGE);
        };
    }

    private void updateVariableFromAccelerator(Object originalReduceVariable, Object newArray) {
        switch (newArray) {
            case int[] intArray -> ((int[]) originalReduceVariable)[0] = intArray[0];
            case float[] floatArray -> ((float[]) originalReduceVariable)[0] = floatArray[0];
            case double[] doubleArray -> ((double[]) originalReduceVariable)[0] = doubleArray[0];
            case long[] longArray -> ((long[]) originalReduceVariable)[0] = longArray[0];
            case IntArray panamaIntArray -> ((IntArray) originalReduceVariable).set(0, panamaIntArray.get(0));
            case FloatArray panamaFloatArray -> ((FloatArray) originalReduceVariable).set(0, panamaFloatArray.get(0));
            case DoubleArray panamaDoubleArray -> ((DoubleArray) originalReduceVariable).set(0, panamaDoubleArray.get(0));
            case LongArray panamaLongArray -> ((LongArray) originalReduceVariable).set(0, panamaLongArray.get(0));
            default -> throw new TornadoRuntimeException("[ERROR] Reduce data type not supported yet: " + newArray.getClass().getTypeName());
        }
    }

    private void mergeHybridMode(Object originalReduceVariable, Object newArray) {
        switch (newArray) {
            case int[] intArray -> {
                int a = ((int[]) hostHybridVariables.get(intArray))[0];
                int b = intArray[0];
                ((int[]) originalReduceVariable)[0] = operateFinalReduction(a, b, hybridMergeTable.get(intArray));
            }
            case float[] floatArray -> {
                float af = ((float[]) hostHybridVariables.get(floatArray))[0];
                float bf = floatArray[0];
                ((float[]) originalReduceVariable)[0] = operateFinalReduction(af, bf, hybridMergeTable.get(floatArray));
            }
            case double[] doubleArray -> {
                double ad = ((double[]) hostHybridVariables.get(doubleArray))[0];
                double bd = doubleArray[0];
                ((double[]) originalReduceVariable)[0] = operateFinalReduction(ad, bd, hybridMergeTable.get(doubleArray));
            }
            case long[] longArray -> {
                long al = ((long[]) hostHybridVariables.get(longArray))[0];
                long bl = longArray[0];
                ((long[]) originalReduceVariable)[0] = operateFinalReduction(al, bl, hybridMergeTable.get(longArray));
            }
            case IntArray panamaIntArray -> {
                int ani = ((IntArray) hostHybridVariables.get(panamaIntArray)).get(0);
                int bni = panamaIntArray.get(0);
                ((IntArray) originalReduceVariable).set(0, operateFinalReduction(ani, bni, hybridMergeTable.get(panamaIntArray)));
            }
            case FloatArray panamaFloatArray -> {
                float anf = ((FloatArray) hostHybridVariables.get(panamaFloatArray)).get(0);
                float bnf = panamaFloatArray.get(0);
                ((FloatArray) originalReduceVariable).set(0, operateFinalReduction(anf, bnf, hybridMergeTable.get(panamaFloatArray)));
            }
            case DoubleArray panamaDoubleArray -> {
                double and = ((DoubleArray) hostHybridVariables.get(panamaDoubleArray)).get(0);
                double bnd = panamaDoubleArray.get(0);
                ((DoubleArray) originalReduceVariable).set(0, operateFinalReduction(and, bnd, hybridMergeTable.get(panamaDoubleArray)));
            }
            case LongArray panamaLongArray -> {
                long anl = ((LongArray) hostHybridVariables.get(panamaLongArray)).get(0);
                long bnl = panamaLongArray.get(0);
                ((LongArray) originalReduceVariable).set(0, operateFinalReduction(anl, bnl, hybridMergeTable.get(panamaLongArray)));
            }
            default -> throw new TornadoRuntimeException("[ERROR] Reduce data type not supported yet: " + newArray.getClass().getTypeName());
        }
    }

    /**
     * Copy out the result back to the original buffer.
     *
     * <p>
     * If the hybrid mode is enabled, it performs the final 1D reduction between the
     * two elements left (one from the accelerator and the other from the CPU)
     * </p>
     */
    private void updateOutputArrays() {
        joinHostThreads();
        for (Entry<Object, Object> pair : originalReduceVariables.entrySet()) {
            Object originalReduceVariable = pair.getKey();
            Object newArray = pair.getValue();
            if (hostHybridVariables != null && hostHybridVariables.containsKey(newArray)) {
                mergeHybridMode(originalReduceVariable, newArray);
            } else {
                updateVariableFromAccelerator(originalReduceVariable, newArray);
            }
        }
    }

    private static class HybridThreadMeta {
        private final TaskPackage taskPackage;
        private final int sizeTargetDevice;

        HybridThreadMeta(TaskPackage taskPackage, int sizeTargetDevice) {
            this.taskPackage = taskPackage;
            this.sizeTargetDevice = sizeTargetDevice;
        }
    }

    private static class SequentialExecutionThread extends Thread {

        private final TaskPackage taskPackage;
        private final Map<Object, Object> hostHybridVariables;
        private final int sizeTargetDevice;
        /** What stopped the host reduction, if anything; read after {@link #join()}. */
        private Throwable failure;

        SequentialExecutionThread(TaskPackage taskPackage, Map<Object, Object> hostHybridVariables, int sizeTargetDevice) {
            this.taskPackage = taskPackage;
            this.hostHybridVariables = hostHybridVariables;
            this.sizeTargetDevice = sizeTargetDevice;
        }

        /**
         * Runs the reduction method on the host to combine the leftover tail of a
         * non-power-of-two reduction with the GPU's partial result.
         *
         * @param taskPackage
         *     {@link TaskPackage} metadata that stores the method parameters.
         * @param hostHybridVariables
         *     HashMap that relates the GPU buffer with the new CPU buffer.
         */
        private void runHostTailReduction(TaskPackage taskPackage, Map<Object, Object> hostHybridVariables) {
            try {
                // 1. Set arguments to the reduction method.
                int numArgs = argCount(taskPackage);
                Object[] args = new Object[numArgs];
                for (int i = 0; i < numArgs; i++) {
                    Object argument = taskPackage.getTaskParameters()[i + argOffset(taskPackage)];
                    args[i] = hostHybridVariables.getOrDefault(argument, argument);
                }

                // 2. The GPU reduced input[0, start); the host must reduce only the leftover tail
                // input[start, size). Neutralise the prefix [0, start) of the input array with the
                // reduction's neutral element so the unmodified reduction method (which loops the full
                // size) reduces only the tail; the output array is already pre-filled with the neutral.
                runReflectiveTailReduction(taskPackage, args, hostHybridVariables, sizeTargetDevice);
            } catch (InvocationTargetException e) {
                failure = e.getCause();
            } catch (ReflectiveOperationException | RuntimeException e) {
                failure = e;
            }
        }

        private static void runReflectiveTailReduction(TaskPackage taskPackage, Object[] args, Map<Object, Object> hostHybridVariables, int start) throws ReflectiveOperationException {
            Object neutral = null;
            for (Object a : args) {
                if (a != null && hostHybridVariables.containsValue(a)) {
                    neutral = elementZero(a);
                    break;
                }
            }
            Object[] hostArgs = args.clone();
            if (neutral != null) {
                for (int i = 0; i < hostArgs.length; i++) {
                    Object a = hostArgs[i];
                    if (a != null && !hostHybridVariables.containsValue(a) && isReducibleArray(a)) {
                        hostArgs[i] = copyWithNeutralPrefix(a, start, neutral);
                    }
                }
            }
            Method method = kernelOf(taskPackage);
            method.setAccessible(true);
            method.invoke(null, hostArgs);
        }

        private static boolean isReducibleArray(Object a) {
            return a instanceof int[] || a instanceof float[] || a instanceof double[] || a instanceof long[] //
                    || a instanceof IntArray || a instanceof FloatArray || a instanceof DoubleArray || a instanceof LongArray;
        }

        private static Object elementZero(Object a) {
            return switch (a) {
                case int[] v -> v[0];
                case float[] v -> v[0];
                case double[] v -> v[0];
                case long[] v -> v[0];
                case IntArray v -> v.get(0);
                case FloatArray v -> v.get(0);
                case DoubleArray v -> v.get(0);
                case LongArray v -> v.get(0);
                default -> null;
            };
        }

        private static Object copyWithNeutralPrefix(Object input, int start, Object neutral) {
            switch (input) {
                case int[] v -> {
                    int[] c = v.clone();
                    for (int i = 0; i < Math.min(start, c.length); i++) {
                        c[i] = (int) neutral;
                    }
                    return c;
                }
                case float[] v -> {
                    float[] c = v.clone();
                    for (int i = 0; i < Math.min(start, c.length); i++) {
                        c[i] = (float) neutral;
                    }
                    return c;
                }
                case double[] v -> {
                    double[] c = v.clone();
                    for (int i = 0; i < Math.min(start, c.length); i++) {
                        c[i] = (double) neutral;
                    }
                    return c;
                }
                case long[] v -> {
                    long[] c = v.clone();
                    for (int i = 0; i < Math.min(start, c.length); i++) {
                        c[i] = (long) neutral;
                    }
                    return c;
                }
                case IntArray v -> {
                    IntArray c = new IntArray(v.getSize());
                    for (int i = 0; i < v.getSize(); i++) {
                        c.set(i, i < start ? (int) neutral : v.get(i));
                    }
                    return c;
                }
                case FloatArray v -> {
                    FloatArray c = new FloatArray(v.getSize());
                    for (int i = 0; i < v.getSize(); i++) {
                        c.set(i, i < start ? (float) neutral : v.get(i));
                    }
                    return c;
                }
                case DoubleArray v -> {
                    DoubleArray c = new DoubleArray(v.getSize());
                    for (int i = 0; i < v.getSize(); i++) {
                        c.set(i, i < start ? (double) neutral : v.get(i));
                    }
                    return c;
                }
                case LongArray v -> {
                    LongArray c = new LongArray(v.getSize());
                    for (int i = 0; i < v.getSize(); i++) {
                        c.set(i, i < start ? (long) neutral : v.get(i));
                    }
                    return c;
                }
                default -> {
                    return input;
                }
            }
        }

        @Override
        public void run() {
            runHostTailReduction(taskPackage, hostHybridVariables);
        }
    }
}
