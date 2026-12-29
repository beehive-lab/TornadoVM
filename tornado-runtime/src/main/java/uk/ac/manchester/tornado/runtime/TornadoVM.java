/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2013-2023, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.runtime;

import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoDeviceFP64NotSupported;
import uk.ac.manchester.tornado.api.exceptions.TornadoFailureException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.options.RuntimeFlags;
import uk.ac.manchester.tornado.api.profiler.TornadoProfiler;
import uk.ac.manchester.tornado.runtime.graph.TornadoExecutionContext;
import uk.ac.manchester.tornado.runtime.graph.TornadoGraph;
import uk.ac.manchester.tornado.runtime.graph.TornadoVMBytecodeResult;
import uk.ac.manchester.tornado.runtime.graph.TornadoVMGraphCompiler;
import uk.ac.manchester.tornado.runtime.interpreter.TornadoVMInterpreter;
import uk.ac.manchester.tornado.runtime.tasks.TornadoTaskGraph;

/**
 * There is an instance of the {@link TornadoVM} per {@link TornadoTaskGraph}.
 * Each TornadoVM contains the logic to orchestrate the execution on the
 * parallel device (e.g., a GPU).
 */
public class TornadoVM {
    private TornadoExecutionContext executionContext;

    private TornadoProfiler timeProfiler;

    private final TornadoVMBytecodeResult[] tornadoVMBytecodes;

    private final TornadoVMInterpreter[] tornadoVMInterpreters;

    // Interpreter indexes in the order they run: an interpreter whose device reads data written on
    // another device runs after that device's interpreter.
    private final int[] executionOrder;

    // For each interpreter, the interpreters it waits for. Empty unless a device reads data
    // written on another device.
    private final int[][] interpretersToWaitFor;

    // Whether another interpreter waits for this one: if so, it waits for its device to finish.
    private final boolean[] hasDependents;

    // Whether the bytecodes run in batches. Fixed here: withBatch on a graph that has already been
    // compiled does not change its bytecodes.
    private final boolean batched;

    /**
     * It constructs a new TornadoVM instance.
     *
     * @param executionContext
     *     the {@link TornadoExecutionContext} for containing the execution
     *     context
     * @param tornadoGraph
     *     the {@link TornadoGraph} representing the TaskGraph
     * @param timeProfiler
     *     the {@link TornadoProfiler} for profiling execution time
     */
    public TornadoVM(TornadoExecutionContext executionContext, TornadoGraph tornadoGraph, TornadoProfiler timeProfiler) {
        this.executionContext = executionContext;
        this.timeProfiler = timeProfiler;
        this.batched = executionContext.getBatchSize() != TornadoExecutionContext.INIT_VALUE;
        this.tornadoVMBytecodes = TornadoVMGraphCompiler.compile(tornadoGraph, executionContext);
        this.tornadoVMInterpreters = new TornadoVMInterpreter[executionContext.getValidContextSize()];
        this.interpretersToWaitFor = new int[tornadoVMInterpreters.length][];
        this.hasDependents = new boolean[tornadoVMInterpreters.length];
        bindBytecodesToInterpreters(tornadoGraph);
        this.executionOrder = computeExecutionOrder();
    }

    /**
     * It returns true if the task-graph was compiled to run in batches.
     */
    public boolean isBatched() {
        return batched;
    }

