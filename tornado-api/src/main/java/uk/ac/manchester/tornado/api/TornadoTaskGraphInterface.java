/*
 * Copyright (c) 2013-2023, APT Group, Department of Computer Science,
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

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.common.TaskPackage;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.ProfilerMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.profiler.ProfilerInterface;
import uk.ac.manchester.tornado.api.runtime.ExecutorFrame;
import uk.ac.manchester.tornado.api.runtime.TaskContextInterface;

public interface TornadoTaskGraphInterface extends ProfilerInterface {

    SchedulableTask getTask(String taskNameID);

    TornadoDevice getDevice();

    void setDevice(TornadoDevice device);

    void updatePersistedObjectState();

    void setDevice(String taskName, TornadoDevice device);

    TornadoDevice getDeviceForTask(String id);

    void addInner(SchedulableTask task);

    boolean isLastDeviceListEmpty();

    void scheduleInner();

    /**
     * Allocates this task-graph's buffers and uploads its inputs, without running any task.
     */
    void transferDataToDevice(ExecutorFrame executionPackage);

    /**
     * Uploads the current host contents of the given objects, without running anything.
     */
    void transferDataToDevice(ExecutorFrame executionPackage, Object... objects);

    void withBatch(String batchSize);

    void withCUDAGraph();

    /**
     * Sets the number of device-side kernel launches that may be pending at once (CUDA Dynamic
     * Parallelism). See {@code TornadoExecutionPlan.withCUDAPendingLaunchCount}.
     */
    void withCUDAPendingLaunchCount(int count);

    void withMemoryLimit(String memoryLimit);

    void withoutMemoryLimit();

    void apply(Consumer<SchedulableTask> consumer);

    void mapAllToInner(TornadoDevice device);

    void dumpTimes();

    void dumpProfiles();

    void dumpEvents();

    void clearProfiles();

    void waitOn();

    void transferToDevice(int mode, Object... objects);

    void transferToHost(int mode, Object... objects);

    void consumeFromDevice(String uniqueTaskGraphName, Object... objects);

    void consumeFromDevice(Object... objects);

    void consumeFromDevice(TornadoTaskGraphInterface producer, Object... objects);

    void consumeFromUnifiedMemory(Object... objects);

    void dump();

    void withPreCompilation(ExecutorFrame executionPackage);

    void freeDeviceMemory();

    /**
     * Resets what one execution plan holds on the device of this task-graph: its compiled kernels, events and
     * command queues.
     */
    default void resetDevice(long executionPlanId) {
        getDevice().clean(executionPlanId);
    }

    void syncRuntimeTransferToHost(Object... objects);

    void syncRuntimeTransferToHost(Object objects, long offset, long partialCopySize);

    String getId();

    TaskContextInterface meta();

    TornadoTaskGraphInterface execute(ExecutorFrame executionPackage);

    /**
     * Runs the task-graph like {@link #execute(ExecutorFrame)}, but may return while the device is
     * still running it; {@link #waitOn()} waits. An implementation that cannot defer the wait
     * waits with {@link #waitOn()} before returning.
     */
    default TornadoTaskGraphInterface executeDeferringWait(ExecutorFrame executionPackage) {
        TornadoTaskGraphInterface graph = execute(executionPackage);
        graph.waitOn();
        return graph;
    }

    void addTask(TaskPackage taskPackage);

    void addPrebuiltTask(TaskPackage taskPackage);

    void addLibraryTask(String id, LibraryTaskDescriptor libraryTaskDescriptor);

    String getTaskGraphName();

    void useDefaultThreadScheduler(boolean use);

    boolean isFinished();

    Set<Object> getArgumentsLookup();

    /**
     * Whether a task of this graph takes a device view. {@link #getArgumentsLookup()} cannot say: it
     * only holds objects declared for a transfer, and a view usually has none.
     */
    boolean hasDeviceViews();

    Collection<?> getOutputs();

    TornadoTaskGraphInterface createImmutableTaskGraph();

    void enableProfiler(ProfilerMode profilerMode);

    void disableProfiler();

    void withConcurrentDevices();

    void withoutConcurrentDevices();

    void withThreadInfo();

    void withoutThreadInfo();

    void withPrintKernel();

    void withoutPrintKernel();

    void withGridScheduler(GridScheduler gridScheduler);

    long getCurrentDeviceMemoryUsage();

    Map<String, List<Object>> getPersistedTaskToObjectsMap();

    void withCompilerFlags(TornadoVMBackendType backendType, String compilerFlags);

    /** Require the host's floating-point rounding for every task in this graph. */
    void withStrictFloatingPoint();

    /** Share TC kernels across array lengths for every task in this graph. */
    void withDynamicShapes();

    void mapOnDeviceMemoryRegion(Object destArray, Object srcArray, long offset, TornadoTaskGraphInterface taskGraphSrc);

    void updateObjectAccess();

    void setLastExecutedTaskGraph(TornadoTaskGraphInterface lastExecutedTaskGraph);

    /**
     * Registers the other task-graphs of the same execution plan, so that
     * {@code consumeFromDevice(producerName, ...)} can resolve its named producer directly instead of
     * relying on the producer being the previously executed graph.
     */
    void setPlanTaskGraphs(java.util.List<TornadoTaskGraphInterface> planTaskGraphs);

    boolean isGridRegistered();

    void withIntraPlanConcurrency();

    void withoutIntraPlanConcurrency();

    void withStagedTransfers();

    void withoutStagedTransfers();
}
