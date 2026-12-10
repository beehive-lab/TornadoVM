/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2013-2020, 2023 APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.runtime.graph;

import java.nio.BufferOverflowException;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Deque;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.common.BatchConfiguration;
import uk.ac.manchester.tornado.runtime.common.TornadoLogger;
import uk.ac.manchester.tornado.runtime.common.TornadoOptions;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.graph.nodes.AbstractNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.AllocateMultipleBuffersNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.ContextOpNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.CopyInNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.CopyOutNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.DeallocateNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.DependentReadNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.OnDeviceObjectNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.PersistedObjectNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.StreamInNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.TaskNode;

public class TornadoVMGraphCompiler {
    private static final AtomicInteger nextGraphId = new AtomicInteger(0);
    /** Devices already warned that they run graph-capture plans uncaptured: one warning per device. */
    private static final Set<String> devicesWarnedWithoutGraphCapture = ConcurrentHashMap.newKeySet();
    /**
     * It generates the TornadoVM byte-codes from a Tornado Task Graph.
     *
     * @param graph
     *     TornadoVM execution Graph.
     * @param executionContext
     *     TornadoVM execution executionContext.
     * @return {@link TornadoVMBytecodeBuilder[]}
     */
    public static TornadoVMBytecodeResult[] compile(TornadoGraph graph, TornadoExecutionContext executionContext) {
        return compileTornadoGraphToTornadoBytecodes(graph, executionContext);
    }

