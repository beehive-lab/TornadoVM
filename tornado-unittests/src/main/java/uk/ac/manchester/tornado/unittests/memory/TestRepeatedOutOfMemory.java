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
package uk.ac.manchester.tornado.unittests.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.exceptions.TornadoOutOfMemoryException;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * An execution that runs out of device memory must leave the plan able to run again. The buffer
 * whose allocation failed used to stay attached to its object, so the next execution reused it
 * and copied data into a buffer with no device memory, which crashed the JVM.
 *
 * <p>
 * How to run (the budget is what makes the test meaningful):
 *
 * <code>
 * tornado-test -V -J"-Dtornado.device.memory=1GB" uk.ac.manchester.tornado.unittests.memory.TestRepeatedOutOfMemory
 * </code>
 */
public class TestRepeatedOutOfMemory extends TornadoTestBase {

    private static final int LARGE = 100 * 1024 * 1024; // 400 MB a buffer: three do not fit in 1 GB
    private static final int SMALL = 1024 * 1024;
    private static final int LOCAL_SIZE = 256;

    public static void add(KernelContext context, IntArray a, IntArray b, IntArray c) {
        int id = context.globalIdx;
        if (id < c.getSize()) {
            c.set(id, a.get(id) + b.get(id));
        }
    }

    private static TornadoExecutionPlan newPlan(String name, IntArray a, IntArray b, IntArray c) {
        KernelContext context = new KernelContext();
        TaskGraph graph = new TaskGraph(name) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("t0", TestRepeatedOutOfMemory::add, context, a, b, c) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        WorkerGrid worker = new WorkerGrid1D(c.getSize());
        worker.setLocalWork(LOCAL_SIZE, 1, 1);
        GridScheduler gridScheduler = new GridScheduler(name + ".t0", worker);
        return new TornadoExecutionPlan(graph.snapshot()).withGridScheduler(gridScheduler);
    }

    @Test
    public void testOutOfMemoryOnEveryExecution() throws TornadoExecutionPlanException {
        IntArray a = new IntArray(LARGE);
        IntArray b = new IntArray(LARGE);
        IntArray c = new IntArray(LARGE);
        a.init(1);
        b.init(2);
        try (TornadoExecutionPlan plan = newPlan("oom", a, b, c)) {
            for (int run = 0; run < 3; run++) {
                assertThrows(TornadoOutOfMemoryException.class, plan::execute, "execution " + run);
            }
        }

        // The device is still usable once the plan that ran out of memory is closed.
        IntArray x = new IntArray(SMALL);
        IntArray y = new IntArray(SMALL);
        IntArray z = new IntArray(SMALL);
        x.init(3);
        y.init(4);
        try (TornadoExecutionPlan plan = newPlan("fits", x, y, z)) {
            plan.execute();
        }
        for (int i = 0; i < z.getSize(); i++) {
            assertEquals(7, z.get(i), "element " + i);
        }
    }
}
