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
package uk.ac.manchester.tornado.runtime.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;

import org.junit.jupiter.api.Test;

public class RecordedTasksTest {

    private static void record(RecordedTasks tasks, int id, int numArgs) {
        tasks.beginTask(id, id, numArgs);
        for (int i = 0; i < numArgs; i++) {
            if (i % 2 == 0) {
                tasks.loadReference(i);
            } else {
                tasks.loadPrimitive(i);
            }
        }
        tasks.launch();
    }

    private static void assertTask(ByteBuffer code, int id, int numArgs) {
        assertEquals(TornadoGraphBitcodes.CONTEXT.index(), code.get());
        assertEquals(id, code.getInt());
        assertEquals(id, code.getInt());
        assertEquals(TornadoGraphBitcodes.ARG_LIST.index(), code.get());
        assertEquals(numArgs, code.getInt());
        for (int i = 0; i < numArgs; i++) {
            assertEquals((i % 2 == 0 ? TornadoGraphBitcodes.LOAD_REF : TornadoGraphBitcodes.LOAD_PRIM).index(), code.get());
            assertEquals(i, code.getInt());
        }
        assertEquals(TornadoGraphBitcodes.LAUNCH.index(), code.get());
    }

    /** 1000 tasks of 10 arguments need far more than the initial capacity. */
    @Test
    public void growsWithTheNumberOfTasks() {
        RecordedTasks tasks = new RecordedTasks();
        for (int id = 0; id < 1000; id++) {
            record(tasks, id, 10);
        }
        ByteBuffer code = tasks.toRead();
        for (int id = 0; id < 1000; id++) {
            assertTask(code, id, 10);
        }
        assertEquals(0, code.remaining());
    }

    @Test
    public void aSnapshotReadsTheSameTasks() {
        RecordedTasks tasks = new RecordedTasks();
        record(tasks, 0, 3);
        ByteBuffer code = tasks.snapshot().toRead();
        assertTask(code, 0, 3);
        assertEquals(0, code.remaining());
    }
}
