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
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.tasks.meta.ScheduleContext;

/** Compiling while a device loads. */
public class DeviceStartTest {

    private static final Duration LIMIT = Duration.ofSeconds(30);

    private static void first(int[] data) {
    }

    private static void second(int[] data) {
    }

    private static TornadoXPUDevice device(Runnable ensureLoaded, Consumer<SchedulableTask> compileAhead) {
        return (TornadoXPUDevice) Proxy.newProxyInstance(DeviceStartTest.class.getClassLoader(), new Class<?>[] { TornadoXPUDevice.class }, (proxy, method, args) -> {
            switch (method.getName()) {
                case "ensureLoaded" -> ensureLoaded.run();
                case "compileAhead" -> compileAhead.accept((SchedulableTask) args[0]);
                default -> throw new UnsupportedOperationException(method.getName());
            }
            return null;
        });
    }

    private static List<SchedulableTask> tasks(String... methods) throws NoSuchMethodException {
        ScheduleContext graph = new ScheduleContext("s0");
        List<SchedulableTask> tasks = new ArrayList<>();
        for (String method : methods) {
            tasks.add(new CompilableTask(graph, "t" + tasks.size(), DeviceStartTest.class.getDeclaredMethod(method, int[].class), new int[1]));
        }
        return tasks;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    public void compilesEveryMethodOnceWhileTheDeviceLoads() throws NoSuchMethodException {
        List<SchedulableTask> tasks = tasks("first", "first", "second");
        List<SchedulableTask> compiled = new ArrayList<>();
        CountDownLatch bothCompiled = new CountDownLatch(2);
        TornadoXPUDevice device = device(() -> await(bothCompiled), task -> {
            compiled.add(task);
            bothCompiled.countDown();
        });
        assertTimeoutPreemptively(LIMIT, () -> DeviceStart.load(device, 0, tasks));
        assertEquals(List.of(tasks.get(0), tasks.get(2)), compiled);
    }

    @Test
    public void stopsCompilingOnceTheDeviceIsLoaded() throws NoSuchMethodException {
        List<SchedulableTask> tasks = tasks("first", "second");
        List<SchedulableTask> compiled = new ArrayList<>();
        AtomicReference<Thread> loader = new AtomicReference<>();
        CountDownLatch compiling = new CountDownLatch(1);
        TornadoXPUDevice device = device(() -> {
            loader.set(Thread.currentThread());
            await(compiling);
        }, task -> {
            compiled.add(task);
            while (loader.get() == null) {
                Thread.onSpinWait();
            }
            compiling.countDown();
            try {
                loader.get().join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        assertTimeoutPreemptively(LIMIT, () -> DeviceStart.load(device, 0, tasks));
        assertEquals(List.of(tasks.get(0)), compiled);
    }

    @Test
    public void leavesTheErrorOfADeviceThatDoesNotLoadToTheCaller() {
        TornadoXPUDevice device = device(() -> {
            throw new IllegalStateException("no device");
        }, task -> {
        });
        assertTimeoutPreemptively(LIMIT, () -> DeviceStart.load(device, 0, List.of()));
    }
}
