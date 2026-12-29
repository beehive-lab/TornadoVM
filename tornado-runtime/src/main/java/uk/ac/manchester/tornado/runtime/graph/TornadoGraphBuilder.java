/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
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
package uk.ac.manchester.tornado.runtime.graph;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.graph.nodes.AbstractNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.AllocateMultipleBuffersNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.AllocateNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.ConstantNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.ContextNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.ContextOpNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.CopyInNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.CopyOutNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.DeallocateNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.DependentReadNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.ObjectNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.OnDeviceObjectNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.PersistedObjectNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.StreamInNode;
import uk.ac.manchester.tornado.runtime.graph.nodes.TaskNode;
import uk.ac.manchester.tornado.runtime.tasks.CompilableTask;
import uk.ac.manchester.tornado.runtime.tasks.LocalObjectState;
import uk.ac.manchester.tornado.runtime.tasks.TornadoGraphBitcodes;

public class TornadoGraphBuilder {

    private static void createStreamInNode(ContextNode context, TornadoGraph graph, ObjectNode arg, AbstractNode[] args, int argIndex, AllocateMultipleBuffersNode persistNode) {
        final var streamInNode = new StreamInNode(context);
        streamInNode.setValue(arg);
        graph.add(streamInNode);
        context.addUse(streamInNode);
        args[argIndex] = streamInNode;
        persistNode.addValue(arg);
    }

    private static void createAllocateNode(ContextNode context, TornadoGraph graph, AbstractNode arg, AbstractNode[] args, int argIndex, AllocateMultipleBuffersNode persistNode) {
        final var allocateNode = new AllocateNode(context);
        allocateNode.setValue((ObjectNode) arg);
        graph.add(allocateNode);
        context.addUse(allocateNode);
        args[argIndex] = allocateNode;
        persistNode.addValue((ObjectNode) arg);
    }

    private static void createOnDeviceNode(ContextNode context, TornadoGraph graph, AbstractNode arg, AbstractNode[] args, int argIndex, AllocateMultipleBuffersNode persistNode) {
        final var onDeviceObjectNode = new OnDeviceObjectNode(context);
        onDeviceObjectNode.setValue((ObjectNode) arg);
        graph.add(onDeviceObjectNode);
        context.addUse(onDeviceObjectNode);
        args[argIndex] = onDeviceObjectNode;
        persistNode.addValue((ObjectNode) arg);
    }

    private static void createCopyInNode(ContextNode context, TornadoGraph graph, AbstractNode arg, AbstractNode[] args, int argIndex, AllocateMultipleBuffersNode persistNode) {
        final var copyInNode = new CopyInNode(context);
        copyInNode.setValue((ObjectNode) arg);
        graph.add(copyInNode);
        context.addUse(copyInNode);
        args[argIndex] = copyInNode;
        persistNode.addValue((ObjectNode) arg);
    }

    /**
     * A task reads an object that a task on another device wrote last. The current value exists
     * only on the writer's device: copy it to the host after the writing task, then upload it to
     * the reader's device on every execution. The graph records that the reader's device has to
     * wait for the writer's device, so that the upload reads the copied-out value.
     */
    private static void createCrossDeviceTransfer(ContextNode readerContext, TornadoGraph graph, DependentReadNode lastWrite, AbstractNode[] args, int argIndex,
            AllocateMultipleBuffersNode persistNode, Map<DependentReadNode, Set<Integer>> uploadedTo) {
        final var writerContext = lastWrite.getContext();
        if (!uploadedTo.containsKey(lastWrite)) {
            final var copyOutNode = new CopyOutNode(writerContext);
            copyOutNode.setValue(lastWrite);
            graph.add(copyOutNode);
            writerContext.addUse(copyOutNode);
            uploadedTo.put(lastWrite, new HashSet<>());
        }
        if (uploadedTo.get(lastWrite).add(readerContext.getDeviceIndex())) {
            createStreamInNode(readerContext, graph, lastWrite.getValue(), args, argIndex, persistNode);
        }
        graph.addDeviceDependency(writerContext.getDeviceIndex(), readerContext.getDeviceIndex());
    }

    /**
     * An output that this graph consumes from another one and that none of its tasks writes. Another
     * graph wrote it, so the host does not have its value: copy it out after {@code task}.
     */
    private static void createCopyOutOfConsumedObject(TornadoGraph graph, OnDeviceObjectNode onDevice, TaskNode task) {
        final var context = onDevice.getContext();
        final var lastValue = new DependentReadNode(context);
        lastValue.setValue(onDevice.getValue());
        lastValue.setDependent(task);
        graph.add(lastValue);
        final var copyOutNode = new CopyOutNode(context);
        copyOutNode.setValue(lastValue);
        graph.add(copyOutNode);
        context.addUse(copyOutNode);
    }

