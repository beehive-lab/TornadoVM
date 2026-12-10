/*
 * Copyright (c) 2024, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.runtime.ExecutorFrame;

/**
 * Executor Class to dispatch Tornado Task-Graphs. An executor plan
 * {@link TornadoExecutionPlan} contains an executor object, which in turn,
 * contains a set of immutable task-graphs. All actions applied to the
 * execution plan affect to all the immutable graphs associated with it.
 */
class TornadoExecutor {

    private final List<ImmutableTaskGraph> immutableTaskGraphList;
    private List<ImmutableTaskGraph> subgraphList;
    private boolean cudaGraph;

    TornadoExecutor(ImmutableTaskGraph... immutableTaskGraphs) {
        immutableTaskGraphList = new ArrayList<>();
        Collections.addAll(immutableTaskGraphList, immutableTaskGraphs);
        registerPlanTaskGraphs();
    }

    /**
     * Lets every task-graph of this plan see its siblings, so that consumeFromDevice(producerName,
     * ...) can resolve the producing graph by name regardless of the execution order.
     */
    private void registerPlanTaskGraphs() {
        List<TornadoTaskGraphInterface> planGraphs = new ArrayList<>();
        for (ImmutableTaskGraph immutableTaskGraph : immutableTaskGraphList) {
            planGraphs.add(immutableTaskGraph.getTaskGraphImplementation());
        }
        for (ImmutableTaskGraph immutableTaskGraph : immutableTaskGraphList) {
            immutableTaskGraph.setPlanTaskGraphs(planGraphs);
        }
    }

    public void withGraphCapture() {
        // Refuse before any task-graph of this plan takes the mode, so the refusal leaves all of them as they were.
        for (ImmutableTaskGraph immutableTaskGraph : immutableTaskGraphList) {
            if (immutableTaskGraph.getTaskGraphImplementation().hasDeviceViewsOnGraphCaptureDevice()) {
                throw new TornadoRuntimeException("Device views do not support graph capture (withGraphCapture) on a device that captures, and task graph "
                        + immutableTaskGraph.getTaskGraph().getTaskGraphName() + " of this plan has some");
            }
        }
        immutableTaskGraphList.forEach(ImmutableTaskGraph::withGraphCapture);
        cudaGraph = true;
    }