    private static TornadoVMBytecodeResult[] compileTornadoGraphToTornadoBytecodes(TornadoGraph graph, TornadoExecutionContext executionContext) {
        final boolean isSingleContextCompilation = shouldGenerateSingleBytecode(executionContext);

        final int numContexts = isSingleContextCompilation ? 1 : executionContext.getValidContextSize();

        final BitSet asyncNodes = graph.filter(ContextOpNode.class::isInstance);

        final IntermediateTornadoGraph intermediateTornadoGraph = new IntermediateTornadoGraph(asyncNodes, graph);

        TornadoVMBytecodeResult[] tornadoVMBytecodeResults = new TornadoVMBytecodeResult[numContexts];

        intermediateTornadoGraph.analyzeDependencies();

        // A non-batched graph whose tasks form a pure dependency chain has no kernel-level
        // concurrency to exploit: the interpreter runs it single-stream even under intra-plan
        // concurrency. Batched graphs are never marked serial: the batch pipeline overlaps
        // CHUNKS of the same task across a buffer ring, which needs the role streams.
        final boolean serialTaskGraph = executionContext.getBatchSize() == TornadoExecutionContext.INIT_VALUE && intermediateTornadoGraph.isTaskChain();

        new TornadoLogger().debug("Compiling bytecodes...");

        // The devices of the contexts, in the order TornadoVM binds the bytecodes to interpreters.
        final Deque<Integer> contextDeviceIndexes = executionContext.getActiveDeviceIndexes();

        int graphId = nextGraphId.getAndIncrement();
        for (int i = 0; i < tornadoVMBytecodeResults.length; i++) {

            // Graph capture is requested per plan but implemented only by some backends (CUDA, HIP), so it
            // is decided per context: on a device without it, that context compiles to the ordinary,
            // uncaptured bytecode, while the plan's other devices still capture.
            final TornadoDevice contextDevice = contextDeviceIndexes.isEmpty() ? null : executionContext.getDevice(contextDeviceIndexes.pop());
            final boolean useGraphCapture = executionContext.isExecutionGraphEnabled() && shouldEmitExecutionGraphBytecodes(contextDevice);

            TornadoVMBytecodeBuilder tornadoVMBytecodeBuilder = new TornadoVMBytecodeBuilder(isSingleContextCompilation, //
                    TornadoVMBytecodeBuilder.estimateBytecodeSize(executionContext.getTaskCount(), executionContext.getObjects().size()));

            try {
                // Generate Context + BEGIN bytecode
                tornadoVMBytecodeBuilder.begin(1, 1, intermediateTornadoGraph.getNumberOfDependencies() + 1);
                boolean noBatches = executionContext.getBatchSize() == TornadoExecutionContext.INIT_VALUE;
                if (noBatches && useGraphCapture) {
                    // Phase 1: Emit allocation nodes outside the capture region.
                    scheduleAndEmitFilteredBytecodes(tornadoVMBytecodeBuilder, graph,
                            intermediateTornadoGraph, 0, 0, 0, i, executionContext,
                            node -> node instanceof AllocateMultipleBuffersNode
                                    || node instanceof OnDeviceObjectNode
                                    || node instanceof CopyInNode);

                    // Phase 2: Graph launch/capture boundary + capturable operations.
                    // EXECUTION_GRAPH_LAUNCH is emitted first, the interpreter checks
                    // whether a captured graph exists:
                    //   - Yes: replay it, skip to after END_CAPTURE
                    //   - No: fall through into BEGIN_CAPTURE (first execution)
                    tornadoVMBytecodeBuilder.executionGraphBeginCapture(graphId);

                    scheduleAndEmitFilteredBytecodes(tornadoVMBytecodeBuilder, graph,
                            intermediateTornadoGraph, 0, 0, 0, i, executionContext,
                            node -> node instanceof StreamInNode
                                    || node instanceof TaskNode
                                    || node instanceof PersistedObjectNode
                                    || node instanceof CopyOutNode);

                    tornadoVMBytecodeBuilder.executionGraphEndCapture(graphId);
                    tornadoVMBytecodeBuilder.executionGraphLaunch(graphId);
                    tornadoVMBytecodeBuilder.barrier(intermediateTornadoGraph.getNumberOfDependencies());

                    // Phase 3: Emit deallocation nodes after the graph has completed.
                    final int[] nodeIds = intermediateTornadoGraph.getNodeIds();
                    for (int j = 0; j < nodeIds.length; j++) {
                        AbstractNode node = graph.getNode(nodeIds[j]);
                        if (node instanceof DeallocateNode deallocNode) {
                            if (shouldEmitAsyncNodeForTheCurrentContext(i, (ContextOpNode) deallocNode,
                                    tornadoVMBytecodeBuilder.isSingleContext(), executionContext)) {
                                tornadoVMBytecodeBuilder.emitAsyncNode(deallocNode, -1, 0, 0, 0);
                            }
                        }
                    }

                } else if (noBatches) {
                    // Generate bytecodes with no batches
                    scheduleAndEmitTornadoVMBytecodes(tornadoVMBytecodeBuilder, graph,
                            intermediateTornadoGraph, 0, 0, 0, i, executionContext);
                } else {
                    // Generate bytecodes for batch processing.
                    // It splits the iteration space and the input arrays into batches
                    scheduleBatchDependentBytecodes(executionContext, tornadoVMBytecodeBuilder,
                            graph, intermediateTornadoGraph);
                }

                // Last operation -> perform synchronisation
                if (!useGraphCapture) {
                    if (TornadoOptions.ENABLE_STREAM_OUT_BLOCKING) {
                        synchronizeOperationLastByteCode(tornadoVMBytecodeBuilder, intermediateTornadoGraph.getNumberOfDependencies());
                    } else {
                        tornadoVMBytecodeBuilder.barrier(intermediateTornadoGraph.getNumberOfDependencies());
                    }
                }

                // Generate END bytecode
                tornadoVMBytecodeBuilder.end();
            } catch (BufferOverflowException e) {
                throw bytecodeOverflow(tornadoVMBytecodeBuilder, e);
            }

            tornadoVMBytecodeResults[i] = new TornadoVMBytecodeResult(tornadoVMBytecodeBuilder.getCode(), tornadoVMBytecodeBuilder.getCodeSize(), serialTaskGraph);

        }

        if (executionContext.meta().isDebug()) {
            intermediateTornadoGraph.printDependencyMatrix();
        }

        return tornadoVMBytecodeResults;
    }