    private static boolean shouldPerformSharedObjectCopy(AbstractNode arg, ContextNode contextNode) {
        return ((ContextOpNode) arg).getContext().getUses().size() != 1 && contextNode.getDeviceIndex() != ((ContextOpNode) arg).getContext().getDeviceIndex();
    }

    /**
     * Whether an object that no task of this graph uses still has to be uploaded once: it is
     * persisted for the graphs that consume it, and its data is not on the device yet. An object
     * consumed from another graph already has a buffer, and one under demand is uploaded on request.
     */
    private static boolean isUploadedForOtherGraphs(TornadoExecutionContext executionContext, LocalObjectState state) {
        return !state.isOnDevice() && !state.isUnderDemand() && !state.isUnifiedMemory() && executionContext.getPersistedObjects().contains(state.getObject());
    }

    /**
     * It constructs a {@link TornadoGraph} from the provided
     * {@link TornadoExecutionContext} and ByteBuffer.
     *
     * @param executionContext
     *     The {@link TornadoExecutionContext} that contains the context of
     *     the graph.
     * @param buffer
     *     The {@link ByteBuffer} containing the bytecode representation of
     *     the graph.
     * @return The constructed {@link TornadoGraph}.
     */
    public static TornadoGraph buildGraph(TornadoExecutionContext executionContext, ByteBuffer buffer) {
        var graph = new TornadoGraph();
        Access[] accesses = null;
        SchedulableTask task;
        AbstractNode[] args = null;
        ContextNode context = null;
        AllocateMultipleBuffersNode persist = null;
        TaskNode taskNode = null;
        int argIndex = 0;
        int taskIndex = 0;

        final var constants = executionContext.getConstants();
        final var objects = executionContext.getObjects();


        final var constantNodes = new ConstantNode[constants.size()];
        for (int i = 0; i < constants.size(); i++) {
            constantNodes[i] = new ConstantNode(i);
            graph.add(constantNodes[i]);
        }

        final var objectNodes = new AbstractNode[objects.size()];
        for (int i = 0; i < objects.size(); i++) {
            objectNodes[i] = new ObjectNode(i);
            graph.add(objectNodes[i]);
        }

        final var states = executionContext.getObjectStates();

        // The node each object was bound to for its first appearance in the current task's argument list.
        final var argNodeInTask = new AbstractNode[objects.size()];

        // The last task that read each object consumed from another graph.
        final var consumedBy = new TaskNode[objects.size()];

        // Objects written on one device and read on another: the devices each one was uploaded to.
        final Map<DependentReadNode, Set<Integer>> crossDeviceUploads = new HashMap<>();

        boolean shouldExit = false;
        while (!shouldExit && buffer.hasRemaining()) {
            final byte op = buffer.get();

            if (op == TornadoGraphBitcodes.ARG_LIST.index()) {
                final int size = buffer.getInt();
                args = new AbstractNode[size];
                argIndex = 0;
                taskNode = new TaskNode(context, taskIndex, args);
                Arrays.fill(argNodeInTask, null);
            } else if (op == TornadoGraphBitcodes.LOAD_REF.index()) {
                final int variableIndex = buffer.getInt();

                if (states.get(variableIndex).isUnifiedMemory() && Objects.requireNonNull(accesses)[argIndex] != Access.READ_ONLY) {
                    throw new TornadoRuntimeException("consumeFromUnifiedMemory only supports read-only task arguments");
                }

                // An object this task has already written, passed again to the same task (aliased
                // arguments): bind it to the node of its first appearance. Its latest access node is
                // the task's own write, so using that would make the task depend on itself.
                if (objectNodes[variableIndex] instanceof DependentReadNode ownWrite && ownWrite.getDependent() == taskNode) {
                    args[argIndex] = argNodeInTask[variableIndex];
                    argIndex++;
                    continue;
                }

                final var arg = objectNodes[variableIndex];
                if (!(arg instanceof ContextOpNode)) {
                    final var objectNode = (ObjectNode) arg;
                    final var state = states.get(objectNode.getIndex());

                    if (state.isUnifiedMemory()) {
                        createAllocateNode(context, graph, arg, args, argIndex, persist);
                    } else if (Objects.requireNonNull(accesses)[argIndex] == Access.WRITE_ONLY) {
                        createAllocateNode(context, graph, arg, args, argIndex, persist);
                    }  else if (state.isOnDevice()) {
                        createOnDeviceNode(context, graph, arg, args, argIndex, persist);
                    } else {
                       if (state.isStreamIn()) {
                            createStreamInNode(context, graph, objectNode, args, argIndex, persist);
                        } else {
                            if (!state.isUnderDemand()) {
                                createCopyInNode(context, graph, arg, args, argIndex, persist);
                            } else {
                                // if it is under demand, we only need to allocate the buffer
                                createAllocateNode(context, graph, arg, args, argIndex, persist);
                            }
                        }
                    }
                } else {
                    if (shouldPerformSharedObjectCopy(arg, context)) {
                        // The object is already bound on another device: transfer it to this device
                        // as well. If a task on that device wrote it, the value has to come from that
                        // device. An EVERY_EXECUTION input must be uploaded on every run, so it gets
                        // a stream-in, not a run-once copy-in.
                        if (arg instanceof DependentReadNode lastWrite) {
                            createCrossDeviceTransfer(context, graph, lastWrite, args, argIndex, persist, crossDeviceUploads);
                        } else if (states.get(variableIndex).isStreamIn() && arg.getInputs().get(0) instanceof ObjectNode objectNode) {
                            createStreamInNode(context, graph, objectNode, args, argIndex, persist);
                        } else {
                            createCopyInNode(context, graph, arg.getInputs().get(0), args, argIndex, persist);
                        }
                    }
                    args[argIndex] = arg;
                }

                final AbstractNode nextAccessNode;
                assert accesses != null;
                if (accesses[argIndex] == Access.WRITE_ONLY || accesses[argIndex] == Access.READ_WRITE) {
                    final var depRead = new DependentReadNode(context);
                    final ObjectNode value;
                    if (objectNodes[variableIndex] instanceof ObjectNode objectNode) {
                        value = objectNode;
                    } else if (objectNodes[variableIndex] instanceof DependentReadNode dependentRead) {
                        value = dependentRead.getValue();
                        if (states.get(variableIndex).isForcedStreamIn()) {
                            createStreamInNode(context, graph, value, args, argIndex, persist);
                        }
                    } else if (objectNodes[variableIndex] instanceof CopyInNode copyInNode) {
                        value = copyInNode.getValue();
                    } else if (objectNodes[variableIndex] instanceof AllocateNode allocateNode) {
                        value = allocateNode.getValue();
                    } else  if (objectNodes[variableIndex] instanceof OnDeviceObjectNode onDeviceObjectNode) {
                        value = onDeviceObjectNode.getValue();
                    } else if (objectNodes[variableIndex] instanceof StreamInNode streamInNode) {
                        value = streamInNode.getValue();
                    } else {
                        throw new TornadoRuntimeException("Invalid graph node in TornadoGraph builder for node: " + objectNodes[variableIndex].getClass().getName());
                    }
                    depRead.setValue(value);
                    depRead.setDependent(taskNode);
                    graph.add(depRead);
                    nextAccessNode = depRead;
                } else {
                    nextAccessNode = args[argIndex];
                }

                if (argNodeInTask[variableIndex] == null) {
                    argNodeInTask[variableIndex] = args[argIndex];
                }
                objectNodes[variableIndex] = nextAccessNode;
                if (nextAccessNode instanceof OnDeviceObjectNode) {
                    consumedBy[variableIndex] = taskNode;
                }
                argIndex++;

                // end-of load reference condition

            } else if (op == TornadoGraphBitcodes.LOAD_PRIM.index()) {
                final int variableIndex = buffer.getInt();
                args[argIndex] = constantNodes[variableIndex];
                argIndex++;
            } else if (op == TornadoGraphBitcodes.LAUNCH.index()) {
                context.addUse(taskNode);
                graph.add(taskNode);
            } else if (op == TornadoGraphBitcodes.CONTEXT.index()) {
                final int globalTaskId = buffer.getInt();
                taskIndex = buffer.getInt();
                task = executionContext.getTask(taskIndex);

                /*
                 * Note, {@code executionContext.getDevices().indexOf} retrieves the device
                 * index in the {@code Device[]} array, which is different from the device index
                 * that appears in the output of the Tornado devices command. So, internally, we
                 * refer to the device index in the {@code Device[]} array and not in the output
                 * of the Tornado devices command.
                 *
                 * For example, in case of three backends with three devices of 0:0, 1:0, 2:0,
                 * the {@code Devices[]} array will have indexes from 0 to 2, but the order of
                 * the devices is not guaranteed. It relies on the order that tasks are added to
                 * the execution context. So, the first device for {@code t0}, then the device
                 * for {@code t2}, etc., may occupy indexes 0, 1, etc. respectively in the
                 * array.
                 *
                 */
                var deviceForTask = executionContext.getDeviceForTask(taskIndex);
                context = graph.addUnique(new ContextNode(executionContext.getDevices().indexOf(deviceForTask), deviceForTask));


                persist = graph.addUnique(new AllocateMultipleBuffersNode(context));
                context.addUse(persist);



                if (task instanceof CompilableTask compilableTask) {
                    accesses = uk.ac.manchester.tornado.runtime.common.KernelAccess.of(compilableTask.getMethod(), compilableTask.meta().getArgumentsAccess().length);
                } else {
                    accesses = task.getArgumentsAccess();
                }
            } else {
                shouldExit = true;
            }
        }

        for (int i = 0; i < states.size(); i++) {
            if (states.get(i).isStreamOut()) {
                // Skip a write that is already copied out for a task on another device.
                if (objectNodes[i] instanceof DependentReadNode dependentRead && !crossDeviceUploads.containsKey(dependentRead)) {
                    final var readNode = dependentRead;
                    context = readNode.getContext();
                    final var copyOutNode = new CopyOutNode(context);
                    copyOutNode.setValue(readNode);
                    graph.add(copyOutNode);
                    context.addUse(copyOutNode);
                } else if (objectNodes[i] instanceof OnDeviceObjectNode onDevice) {
                    createCopyOutOfConsumedObject(graph, onDevice, consumedBy[i]);
                } else if (objectNodes[i] instanceof ObjectNode objectNode && states.get(i).isOnDevice()) {
                    // no task of this graph uses it
                    final var onDevice = new OnDeviceObjectNode(context);
                    onDevice.setValue(objectNode);
                    graph.add(onDevice);
                    context.addUse(onDevice);
                    persist.addValue(objectNode);
                    createCopyOutOfConsumedObject(graph, onDevice, taskNode);
                }
            } else if (states.get(i).isStreamIn() && objectNodes[i] instanceof ObjectNode objectNode) {
                final var streamInNode = new StreamInNode(context);
                streamInNode.setValue(objectNode);
                graph.add(streamInNode);
                assert context != null;
                context.addUse(streamInNode);
                assert persist != null;
                persist.addValue((ObjectNode) objectNodes[i]);
            } else if (objectNodes[i] instanceof ObjectNode objectNode && isUploadedForOtherGraphs(executionContext, states.get(i))) {
                final var copyInNode = new CopyInNode(context);
                copyInNode.setValue(objectNode);
                graph.add(copyInNode);
                assert context != null;
                context.addUse(copyInNode);
                assert persist != null;
                persist.addValue(objectNode);
            }
        }

        // Add deallocate nodes to the graph for each copy-in/allocate/stream-in
        final var asyncNodes = graph.filter(ContextOpNode.class::isInstance);
        int dependencyIndex = asyncNodes.previousSetBit(asyncNodes.length() - 1);
        var dependencyNode = (ContextOpNode) graph.getNode(dependencyIndex);
        for (int i = asyncNodes.nextSetBit(0); i != -1 && i < asyncNodes.length(); i = asyncNodes.nextSetBit(i + 1)) {
            var node = (ContextOpNode) graph.getNode(i);
            if (node instanceof CopyInNode || node instanceof AllocateNode || node instanceof StreamInNode || node instanceof OnDeviceObjectNode) {

                var objectNode = getObjectNodeFromNode(node);

                var contextNode = node.getContext();

                var targetObject = objects.get(objectNode.getIndex());

                // Check if the target object is marked as persistent in the execution context.
                boolean isPersistedObject = executionContext.getPersistedObjects().contains(targetObject);

                // If the object is NOT persistent, proceed with de-allocation. Prevents dealloc for Under_Demand objects
                if (isPersistedObject) {
                    var persistNode = new PersistedObjectNode(contextNode);
                    persistNode.setValue(objectNode);
                    graph.add(persistNode);
                    contextNode.addUse(persistNode);
                } else {
                    var deallocateNode = new DeallocateNode(contextNode);
                    deallocateNode.setValue(objectNode);
                    deallocateNode.setDependent(dependencyNode);
                    graph.add(deallocateNode);
                    contextNode.addUse(deallocateNode);
                }
            }
        }

        return graph;
    }

    /**
     * Helper method to extract the ObjectNode from a ContextOpNode instance.
     */
    private static ObjectNode getObjectNodeFromNode(ContextOpNode node) {
        if (node instanceof CopyInNode copyInNode) {
            return copyInNode.getValue();
        } else if (node instanceof AllocateNode allocateNode) {
            return allocateNode.getValue();
        } else if (node instanceof StreamInNode streamInNode) {
            return streamInNode.getValue();
        } else if (node instanceof OnDeviceObjectNode onDeviceObjectNode) {
            return  onDeviceObjectNode.getValue();
        }
        throw new IllegalArgumentException("Unknown node type: " + node.getClass());
    }
}
