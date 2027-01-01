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
package uk.ac.manchester.tornado.unittests.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * A task-graph that uploads and persists an array none of its own tasks use, for a later graph of
 * the plan to consume. The array has to reach the device all the same.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.api.TestPersistUnusedArray
 * </code>
 */
public class TestPersistUnusedArray extends TornadoTestBase {

    private static final int SIZE = 1024;

    public static void addOne(KernelContext context, IntArray in, IntArray out) {
        int i = context.globalIdx;
        out.set(i, in.get(i) + 1);
    }

    private static GridScheduler scheduler(String... taskNames) {
        GridScheduler scheduler = new GridScheduler();
        for (String taskName : taskNames) {
            scheduler.addWorkerGrid(taskName, new WorkerGrid1D(SIZE));
        }
        return scheduler;
    }

    /** Loads {@code unused} for another graph, next to a task that works on other arrays. */
    private static TaskGraph loader(int mode, IntArray unused) {
        IntArray in = new IntArray(SIZE);
        IntArray out = new IntArray(SIZE);
        return new TaskGraph("loader") //
                .transferToDevice(mode, in, unused) //
                .task("work", TestPersistUnusedArray::addOne, new KernelContext(), in, out) //
                .persistOnDevice(unused);
    }

    private static TaskGraph consumer(String producer, IntArray consumed, IntArray result) {
        return new TaskGraph("consumer") //
                .consumeFromDevice(producer, consumed) //
                .task("read", TestPersistUnusedArray::addOne, new KernelContext(), consumed, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);
    }

    private static void assertAll(int expected, IntArray result) {
        for (int i = 0; i < SIZE; i++) {
            assertEquals(expected, result.get(i));
        }
    }

    /** The array is uploaded by the first run of its graph, and only by that one. */
    @Test
    public void testFirstExecution() throws TornadoExecutionPlanException {
        IntArray unused = new IntArray(SIZE);
        IntArray result = new IntArray(SIZE);
        unused.init(41);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(loader(DataTransferMode.FIRST_EXECUTION, unused).snapshot(), consumer("loader", unused, result).snapshot())) {
            plan.withGridScheduler(scheduler("loader.work", "consumer.read"));
            plan.withGraph(0).execute();
            plan.withGraph(1).execute();
            assertAll(42, result);

            unused.init(7);
            plan.withGraph(0).execute();
            plan.withGraph(1).execute();
            assertAll(42, result);
        }
    }

    /** The array is uploaded again by every run of its graph. */
    @Test
    public void testEveryExecution() throws TornadoExecutionPlanException {
        IntArray unused = new IntArray(SIZE);
        IntArray result = new IntArray(SIZE);
        unused.init(41);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(loader(DataTransferMode.EVERY_EXECUTION, unused).snapshot(), consumer("loader", unused, result).snapshot())) {
            plan.withGridScheduler(scheduler("loader.work", "consumer.read"));
            plan.withGraph(0).execute();
            plan.withGraph(1).execute();
            assertAll(42, result);

            unused.init(7);
            plan.withGraph(0).execute();
            plan.withGraph(1).execute();
            assertAll(8, result);
        }
    }

    /** A graph between the two consumes the array and persists it again, without using it either. */
    @Test
    public void testPassedOnByAGraphThatDoesNotUseIt() throws TornadoExecutionPlanException {
        IntArray unused = new IntArray(SIZE);
        IntArray in = new IntArray(SIZE);
        IntArray out = new IntArray(SIZE);
        IntArray result = new IntArray(SIZE);
        unused.init(41);

        TaskGraph relay = new TaskGraph("relay") //
                .consumeFromDevice("loader", unused) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, in) //
                .task("work", TestPersistUnusedArray::addOne, new KernelContext(), in, out) //
                .persistOnDevice(unused);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(loader(DataTransferMode.FIRST_EXECUTION, unused).snapshot(), relay.snapshot(), consumer("relay", unused, result).snapshot())) {
            plan.withGridScheduler(scheduler("loader.work", "relay.work", "consumer.read"));
            plan.withGraph(0).execute();
            plan.withGraph(1).execute();
            plan.withGraph(2).execute();
            assertAll(42, result);
        }
    }
}
