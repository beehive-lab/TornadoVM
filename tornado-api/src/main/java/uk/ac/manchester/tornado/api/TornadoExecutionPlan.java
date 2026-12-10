/*
 * Copyright (c) 2013-2024, APT Group, Department of Computer Science,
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
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.exceptions.TornadoDeviceViewNotSupported;
import uk.ac.manchester.tornado.api.enums.ProfilerMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.DeviceViewBinding;
import uk.ac.manchester.tornado.api.plan.types.OffConcurrentDevices;
import uk.ac.manchester.tornado.api.plan.types.OffMemoryLimit;
import uk.ac.manchester.tornado.api.plan.types.OffPlanResultsHistory;
import uk.ac.manchester.tornado.api.plan.types.OffPrintKernel;
import uk.ac.manchester.tornado.api.plan.types.OffProfiler;
import uk.ac.manchester.tornado.api.plan.types.OffThreadInfo;
import uk.ac.manchester.tornado.api.plan.types.WithAllGraphs;
import uk.ac.manchester.tornado.api.plan.types.WithBatch;
import uk.ac.manchester.tornado.api.plan.types.WithCUDAGraph;
import uk.ac.manchester.tornado.api.plan.types.WithCUDAPendingLaunchCount;
import uk.ac.manchester.tornado.api.plan.types.WithGraphCapture;
import uk.ac.manchester.tornado.api.plan.types.WithClearProfiles;
import uk.ac.manchester.tornado.api.plan.types.WithCompilerFlags;
import uk.ac.manchester.tornado.api.plan.types.WithStrictFloatingPoint;
import uk.ac.manchester.tornado.api.plan.types.WithConcurrentDevices;
import uk.ac.manchester.tornado.api.plan.types.WithDefaultScheduler;
import uk.ac.manchester.tornado.api.plan.types.WithDevice;
import uk.ac.manchester.tornado.api.plan.types.WithDynamicShapes;
import uk.ac.manchester.tornado.api.plan.types.WithFreeDeviceMemory;
import uk.ac.manchester.tornado.api.plan.types.WithGraph;
import uk.ac.manchester.tornado.api.plan.types.WithGridScheduler;
import uk.ac.manchester.tornado.api.plan.types.WithIntraPlanConcurrency;
import uk.ac.manchester.tornado.api.plan.types.WithStagedTransfers;
import uk.ac.manchester.tornado.api.plan.types.WithMemoryLimit;
import uk.ac.manchester.tornado.api.plan.types.WithPlanResultsHistory;
import uk.ac.manchester.tornado.api.plan.types.WithPreCompilation;
import uk.ac.manchester.tornado.api.plan.types.WithPrintKernel;
import uk.ac.manchester.tornado.api.plan.types.WithProfiler;
import uk.ac.manchester.tornado.api.plan.types.WithResetDevice;
import uk.ac.manchester.tornado.api.plan.types.WithThreadInfo;
import uk.ac.manchester.tornado.api.plan.types.WithWarmUpIterations;
import uk.ac.manchester.tornado.api.plan.types.WithWarmUpTime;
import uk.ac.manchester.tornado.api.runtime.ExecutorFrame;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;

/**
 * Class to create and optimize execution plans for running a set of
 * immutable tasks-graphs on modern hardware. An executor plan contains an
 * executor object, which in turn, contains a set of immutable task-graphs.
 * All actions applied to the execution plan affect to all the immutable
 * graphs associated with it.
 *
 * @since v0.15
 */
public sealed class TornadoExecutionPlan implements AutoCloseable permits ExecutionPlanType {

    private static final AtomicLong globalExecutionPlanCounter = new AtomicLong(0);

    /** The backends whose kernels are built by a compiler that takes flags. */
    private static final TornadoVMBackendType[] COMPILED_BACKENDS = { TornadoVMBackendType.OPENCL, TornadoVMBackendType.CUDA, TornadoVMBackendType.METAL, TornadoVMBackendType.HIP };

    /**
     * The TornadoVM executor is a list of chain of actions to be performed.
     * Each action can enable/disable runtime features, influence the compiler,
     * influence the code optimization, adapt runtime parameters, etc.
     */
    protected TornadoExecutor tornadoExecutor;

    protected ExecutorFrame executionFrame;

    /**
     * Reference to the Root of the List.
     */
    protected TornadoExecutionPlan rootNode;

    /**
     * Reference to the next node in the list.
     */
    protected TornadoExecutionPlan childLink;

    /**
     * Reference to the previous node in the list.
     */
    protected TornadoExecutionPlan parentLink;

    /**
     * Result of the most recent {@link #execute()} of this plan. Like the fields below, it is
     * only used on the root node, so that every node of the plan chain shares it.
     */
    protected TornadoExecutionResult lastPlanResult;

    /**
     * Number of times {@link #execute()} has been called on this plan.
     */
    protected long numPlanResults;

    /**
     * Every result since {@link #withPlanResultsHistory()} was enabled, or {@code null} when only
     * the latest result is kept (the default). Keeping every result grows the heap by one entry
     * per execution for as long as the history is enabled.
     */
    protected List<TornadoExecutionResult> planResultsHistory;

    /**
     * Index of the execution stored at position 0 of {@link #planResultsHistory}.
     */
    protected long planResultsHistoryStart;

    /**
     * Create an Execution Plan: Object to create and optimize an execution plan for
     * running a set of immutable tasks-graphs. An executor plan contains an
     * executor object, which in turn, contains a set of immutable task-graphs. All
     * actions applied to the execution plan affect to all the immutable graphs
     * associated with it.
     *
     * @param immutableTaskGraphs
     *     {@link ImmutableTaskGraph}
     */
    public TornadoExecutionPlan(ImmutableTaskGraph... immutableTaskGraphs) {
        tornadoExecutor = new TornadoExecutor(immutableTaskGraphs);
        final long id = globalExecutionPlanCounter.incrementAndGet();
        executionFrame = new ExecutorFrame(id);
        updateAccess(immutableTaskGraphs);
        rootNode = this;
    }

