/*
 * Copyright (c) 2025, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.unittests.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.TestHello;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * How to run?
 *
 * <p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.api.TestSharedBuffers
 * </code>
 * </p>
 */
public class TestSharedBuffers extends TornadoTestBase {
    private static final int numElements = 16;

    /**
     * An empty utility method that performs no operations.
     * Used to force array transfer to device to be consumed later.
     *
     * @param a
     *     First integer array to be transferred to device
     * @param b
     *     Second integer array to be transferred to device
     */
    public static void empty(IntArray a, IntArray b) {
        if (a.getSize() != b.getSize()) {
        }
    }

    // Utility methods to satisfy task requirements for each graph
    public static void initializeContext(IntArray context, int size) {
        for (int i = 0; i < size; i++) {
            context.set(i, 1);  // Set initial context values
        }
    }

    public static void forcePropagate(IntArray output) {
        output.set(0, output.get(0));
    }

    public static void updateContext(IntArray context, int size) {
        for (int i = 0; i < size; i++) {
            context.set(i, context.get(i) + 1);  // Increment context
        }
    }

    public static void prepareOutput(IntArray context, int size) {
        for (int i = 0; i < size; i++) {
            context.set(i, context.get(i) * 2);  // Modify context before final processing
        }
    }

    public static void finalizeContext(IntArray context, int size) {
        for (int i = 0; i < size; i++) {
            context.set(i, context.get(i) + 10);  // Final context modification
        }
    }

    public static void processBuffer(IntArray input, IntArray output, IntArray context, int size) {
        for (int i = 0; i < size; i++) {
            output.set(i, input.get(i) + context.get(i));
        }
    }