    /**
     * It binds bytecodes to interpreters for each valid context. One valid context
     * per assigned device.
     */
    private void bindBytecodesToInterpreters(TornadoGraph tornadoGraph) {
        assert tornadoVMInterpreters.length == executionContext.getValidContextSize();
        final Deque<Integer> activeDevices = executionContext.getActiveDeviceIndexes();
        int bound = executionContext.getValidContextSize();
        final int[] deviceIndexes = new int[bound];
        for (int i = 0; i < bound; i++) {
            deviceIndexes[i] = activeDevices.pop();
            tornadoVMInterpreters[i] = new TornadoVMInterpreter(executionContext, //
                    tornadoVMBytecodes[i],  //
                    timeProfiler,  //
                    executionContext.getDevice(deviceIndexes[i]));
        }

        for (int i = 0; i < bound; i++) {
            List<Integer> waitFor = new ArrayList<>();
            for (int writerDevice : tornadoGraph.getDevicesToWaitFor(deviceIndexes[i])) {
                for (int j = 0; j < bound; j++) {
                    if (deviceIndexes[j] == writerDevice && j != i) {
                        waitFor.add(j);
                        hasDependents[j] = true;
                    }
                }
            }
            interpretersToWaitFor[i] = waitFor.stream().mapToInt(Integer::intValue).toArray();
        }
    }

    /**
     * Orders the interpreters so that each one runs after the interpreters it waits for. Without
     * dependencies between devices, this is the order of the devices.
     *
     * @throws TornadoRuntimeException
     *     if two devices each read data the other one writes.
     */
    private int[] computeExecutionOrder() {
        final int n = tornadoVMInterpreters.length;
        final int[] order = new int[n];
        final boolean[] placed = new boolean[n];
        int count = 0;
        while (count < n) {
            final int before = count;
            for (int i = 0; i < n; i++) {
                if (!placed[i] && allPlaced(interpretersToWaitFor[i], placed)) {
                    placed[i] = true;
                    order[count++] = i;
                }
            }
            if (count == before) {
                throw new TornadoRuntimeException("[UNSUPPORTED] Tasks on different devices of this task graph read each other's results in a cycle. "
                        + "Move the tasks that exchange data to the same device.");
            }
        }
        return order;
    }

    private static boolean allPlaced(int[] interpreters, boolean[] placed) {
        for (int interpreter : interpreters) {
            if (!placed[interpreter]) {
                return false;
            }
        }
        return true;
    }

    private boolean hasDeviceDependencies() {
        for (boolean dependents : hasDependents) {
            if (dependents) {
                return true;
            }
        }
        return false;
    }

    /**
     * Runs one interpreter. If another interpreter reads data this one writes, it also waits for
     * its device: the copy-out of that data has to be complete before the other device uploads it.
     */
    private void executeInterpreter(int index) {
        tornadoVMInterpreters[index].execute();
        if (hasDependents[index]) {
            tornadoVMInterpreters[index].waitForDevice();
        }
    }

    /**
     * It executes the interpreter manager either concurrently in multiple threads
     * or in single-threaded mode.
     *
     * @return An {@link Event} indicating the completion of execution.
     */
    public Event execute(boolean isParallel, TornadoProfiler profiler) {
        // Set the profiler for all interpreters
        this.timeProfiler = profiler;
        for (TornadoVMInterpreter tornadoVMInterpreter : tornadoVMInterpreters) {
            tornadoVMInterpreter.setTimeProfiler(timeProfiler);
        }

        if (shouldInterpreterRunInParallel(isParallel)) {
            return executeInterpreterThreadManager(isParallel);
        } else {
            return executeInterpreterSingleThreaded();
        }
    }

    private int calculateNumberOfJavaThreads(boolean isTaskGraphConcurrent) {
        return shouldRunConcurrently(isTaskGraphConcurrent) ? executionContext.getValidContextSize() : 1;
    }

    private boolean shouldInterpreterRunInParallel(boolean isParallel) {
        return calculateNumberOfJavaThreads(isParallel) != 1;
    }

    private Event executeInterpreterSingleThreaded() {
        for (int index : executionOrder) {
            executeInterpreter(index);
        }
        return new EmptyEvent();
    }