    /**
     * If the {@code TornadoExecutionPlan} consists of multiple task-graphs, this function
     * updates the access type of the input and output data of each task-graph, as necessary.
     *
     * @param immutableTaskGraphs
     *     The list of the immutable task-graphs in the {@code TornadoExecutionPlan}
     */
    private void updateAccess(ImmutableTaskGraph... immutableTaskGraphs) {
        if (immutableTaskGraphs.length > 1) {
            for (ImmutableTaskGraph immutableTaskGraph : immutableTaskGraphs) {
                TaskGraph taskGraph = immutableTaskGraph.getTaskGraph();
                TornadoTaskGraphInterface taskGraphImpl = taskGraph.getTaskGraphImpl();
                taskGraphImpl.updateObjectAccess();
            }
        }
    }

    /**
     * The default device of TornadoVM: device 0 of backend 0. A method, not a field, so that a program
     * that runs on another backend never creates backend 0 (on a machine with OpenCL and CUDA, a CUDA
     * program does not pay for OpenCL's platforms and contexts).
     *
     * @return the default {@link TornadoDevice}
     */
    public static TornadoDevice getDefaultDevice() {
        return TornadoRuntimeProvider.getTornadoRuntime().getDefaultDevice();
    }

    /**
     * Starts creating backend {@code backendIndex} and initialising its device {@code deviceIndex}
     * (context, queues and device memory) on a background thread, and returns at once. The work then
     * overlaps the program's own set-up, such as preparing its data, instead of delaying its first
     * execution. An execution that reaches the device first waits for it to be ready. (Unlike
     * {@link #withWarmUpIterations(int)}, it runs nothing: it only prepares the device.)
     *
     * @param backendIndex
     *     the backend, as in {@link #getDevice(int, int)}
     * @param deviceIndex
     *     the device within the backend
     * @return a future that completes with the device once it is ready, or exceptionally with the
     *     reason it could not be initialised (which its first execution reports too)
     */
    public static CompletableFuture<TornadoDevice> initializeDeviceAsync(int backendIndex, int deviceIndex) {
        return CompletableFuture.supplyAsync(() -> {
            TornadoDevice device = getDevice(backendIndex, deviceIndex);
            device.ensureLoaded(0); // a device is initialised once for all plans: no backend uses the plan id here
            return device;
        }, task -> Thread.ofPlatform().daemon().name("tornado-device-init").start(task));
    }

    /**
     * {@link #initializeDeviceAsync(int, int)} for the default device ({@link #getDefaultDevice()}).
     *
     * @return a future that completes with the default device once it is ready
     */
    public static CompletableFuture<TornadoDevice> initializeDeviceAsync() {
        return initializeDeviceAsync(0, 0);
    }

    /**
     * Method to obtain a specific device using the driver index (backend index) and
     * device index.
     *
     * @param driverIndex
     *     Integer value that identifies the backend to be used.
     * @param deviceIndex
     *     Integer value that identifies the device within the backend to be
     *     used.
     * @return {@link TornadoDevice}
     *
     */
    public static TornadoDevice getDevice(int driverIndex, int deviceIndex) {
        return TornadoRuntimeProvider.getTornadoRuntime().getBackend(driverIndex).getDevice(deviceIndex);
    }

    /**
     * Method to return the total number of execution plans instantiated in a single JVM instance.
     *
     * @since 1.0.2
     * 
     * @return int
     */
    public static int getTotalPlans() {
        return globalExecutionPlanCounter.intValue();
    }

    /**
     * Return a data structure that contains all drivers and devices that the TornadoVM Runtime can access.
     * 
     * @return {@link TornadoDeviceMap}
     */
    public static TornadoDeviceMap getTornadoDeviceMap() {
        return new TornadoDeviceMap();
    }

    /**
     * Execute an execution plan. It returns a {@link TornadoExecutionPlan} for
     * further build different optimization after the execution as well as obtain
     * the profiler results.
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionResult execute() {
        tornadoExecutor.execute(executionFrame);
        TornadoProfilerResult profilerResult = new TornadoProfilerResult(tornadoExecutor, this::getTraceExecutionPlan);
        TornadoExecutionResult executionResult = new TornadoExecutionResult(profilerResult);
        TornadoExecutionPlan root = rootNode;
        root.lastPlanResult = executionResult;
        if (root.planResultsHistory != null) {
            root.planResultsHistory.add(executionResult);
        }
        root.numPlanResults++;
        tornadoExecutor.updateLastExecutedTaskGraph();
        return executionResult;
    }

    /**
     * Binds an existing device allocation to a {@code deviceView} argument of this plan, for the
     * executions that follow.
     *
     * <p>
     * Use this method for device buffers owned by another library, including shared Metal buffers
     * that the CPU can access. Eligible host-backed TornadoVM arrays instead use
     * {@link TaskGraph#consumeFromUnifiedMemory(Object...)}. These are separate API contracts;
     * shared physical memory does not make a device view eligible for consumption.
     * </p>
     *
     * <p>
     * The buffer is <b>borrowed</b>: TornadoVM reads and (for a read-write view) writes through it
     * and does nothing else to it -- no allocation, no implicit transfer in either direction, no
     * header written into it, no free. Keeping it alive while the plan may run, freeing it after,
     * and making another stream's data visible to this one are the caller's. Rebinding between
     * batches is the expected use; one view belongs to one plan at a time.
     * </p>
     *
     * <p>
     * CUDA, HIP and Metal backends. A plan that runs on any other backend refuses the binding with
     * {@link TornadoDeviceViewNotSupported} here, rather than at execution. On CUDA and HIP,
     * {@code deviceBuffer} is a device address. On Metal, it is an {@code id<MTLBuffer>} of the
     * plan's device, and {@link #execute()} returns once the task graph's work has finished, because
     * a plan gives the caller nothing to wait on for the command queue it uses. Work that produces the
     * buffer's contents must finish before {@link #execute()} on both.
     * </p>
     *
     * <p>
     * The binding is checked again before every execution. {@link DeviceViewBinding} states the
     * contract and the execution modes a view does not support.
     * </p>
     *
     * @param view
     *     An array created by a {@code deviceView} factory, e.g. {@code FloatArray.deviceView(n)}.
     * @param deviceBuffer
     *     The device allocation: a CUDA or HIP device address, or a Metal {@code id<MTLBuffer>}.
     * @param byteLength
     *     How many bytes are valid from the start of the allocation; must be a whole number of
     *     elements and must fit in the view's capacity.
     * @return {@link TornadoExecutionPlan}
     * @throws TornadoDeviceViewNotSupported
     *     if this plan does not run on the CUDA, HIP or Metal backend.
     * @since 8.1.1
     */
    public TornadoExecutionPlan bindDeviceBuffer(TornadoNativeArray view, long deviceBuffer, long byteLength) {
        return bindDeviceBuffer(view, deviceBuffer, byteLength, -1, -1, false);
    }