    private static void scheduleAndEmitFilteredBytecodes(
            TornadoVMBytecodeBuilder tornadoVMBytecodeBuilder, TornadoGraph graph,
            IntermediateTornadoGraph intermediateTornadoGraph, long offset,
            long bufferBatchSize, long nThreads, int id,
            TornadoExecutionContext executionContext,
            Predicate<AbstractNode> nodeFilter) {

        final int[] nodeIds = intermediateTornadoGraph.getNodeIds();
        final BitSet[] dependencies = intermediateTornadoGraph.getDependencies();

        final BitSet scheduled = new BitSet(dependencies.length);
        scheduled.clear();
        final BitSet nodes = new BitSet(graph.getValid().length());
        final int[] depLists = new int[dependencies.length];
        Arrays.fill(depLists, -1);
        int index = 0;
        for (int i = 0; i < dependencies.length; i++) {
            if (!dependencies[i].isEmpty()) {
                final AbstractNode current = graph.getNode(nodeIds[i]);
                if (current instanceof DependentReadNode) {
                    continue;
                }
                depLists[i] = index;
                index++;
            }
        }

        while (scheduled.cardinality() < dependencies.length) {
            final int scheduledBefore = scheduled.cardinality();
            for (int i = 0; i < dependencies.length; i++) {
                if (!scheduled.get(i)) {
                    final BitSet outstandingDeps = new BitSet(nodes.length());
                    outstandingDeps.or(dependencies[i]);
                    outstandingDeps.andNot(nodes);

                    if (outstandingDeps.isEmpty()) {
                        final ContextOpNode asyncNode = (ContextOpNode) graph.getNode(nodeIds[i]);

                        // Only emit bytecodes for nodes that match the filter
                        if (nodeFilter.test(asyncNode)
                                && shouldEmitAsyncNodeForTheCurrentContext(id, asyncNode,
                                tornadoVMBytecodeBuilder.isSingleContext(), executionContext)) {
                            try {
                                tornadoVMBytecodeBuilder.emitAsyncNode(asyncNode,
                                        (dependencies[i].isEmpty()) ? -1 : depLists[i],
                                        offset, bufferBatchSize, nThreads);
                            } catch (BufferOverflowException e) {
                                throw bytecodeOverflow(tornadoVMBytecodeBuilder, e);
                            }

                            // Emit dependency edges only for nodes that were actually emitted
                            for (int j = 0; j < dependencies.length; j++) {
                                if (j == i) {
                                    continue;
                                }
                                if (dependencies[j].get(nodeIds[i]) && depLists[j] != -1) {
                                    tornadoVMBytecodeBuilder.emitAddDependency(depLists[j]);
                                }
                            }
                        }

                        // Always mark as scheduled regardless of filter,
                        // so downstream nodes' dependencies are satisfied
                        scheduled.set(i);
                        nodes.set(nodeIds[i]);
                    }
                }
            }
            if (scheduled.cardinality() == scheduledBefore) {
                throw new TornadoRuntimeException(unschedulableNodesMessage(graph, nodeIds, dependencies, scheduled, nodes));
            }
        }
    }

    /**
     * Describes the nodes left when a scheduling pass makes no progress: each one still waits for a
     * dependency that can never be scheduled (a cycle, or a node missing from the graph).
     */
    private static String unschedulableNodesMessage(TornadoGraph graph, int[] nodeIds, BitSet[] dependencies, BitSet scheduled, BitSet nodes) {
        StringBuilder message = new StringBuilder("[ERROR] Unable to schedule the task graph: the following nodes wait on dependencies that can never be satisfied:");
        for (int i = scheduled.nextClearBit(0); i < dependencies.length; i = scheduled.nextClearBit(i + 1)) {
            BitSet outstanding = (BitSet) dependencies[i].clone();
            outstanding.andNot(nodes);
            message.append("\n  node ").append(nodeIds[i]).append(" (").append(graph.getNode(nodeIds[i])).append(") waits on ").append(outstanding);
        }
        return message.toString();
    }