    /**
     * It executes the interpreter manager either in concurrently in multiple
     * threads or in single-threaded mode.
     *
     * @return An {@link Event} indicating the completion of execution.
     */
    private Event executeInterpreterThreadManager(boolean isParallel) {
        // Create a thread pool with a fixed number of threads
        int numberOfJavaThreads = calculateNumberOfJavaThreads(isParallel);
        ExecutorService executor = Executors.newFixedThreadPool(numberOfJavaThreads);

        // Create a list to hold the futures of each execution
        List<Future<?>> futures = new ArrayList<>();

        // Submit each task to the thread pool
        if (hasDeviceDependencies()) {
            // An interpreter starts once the interpreters it waits for have finished. Waiting on
            // the futures in execution order reports the failure of an interpreter before the
            // failures it causes in the interpreters that wait for it.
            final CompletableFuture<?>[] byIndex = new CompletableFuture<?>[tornadoVMInterpreters.length];
            for (int index : executionOrder) {
                CompletableFuture<?>[] predecessors = new CompletableFuture<?>[interpretersToWaitFor[index].length];
                for (int p = 0; p < predecessors.length; p++) {
                    predecessors[p] = byIndex[interpretersToWaitFor[index][p]];
                }
                CompletableFuture<Void> future = CompletableFuture.allOf(predecessors).thenRunAsync(() -> executeInterpreter(index), executor);
                byIndex[index] = future;
                futures.add(future);
            }
        } else {
            for (TornadoVMInterpreter tornadoVMInterpreter : tornadoVMInterpreters) {
                Future<?> future = executor.submit(tornadoVMInterpreter::execute);
                futures.add(future);
            }
        }
        // Wait for all tasks to complete
        try {
            for (Future<?> future : futures) {
                future.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TornadoRuntimeException("Interrupted while waiting for the devices of an execution plan", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof TornadoBailoutRuntimeException) {
                throw new TornadoBailoutRuntimeException(e.getMessage(), e);
            } else if (cause instanceof TornadoFailureException) {
                throw new TornadoFailureException(e);
            } else if (cause instanceof TornadoRuntimeException) {
                throw new TornadoRuntimeException(e);
            } else if (cause instanceof TornadoDeviceFP64NotSupported) {
                throw new TornadoDeviceFP64NotSupported(e.getMessage());
            } else {
                throw new TornadoRuntimeException(e);
            }
        } finally {
            // Shutdown the executor after all tasks have completed
            executor.shutdown();
        }

        return new EmptyEvent();
    }

    private boolean shouldRunConcurrently(boolean isTaskGraphConcurrent) {
        return (isTaskGraphConcurrent || RuntimeFlags.CONCURRENT_DEVICES.get()) && (executionContext.getValidContextSize() > 1);
    }

    public void executeActionOnInterpreters(Consumer<TornadoVMInterpreter> action) {
        for (TornadoVMInterpreter tornadoVMInterpreter : tornadoVMInterpreters) {
            action.accept(tornadoVMInterpreter);
        }
    }

    /**
     * Allocates the plan's buffers and uploads its inputs on every interpreter, without running
     * any task.
     */
    public void transferDataToDevice() {
        executeActionOnInterpreters(TornadoVMInterpreter::transferDataToDevice);
    }

    public void dumpProfiles() {
        executeActionOnInterpreters(TornadoVMInterpreter::dumpProfiles);
    }

    public void dumpEvents() {
        executeActionOnInterpreters(TornadoVMInterpreter::dumpEvents);
    }

    public void clearProfiles() {
        executeActionOnInterpreters(TornadoVMInterpreter::clearProfiles);
    }

    public void destroyExecutionGraphs() {
        executeActionOnInterpreters(TornadoVMInterpreter::destroyExecutionGraphs);
    }

    public void printTimes() {
        executeActionOnInterpreters(TornadoVMInterpreter::printTimes);
    }

    public void withPreCompilation() {
        executeActionOnInterpreters(TornadoVMInterpreter::withPreCompilation);
    }

    public void setGridScheduler(GridScheduler gridScheduler) {
        for (TornadoVMInterpreter interpreter : tornadoVMInterpreters) {
            interpreter.setGridScheduler(gridScheduler);
        }
    }

}