    /**
     * Binds an existing device allocation to a {@code deviceView} argument of this plan, stating the
     * device it belongs to, how many of its elements hold data, and whether the kernel may write
     * through it. See {@link #bindDeviceBuffer(TornadoNativeArray, long, long)}.
     *
     * @param view
     *     An array created by a {@code deviceView} factory.
     * @param deviceBuffer
     *     The device allocation: a CUDA or HIP device address, or a Metal {@code id<MTLBuffer>}.
     * @param byteLength
     *     How many bytes are valid from the start of the allocation.
     * @param logicalLength
     *     How many elements of that span hold data, or -1 to derive it from {@code byteLength}. This
     *     is what {@code getSize()} reports; it is not necessarily a row count (a {@code LIST}
     *     offsets array holds one more element than there are rows).
     * @param deviceIndex
     *     Index of the device the allocation belongs to, or -1 when the caller does not state it.
     *     When given, it is checked against the device this plan runs on.
     * @param readOnly
     *     Whether the kernel may only read through this view.
     * @return {@link TornadoExecutionPlan}
     * @since 8.1.1
     */
    public TornadoExecutionPlan bindDeviceBuffer(TornadoNativeArray view, long deviceBuffer, long byteLength, long logicalLength, int deviceIndex, boolean readOnly) {
        return bindDeviceBuffer(view, deviceBuffer, 0, byteLength, logicalLength, deviceIndex, readOnly);
    }

    /**
     * Binds part of an existing device allocation to a {@code deviceView} argument of this plan, so
     * that views can share one allocation. See
     * {@link #bindDeviceBuffer(TornadoNativeArray, long, long, long, int, boolean)}.
     *
     * @param view
     *     An array created by a {@code deviceView} factory.
     * @param deviceBuffer
     *     The device allocation: a CUDA or HIP device address, or a Metal {@code id<MTLBuffer>}.
     * @param byteOffset
     *     Where element 0 of the view starts in the allocation; must align to the element size.
     * @param byteLength
     *     How many bytes are valid from {@code byteOffset}.
     * @param logicalLength
     *     How many elements of that span hold data, or -1 to derive it from {@code byteLength}.
     * @param deviceIndex
     *     Index of the device the allocation belongs to, or -1 when the caller does not state it.
     * @param readOnly
     *     Whether the kernel may only read through this view.
     * @return {@link TornadoExecutionPlan}
     * @since 8.1.1
     */
    public TornadoExecutionPlan bindDeviceBuffer(TornadoNativeArray view, long deviceBuffer, long byteOffset, long byteLength, long logicalLength, int deviceIndex, boolean readOnly) {
        Objects.requireNonNull(view, "view");
        if (!view.isDeviceView()) {
            throw new IllegalArgumentException("Only an array created by a deviceView factory can be bound to an external device buffer. "
                    + "A normal array owns a TornadoVM buffer with a header, and overwriting that with a foreign buffer would corrupt both.");
        }
        TornadoDevice planDevice = tornadoExecutor.getDevice(0);
        if (planDevice == null) {
            // What the handle means depends on the backend, and it must not be guessed.
            throw new TornadoDeviceViewNotSupported("This plan has no device yet, so nothing says which backend the device buffer belongs to");
        }
        // Per device, not per build: a single installation may be built with several backends
        // (make BACKEND=opencl,cuda), so what matters is the backend this plan runs on.
        TornadoVMBackendType backend = planDevice.getTornadoVMBackend();
        if (backend != TornadoVMBackendType.CUDA && backend != TornadoVMBackendType.HIP && backend != TornadoVMBackendType.METAL) {
            throw new TornadoDeviceViewNotSupported("Device views are implemented for the CUDA, HIP and Metal backends, and this plan runs on " + backend + ". Use an ordinary array instead.");
        }
        checkBoundDevice(planDevice, deviceIndex);
        view.deviceViewBinding().bind(backend, deviceBuffer, byteOffset, byteLength, logicalLength, deviceIndex, readOnly, rootNode.executionFrame);
        return this;
    }

    private static void checkBoundDevice(TornadoDevice planDevice, int deviceIndex) {
        if (deviceIndex >= 0) {
            TornadoDeviceContext planContext = planDevice == null ? null : planDevice.getDeviceContext();
            if (planContext != null && planContext.getDeviceIndex() != deviceIndex) {
                throw new IllegalArgumentException("The buffer belongs to device " + deviceIndex + " but this plan runs on device " + planContext.getDeviceIndex()
                        + "; a device buffer is only valid on its own device.");
            }
        }
    }

    /**
     * Releases the binding of a {@code deviceView} argument made with
     * {@link #bindDeviceBuffer(TornadoNativeArray, long, long)}. The device memory is the caller's
     * and is not freed. A view must be unbound before another plan may bind it.
     *
     * @param view
     *     The device view to unbind.
     * @return {@link TornadoExecutionPlan}
     * @since 8.1.1
     */
    public TornadoExecutionPlan unbindDeviceBuffer(TornadoNativeArray view) {
        Objects.requireNonNull(view, "view");
        if (!view.isDeviceView()) {
            throw new IllegalArgumentException("This array is not a device view, so it has no external binding to release");
        }
        view.deviceViewBinding().unbind(rootNode.executionFrame);
        return this;
    }