    private static boolean shouldGenerateSingleBytecode(TornadoExecutionContext executionContext) {
        boolean isSingleDeviceExecution = executionContext.getValidContextSize() == 1;
        boolean isBatchEnabled = executionContext.getBatchSize() != -1;

        if (isBatchEnabled && !isSingleDeviceExecution) {
            throw new TornadoRuntimeException("[UNSUPPORTED] Batches can only be enabled for single device execution");
        }

        return isSingleDeviceExecution;
    }

    private static void scheduleBatchDependentBytecodes(TornadoExecutionContext executionContext, TornadoVMBytecodeBuilder tornadoVMBytecodeBuilder, TornadoGraph graph,
            IntermediateTornadoGraph intermediateTornadoGraph) {
        final long batchSize = executionContext.getBatchSize();

        BatchConfiguration batchConfiguration = BatchConfiguration.computeChunkSizes(executionContext, batchSize);

        long offset = 0;
        long numberOfThreads = batchSize / batchConfiguration.getNumBytesType();
        for (int i = 0; i < batchConfiguration.getTotalChunks(); i++) {
            offset = (batchSize * i);
            scheduleAndEmitTornadoVMBytecodes(tornadoVMBytecodeBuilder, graph, intermediateTornadoGraph, offset, batchSize, numberOfThreads, 1, executionContext);
        }
        // Last chunk
        if (batchConfiguration.getRemainingChunkSize() != 0) {
            offset += (batchSize);
            numberOfThreads = batchConfiguration.getRemainingChunkSize() / batchConfiguration.getNumBytesType();
            long realBatchSize = batchConfiguration.getTotalChunks() == 0 ? 0 : batchConfiguration.getRemainingChunkSize();
            long realOffsetSize = batchConfiguration.getTotalChunks() == 0 ? 0 : offset;
            scheduleAndEmitTornadoVMBytecodes(tornadoVMBytecodeBuilder, graph, intermediateTornadoGraph, realOffsetSize, realBatchSize, numberOfThreads, 1, executionContext);
        }
    }

    /**
     * The error for a graph whose TornadoVM bytecode does not fit its buffer, with the property that
     * raises the limit and a value that would.
     */
    private static TornadoRuntimeException bytecodeOverflow(TornadoVMBytecodeBuilder builder, BufferOverflowException cause) {
        TornadoRuntimeException error = new TornadoRuntimeException("[ERROR] The TornadoVM bytecode for this task graph does not fit its " + builder.getCapacity()
                + "-byte buffer. Increase the buffer size with -Dtornado.tvm.maxbytecodesize=<bytes>, e.g. -Dtornado.tvm.maxbytecodesize=" + 2 * builder.getCapacity());
        error.initCause(cause);
        return error;
    }

    private static void synchronizeOperationLastByteCode(TornadoVMBytecodeBuilder result, int numDepLists) {
        final byte[] code = result.getCode();
        int position = result.getLastCopyOutPosition();
        if (code[position] == TornadoVMBytecodes.TRANSFER_DEVICE_TO_HOST_ALWAYS.value()) {
            code[position] = TornadoVMBytecodes.TRANSFER_DEVICE_TO_HOST_ALWAYS_BLOCKING.value();
        } else {
            result.barrier(numDepLists);
        }
    }

