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
package uk.ac.manchester.tornado.portable;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.exceptions.TornadoLibraryTaskNotSupported;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.portable.kernels.PortableKernels;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryInvocation;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;

/**
 * Tier B behind the cuDF library tasks: the compute functions of {@code Cudf} run as
 * {@link PortableCudf} KernelContext kernels on a device where the native library does not serve
 * (an AMD GPU that hipDF does not support, or an NVIDIA GPU without RAPIDS), or everywhere
 * under {@code -Dtornado.lib.tier=portable}. A framework's task graph is unchanged: its
 * {@code Cudf.*} library task reaches this provider through the registry.
 *
 * <p>How a call runs. The library task's arguments are device buffers of the calling plan. The
 * first call of a function at a shape (its capacities and the parameters that size its kernels)
 * builds a nested {@link TornadoExecutionPlan} on the same device whose task graph is the
 * {@link PortableCudf} pipeline over {@code deviceView} arrays; every call then binds those views to
 * the task's device buffers, writes the live sizes into the nested plan's {@code meta}, and runs it.
 * The nested plan has its own stream, so the calling plan's stream is synchronised before it runs
 * (the task's inputs are produced there) and the nested plan's after (its outputs are read there).
 * Those two synchronisations are the cost of a call beyond the kernels themselves, and the reason a
 * call cannot be recorded in a graph capture, which it refuses.
 *
 * <p>Differences from the native tasks: groups come out in key order, and {@code reduce} and
 * {@code runningSum} agree to rounding. A {@code selectedIndices} result larger than its capacity
 * fails, as the native task does ({@link PortableCudf#selectedIndices} itself writes the first
 * {@code capacity} positions and reports the full count).
 */
public final class PortableCudfProvider implements TornadoLibraryProvider {

    /** {@code Cudf.LIBRARY_NAME}. */
    static final String LIBRARY_NAME = Capabilities.CUDF;

    /** The cuDF functions tier B implements. */
    public static final Set<String> FUNCTIONS = Set.of("sortedOrder", "sortedOrderMulti", "sortedOrderLongs", "sortKeys", "groupSum", "groupAggregate",
            "groupAggregateLongs", "runningSum", "reduce", "selectedIndices", "containedIn");

    /** {@code CudfType.INT32.code()}; INT64 is 1. */
    private static final int TYPE_INT32 = 0;

    /** {@code CudfAggregation.COUNT.code()}. */
    private static final int AGGREGATION_COUNT = 4;

    /** A nested plan per (function, shape), and the views and meta it reads. */
    private static final class Nested {
        private final TornadoExecutionPlan plan;
        /** The view standing for each argument of the library task, by argument index; null for scalars. */
        private final TornadoNativeArray[] views;
        private final IntArray meta;
        /** For the sort-free group-by: the key range it found, copied back each run (see PortableCudf#groupAggregateDense). */
        private final LongArray range;
        /** For selectedIndices: the count it found, copied back each run so that an overflow fails. */
        private final IntArray selected;

        private Nested(TornadoExecutionPlan plan, TornadoNativeArray[] views, IntArray meta, LongArray range, IntArray selected) {
            this.plan = plan;
            this.views = views;
            this.meta = meta;
            this.range = range;
            this.selected = selected;
        }
    }

    private static final class PortableContext implements LibraryContext {
        private final TornadoXPUDevice device;
        private final Map<String, Nested> plans = new HashMap<>();
        private int graphs;

        private PortableContext(TornadoXPUDevice device) {
            this.device = device;
        }
    }

    @Override
    public String libraryName() {
        return LIBRARY_NAME;
    }

    @Override
    public boolean canHandle(TornadoXPUDevice device) {
        // The task's buffers are bound to the nested plan as device views, which the CUDA and HIP
        // backends implement.
        if (!(device instanceof TornadoNativeStreamSupport)) {
            return false;
        }
        TornadoVMBackendType backend = device.getTornadoVMBackend();
        if (backend != TornadoVMBackendType.CUDA && backend != TornadoVMBackendType.HIP) {
            return false;
        }
        return Capabilities.forcedPortable() || !nativeServes(backend);
    }

    @Override
    public boolean supports(String functionName) {
        return FUNCTIONS.contains(functionName);
    }