    /**
     * Binds a CUDA device address to a device view of this plan: the CUDA-only compatibility form of
     * {@link #bindDeviceBuffer(TornadoNativeArray, long, long)}, whose address is never taken for
     * another backend's handle.
     *
     * @param view
     *     An array created by a {@code deviceView} or {@code cudaDeviceView} factory.
     * @param devicePointer
     *     Device address of the first element.
     * @param byteLength
     *     How many bytes are valid at that address; must be a whole number of elements and must fit
     *     in the view's capacity.
     * @return {@link TornadoExecutionPlan}
     * @throws TornadoDeviceViewNotSupported
     *     if this plan does not run on the CUDA backend.
     * @since 8.0.1
     * @deprecated since 8.3.0, use {@link #bindDeviceBuffer(TornadoNativeArray, long, long)}; the vendor-neutral form also binds HIP and Metal handles. To be removed in 9.0.
     */
    @Deprecated(since = "8.3.0")
    public TornadoExecutionPlan bindCUDADeviceBuffer(TornadoNativeArray view, long devicePointer, long byteLength) {
        return bindCUDADeviceBuffer(view, devicePointer, byteLength, -1, -1, false);
    }

    /**
     * Binds a CUDA device address to a device view of this plan: the CUDA-only compatibility form of
     * {@link #bindDeviceBuffer(TornadoNativeArray, long, long, long, int, boolean)}.
     *
     * @param view
     *     An array created by a {@code deviceView} or {@code cudaDeviceView} factory.
     * @param devicePointer
     *     Device address of the first element.
     * @param byteLength
     *     How many bytes are valid at that address.
     * @param logicalLength
     *     How many elements of that span hold data, or -1 to derive it from {@code byteLength}.
     * @param deviceIndex
     *     Index of the device the address belongs to, or -1 when the caller does not state it.
     * @param readOnly
     *     Whether the kernel may only read through this view.
     * @return {@link TornadoExecutionPlan}
     * @throws TornadoDeviceViewNotSupported
     *     if this plan does not run on the CUDA backend.
     * @since 8.0.1
     * @deprecated since 8.3.0, use {@link #bindDeviceBuffer(TornadoNativeArray, long, long, long, int, boolean)}; the vendor-neutral form also binds HIP and Metal handles. To be removed in 9.0.
     */
    @Deprecated(since = "8.3.0")
    public TornadoExecutionPlan bindCUDADeviceBuffer(TornadoNativeArray view, long devicePointer, long byteLength, long logicalLength, int deviceIndex, boolean readOnly) {
        Objects.requireNonNull(view, "view");
        if (!view.isDeviceView()) {
            throw new IllegalArgumentException("Only an array created by a deviceView factory can be bound to an external device address. "
                    + "A normal array owns a TornadoVM buffer with a header, and overwriting that with a foreign pointer would corrupt both.");
        }
        TornadoDevice planDevice = tornadoExecutor.getDevice(0);
        if (planDevice != null && planDevice.getTornadoVMBackend() != TornadoVMBackendType.CUDA) {
            throw new TornadoDeviceViewNotSupported("bindCUDADeviceBuffer binds a CUDA device address, and this plan runs on " + planDevice.getTornadoVMBackend()
                    + ". Use bindDeviceBuffer for a handle of that backend, or an ordinary array.");
        }
        checkBoundDevice(planDevice, deviceIndex);
        DeviceViewBinding binding = view.deviceViewBinding();
        if (devicePointer % binding.elementSize() != 0) {
            throw new IllegalArgumentException("The device address 0x" + Long.toHexString(devicePointer) + " is not aligned to the " + binding.elementSize() + "-byte element size");
        }
        binding.bind(TornadoVMBackendType.CUDA, devicePointer, 0, byteLength, logicalLength, deviceIndex, readOnly, rootNode.executionFrame);
        return this;
    }

    /**
     * Releases a binding made with {@link #bindCUDADeviceBuffer(TornadoNativeArray, long, long)}: the
     * compatibility form of {@link #unbindDeviceBuffer(TornadoNativeArray)}.
     *
     * @param view
     *     The device view to unbind.
     * @return {@link TornadoExecutionPlan}
     * @since 8.0.1
     * @deprecated since 8.3.0, use {@link #unbindDeviceBuffer(TornadoNativeArray)}, which releases a binding of any backend. To be removed in 9.0.
     */
    @Deprecated(since = "8.3.0")
    public TornadoExecutionPlan unbindCUDADeviceBuffer(TornadoNativeArray view) {
        return unbindDeviceBuffer(view);
    }

    /**
     * Select a graph from the {@link TornadoExecutionPlan} to execute.
     * This method allows developers to select a specific graph from the
     * execution plan to launch. Developers can choose which graph from
     * the input list to use (passed in the constructor).
     *
     * 
     * @since 1.0.9
     * @param graphIndex
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withGraph(int graphIndex) {
        tornadoExecutor.selectGraph(graphIndex);
        if (executionFrame.getGridScheduler() != null) {
            // withGridScheduler() validated the task names when the plan registered the scheduler:
            // only attach it to the selected graph, without checking the names again.
            tornadoExecutor.attachGridScheduler(executionFrame.getGridScheduler());
        }
        return new WithGraph(this, graphIndex);
    }

    /**
     * Select all graphs from the {@link TornadoExecutionPlan}. This method
     * has an effect if the {@link #withGraph(int)} method was invoked.
     *
     * @since 1.0.9
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withAllGraphs() {
        tornadoExecutor.selectAll();
        return new WithAllGraphs(this);
    }

    /**
     * It invokes the JIT compiler for all immutable tasks-graphs associated to an
     * executor.
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withPreCompilation() {
        tornadoExecutor.withPreCompilation(executionFrame);
        return new WithPreCompilation(this);
    }

    /**
     * It selects a specific device for all immutable tasks graphs associated to an
     * executor.
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withDevice(TornadoDevice device) {
        tornadoExecutor.setDevice(device);
        return new WithDevice(this, device);
    }

    /**
     * Print all operations enabled/disabled from the Execution Plan.
     * 
     * @since 1.0.8
     */
    public void printTraceExecutionPlan() {
        System.out.println(Objects.requireNonNullElse(childLink, this));
    }

    /**
     * Returns a string with all the operations enabled/disabled from the
     * Execution Plan.
     *
     * @since 1.0.8
     */
    public String getTraceExecutionPlan() {
        if (childLink != null) {
            return childLink.toString();
        }
        return toString();
    }

    @Override
    public String toString() {
        return "Root";
    }

