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

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;

/**
 * The first use of a device. Creating its context takes the driver tens of milliseconds or more, in
 * which the thread that needs it would only wait. The kernels of the execution plan have to be compiled
 * next, and most of that work does not need the device: so the device loads on another thread, and this
 * one compiles until it is ready.
 */
final class DeviceStart {

    private DeviceStart() {
    }

    /**
     * Returns when {@code device} is loaded, or could not be: the caller loads it again, which returns at
     * once in the first case and reports the reason in the second.
     *
     * @param device
     *     the device to load
     * @param executionPlanId
     *     the execution plan that needs it
     * @param tasks
     *     the tasks that will run on it, those that run first at the front
     */
    static void load(TornadoXPUDevice device, long executionPlanId, List<SchedulableTask> tasks) {
        Thread loader = Thread.ofPlatform().daemon().name("tornado-device-load").start(() -> {
            try {
                device.ensureLoaded(executionPlanId);
            } catch (RuntimeException | Error e) {
                // the caller finds the same error
            }
        });
        // One task per method: the others mostly reuse its code, and the compiler decides which
        // scalar arguments to share code across by the values it sees, in the order of the launches.
        Set<Method> compiled = new HashSet<>();
        for (SchedulableTask task : tasks) {
            if (!loader.isAlive()) {
                return;
            }
            if (task instanceof CompilableTask compilable && compiled.add(compilable.getMethod())) {
                device.compileAhead(task);
            }
        }
        try {
            loader.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // the caller waits for the device in any case
        }
    }
}