    public static void increment(IntArray array) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, array.get(i) + 1);
        }
    }

    public static void incrementWithContext(KernelContext context, IntArray array, int size) {
        int i = context.globalIdx;
        if (i < size) {
            array.set(i, array.get(i) + 1);
        }
    }

    public static void addOneWithContext(KernelContext context, IntArray source, IntArray destination, int size) {
        int i = context.globalIdx;
        if (i < size) {
            destination.set(i, source.get(i) + 1);
        }
    }

    public static void copy(IntArray source, IntArray destination) {
        for (@Parallel int i = 0; i < source.getSize(); i++) {
            destination.set(i, source.get(i));
        }
    }

    /**
     * The producing task-graph is not the previously executed one when the consumer runs.
     *
     * <p>
     * A plan that revisits graphs - an iterative solver running
     * {@code producer -> other -> other -> consumer} - must still see the producer's data. Resolving the
     * producer from "whatever ran last" silently hands the consumer its own, separate device buffer.
     * </p>
     */
    @Test
    public void testConsumeFromNonAdjacentProducer() throws TornadoExecutionPlanException {
        IntArray shared = new IntArray(numElements);
        IntArray unrelated = new IntArray(numElements);
        IntArray result = new IntArray(numElements);
        shared.init(0);
        unrelated.init(0);
        result.init(-1);

        TaskGraph producer = new TaskGraph("producer") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, shared) //
                .task("produce", TestSharedBuffers::increment, shared) //
                .persistOnDevice(shared);

        TaskGraph other = new TaskGraph("other") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, unrelated) //
                .task("touch", TestSharedBuffers::increment, unrelated) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, unrelated);

        TaskGraph consumer = new TaskGraph("consumer") //
                .consumeFromDevice("producer", shared) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, result) //
                .task("copy", TestSharedBuffers::copy, shared, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(producer.snapshot(), other.snapshot(), consumer.snapshot())) {
            plan.withGraph(0).execute();
            plan.withGraph(0).execute();
            plan.withGraph(0).execute();
            // another graph runs in between, so the producer is no longer the previously executed graph
            plan.withGraph(1).execute();
            plan.withGraph(2).execute();
        }

        for (int i = 0; i < numElements; i++) {
            assertEquals(3, result.get(i));
        }
    }

    /**
     * The consumer runs before its producer ever has.
     *
     * <p>
     * A persisted object without a device buffer must be allocated rather than dereferenced: a pipeline
     * can legitimately reach the consumer first (KFusion's ICP runs before the first raycast exists).
     * The contents of that fresh buffer are undefined, so only the absence of a failure is asserted
     * here; once the producer has run, its data must be visible.
     * </p>
     */
    @Test
    public void testConsumeBeforeProducerHasRun() throws TornadoExecutionPlanException {
        IntArray shared = new IntArray(numElements);
        IntArray result = new IntArray(numElements);
        shared.init(0);
        result.init(-1);

        TaskGraph producer = new TaskGraph("producer") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, shared) //
                .task("produce", TestSharedBuffers::increment, shared) //
                .persistOnDevice(shared);

        TaskGraph consumer = new TaskGraph("consumer") //
                .consumeFromDevice("producer", shared) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, result) //
                .task("copy", TestSharedBuffers::copy, shared, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(producer.snapshot(), consumer.snapshot())) {
            // consumer first: must not throw, even though no device buffer exists yet
            plan.withGraph(1).execute();

            plan.withGraph(0).execute();
            plan.withGraph(1).execute();
        }

        for (int i = 0; i < numElements; i++) {
            assertEquals(1, result.get(i));
        }
    }

    @Test
    public void testSingleReadWriteSharedObject() throws TornadoExecutionPlanException {
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);

        a.init(10);
        b.init(20);

        // Create first task graph named "s0"
        TaskGraph tg1 = new TaskGraph("s0") //
                // Transfer arrays 'a' and 'b' to the device only on first execution
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                // Execute the add method (a + b = c)
                .task("t0", TestHello::add, a, b, c) //
                // Keep array 'c' on the device memory for later use
                .persistOnDevice(c);

        // Create second task graph named "s1"
        TaskGraph tg2 = new TaskGraph("s1") //
                // Get array 'c' from the first task graph (no new transfer needed)
                .consumeFromDevice(tg1.getTaskGraphName(), c) //
                // Execute the add method (c + c = c), effectively doubling the value
                .task("t1", TestHello::add, c, c, c) //
                // Transfer results back to host memory after execution
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(tg1.snapshot(), tg2.snapshot())) {

            // Execute the first graph (a + b = c) -> c = 30
            executionPlan.withGraph(0).execute();

            // Execute the second graph (c + c = c) -> c = 60
            executionPlan.withGraph(1).execute();

            // Verify results: for each element, check if value is 60
            for (int i = 0; i < a.getSize(); i++) {
                assertEquals(60, c.get(i)); // Expected: (10 + 20) + (30 + 30) = 60
            }

        }
    }

    @Test
    public void testMixInputConsumeAndCopy() throws TornadoExecutionPlanException {
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);
        IntArray d = new IntArray(numElements);

        a.init(10);
        b.init(20);
        d.init(50);

        // Create first task graph named "s0"
        TaskGraph tg1 = new TaskGraph("s0") //
                // Transfer arrays 'a' and 'b' to the device only on first execution
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                // Execute the add method (a + b = c)
                .task("t0", TestHello::add, a, b, c) //
                // Keep array 'c' on the device memory for later use
                .persistOnDevice(c);

        // Create second task graph named "s1"
        TaskGraph tg2 = new TaskGraph("s1") //
                // Get array 'c' from the first task graph (no new transfer needed)
                .consumeFromDevice(tg1.getTaskGraphName(), c) //
                // Transfer array 'd' to the device (this is a new input, not from first graph)
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, d) //
                // Execute the add method (c + d = c), adding 'd' to the existing result in 'c'
                .task("t1", TestHello::add, c, d, c) //
                // Transfer results back to host memory after execution
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(tg1.snapshot(), tg2.snapshot())) {
            // Execute the first graph (a + b = c) -> c = 30
            executionPlan.withGraph(0).execute();
            // Execute the second graph (c + d = c) -> c = 80
            executionPlan.withGraph(1).execute();

            // Verify results: for each element, check if value is 80
            for (int i = 0; i < a.getSize(); i++) {
                assertEquals(80, c.get(i)); // Expected: (10 + 20) + 50 = 80
            }
        }
    }

    /**
     * Tests input data sharing and persistence between task graphs in Tornado.
     * This test verifies that input data can be properly copied to a device,
     * persisted, and then consumed by a subsequent task graph.
     *
     * <p>The test executes two task graphs:
     * <ol>
     * <li>A "force copy" graph that transfers input and intermediateValues arrays to the device
     * without modifying them, and persists the input </li>
     * <li>A computation graph that consumes the persisted input data, re-transfers
     * the intermediateValues data, and performs an addition operation</li>
     * </ol>
     *
     */
    @Test
    public void testForcedCopyInData() throws TornadoExecutionPlanException {
        // Create test arrays
        IntArray input = new IntArray(numElements);
        IntArray intermediateValues = new IntArray(numElements);
        IntArray output = new IntArray(numElements);

        // Initialize with test values
        input.init(25);
        intermediateValues.init(5);

        // Task Graph -1: Hack to force copy-in data to the device
        TaskGraph forceCopyGraph = new TaskGraph("forceCopyGraph") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input, intermediateValues) //
                .task("emptyTask", TestSharedBuffers::empty, input, intermediateValues) //
                .persistOnDevice(input); //

        // Task Graph 0: Simplified main computation with single task
        TaskGraph computeGraph = new TaskGraph("computeGraph")
                // Consume the input data from previous graph
                .consumeFromDevice(forceCopyGraph.getTaskGraphName(), input)
                // Re-transfrer
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, intermediateValues)
                // Simple task: add input and intermediateValues to get output
                .task("addTask", TestHello::add, input, intermediateValues, output)
                // Transfer results back to host
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(forceCopyGraph.snapshot(), computeGraph.snapshot())) {
            // Execute the forced copy graph first
            executionPlan.withGraph(0).execute();

            // Then execute the main computation graph
            executionPlan.withGraph(1).execute();

            // Verify results: input + intermediateValues = 25 + 5 = 30
            for (int i = 0; i < input.getSize(); i++) {
                assertEquals(30, output.get(i));
            }
        }
    }

    @Test
    public void testMultipleSharedObjects() throws TornadoExecutionPlanException {
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);
        IntArray d = new IntArray(numElements);

        a.init(10);
        b.init(20);

        // Create first task graph named "s0"
        TaskGraph tg1 = new TaskGraph("s0") //
                // Transfer arrays 'a' and 'b' to the device only on first execution
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                // Execute the add method (a + b = c)
                .task("t0", TestHello::add, a, b, c) //
                // Keep arrays 'a' and 'b' on the device memory for later use
                .persistOnDevice(a, b);

        // Create second task graph named "s1"
        TaskGraph tg2 = new TaskGraph("s1") //
                // Get arrays 'a' and 'b' from the first task graph (no new transfer needed)
                .consumeFromDevice(tg1.getTaskGraphName(), a, b) //
                // Execute the add method (a + b = d), creating separate output in 'd'
                .task("t1", TestHello::add, a, b, d) //
                // Transfer results back to host memory after execution
                .transferToHost(DataTransferMode.EVERY_EXECUTION, d);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(tg1.snapshot(), tg2.snapshot())) {
            // Execute the first graph (a + b = c)
            executionPlan.withGraph(0).execute();

            // Execute the second graph (a + b = d)
            executionPlan.withGraph(1).execute();

            // Verify results: for each element, check if value is 30
            for (int i = 0; i < a.getSize(); i++) {
                assertEquals(30, d.get(i)); // Expected: 10 + 20 = 30
            }
        }
    }

    @Test
    public void testMultipleSharedObjectsEmptyConsume() throws TornadoExecutionPlanException {
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);
        IntArray d = new IntArray(numElements);

        a.init(10);
        b.init(20);

        // Create first task graph named "s0"
        TaskGraph tg1 = new TaskGraph("s0") //
                // Transfer arrays 'a' and 'b' to the device only on first execution
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                // Execute the add method (a + b = c)
                .task("t0", TestHello::add, a, b, c) //
                // Keep arrays 'a' and 'b' on the device memory for later use
                .persistOnDevice(a, b);

        // Create second task graph named "s1"
        TaskGraph tg2 = new TaskGraph("s1") //
                // Get arrays 'a' and 'b' from the first task graph (no new transfer needed)
                .consumeFromDevice(a, b) //
                // Execute the add method (a + b = d), creating separate output in 'd'
                .task("t1", TestHello::add, a, b, d) //
                // Transfer results back to host memory after execution
                .transferToHost(DataTransferMode.EVERY_EXECUTION, d);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(tg1.snapshot(), tg2.snapshot())) {
            // Execute the first graph (a + b = c)
            executionPlan.withGraph(0).execute();

            // Execute the second graph (a + b = d)
            executionPlan.withGraph(1).execute();

            // Verify results: for each element, check if value is 30
            for (int i = 0; i < a.getSize(); i++) {
                assertEquals(30, d.get(i)); // Expected: 10 + 20 = 30
            }
        }
    }

    @Test
    public void testThreeTaskGraphsWithSharedBuffers() throws TornadoExecutionPlanException {
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);
        IntArray d = new IntArray(numElements);
        IntArray r = new IntArray(numElements);

        a.init(10);
        b.init(20);
        d.init(5);

        // Create first task graph named "s0"
        TaskGraph tg1 = new TaskGraph("s0") //
                // Transfer arrays 'a' and 'b' to the device only on first execution
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                // Execute the add method (a + b = c)
                .task("t0", TestHello::add, a, b, c) //
                // Keep arrays 'a' and 'b' on the device memory for later use
                .persistOnDevice(c);

        // Create second task graph named "s1"
        TaskGraph tg2 = new TaskGraph("s1") //
                // Get arrays 'a' and 'b' from the first task graph (no new transfer needed)
                .consumeFromDevice("s0", c) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, d) //
                // Execute the add method (a + b = d), creating separate output in 'd'
                .task("t1", TestHello::add, c, d, r) //
                // Transfer results back to host memory after execution
                .persistOnDevice(r);

        // Create third task graph named "s2"
        TaskGraph tg3 = new TaskGraph("s2") //
                // Get arrays 'a' and 'b' from the first task graph (no new transfer needed)
                .consumeFromDevice("s1", r) //
                // Execute the add method (a + b = d), creating separate output in 'd'
                .task("t1", TestHello::add, r, r, r) //
                // Transfer results back to host memory after execution
                .transferToHost(DataTransferMode.EVERY_EXECUTION, r);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(tg1.snapshot(), tg2.snapshot(), tg3.snapshot())) {
            // Execute the first graph (a + b = c)
            executionPlan.withGraph(0).execute();
            // Execute the second graph (a + b = d)
            executionPlan.withGraph(1).execute();
            // Execute the second graph (a + b = d)
            executionPlan.withGraph(2).execute();

            // Verify results: for each element, check if value is 30
            for (int i = 0; i < a.getSize(); i++) {
                assertEquals(70, r.get(i)); // Expected: 35 + 35 = 70
            }
        }
    }

    @Test
    public void testThreeTaskGraphsWithSharedBuffersEmptyConsume() throws TornadoExecutionPlanException {
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);
        IntArray d = new IntArray(numElements);
        IntArray r = new IntArray(numElements);

        a.init(10);
        b.init(20);
        d.init(5);

        // Create first task graph named "s0"
        TaskGraph tg1 = new TaskGraph("s0") //
                // Transfer arrays 'a' and 'b' to the device only on first execution
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                // Execute the add method (a + b = c)
                .task("t0", TestHello::add, a, b, c) //
                // Keep arrays 'a' and 'b' on the device memory for later use
                .persistOnDevice(c);

        // Create second task graph named "s1"
        TaskGraph tg2 = new TaskGraph("s1") //
                // Get arrays 'a' and 'b' from the first task graph (no new transfer needed)
                .consumeFromDevice(c) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, d) //
                // Execute the add method (a + b = d), creating separate output in 'd'
                .task("t1", TestHello::add, c, d, r) //
                // Transfer results back to host memory after execution
                .persistOnDevice(r);

        // Create third task graph named "s2"
        TaskGraph tg3 = new TaskGraph("s2") //
                // Get arrays 'a' and 'b' from the first task graph (no new transfer needed)
                .consumeFromDevice(r) //
                // Execute the add method (a + b = d), creating separate output in 'd'
                .task("t1", TestHello::add, r, r, r) //
                // Transfer results back to host memory after execution
                .transferToHost(DataTransferMode.EVERY_EXECUTION, r);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(tg1.snapshot(), tg2.snapshot(), tg3.snapshot())) {
            // Execute the first graph (a + b = c)
            executionPlan.withGraph(0).execute();
            // Execute the second graph (c + d = r)
            executionPlan.withGraph(1).execute();
            // Execute the second graph (r + r = r)
            TornadoExecutionResult executionResult = executionPlan.withGraph(2).execute();

            // Verify results: for each element, check if value is 30
            for (int i = 0; i < a.getSize(); i++) {
                assertEquals(70, r.get(i)); // Expected: 35 + 35 = 70
            }
        }
    }

    @Test
    public void testReusePersistingTaskGraph() throws TornadoExecutionPlanException {
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);

        a.init(10);
        b.init(20);

        // A single task graph that persists its own output on the device and is reused
        // several times. On reuse, the previously-executed task graph is the graph itself,
        // so updatePersistedObjectState() reads back what it stored on the prior run. If the
        // persisted objects were stored as a nested list, the reused run would surface an
        // ArrayList as a device object ("Unsupported type: ArrayList").
        TaskGraph tg = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("t0", TestHello::add, a, b, c) //
                .persistOnDevice(c) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(tg.snapshot())) {
            executionPlan.withMemoryLimit("1GB");
            for (int iteration = 0; iteration < 4; iteration++) {
                executionPlan.execute();
                for (int i = 0; i < numElements; i++) {
                    assertEquals(30, c.get(i)); // 10 + 20 = 30
                }
            }
        }
    }

    @Test
    public void testFourTaskGraphsWithPersistentBuffers() throws TornadoExecutionPlanException {
        int numElements = 10;

        // Create arrays for task graphs
        IntArray inputBuffer = new IntArray(numElements);
        IntArray intermediateBuffer1 = new IntArray(numElements);
        IntArray intermediateBuffer2 = new IntArray(numElements);
        IntArray outputBuffer = new IntArray(numElements);

        IntArray contextBuffer = new IntArray(numElements);

        inputBuffer.init(10);
        contextBuffer.init(2);

        // @formatter:off
        // First Task Graph: Initial Processing
        TaskGraph firstGraph = new TaskGraph("firstProcessing")
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, inputBuffer, contextBuffer)
                .task("initializeContext", TestSharedBuffers::initializeContext, contextBuffer, numElements)
                .task("processInitial", TestSharedBuffers::processBuffer, inputBuffer, intermediateBuffer1, contextBuffer, numElements)
                .persistOnDevice(intermediateBuffer1, contextBuffer);

        // Second Task Graph: Intermediate Processing
        TaskGraph secondGraph = new TaskGraph("intermediateProcessing")
                .consumeFromDevice(firstGraph.getTaskGraphName(), intermediateBuffer1, contextBuffer)
                .task("updateContext", TestSharedBuffers::updateContext, contextBuffer, numElements)
                .task("processIntermediate", TestSharedBuffers::processBuffer, intermediateBuffer1, intermediateBuffer2, contextBuffer, numElements)
                .persistOnDevice(intermediateBuffer2, contextBuffer);

        // Third Task Graph: Pre-Final Processing
        TaskGraph thirdGraph = new TaskGraph("preFinalProcessing")
                .consumeFromDevice(secondGraph.getTaskGraphName(), intermediateBuffer2, contextBuffer)
                .task("prepareOutput", TestSharedBuffers::prepareOutput, contextBuffer, numElements)
                .task("processPreFinal", TestSharedBuffers::processBuffer, intermediateBuffer2, outputBuffer, contextBuffer, numElements)
                .persistOnDevice(outputBuffer, contextBuffer);

        // Fourth Task Graph: Final Transfer
        TaskGraph fourthGraph = new TaskGraph("finalTransfer")
                .consumeFromDevice(thirdGraph.getTaskGraphName(), outputBuffer, contextBuffer)
                .task("finalizeContext", TestSharedBuffers::finalizeContext, contextBuffer, numElements)
                .task("empty", TestSharedBuffers::forcePropagate, outputBuffer)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, outputBuffer, contextBuffer);

        // @formatter:on
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(firstGraph.snapshot(), secondGraph.snapshot(), thirdGraph.snapshot(), fourthGraph.snapshot())) {

            // Execute each graph sequentially
            for (int graphIndex = 0; graphIndex < 4; graphIndex++) {
                executionPlan.withGraph(graphIndex).execute();
            }

            // Minimal verification
            boolean hasNonZeroOutput = false;
            for (int i = 0; i < numElements; i++) {
                if (outputBuffer.get(i) != 0) {
                    hasNonZeroOutput = true;
                }
            }

            assertTrue(hasNonZeroOutput, "Output array should have non-zero values");
        }
    }

    @Test
    public void testThreeTaskGraphsWithSharedContextBuffer() throws TornadoExecutionPlanException {
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);

        // This is the shared array that will be persisted and consumed across all task graphs
        IntArray sharedContext = new IntArray(numElements);

        a.init(10);
        b.init(20);
        sharedContext.init(1);

        // First task graph: initialize and use the context array
        TaskGraph tg1 = new TaskGraph("s0").transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b).task("t0", TestHello::add, a, b, c)
                // Persist both the result and the input arrays
                .persistOnDevice(c);

        // Second task graph: reuse the shared context array
        TaskGraph tg2 = new TaskGraph("s1")
                // Consume both the result and the context from the previous graph
                .consumeFromDevice("s0", c)
                // Modify the shared context (using updateContext from the failing test)
                .task("updateContext", TestSharedBuffers::updateContext, sharedContext, numElements)
                // Use the context in computation
                .task("addWithContext", TestSharedBuffers::processBuffer, c, c, sharedContext, numElements)
                // Persist both again for the next graph
                .persistOnDevice(c, sharedContext);

        // Third task graph: reuse the shared context array again
        TaskGraph tg3 = new TaskGraph("s2")
                // Consume both the result and the context from the previous graph
                .consumeFromDevice("s1", c, sharedContext)
                // Modify the context one more time
                .task("finalizeContext", TestSharedBuffers::finalizeContext, sharedContext, numElements)
                // Apply the context to the result
                .task("processWithFinalContext", TestSharedBuffers::processBuffer, c, c, sharedContext, numElements)
                // Add a force propagation operation to ensure proper transfer
                .task("forcePropagate", TestSharedBuffers::forcePropagate, c)
                // Transfer both back to the host
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c, sharedContext);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(tg1.snapshot(), tg2.snapshot(), tg3.snapshot())) {

            for (int i = 0; i < 5; i++) {
                executionPlan.withGraph(0).execute();

                // Execute the second graph
                executionPlan.withGraph(1).execute();

                // Execute the third graph
                executionPlan.withGraph(2).execute();
            }

            executionPlan.getTraceExecutionPlan();

            // Add assertions based on expected values
            boolean hasNonZeroOutput = false;
            for (int i = 0; i < numElements; i++) {
                if (c.get(i) != 0) {
                    hasNonZeroOutput = true;
                    break;
                }
            }

            assertTrue(hasNonZeroOutput, "Output array should have non-zero values");
        }
    }

    /**
     * An under-demand copy-out in a multi-graph plan touches only the graph that holds the object.
     *
     * <p>
     * {@code TornadoExecutionResult.transferToHost} is forwarded to every graph of the plan. A graph that
     * does not hold the requested object must ignore it: syncing its execution context instead copies
     * out all of its persisted buffers, overwriting their host copies and costing a full transfer.
     * </p>
     */
    @Test
    public void testUnderDemandCopyOutLeavesOtherGraphsAlone() throws TornadoExecutionPlanException {
        IntArray persisted = new IntArray(numElements);
        IntArray output = new IntArray(numElements);
        persisted.init(0);
        output.init(0);

        TaskGraph producer = new TaskGraph("producer") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, persisted) //
                .task("increment", TestSharedBuffers::incrementWithContext, new KernelContext(), persisted, numElements) //
                .persistOnDevice(persisted);

        TaskGraph consumer = new TaskGraph("consumer") //
                .consumeFromDevice("producer", persisted) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, output) //
                .task("addOne", TestSharedBuffers::addOneWithContext, new KernelContext(), persisted, output, numElements) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, output);

        WorkerGrid producerGrid = new WorkerGrid1D(numElements);
        producerGrid.setLocalWork(numElements, 1, 1);
        WorkerGrid consumerGrid = new WorkerGrid1D(numElements);
        consumerGrid.setLocalWork(numElements, 1, 1);
        GridScheduler gridScheduler = new GridScheduler("producer.increment", producerGrid);
        gridScheduler.addWorkerGrid("consumer.addOne", consumerGrid);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(producer.snapshot(), consumer.snapshot())) {
            TornadoExecutionResult result = plan.withGridScheduler(gridScheduler).execute();

            // The device copy of persisted is now 1. Its host copy must stay as set here, since
            // nothing requested it.
            persisted.init(-7);
            result.transferToHost(output);

            for (int i = 0; i < numElements; i++) {
                assertEquals(2, output.get(i));
                assertEquals(-7, persisted.get(i));
            }
        }
    }

    /**
     * A graph can copy out an object that it consumes from another graph and only reads: the host does
     * not have the value yet, because the other graph wrote it on the device.
     */
    @Test
    public void testCopyOutOfConsumedObjectThatIsOnlyRead() throws TornadoExecutionPlanException {
        copyOutConsumedObject(true);
    }

    /** As {@link #testCopyOutOfConsumedObjectThatIsOnlyRead()}, for an object that no task of the consumer uses. */
    @Test
    public void testCopyOutOfConsumedObjectThatNoTaskUses() throws TornadoExecutionPlanException {
        copyOutConsumedObject(false);
    }

    private void copyOutConsumedObject(boolean consumerReadsIt) throws TornadoExecutionPlanException {
        IntArray read = new IntArray(numElements);
        IntArray other = new IntArray(numElements);
        IntArray output = new IntArray(numElements);
        read.init(10);
        other.init(20);
        IntArray input = consumerReadsIt ? read : other;

        TaskGraph producer = new TaskGraph("producer") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, read, other) //
                .task("read", TestSharedBuffers::incrementWithContext, new KernelContext(), read, numElements) //
                .task("other", TestSharedBuffers::incrementWithContext, new KernelContext(), other, numElements) //
                .persistOnDevice(read, other);

        TaskGraph consumer = new TaskGraph("consumer") //
                .consumeFromDevice("producer", read, other) //
                .task("addOne", TestSharedBuffers::addOneWithContext, new KernelContext(), input, output, numElements) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, read, output);

        GridScheduler gridScheduler = new GridScheduler();
        for (String task : new String[] { "producer.read", "producer.other", "consumer.addOne" }) {
            WorkerGrid grid = new WorkerGrid1D(numElements);
            grid.setLocalWork(numElements, 1, 1);
            gridScheduler.addWorkerGrid(task, grid);
        }

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(producer.snapshot(), consumer.snapshot())) {
            plan.withGridScheduler(gridScheduler);
            for (int run = 1; run <= 3; run++) {
                plan.withGraph(0).execute();
                plan.withGraph(1).execute();
                for (int i = 0; i < numElements; i++) {
                    assertEquals(10 + run, read.get(i));
                    assertEquals((consumerReadsIt ? 11 : 21) + run, output.get(i));
                }
            }
        }
    }

    public static void addOne(KernelContext context, IntArray a) {
        int i = context.globalIdx;
        if (i < a.getSize()) {
            a.set(i, a.get(i) + 1);
        }
    }

    /**
     * A plan of three graphs chained with consumeFromDevice without a producer name, run with
     * {@code execute()} on the whole plan rather than graph by graph: each graph must see the
     * previous graph's result.
     */
    @Test
    public void testWholePlanExecuteChainsEmptyConsume() throws TornadoExecutionPlanException {
        IntArray a = new IntArray(numElements);
        a.init(0);

        TaskGraph g0 = new TaskGraph("g0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t", TestSharedBuffers::addOne, new KernelContext(), a) //
                .persistOnDevice(a);
        TaskGraph g1 = new TaskGraph("g1") //
                .consumeFromDevice(a) //
                .task("t", TestSharedBuffers::addOne, new KernelContext(), a) //
                .persistOnDevice(a);
        TaskGraph g2 = new TaskGraph("g2") //
                .consumeFromDevice(a) //
                .task("t", TestSharedBuffers::addOne, new KernelContext(), a) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a);

        WorkerGrid worker = new WorkerGrid1D(numElements);
        worker.setLocalWork(numElements, 1, 1);
        GridScheduler scheduler = new GridScheduler();
        scheduler.addWorkerGrid("g0.t", worker);
        scheduler.addWorkerGrid("g1.t", worker);
        scheduler.addWorkerGrid("g2.t", worker);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(g0.snapshot(), g1.snapshot(), g2.snapshot())) {
            executionPlan.withGridScheduler(scheduler).execute();

            for (int i = 0; i < a.getSize(); i++) {
                assertEquals(3, a.get(i));
            }
        }
    }
}