    /**
     * It selects a specific device for one particular task of the task-graph.
     *
     * @param taskName
     *     The task-name is identified by the task-graph name followed by a dot (".") and
     *     the task name. For example: "graph.task1".
     * @param device
     *     The device is an instance of a {@link TornadoDevice}
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withDevice(String taskName, TornadoDevice device) {
        tornadoExecutor.setDevice(taskName, device);
        return new WithDevice(this, device);
    }

    /**
     * It enables multiple tasks in a task graph to run concurrently on the same
     * or different devices. Note that the TornadoVM runtime does not check for
     * data dependencies across tasks when using this API call. Thus, it is
     * the responsibility of the programmer to provide tasks with no data dependencies
     * when invoking the method {@link TornadoExecutionPlan#withConcurrentDevices}.
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withConcurrentDevices() {
        tornadoExecutor.withConcurrentDevices();
        return new WithConcurrentDevices(this);
    }

    /**
     * It disables multiple tasks in a task graph to run concurrently on the same
     * or different devices.
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withoutConcurrentDevices() {
        tornadoExecutor.withoutConcurrentDevices();
        return new OffConcurrentDevices(this);
    }

    /**
     * It obtains the device for a specific immutable task-graph. Note that,
     * ideally, different task immutable task-graph could be executed on different
     * devices.
     *
     * @param immutableTaskGraphIndex
     *     Index of a specific immutable task-graph
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoDevice getDevice(int immutableTaskGraphIndex) {
        return tornadoExecutor.getDevice(immutableTaskGraphIndex);
    }

    /**
     * Mark all device buffers that correspond to the current execution plan as free
     * in order for the TornadoVM runtime system to reuse those buffers and avoid
     * continuous device memory deallocation and allocation.
     *
     * <p>
     * Note that, in this context, "free device memory" means the TornadoVM runtime
     * system marks device buffers to be reusable, thus, for the runtime system,
     * device buffers are no longer linked to the current execution plan.
     * </p>
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan freeDeviceMemory() {
        tornadoExecutor.freeDeviceMemory();
        return new WithFreeDeviceMemory(this);
    }

    /**
     * Use a {@link GridScheduler} for thread dispatch. The same GridScheduler will
     * be applied to all tasks within the executor. Note that the grid-scheduler API
     * can specify all workers for each task-graph.
     *
     * @param gridScheduler
     *     {@link GridScheduler}
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withGridScheduler(GridScheduler gridScheduler) {
        boolean isGridRegistered = tornadoExecutor.withGridScheduler(gridScheduler);
        if (!isGridRegistered) {
            // check for the whole set of task-graphs
            isGridRegistered = tornadoExecutor.checkAllTaskGraphsForGridScheduler();
            if (!isGridRegistered) {
                throw new TornadoRuntimeException("[ERROR] GridScheduler Name not registered in any task-graph");
            }
        }
        executionFrame.setGridScheduler(gridScheduler);
        return new WithGridScheduler(this, gridScheduler);
    }

    /**
     * Notify the TornadoVM runtime system to utilize the default thread scheduler.
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withDefaultScheduler() {
        tornadoExecutor.withDefaultScheduler();
        return new WithDefaultScheduler(this);
    }


    /**
     * Enable batch processing. TornadoVM will split the iteration space in smaller
     * batches (with batch size specified by the user). This is used mainly when
     * users want to execute big data applications that do not fit on the device's
     * global memory.
     *
     * @param batchSize
     *     String in the format a number + "MB" Example "512MB".
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withBatch(String batchSize) {
        tornadoExecutor.withBatch(batchSize);
        return new WithBatch(this, batchSize);
    }

    /**
     * Enables the profiler. The profiler includes options to query device kernel
     * time, data transfers and compilation at different stages (JIT, driver
     * compilation, Graal, etc.).
     *
     * @param profilerMode
     *     {@link ProfilerMode}
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withProfiler(ProfilerMode profilerMode) {
        executionFrame.setProfilerMode(profilerMode);
        return new WithProfiler(this, profilerMode);
    }

    /**
     * Disables the profiler if previous execution plan had the profiler enabled.
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withoutProfiler() {
        executionFrame.setProfilerOff();
        return new OffProfiler(this);
    }

    /**
     * This method sets a limit to the amount of memory used on the target
     * hardware accelerator. The TornadoVM runtime will check that the
     * current instance of the {@link TornadoExecutionPlan} does not exceed
     * the limit that was specified.
     *
     * @param memoryLimit
     *     Specify the limit in a string format. E.g., "1GB", "512MB".
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withMemoryLimit(String memoryLimit) {
        tornadoExecutor.withMemoryLimit(memoryLimit);
        return new WithMemoryLimit(this, memoryLimit);
    }

    /**
     * It disables the memory limit for the current instance of an
     * {@link TornadoExecutionPlan}. This is the default action.
     * If the memory limit is not set, then the maximum memory to use
     * is set to the maximum buffer allocation (e.g., 1/4 of the total
     * capacity using the OpenCL backend), or the maximum memory available
     * on the target device.
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withoutMemoryLimit() {
        tornadoExecutor.withoutMemoryLimit();
        return new OffMemoryLimit(this);
    }

    /**
     * Reset the execution context for the current execution plan. The TornadoVM
     * runtime system will clean the code cache and all events associated with the
     * current execution. It resets the internal GPU/CPU execution context to
     * its default values.
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan resetDevice() {
        tornadoExecutor.resetDevice();
        return new WithResetDevice(this);
    }

    /**
     * Obtains the ID that was assigned to the execution plan.
     */
    public long getId() {
        return executionFrame.getExecutionPlanId();
    }

    /**
     * Obtains the total number of execution plans instantiated in a TornadoVM application.
     */
    public long getGlobalExecutionPlansCounter() {
        return globalExecutionPlanCounter.get();
    }