    private static void scheduleAndEmitTornadoVMBytecodes(TornadoVMBytecodeBuilder tornadoVMBytecodeBuilder, TornadoGraph graph, IntermediateTornadoGraph intermediateTornadoGraph, long offset,
            long bufferBatchSize, long nThreads, int id, TornadoExecutionContext executionContext) {
        final int[] nodeIds = intermediateTornadoGraph.getNodeIds();
        final BitSet[] dependencies = intermediateTornadoGraph.getDependencies();

        final BitSet scheduled = new BitSet(dependencies.length);
        scheduled.clear();
        final BitSet nodes = new BitSet(graph.getValid().length());
        final int[] depLists = new int[dependencies.length];
        Arrays.fill(depLists, -1);
        int index = 0;
        for (int i = 0; i < dependencies.length; i++) {
            if (!dependencies[i].isEmpty()) {
                final AbstractNode current = graph.getNode(nodeIds[i]);
                if (current instanceof DependentReadNode) {
                    continue;
                }
                depLists[i] = index;
                index++;
            }
        }

        while (scheduled.cardinality() < dependencies.length) {
            final int scheduledBefore = scheduled.cardinality();
            for (int i = 0; i < dependencies.length; i++) {
                if (!scheduled.get(i)) {
                    final BitSet outstandingDeps = new BitSet(nodes.length());
                    outstandingDeps.or(dependencies[i]);
                    outstandingDeps.andNot(nodes);

                    if (outstandingDeps.isEmpty()) {
                        final ContextOpNode asyncNode = (ContextOpNode) graph.getNode(nodeIds[i]);

                        if (shouldEmitAsyncNodeForTheCurrentContext(id, asyncNode, tornadoVMBytecodeBuilder.isSingleContext(), executionContext)) {
                            try {
                                tornadoVMBytecodeBuilder.emitAsyncNode(asyncNode, (dependencies[i].isEmpty()) ? -1 : depLists[i], offset, bufferBatchSize, nThreads);
                            } catch (BufferOverflowException e) {
                                throw bytecodeOverflow(tornadoVMBytecodeBuilder, e);
                            }
                        }

                        for (int j = 0; j < dependencies.length; j++) {
                            if (j == i) {
                                continue;
                            }
                            if (dependencies[j].get(nodeIds[i]) && depLists[j] != -1) {
                                tornadoVMBytecodeBuilder.emitAddDependency(depLists[j]);
                            }
                        }
                        scheduled.set(i);
                        nodes.set(nodeIds[i]);
                    }
                }
            }
            if (scheduled.cardinality() == scheduledBefore) {
                throw new TornadoRuntimeException(unschedulableNodesMessage(graph, nodeIds, dependencies, scheduled, nodes));
            }
        }
    }

    /**
     * It determines whether an asynchronous node should be emitted for the current
     * context based on the provided parameters.
     *
     * @param id
     *     The index of the device in the list of devices from the execution
     *     context.
     * @param asyncNode
     *     The asynchronous node being considered for emission.
     * @param singleContext
     *     A flag indicating if the operation is being executed in a single
     *     context. If true, the method will always return true. If false, it
     *     will check the context's device at the given index.
     * @param executionContext
     *     The {@link TornadoExecutionContext} containing the list of
     *     devices.
     * @return True if the asynchronous node should be emitted for the current
     *     context, otherwise false.
     */
    private static boolean shouldEmitAsyncNodeForTheCurrentContext(int id, ContextOpNode asyncNode, boolean singleContext, TornadoExecutionContext executionContext) throws IndexOutOfBoundsException {
        return singleContext || (id >= 0 && id < executionContext.getDevices().size() && asyncNode.getContext().getDevice().equals(executionContext.getDevices().get(id)));
    }

    /**
     * Whether a context's device can capture and replay execution graphs. When it cannot, it prints
     * one warning per device, and the caller compiles that context without capture: graph capture is
     * a performance option, so a plan that asks for it must still run, with the same results, on
     * Metal, OpenCL and SPIR-V.
     */
    private static boolean shouldEmitExecutionGraphBytecodes(TornadoDevice device) {
        if (device instanceof TornadoXPUDevice xpuDevice && xpuDevice.supportsExecutionGraphs()) {
            return true;
        }
        if (device == null) {
            return false;
        }
        String deviceName = device.getDeviceName() + " (" + device.getTornadoVMBackend() + ")";
        if (devicesWarnedWithoutGraphCapture.add(deviceName)) {
            System.err.println("[TornadoVM] WARNING: graph capture (withGraphCapture/withCUDAGraph) is supported on the CUDA and HIP backends only; " //
                    + "plans on " + deviceName + " run without it.");
        }
        return false;
    }

}