    public void withoutGraphCapture() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::withoutGraphCapture);
        cudaGraph = false;
    }

    /**
     * Refuses a mode that device views do not support before any task-graph of this plan takes it, so
     * that the refusal leaves all of them as they were.
     */
    private void refuseDeviceViews(String mode) {
        for (ImmutableTaskGraph immutableTaskGraph : immutableTaskGraphList) {
            if (immutableTaskGraph.getTaskGraphImplementation().hasDeviceViews()) {
                throw new TornadoRuntimeException("Device views do not support " + mode + ", and task graph " + immutableTaskGraph.getTaskGraph().getTaskGraphName() + " of this plan has some");
            }
        }
    }

    void withCUDAPendingLaunchCount(int count) {
        immutableTaskGraphList.forEach(immutableTaskGraph -> immutableTaskGraph.withCUDAPendingLaunchCount(count));
    }

    public void withIntraPlanConcurrency() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::withIntraPlanConcurrency);
    }

    public void withoutIntraPlanConcurrency() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::withoutIntraPlanConcurrency);
    }

    public void withStagedTransfers() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::withStagedTransfers);
    }

    public void withoutStagedTransfers() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::withoutStagedTransfers);
    }

    void execute(ExecutorFrame executionPackage) {
        if (canWaitOnce(executionPackage)) {
            executeWaitingOnce(executionPackage);
            return;
        }
        for (ImmutableTaskGraph immutableTaskGraph : immutableTaskGraphList) {
            immutableTaskGraph.execute(executionPackage);
            // The next graph's consumeFromDevice without a producer name imports from the graph
            // executed last, so record it after every graph, not once after the whole plan:
            // otherwise each graph of a multi-graph plan reads fresh buffers instead of the
            // previous graph's results.
            if (immutableTaskGraphList.size() > 1) {
                immutableTaskGraphList.forEach(other -> other.setLastExecutedTaskGraph(immutableTaskGraph));
            }
        }
    }

    /**
     * Whether the plan can wait for the device once, after its last task-graph: several task-graphs
     * replayed as CUDA graphs, all on the same CUDA device, with the profiler off. One device's
     * stream then orders every graph after the previous one. Graphs on different devices need the
     * host to wait between them, and the profiler's totals need each graph to have finished. A
     * profiler enabled with {@code -Dtornado.profiler} rather than on the plan is checked by each
     * task-graph, which then waits for the device ({@link TornadoTaskGraphInterface#executeDeferringWait}).
     */
    private boolean canWaitOnce(ExecutorFrame executionPackage) {
        if (!cudaGraph || immutableTaskGraphList.size() < 2 || executionPackage.getProfilerMode() != null) {
            return false;
        }
        TornadoDevice device = immutableTaskGraphList.get(0).getDevice();
        if (device == null || device.getTornadoVMBackend() != TornadoVMBackendType.CUDA) {
            return false;
        }
        for (ImmutableTaskGraph immutableTaskGraph : immutableTaskGraphList) {
            if (!device.equals(immutableTaskGraph.getDevice())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Runs a plan of several task-graphs replayed as CUDA graphs on one CUDA device, waiting for the
     * device once at the end instead of after every graph. The graphs share the device's stream for
     * the plan, which orders them, so the host has no reason to wait between them: each wait left the
     * device idle for a launch latency per graph (3 graphs per call for a batch-1 ResNet-50 in
     * jitNN). A graph that copies to the host still waits for its copies when it is launched, and a
     * graph that cannot leave the device running (see
     * {@link TornadoTaskGraphInterface#executeDeferringWait}) waits for the device before the next
     * graph is launched.
     *
     * <p>
     * A device fault in one graph may surface while a later graph is launched or at the closing
     * wait. The exception then carries, as a suppressed exception, the names of the graphs that were
     * in flight, any of which may have caused it.
     * </p>
     */
    private void executeWaitingOnce(ExecutorFrame executionPackage) {
        List<TornadoTaskGraphInterface> launched = new ArrayList<>(immutableTaskGraphList.size());
        ImmutableTaskGraph running = null;
        try {
            for (ImmutableTaskGraph immutableTaskGraph : immutableTaskGraphList) {
                running = immutableTaskGraph;
                launched.add(immutableTaskGraph.executeWithoutWaiting(executionPackage));
                immutableTaskGraphList.forEach(other -> other.setLastExecutedTaskGraph(immutableTaskGraph));
            }
        } catch (RuntimeException failure) {
            // Leave nothing running on the device behind the exception: the graphs launched before,
            // and the one that threw, which may have launched its work before failing.
            for (TornadoTaskGraphInterface graph : launched) {
                try {
                    graph.waitOn();
                } catch (RuntimeException e) {
                    failure.addSuppressed(e);
                }
            }
            if (running != null) {
                // a second wait on a graph already in `launched` returns at once
                try {
                    running.waitOn();
                } catch (RuntimeException e) {
                    failure.addSuppressed(e);
                }
            }
            if (running != null && !launched.isEmpty()) {
                failure.addSuppressed(graphsInFlight("launching task-graph " + running.getTaskGraph().getTaskGraphName(), launched.size()));
            }
            throw failure;
        }
        // the first wait drains the shared stream; the others return at once
        try {
            for (TornadoTaskGraphInterface graph : launched) {
                graph.waitOn();
            }
        } catch (RuntimeException failure) {
            failure.addSuppressed(graphsInFlight("waiting for the device at the end of execute()", launched.size()));
            throw failure;
        }
    }

    /**
     * Names the first {@code count} task-graphs of the plan, launched without waiting, for an
     * exception raised while {@code when}: a device fault in any of them can surface there, not only
     * in the task-graph being launched or waited for.
     */
    private TornadoRuntimeException graphsInFlight(String when, int count) {
        String names = immutableTaskGraphList.subList(0, count).stream() //
                .map(graph -> graph.getTaskGraph().getTaskGraphName()) //
                .collect(Collectors.joining(", "));
        return new TornadoRuntimeException("Raised while " + when + ", with task-graphs launched without waiting for the device: " + names
                + ". A device fault in any of them can surface here.");
    }

    /**
     * Attaches an already validated grid scheduler to the selected graphs, without checking the task names again.
     */
    void attachGridScheduler(GridScheduler gridScheduler) {
        immutableTaskGraphList.forEach(immutableTaskGraph -> immutableTaskGraph.withGridScheduler(gridScheduler));
    }

    boolean withGridScheduler(GridScheduler gridScheduler) {
        boolean checkGridRegistered = false;
        for (ImmutableTaskGraph immutableTaskGraph : immutableTaskGraphList) {
            immutableTaskGraph.withGridScheduler(gridScheduler);
            checkGridRegistered |= immutableTaskGraph.isGridRegistered();
        }
        return checkGridRegistered;
    }

    void updateLastExecutedTaskGraph() {
        ImmutableTaskGraph last = immutableTaskGraphList.getLast();
        immutableTaskGraphList.forEach(immutableTaskGraph -> immutableTaskGraph.setLastExecutedTaskGraph(immutableTaskGraphList.getLast()));

        if (subgraphList != null) {
            for (ImmutableTaskGraph immutableTaskGraph : subgraphList) {
                immutableTaskGraph.setLastExecutedTaskGraph(last);
            }
        }
    }

    void withPreCompilation(ExecutorFrame executorFrame) {
        immutableTaskGraphList.forEach(immutableTaskGraph -> immutableTaskGraph.withPreCompilation(executorFrame));
    }

    void withBatch(String batchSize) {
        refuseDeviceViews("withBatch");
        immutableTaskGraphList.forEach(immutableTaskGraph -> immutableTaskGraph.withBatch(batchSize));
    }

    void withMemoryLimit(String memoryLimit) {
        immutableTaskGraphList.forEach(immutableTaskGraph -> immutableTaskGraph.withMemoryLimit(memoryLimit));
    }

    public void withoutMemoryLimit() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::withoutMemoryLimit);
    }

    /**
     * For all task-graphs contained in an Executor, update the device.
     *
     * @param device
     *     {@link TornadoDevice} object
     */
    void setDevice(TornadoDevice device) {
        immutableTaskGraphList.forEach(immutableTaskGraph -> immutableTaskGraph.withDevice(device));
    }

    void setDevice(String taskName, TornadoDevice device) {
        immutableTaskGraphList.forEach(immutableTaskGraph -> immutableTaskGraph.withDevice(taskName, device));
    }

    void withConcurrentDevices() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::withConcurrentDevices);
    }

    void withoutConcurrentDevices() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::withoutConcurrentDevices);
    }

    void freeDeviceMemory() {
        // every task-graph of the plan, not only the ones a withGraph(i) has currently selected
        allTaskGraphs().forEach(ImmutableTaskGraph::freeDeviceMemory);
    }

    void transferToHost(Object... objects) {
        if (immutableTaskGraphList.size() == 1) {
            immutableTaskGraphList.getFirst().transferToHost(objects);
            return;
        }
        for (ImmutableTaskGraph immutableTaskGraph : immutableTaskGraphList) {
            List<Object> objectsForGraph = new ArrayList<>(objects.length);
            for (Object object : objects) {
                if (isTransferredBy(immutableTaskGraph, object)) {
                    objectsForGraph.add(object);
                }
            }
            if (!objectsForGraph.isEmpty()) {
                immutableTaskGraph.transferToHost(objectsForGraph.toArray());
            }
        }
    }

    void partialTransferToHost(DataRange dataRange) {
        // At this point we compute the offsets and the total size in bytes.
        dataRange.materialize();
        for (ImmutableTaskGraph immutableTaskGraph : immutableTaskGraphList) {
            if (immutableTaskGraphList.size() == 1 || isTransferredBy(immutableTaskGraph, dataRange.getArray())) {
                immutableTaskGraph.transferToHost(dataRange.getArray(), dataRange.getOffset(), dataRange.getPartialSize());
            }
        }
    }

    /**
     * In a plan with several task-graphs, an object that some graph takes as a task parameter is
     * copied out only by the graphs that take it. Any other object may be a field captured by a
     * graph (for example, of the receiver of an instance-method task), so every graph syncs it, which
     * copies out that graph's whole context.
     */
    private boolean isTransferredBy(ImmutableTaskGraph immutableTaskGraph, Object object) {
        if (immutableTaskGraph.takesAsParameter(object)) {
            return true;
        }
        for (ImmutableTaskGraph other : immutableTaskGraphList) {
            if (other.takesAsParameter(object)) {
                return false;
            }
        }
        return true;
    }

    void transferDataToDevice(ExecutorFrame executionPackage) {
        allTaskGraphs().forEach(immutableTaskGraph -> immutableTaskGraph.transferDataToDevice(executionPackage));
    }

    void transferDataToDevice(ExecutorFrame executionPackage, Object... objects) {
        allTaskGraphs().forEach(immutableTaskGraph -> immutableTaskGraph.transferDataToDevice(executionPackage, objects));
    }

    /**
     * Every task-graph of the plan, including the ones a {@code withGraph(i)} has currently
     * selected away: an upload is about the plan's data, not about which graph runs next.
     */
    private List<ImmutableTaskGraph> allTaskGraphs() {
        return subgraphList != null ? subgraphList : immutableTaskGraphList;
    }

    boolean isFinished() {
        boolean result = true;
        for (ImmutableTaskGraph immutableTaskGraph : immutableTaskGraphList) {
            result &= immutableTaskGraph.isFinished();
        }
        return result;
    }

    void resetDevice() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::resetDevice);
    }

    long getTotalTime() {
        return immutableTaskGraphList.stream().map(ImmutableTaskGraph::getTotalTime).mapToLong(Long::longValue).sum();
    }

    long getCompileTime() {
        return immutableTaskGraphList.stream().map(ImmutableTaskGraph::getCompileTime).mapToLong(Long::longValue).sum();
    }

    long getTornadoCompilerTime() {
        return immutableTaskGraphList.stream().map(ImmutableTaskGraph::getTornadoCompilerTime).mapToLong(Long::longValue).sum();
    }

    long getDriverInstallTime() {
        return immutableTaskGraphList.stream().map(ImmutableTaskGraph::getDriverInstallTime).mapToLong(Long::longValue).sum();
    }

    long getDataTransfersTime() {
        return immutableTaskGraphList.stream().map(ImmutableTaskGraph::getDataTransfersTime).mapToLong(Long::longValue).sum();
    }

    long getDeviceWriteTime() {
        return immutableTaskGraphList.stream().map(ImmutableTaskGraph::getDeviceWriteTime).mapToLong(Long::longValue).sum();
    }

    long getDeviceReadTime() {
        return immutableTaskGraphList.stream().map(ImmutableTaskGraph::getDeviceReadTime).mapToLong(Long::longValue).sum();
    }

    long getDataTransferDispatchTime() {
        return immutableTaskGraphList.stream().map(ImmutableTaskGraph::getDataTransferDispatchTime).mapToLong(Long::longValue).sum();
    }

    long getKernelDispatchTime() {
        return immutableTaskGraphList.stream().map(ImmutableTaskGraph::getKernelDispatchTime).mapToLong(Long::longValue).sum();
    }

    long getDeviceKernelTime() {
        return immutableTaskGraphList.stream().map(ImmutableTaskGraph::getDeviceKernelTime).mapToLong(Long::longValue).sum();
    }

    long getTotalBytesCopyIn() {
        return immutableTaskGraphList.stream().map(ImmutableTaskGraph::getTotalBytesCopyIn).mapToLong(Long::longValue).sum();
    }

    long getTotalBytesCopyOut() {
        return immutableTaskGraphList.stream().map(ImmutableTaskGraph::getTotalBytesCopyOut).mapToLong(Long::longValue).sum();
    }

    String getProfileLog() {
        return immutableTaskGraphList.stream().map(ImmutableTaskGraph::getProfileLog).collect(Collectors.joining());
    }

    void dumpProfiles() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::dumpProfiles);
    }

    void clearProfiles() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::clearProfiles);
    }

    void withDefaultScheduler() {
        immutableTaskGraphList.forEach(immutableTaskGraph -> immutableTaskGraph.withDefaultScheduler(true));
    }

    TornadoDevice getDevice(int immutableTaskGraphIndex) {
        if (immutableTaskGraphList.size() < immutableTaskGraphIndex) {
            throw new TornadoRuntimeException("TaskGraph index #" + immutableTaskGraphIndex + " does not exist in current executor");
        }
        return immutableTaskGraphList.get(immutableTaskGraphIndex).getDevice();
    }

    void withThreadInfo() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::withThreadInfo);
    }

    List<Object> getOutputs() {
        List<Object> outputs = new ArrayList<>();
        immutableTaskGraphList.forEach(immutableTaskGraph -> outputs.addAll(immutableTaskGraph.getOutputs()));
        return outputs;
    }

    void withoutThreadInfo() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::withoutThreadInfo);
    }

    void withPrintKernel() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::withPrintKernel);
    }

    void withoutPrintKernel() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::withoutPrintKernel);
    }

    void withStrictFloatingPoint() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::withStrictFloatingPoint);
    }

    void withDynamicShapes() {
        immutableTaskGraphList.forEach(ImmutableTaskGraph::withDynamicShapes);
    }

    void withCompilerFlags(TornadoVMBackendType backendType, String compilerFlags) {
        immutableTaskGraphList.forEach(immutableTaskGraph -> immutableTaskGraph.withCompilerFlags(backendType, compilerFlags));
    }

    long getTotalBytesTransferred() {
        return immutableTaskGraphList.stream().mapToLong(ImmutableTaskGraph::getTotalBytesTransferred).sum();
    }

    long getTotalDeviceMemoryUsage() {
        return immutableTaskGraphList.stream().mapToLong(ImmutableTaskGraph::getTotalDeviceMemoryUsage).sum();
    }

    long getCurrentDeviceMemoryUsage() {
        return allTaskGraphs().stream().mapToLong(ImmutableTaskGraph::getCurrentDeviceMemoryUsage).sum();
    }

    void selectGraph(int graphIndex) {
        if (subgraphList == null) {
            subgraphList = new ArrayList<>();
            immutableTaskGraphList.forEach(g -> Collections.addAll(subgraphList, g));
        }
        processPersistentStates(graphIndex);
        immutableTaskGraphList.clear();
        Collections.addAll(immutableTaskGraphList, subgraphList.get(graphIndex));
    }

    /**
     * Processes the persistent states of a specified subgraph.
     *
     * @param graphIndex
     *     The index of the subgraph to process.
     */
    private void processPersistentStates(int graphIndex) {
        // Validate that the graphIndex is within bounds of subgraphList
        if (graphIndex < 0 || graphIndex >= subgraphList.size()) {
            throw new TornadoRuntimeException("Error: graphIndex out of bounds: " + graphIndex);
        }

        // Store the selected graph before clearing the list
        ImmutableTaskGraph selectedGraph = subgraphList.get(graphIndex);

        // Clear and update the immutableTaskGraphList
        immutableTaskGraphList.clear();
        Collections.addAll(immutableTaskGraphList, selectedGraph);

    }

    private ImmutableTaskGraph getGraph(int graphIndex) {
        if (graphIndex < immutableTaskGraphList.size()) {
            return immutableTaskGraphList.get(graphIndex);
        } else {
            throw new TornadoRuntimeException("TaskGraph index #" + graphIndex + " does not exist in current executor");
        }
    }

    private ImmutableTaskGraph getGraphByName(String uniqueName) {
        for (ImmutableTaskGraph immutableTaskGraph : immutableTaskGraphList) {
            if (immutableTaskGraph.getTaskGraph().getTaskGraphName().equals(uniqueName)) {
                return immutableTaskGraph;
            }
        }
        throw new TornadoRuntimeException("TaskGraph with name " + uniqueName + " does not exist in current executor");
    }

    void selectAll() {
        if (subgraphList == null) {
            return;
        }
        immutableTaskGraphList.clear();
        subgraphList.forEach(g -> Collections.addAll(immutableTaskGraphList, g));
        subgraphList = null;
    }

    void mapOnDeviceMemoryRegion(Object destArray, Object srcArray, long offset, int fromGraphIndex, int toGraphIndex) {
        // Be sure to update the whole list of graphs
        selectAll();

        // Guard checks
        if (immutableTaskGraphList.size() < 2) {
            throw new TornadoRuntimeException("MapOnDeviceMemoryRegion needs at least two task graphs");
        } else if (immutableTaskGraphList.size() < fromGraphIndex) {
            throw new TornadoRuntimeException("TaskGraph index #" + fromGraphIndex + " does not exist in current executor");
        } else if (immutableTaskGraphList.size() < toGraphIndex) {
            throw new TornadoRuntimeException("TaskGraph index #" + toGraphIndex + " does not exist in current executor");
        }
        // Identify the task-graphs to take for the update operation
        ImmutableTaskGraph taskGraphSrc = getGraph(fromGraphIndex);
        ImmutableTaskGraph taskGraphDest = getGraph(toGraphIndex);
        taskGraphDest.mapOnDeviceMemoryRegion(destArray, srcArray, offset, taskGraphSrc);
    }

    boolean checkAllTaskGraphsForGridScheduler() {
        if (subgraphList == null) {
            return false;
        }
        for (ImmutableTaskGraph immutableTaskGraph : subgraphList) {
            if (immutableTaskGraph.isGridRegistered()) {
                return true;
            }
        }
        return false;
    }

    public void withWarmUpTime(long milliseconds, ExecutorFrame executorFrame) throws InterruptedException {
        AtomicBoolean run = new AtomicBoolean(true);

        // If iterations takes more than the specified amount of milliseconds,
        // the next run is stopped. This means that the amount if milliseconds
        // specified is "at least" the time that the warm-up will take.
        Thread warmUpThread = new Thread(() -> {
            while (run.get()) {
                runForWarmUp(executorFrame);
            }
        });

        Thread controllerThread = new Thread(() -> {
            try {
                Thread.sleep(milliseconds);
            } catch (InterruptedException e) {
                throw new TornadoRuntimeException(e);
            }
            run.set(false);
        });
        warmUpThread.start();
        controllerThread.start();

        warmUpThread.join();
        controllerThread.join();
    }

    private void runForWarmUp(ExecutorFrame executorFrame) {
        immutableTaskGraphList.forEach(immutableTaskGraph -> {
            immutableTaskGraph.execute(executorFrame);
            // Update state for all task-graphs within the execution plan: the graph that just ran
            // is the one the next graph imports its consumed buffers from.
            immutableTaskGraphList.forEach(itg -> itg.setLastExecutedTaskGraph(immutableTaskGraph));
        });
    }

    public void withWarmUpIterations(int iterations, ExecutorFrame executorFrame) {
        IntStream.range(0, iterations).forEach(iteration -> runForWarmUp(executorFrame));
    }
}