    /**
     * Clean all events associated with previous executions.
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan clearProfiles() {
        tornadoExecutor.clearProfiles();
        return new WithClearProfiles(this);
    }

    /**
     * Enable printing of the Thread-Block Deployment for the generated kernels.
     *
     * @since 1.0.2
     * 
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withThreadInfo() {
        tornadoExecutor.withThreadInfo();
        return new WithThreadInfo(this);
    }

    /**
     * Disable printing of the Thread-Block Deployment for the generated kernels.
     *
     * @since 1.0.2
     * 
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withoutThreadInfo() {
        tornadoExecutor.withoutThreadInfo();
        return new OffThreadInfo(this);
    }

    /**
     * Keep the result of every execution from now on, so that {@link #getPlanResult(int)} returns
     * the object that each {@link #execute()} call returned. By default, only the latest result is
     * kept.
     *
     * <p>
     * The history grows by one entry per execution until it is disabled with
     * {@link #withoutPlanResultsHistory()} or the plan is released, so avoid it on plans that
     * execute many times.
     * </p>
     *
     * @since 7.0.2
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withPlanResultsHistory() {
        TornadoExecutionPlan root = rootNode;
        if (root.planResultsHistory == null) {
            root.planResultsHistory = new ArrayList<>();
            root.planResultsHistoryStart = root.numPlanResults;
        }
        return new WithPlanResultsHistory(this);
    }

    /**
     * Keep only the latest execution result (the default), and release the history recorded by
     * {@link #withPlanResultsHistory()}.
     *
     * @since 7.0.2
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withoutPlanResultsHistory() {
        rootNode.planResultsHistory = null;
        return new OffPlanResultsHistory(this);
    }

    /**
     * Enable printing of the generated kernels for each task in a task-graph.
     *
     * @since 1.0.2
     * 
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withPrintKernel() {
        tornadoExecutor.withPrintKernel();
        return new WithPrintKernel(this);
    }

    /**
     * Disable printing of the generated kernels for each task in a task-graph.
     * 
     * @since 1.0.2
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withoutPrintKernel() {
        tornadoExecutor.withoutPrintKernel();
        return new OffPrintKernel(this);
    }

    /**
     * Add compiler flags for one backend to the flags this plan's kernels are built with.
     *
     * <p>
     * The flags are merged into the backend's defaults rather than replacing them: an option given
     * here replaces a default option of the same name ({@code --fmad=true} replaces
     * {@code --fmad=false}, {@code -cl-std=CL3.0} replaces {@code -cl-std=CL2.0}), and every other
     * default is kept. The defaults are, for {@link TornadoVMBackendType#CUDA}, the
     * {@code -Dtornado.cuda.compile.profile} options, {@code -Dtornado.cuda.compiler.flags}, and
     * the {@code --fmad=false} implied by {@code -Dtornado.enable.fma=false} or
     * {@link #withStrictFloatingPoint()}; for {@link TornadoVMBackendType#OPENCL},
     * {@code -Dtornado.opencl.compiler.flags} ({@code -cl-mad-enable -cl-fast-relaxed-math -w}
     * unless set); for {@link TornadoVMBackendType#HIP}, the {@code -Dtornado.hip.compile.profile}
     * options, {@code -Dtornado.hip.compiler.flags}, and the {@code -ffp-contract=off} implied by
     * {@code -Dtornado.enable.fma=false} or {@link #withStrictFloatingPoint()}. To build OpenCL kernels without one of those defaults, change
     * {@code -Dtornado.opencl.compiler.flags}. {@link TornadoVMBackendType#METAL} compiles through
     * {@code MTLCompileOptions}, which takes no option string, so its flags are kept but not used.
     * </p>
     *
     * <p>
     * A later call for the same backend replaces an earlier one.
     * </p>
     *
     * @param backend
     *     {@link TornadoVMBackendType}
     * @param compilerFlags
     *     {@link String}
     * @since 1.0.7
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withCompilerFlags(TornadoVMBackendType backend, String compilerFlags) {
        tornadoExecutor.withCompilerFlags(backend, compilerFlags);
        return new WithCompilerFlags(this, compilerFlags);
    }

    /**
     * Add compiler flags for whichever backend this plan's kernels are compiled by, merged into that
     * backend's defaults as {@link #withCompilerFlags(TornadoVMBackendType, String)} does.
     *
     * <p>
     * The flags are passed as they are to the backend's compiler, so they must be ones it accepts:
     * NVRTC options for a plan on a CUDA device, OpenCL build options for an OpenCL device. A plan
     * whose task-graphs run on devices of different backends should name the backend instead.
     * </p>
     *
     * @param compilerFlags
     *     {@link String}
     * @since 7.3.2
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withCompilerFlags(String compilerFlags) {
        for (TornadoVMBackendType backend : COMPILED_BACKENDS) {
            tornadoExecutor.withCompilerFlags(backend, compilerFlags);
        }
        return new WithCompilerFlags(this, compilerFlags);
    }

    /**
     * Requires this plan's kernels to round floating-point arithmetic the way the host does.
     *
     * <p>
     * A device fuses {@code a * b + c} into one operation with a single rounding, which is more
     * accurate than the host's two roundings and therefore a different answer. Use this when device
     * and host results must agree. It disables both places the CUDA backend fuses -- the compiler
     * phase and NVRTC's contraction -- since turning off either alone leaves the other.
     *
     * <p>
     * Scoped to this plan, and can only make a task stricter, so it composes with
     * {@code -Dtornado.enable.fma=false}.
     *
     * <p>
     * Implemented for the CUDA backend. Elsewhere the call is accepted and has no effect, so check
     * the backend before relying on it as a correctness guarantee.
     *
     * @since 7.0.2
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withStrictFloatingPoint() {
        tornadoExecutor.withStrictFloatingPoint();
        return new WithStrictFloatingPoint(this);
    }

    /**
     * Lets the plan run with array sizes that change between executions without compiling every
     * kernel again for each new size. A kernel that never reads the length of an array argument
     * (sizes passed as scalars) is compiled once and shared by all tasks over arrays of other
     * lengths; scalar arguments that keep changing become runtime values.
     *
     * <p>
     * Shared code is less specialised: it can need more registers and run slower than code
     * compiled for one size, so use it only for workloads whose shapes change, such as model
     * serving with changing batch or sequence sizes. {@code -Dtornado.tc.dynamicShapes=true}
     * turns it on for every plan.
     *
     * <p>
     * Applies to kernels compiled by TC; elsewhere the call is accepted and has no effect.
     *
     * @since 8.0.1
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withDynamicShapes() {
        tornadoExecutor.withDynamicShapes();
        return new WithDynamicShapes(this);
    }

    /**
     * @since 1.0.4
     * 
     * @throws {@link
     *     TornadoExecutionPlanException}
     */
    @Override
    public void close() throws TornadoExecutionPlanException {
        tornadoExecutor.freeDeviceMemory();
    }