    /** Whether the native cuDF shim serves this backend: RAPIDS on CUDA, hipDF on HIP. */
    static boolean nativeServes(TornadoVMBackendType backend) {
        try {
            Class<?> provider = Class.forName("uk.ac.manchester.tornado.cudf.provider.CudfLibraryProvider");
            if (!Boolean.TRUE.equals(provider.getMethod("isAvailable").invoke(null))) {
                return false;
            }
            boolean hipdf = Boolean.TRUE.equals(provider.getMethod("isHipdf").invoke(null));
            return backend == (hipdf ? TornadoVMBackendType.HIP : TornadoVMBackendType.CUDA);
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }

    @Override
    public LibraryContext createContext(TornadoXPUDevice device, long executionPlanId) {
        return new PortableContext(device);
    }

    @Override
    public void prepare(LibraryTaskDescriptor descriptor, LibraryContext context) {
        // The nested plan is built on the first dispatch, when the live sizes are known.
    }

    @Override
    public void dispatch(String functionName, LibraryInvocation invocation) {
        if (!FUNCTIONS.contains(functionName)) {
            throw new TornadoLibraryTaskNotSupported("[UNSUPPORTED] cuDF " + functionName + " has no portable (tier B) implementation");
        }
        if (invocation.isCapturing()) {
            throw new TornadoLibraryTaskNotSupported("[UNSUPPORTED] cuDF " + functionName + " in tier B runs a nested execution plan, which a graph capture cannot record");
        }
        PortableContext context = (PortableContext) invocation.getContext();
        TornadoXPUDevice device = invocation.getDevice();
        Call call = Call.of(functionName, invocation);
        int outGroupsArg = groupCountArg(functionName);

        // The task's inputs are produced on the calling plan's stream; the nested plan has its own.
        if (call.meta[0] == 0 && ZERO_ROWS_WRITE_NOTHING.contains(functionName)) {
            // No rows (an equality set already on the device, say): a sort, membership test or
            // running sum of nothing writes nothing, so no nested plan runs.
            return;
        }
        if (outGroupsArg >= 0 && call.meta[0] == 0 && DeviceMemset.available(device.getTornadoVMBackend())) {
            // No live rows (a batch another path grouped, say): zero groups -- or zero selected
            // rows -- queued in order on the calling plan's stream, instead of a nested plan whose
            // kernels span the whole capacity.
            DeviceMemset.fill32(device.getTornadoVMBackend(), invocation.getDevicePointer(outGroupsArg), 0, 1,
                    ((TornadoNativeStreamSupport) device).getNativeStream(invocation.getExecutionPlanId()));
            return;
        }
        device.sync(invocation.getExecutionPlanId());
        if (denseCandidate(call)) {
            Nested dense = context.plans.computeIfAbsent(call.key() + ":dense", key -> build(context, call, true));
            run(dense, call, invocation, device, functionName);
            if (dense.range.get(2) != 0) {
                return;
            }
        }
        Nested nested = context.plans.computeIfAbsent(call.key(), key -> build(context, call, false));
        run(nested, call, invocation, device, functionName);
        if (nested.selected != null && nested.selected.get(0) > call.fixed()[0]) {
            // the native task's contract: a filter larger than its capacity fails rather than truncating
            throw new TornadoRuntimeException("[ERROR] cuDF selectedIndices (tier B) kept " + nested.selected.get(0) + " rows but capacity is " + call.fixed()[0]);
        }
    }

    /** Functions whose call over zero rows writes nothing at all. */
    private static final Set<String> ZERO_ROWS_WRITE_NOTHING = Set.of("sortedOrder", "sortedOrderMulti", "sortedOrderLongs", "sortKeys", "runningSum", "containedIn");

    /** The argument holding the count a call over zero rows sets to 0 (groups, selected rows), or -1. */
    private static int groupCountArg(String function) {
        return switch (function) {
            case "groupSum" -> 5;
            case "groupAggregate", "groupAggregateLongs" -> 7;
            case "selectedIndices" -> 4;
            default -> -1;
        };
    }

    /**
     * Whether a call may take the sort-free group-by: one key column. Whether the keys' range is
     * small enough is found on the device; when it is not, the sorting plan runs after.
     */
    private static boolean denseCandidate(Call call) {
        if (DENSE_OFF) {
            return false;
        }
        return switch (call.function()) {
            case "groupSum", "groupAggregate" -> true;
            case "groupAggregateLongs" -> call.fixed()[0] == 1;
            default -> false;
        };
    }

    /** {@code -Dtornado.portable.denseGroupBy=false} always sorts. */
    private static final boolean DENSE_OFF = "false".equalsIgnoreCase(System.getProperty("tornado.portable.denseGroupBy"));

    /** Binds the views to the task's buffers, writes the live sizes, runs the nested plan, and waits for it. */
    private static void run(Nested nested, Call call, LibraryInvocation invocation, TornadoXPUDevice device, String functionName) {
        for (int i = 0; i < nested.views.length; i++) {
            if (nested.views[i] != null) {
                long elements = nested.views[i].getSize();
                nested.plan.bindDeviceBuffer(nested.views[i], invocation.getDevicePointer(i), elements * nested.views[i].getElementSize());
            }
        }
        for (int i = 0; i < call.meta.length; i++) {
            nested.meta.set(i, call.meta[i]);
        }
        try {
            nested.plan.execute();
        } catch (RuntimeException e) {
            if (e instanceof TornadoLibraryTaskNotSupported) {
                throw e;
            }
            throw new TornadoRuntimeException("[ERROR] cuDF " + functionName + " (tier B) failed: " + e);
        }
        device.sync(nested.plan.getId());
        if (device instanceof TornadoNativeStreamSupport nativeDevice) {
            // the nested plan may have made its own context current
            nativeDevice.makeNativeContextCurrent();
        }
    }

    /**
     * One call's view of a library task: the live sizes for {@code meta}, the arguments that become
     * views with their capacities, and the parameters fixed when the nested graph is built.
     */
    private record Call(String function, int[] meta, int[] viewArgs, Object[] arrays, int[] fixed) {

        String key() {
            StringBuilder key = new StringBuilder(function);
            for (int i = 0; i < viewArgs.length; i++) {
                key.append(':').append(viewArgs[i]).append('=').append(arrays[i].getClass().getSimpleName()).append(((TornadoNativeArray) arrays[i]).getSize());
            }
            return key.append(':').append(Arrays.toString(fixed)).toString();
        }

        static Call of(String f, LibraryInvocation inv) {
            return switch (f) {
                // (n, keys, outOrder)
                case "sortedOrder" -> new Call(f, new int[] { intArg(inv, 0) }, new int[] { 1, 2 }, arrays(inv, 1, 2), new int[0]);
                // (n, keyColumns, descendingMask, keys, outOrder): columns at a stride of n
                case "sortedOrderMulti" -> new Call(f, new int[] { intArg(inv, 0) }, new int[] { 3, 4 }, arrays(inv, 3, 4),
                        new int[] { intArg(inv, 1), intArg(inv, 2), intArg(inv, 0) });
                // (int[] size{rows, columns}, keys, stride, outOrder)
                case "sortedOrderLongs" -> {
                    int[] size = (int[]) inv.getArg(0);
                    yield new Call(f, new int[] { size[0] }, new int[] { 1, 3 }, arrays(inv, 1, 3), new int[] { size[1], intArg(inv, 2) });
                }
                // (int[] size, keys, out, type)
                case "sortKeys" -> new Call(f, new int[] { ((int[]) inv.getArg(0))[0] }, new int[] { 1, 2 }, arrays(inv, 1, 2), new int[] { intArg(inv, 3) });
                // (n, keys, values, outKeys, outSums, outGroups)
                case "groupSum" -> new Call(f, new int[] { intArg(inv, 0) }, new int[] { 1, 2, 3, 4, 5 }, arrays(inv, 1, 2, 3, 4, 5), new int[] { intArg(inv, 0) });
                // (n, columns, aggregation, keys, values, outKeys, outResults, outGroups): columns at a stride of n
                case "groupAggregate" -> new Call(f, new int[] { intArg(inv, 0) }, new int[] { 3, 4, 5, 6, 7 }, arrays(inv, 3, 4, 5, 6, 7),
                        new int[] { intArg(inv, 1), intArg(inv, 2), intArg(inv, 0) });
                // (int[] size{rows, keyColumns, valueColumns}, aggregation, keys, values, stride, outKeys, outResults, outGroups)
                case "groupAggregateLongs" -> {
                    int[] size = (int[]) inv.getArg(0);
                    yield new Call(f, new int[] { size[0] }, new int[] { 2, 3, 5, 6, 7 }, arrays(inv, 2, 3, 5, 6, 7),
                            new int[] { size[1], size[2], intArg(inv, 1), intArg(inv, 4) });
                }
                // (n, values, out)
                case "runningSum" -> new Call(f, new int[] { intArg(inv, 0) }, new int[] { 1, 2 }, arrays(inv, 1, 2), new int[0]);
                // (n, operation, values, out)
                case "reduce" -> {
                    int n = intArg(inv, 0);
                    int operation = intArg(inv, 1);
                    if (operation == AGGREGATION_COUNT) {
                        throw new TornadoRuntimeException("[ERROR] cuDF reduce refuses COUNT: ungrouped, it is the row count the caller already has");
                    }
                    if (n <= 0) {
                        throw new TornadoRuntimeException("[ERROR] cuDF reduce refuses an empty column");
                    }
                    yield new Call(f, new int[] { n }, new int[] { 2, 3 }, arrays(inv, 2, 3), new int[] { operation });
                }
                // (n, capacity, mask, outIndices, outCount)
                case "selectedIndices" -> new Call(f, new int[] { intArg(inv, 0) }, new int[] { 2, 3, 4 }, arrays(inv, 2, 3, 4), new int[] { intArg(inv, 1) });
                // (int[] sizes{keys, set}, keys, set, outMask, type)
                case "containedIn" -> {
                    int[] sizes = (int[]) inv.getArg(0);
                    yield new Call(f, new int[] { sizes[0], sizes[1] }, new int[] { 1, 2, 3 }, arrays(inv, 1, 2, 3), new int[] { intArg(inv, 4) });
                }
                default -> throw new IllegalStateException(f);
            };
        }

        private static int intArg(LibraryInvocation inv, int index) {
            return ((Number) inv.getArg(index)).intValue();
        }

        private static Object[] arrays(LibraryInvocation inv, int... indices) {
            Object[] out = new Object[indices.length];
            for (int i = 0; i < indices.length; i++) {
                out[i] = inv.getArg(indices[i]);
            }
            return out;
        }
    }

    /** A view of the same type and capacity as the task's argument. */
    private static TornadoNativeArray viewLike(Object array) {
        if (array instanceof IntArray a) {
            return IntArray.deviceView(a.getSize());
        } else if (array instanceof LongArray a) {
            return LongArray.deviceView(a.getSize());
        } else if (array instanceof DoubleArray a) {
            return DoubleArray.deviceView(a.getSize());
        } else if (array instanceof ByteArray a) {
            return ByteArray.deviceView(a.getSize());
        }
        throw new TornadoLibraryTaskNotSupported("[UNSUPPORTED] tier B has no device view for " + (array == null ? "null" : array.getClass().getSimpleName()));
    }

    private static Nested build(PortableContext context, Call call, boolean dense) {
        int arguments = 0;
        for (int index : call.viewArgs()) {
            arguments = Math.max(arguments, index + 1);
        }
        TornadoNativeArray[] views = new TornadoNativeArray[arguments];
        for (int i = 0; i < call.viewArgs().length; i++) {
            views[call.viewArgs()[i]] = viewLike(call.arrays()[i]);
        }
        IntArray meta = new IntArray(2);
        String name = "tierB" + (context.graphs++);
        TaskGraph graph = new TaskGraph(name);
        GridScheduler grid = new GridScheduler();
        PortableGraph pg = new PortableGraph(graph, grid, "k");
        PortableCudf.bindMeta(pg, meta);
        int[] x = call.fixed();
        TornadoNativeArray[] v = views;
        LongArray range = null;
        if (dense) {
            range = new LongArray(3);
            graph.transferToDevice(DataTransferMode.FIRST_EXECUTION, range);
            switch (call.function()) {
                case "groupSum" -> PortableCudf.groupAggregateDense(pg, meta, v[1].getSize(), 1, 0, (IntArray) v[1], null, (DoubleArray) v[2], x[0], (IntArray) v[3], null,
                        (DoubleArray) v[4], (IntArray) v[5], range);
                case "groupAggregate" -> PortableCudf.groupAggregateDense(pg, meta, v[3].getSize(), x[0], x[1], (IntArray) v[3], null, (DoubleArray) v[4], x[2], (IntArray) v[5],
                        null, (DoubleArray) v[6], (IntArray) v[7], range);
                case "groupAggregateLongs" -> PortableCudf.groupAggregateDense(pg, meta, x[3], x[1], x[2], null, (LongArray) v[2], (DoubleArray) v[3], x[3], null,
                        (LongArray) v[5], (DoubleArray) v[6], (IntArray) v[7], range);
                default -> throw new IllegalStateException(call.function());
            }
            graph.transferToHost(DataTransferMode.EVERY_EXECUTION, range);
            ImmutableTaskGraph snapshot = graph.snapshot();
            TornadoExecutionPlan plan = new TornadoExecutionPlan(snapshot);
            plan.withDevice(context.device).withGridScheduler(grid);
            return new Nested(plan, views, meta, range, null);
        }
        IntArray selected = null;
        switch (call.function()) {
            case "sortedOrder" -> PortableCudf.sortedOrder(pg, meta, v[1].getSize(), (IntArray) v[1], (IntArray) v[2]);
            case "sortedOrderMulti" -> PortableCudf.sortedOrderMulti(pg, meta, v[3].getSize(), x[0], x[1], (IntArray) v[3], x[2], (IntArray) v[4]);
            case "sortedOrderLongs" -> PortableCudf.sortedOrderLongs(pg, meta, x[1], x[0], (LongArray) v[1], x[1], (IntArray) v[3]);
            case "sortKeys" -> {
                if (x[0] == TYPE_INT32) {
                    PortableCudf.sortKeys(pg, meta, v[1].getSize(), (IntArray) v[1], (IntArray) v[2]);
                } else {
                    PortableCudf.sortKeys(pg, meta, v[1].getSize(), (LongArray) v[1], (LongArray) v[2]);
                }
            }
            case "groupSum" -> PortableCudf.groupAggregate(pg, meta, v[1].getSize(), 1, 0, (IntArray) v[1], (DoubleArray) v[2], x[0], (IntArray) v[3], (DoubleArray) v[4],
                    (IntArray) v[5]);
            case "groupAggregate" -> PortableCudf.groupAggregate(pg, meta, v[3].getSize(), x[0], x[1], (IntArray) v[3], (DoubleArray) v[4], x[2], (IntArray) v[5],
                    (DoubleArray) v[6], (IntArray) v[7]);
            case "groupAggregateLongs" -> PortableCudf.groupAggregateLongs(pg, meta, x[3], x[0], x[1], x[2], (LongArray) v[2], (DoubleArray) v[3], x[3], (LongArray) v[5],
                    (DoubleArray) v[6], (IntArray) v[7]);
            case "runningSum" -> PortableCudf.runningSum(pg, meta, v[1].getSize(), (DoubleArray) v[1], (DoubleArray) v[2]);
            case "reduce" -> PortableCudf.reduce(pg, meta, v[2].getSize(), x[0], (DoubleArray) v[2], (DoubleArray) v[3]);
            case "selectedIndices" -> {
                PortableCudf.selectedIndices(pg, meta, v[2].getSize(), x[0], (ByteArray) v[2], (IntArray) v[3], (IntArray) v[4]);
                selected = new IntArray(1);
                graph.task(pg.nextTask(PortableGraph.B), PortableKernels::copyFirstInt, pg.context(), (IntArray) v[4], selected);
                graph.transferToHost(DataTransferMode.EVERY_EXECUTION, selected);
            }
            case "containedIn" -> {
                if (x[0] == TYPE_INT32) {
                    PortableCudf.containedIn(pg, meta, v[1].getSize(), v[2].getSize(), (IntArray) v[1], (IntArray) v[2], (ByteArray) v[3]);
                } else {
                    PortableCudf.containedIn(pg, meta, v[1].getSize(), v[2].getSize(), (LongArray) v[1], (LongArray) v[2], (ByteArray) v[3]);
                }
            }
            default -> throw new IllegalStateException(call.function());
        }
        ImmutableTaskGraph snapshot = graph.snapshot();
        TornadoExecutionPlan plan = new TornadoExecutionPlan(snapshot);
        plan.withDevice(context.device).withGridScheduler(grid);
        return new Nested(plan, views, meta, null, selected);
    }

    @Override
    public void destroyContext(LibraryContext context) {
        for (Nested nested : ((PortableContext) context).plans.values()) {
            try {
                nested.plan.close();
            } catch (TornadoExecutionPlanException e) {
                // the plan's resources are released by the runtime regardless
            }
        }
        ((PortableContext) context).plans.clear();
    }
}
