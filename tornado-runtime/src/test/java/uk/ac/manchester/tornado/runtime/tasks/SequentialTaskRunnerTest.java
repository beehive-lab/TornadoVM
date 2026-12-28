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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Method;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.common.TaskPackage;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task20;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;

public class SequentialTaskRunnerTest {

    private static final IllegalStateException FAILURE = new IllegalStateException("kernel");

    private static void increment(int[] data) {
        data[0]++;
    }

    static void fail(int[] data) {
        throw FAILURE;
    }

    @Test
    public void runsEveryTaskInOrder() {
        int[] data = { 1 };
        TaskPackage add = new TaskPackage("t0", SequentialTaskRunnerTest::increment, data);
        TaskPackage scale = new TaskPackage("t1", (int[] a, Integer factor) -> a[0] *= factor, data, 10);
        SequentialTaskRunner.run(List.of(add, scale));
        assertEquals(20, data[0]);
    }

    @Test
    public void passesTwentyArgumentsInOrder() {
        int[] seen = new int[20];
        Task20<Integer, Integer, Integer, Integer, Integer, Integer, Integer, Integer, Integer, Integer, Integer, Integer, Integer, Integer, Integer, Integer, Integer, Integer, Integer, Integer> kernel = ( //
                a, b, c, d, e, f, g, h, i, j, k, l, m, n, o, p, q, r, s, t) -> {
            Integer[] all = { a, b, c, d, e, f, g, h, i, j, k, l, m, n, o, p, q, r, s, t };
            for (int x = 0; x < all.length; x++) {
                seen[x] = all[x];
            }
        };
        SequentialTaskRunner.run(List.of(new TaskPackage("t0", kernel, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20)));
        assertArrayEquals(IntStream.rangeClosed(1, 20).toArray(), seen);
    }

    @Test
    public void aFailingMethodTaskKeepsItsCause() throws NoSuchMethodException {
        Method method = SequentialTaskRunnerTest.class.getDeclaredMethod("fail", int[].class);
        List<TaskPackage> tasks = List.of(TaskPackage.createPackage("t0", method, new int[1]));
        TornadoRuntimeException failure = assertThrows(TornadoRuntimeException.class, () -> SequentialTaskRunner.run(tasks));
        assertSame(FAILURE, failure.getCause());
    }
}