    /**
     * Returns the bytes of runtime-owned device buffers in the current execution. Storage consumed
     * from unified memory belongs to the caller and is not counted.
     * 
     * @return long
     *     Number of bytes used.
     */
    public long getCurrentDeviceMemoryUsage() {
        return tornadoExecutor.getCurrentDeviceMemoryUsage();
    }

    /**
     * Returns the result of an execution of this plan.
     *
     * <p>
     * By default the plan keeps only the latest result, and any index of an execution that has
     * taken place returns it. With {@link #withPlanResultsHistory()} enabled, the plan keeps every
     * result from that point on, and an index recorded in the history returns the result of that
     * execution.
     * </p>
     *
     * <p>
     * Every {@link TornadoExecutionResult} is a live view of the plan's executor: its profiler
     * reads the executor's current timers, not a snapshot taken at that execution. A result kept
     * in the history is therefore the object returned by that {@code execute()} call, but its
     * timers report the latest execution.
     * </p>
     *
     * @param index
     *     Index of the execution, starting at 0.
     * @return {@link TornadoExecutionResult}
     * @throws TornadoRuntimeException
     *     if no execution with that index has taken place.
     */
    public TornadoExecutionResult getPlanResult(int index) {
        TornadoExecutionPlan root = rootNode;
        if (index < 0 || index >= root.numPlanResults) {
            throw new TornadoRuntimeException("[ERROR] Execution result not found");
        }
        if (root.planResultsHistory != null && index >= root.planResultsHistoryStart) {
            return root.planResultsHistory.get((int) (index - root.planResultsHistoryStart));
        }
        return root.lastPlanResult;
    }

    /**
     * This function maps the device memory region that corresponds to a TornadoVM object to another on-device memory region.
     * This call instructs the TornadoVM runtime to avoid transferring data between `device` -> `host` -> `device`. Instead,
     * it can update the corresponding device pointers.
     *
     * <p>
     * The semantics are as follows: there is the source object, and the destination object. This call maps the dest object
     * to the source object from a given offset. The source object is passed from the task-graph `fromGraphIndex`, and
     * the destination object is taken from the `toGraphIndex`. This method can be invoked in a multi-task-graph execution
     * plan. It will not work if there is only one task-graph in the execution plan.
     * </p>
     * 
     * @param destTornadoArray
     * @param srcTornadoArray
     * @param offset
     * @param fromGraphIndex
     * @param toGraphIndex
     *
     * @since v1.1.0
     */
    public void mapOnDeviceMemoryRegion(Object destTornadoArray, Object srcTornadoArray, long offset, int fromGraphIndex, int toGraphIndex) {
        tornadoExecutor.mapOnDeviceMemoryRegion(destTornadoArray, srcTornadoArray, offset, fromGraphIndex, toGraphIndex);
    }

    /**
     * This function allows developers to warm up the whole execution plan before running it. This covers
     * copy in and out data, compiling all tasks and executing all tasks once for the specified amount
     * of time.
     * 
     * @param milliseconds
     *     Amount of time to warm up the execution plan. This amount means that the execution plan will run,
     *     at least for the specified amount of time. if the tasks within the task-graphs
     *     takes longer to execute, in a second run, the code will not be dispatched.
     * @return {@link TornadoExecutionPlan}
     * 
     * @throws {@link
     *     InterruptedException}
     */
    public TornadoExecutionPlan withWarmUpTime(long milliseconds) throws InterruptedException {
        if (milliseconds < 0) {
            throw new TornadoRuntimeException("[ERROR] Warm-up time cannot be negative");
        }
        tornadoExecutor.withWarmUpTime(milliseconds, executionFrame);
        return new WithWarmUpTime(this, milliseconds);
    }

    /**
     * This function allows developers to warm up the whole execution plan before running it. This covers
     * copy in and out data, compiling all tasks and executing all tasks once for the specified amount
     * of time.
     *
     * @param iterations
     *     Number of iterations to run the whole execution plan as warm-up.
     * @return {@link TornadoExecutionPlan}
     *
     */
    public TornadoExecutionPlan withWarmUpIterations(int iterations) {
        if (iterations < 0) {
            throw new TornadoRuntimeException("[ERROR] Warm-up time cannot be negative");
        }
        tornadoExecutor.withWarmUpIterations(iterations, executionFrame);
        return new WithWarmUpIterations(this, iterations);
    }

    /**
     * Uploads this plan's inputs to the device without running it: buffers are allocated and every
     * declared copy-in is performed, while the tasks themselves are skipped. The data is on the
     * device when the call returns.
     *
     * <p>This is the copy-in counterpart of
     * {@link TornadoExecutionResult#transferToHost(Object...)}. It exists for plans whose inputs
     * are large and stable - model weights, lookup tables, a mesh - where the first execution
     * would otherwise pay the whole upload, and where the alternative today is to run the plan once
     * on dummy data purely to make the transfer happen.
     *
     * <p>Applies to every task-graph of the plan. Objects declared
     * {@link uk.ac.manchester.tornado.api.enums.DataTransferMode#FIRST_EXECUTION} are uploaded once
     * and will not be re-uploaded by the first real execution; objects declared
     * {@code EVERY_EXECUTION} are uploaded here as well and again on each execution, as their mode
     * says.
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan transferToDevice() {
        tornadoExecutor.transferDataToDevice(executionFrame);
        return this;
    }

    /**
     * Uploads the current host contents of the given objects to the device, without running the
     * plan. Use it to refresh one input between executions, or to place an input before the first
     * one, when running the plan is not what you want.
     *
     * <p>Each object is uploaded by the task-graphs of this plan that take it as a parameter;
     * graphs that do not know it ignore it. The data is on the device when the call returns. An
     * object that has no device buffer yet gets one, so this works before the plan has ever run.
     *
     * @param objects
     *     Host objects to upload.
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan transferToDevice(Object... objects) {
        tornadoExecutor.transferDataToDevice(executionFrame, objects);
        return this;
    }

    /**
     * Sets how many kernel launches from device code ({@link KernelContext#launch}, CUDA Dynamic
     * Parallelism) may be pending at once on the device this plan runs on. A device-side launch
     * beyond the limit fails and its kernel does not run (the failure is printed from the device).
     * Raise it for kernels that launch many children, for example one per thread block or a deep
     * recursion.
     *
     * <p>
     * It sets {@code CU_LIMIT_DEV_RUNTIME_PENDING_LAUNCH_COUNT} on the device's CUDA context before
     * the plan runs, so it holds for everything that runs on that device from then on. Without it,
     * {@code -Dtornado.cuda.dp.pendingLaunchCount} applies, or else the driver's default (2048).
     * CUDA backend only, because device-side launch exists only there: a no-op on HIP, Metal,
     * OpenCL and SPIR-V. The vendor name is kept on purpose.
     * </p>
     *
     * @param count
     *     the maximum number of pending device-side launches; must be positive
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withCUDAPendingLaunchCount(int count) {
        if (count <= 0) {
            throw new IllegalArgumentException("The pending device-side launch count must be positive, got " + count);
        }
        tornadoExecutor.withCUDAPendingLaunchCount(count);
        return new WithCUDAPendingLaunchCount(this);
    }

    /**
     * Captures the device work of this plan into an execution graph on its first run, and replays the
     * captured graph on every later run instead of issuing each copy and kernel launch again. This
     * removes most of the host-side launch cost of plans with many small kernels.
     *
     * <p>
     * Where it runs:
     * </p>
     * <ul>
     * <li><b>CUDA</b> (NVIDIA): CUDA stream capture, replayed as one CUDA graph launch.</li>
     * <li><b>HIP</b> (AMD ROCm): HIP stream capture, replayed as one HIP graph launch.</li>
     * <li><b>Metal, OpenCL, SPIR-V</b>: not supported. The plan runs without capture, with the same
     * results, and TornadoVM prints one warning per device. Use
     * {@link uk.ac.manchester.tornado.api.common.TornadoDevice#supportsGraphCapture()} to ask first.</li>
     * </ul>
     *
     * <p>
     * A captured graph replays the device addresses and launch parameters it was captured with, so
     * device views ({@link #bindDeviceBuffer}) and {@link #withBatch} are refused together with graph
     * capture on the devices where it takes effect; elsewhere the plan runs uncaptured and they work as usual.
     * A plan whose tasks run on several devices captures on those that support it. Allocations and the first upload of each buffer run outside the capture. Default is off.
     * </p>
     *
     * @return {@link TornadoExecutionPlan}
     * @since 8.3.0
     */
    public TornadoExecutionPlan withGraphCapture() {
        tornadoExecutor.withGraphCapture();
        return new WithGraphCapture(this);
    }

    /**
     * Turns graph capture off for this plan (see {@link #withGraphCapture()}). A plan that has already
     * run is compiled again without capture at its next run, and its captured graphs are released.
     *
     * @return {@link TornadoExecutionPlan}
     * @since 8.3.0
     */
    public TornadoExecutionPlan withoutGraphCapture() {
        tornadoExecutor.withoutGraphCapture();
        return this;
    }

    /**
     * Enables execution-graph capture. Despite its name this is not CUDA-only: it is the same as
     * {@link #withGraphCapture()}, and runs on CUDA and HIP, and uncaptured (with a warning) on Metal and
     * OpenCL.
     *
     * @return {@link WithCUDAGraph}, so that existing {@code instanceof} checks keep working.
     * @deprecated since 8.3.0, use {@link #withGraphCapture()}.
     */
    @Deprecated(since = "8.3.0")
    public TornadoExecutionPlan withCUDAGraph() {
        tornadoExecutor.withGraphCapture();
        return new WithCUDAGraph(this);
    }

    /**
     * Enables intra-plan concurrency for this execution plan: DAG-independent operations
     * (e.g. H2D copies, kernels, D2H copies) are routed to separate role streams so they
     * may overlap, with cross-stream ordering preserved via device events derived from the
     * bytecode dependency DAG.
     * Realised with CUDA streams on the CUDA backend (NVIDIA) and with HIP streams on the HIP
     * backend (AMD). A no-op on the OpenCL, Metal and SPIR-V backends, where the plan runs on one
     * queue with the same results.
     * Default is off (single stream).
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withIntraPlanConcurrency() {
        tornadoExecutor.withIntraPlanConcurrency();
        return new WithIntraPlanConcurrency(this);
    }

    /**
     * Disables intra-plan concurrency for this execution plan (single-stream execution).
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withoutIntraPlanConcurrency() {
        tornadoExecutor.withoutIntraPlanConcurrency();
        return this;
    }

    /**
     * Enables staged host-to-device transfers for this execution plan: large one-shot uploads
     * (e.g. {@code FIRST_EXECUTION} model weights) are chunked and copied through a ring of
     * pinned host staging buffers, so filling chunk {@code i+1} overlaps the DMA of chunk
     * {@code i}. Buffers served by the ring also skip the whole-segment host pin, whose
     * synchronous page-in dominates the cost of large (often mmap'd) sources.
     * Only transfers that are non-batched, read-only and at least
     * {@code -Dtornado.staged.min.size} bytes (default 16MB) are staged; every other buffer keeps
     * the default direct path, including host pinning.
     * Realised on the CUDA and HIP backends, with pinned host staging buffers on each.
     * A no-op on the OpenCL, Metal and SPIR-V backends.
     * Default is off, and can also be enabled process-wide with
     * {@code -Dtornado.staged.transfers=true}.
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withStagedTransfers() {
        tornadoExecutor.withStagedTransfers();
        return new WithStagedTransfers(this);
    }

    /**
     * Disables staged host-to-device transfers for this execution plan (direct transfers).
     *
     * @return {@link TornadoExecutionPlan}
     */
    public TornadoExecutionPlan withoutStagedTransfers() {
        tornadoExecutor.withoutStagedTransfers();
        return this;
    }
}
