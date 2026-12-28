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
package uk.ac.manchester.tornado.drivers.neuron;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import uk.ac.manchester.tornado.api.TornadoDeviceContext;
import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.memory.TornadoMemoryProvider;
import uk.ac.manchester.tornado.api.options.RuntimeFlags;
import uk.ac.manchester.tornado.runtime.EmptyEvent;
import uk.ac.manchester.tornado.runtime.TornadoCoreRuntime;

/** The state of one NeuronCore: the code installed on it and the latest commands. */
public final class NeuronDeviceContext implements TornadoDeviceContext {

    /** Events kept for the profiler before the oldest are forgotten. */
    private static final int EVENT_WINDOW = 4096;

    private record CodeKey(long executionPlanId, String taskId, String method) {
    }

    private final NeuronTargetDevice device;
    private final Map<CodeKey, NeuronInstalledCode> code = new ConcurrentHashMap<>();
    private final Set<Long> plans = ConcurrentHashMap.newKeySet();
    private final Set<Long> resetPlans = ConcurrentHashMap.newKeySet();
    private final NeuronEvent[] events = new NeuronEvent[EVENT_WINDOW];
    private int nextEvent;

    NeuronDeviceContext(NeuronTargetDevice device) {
        this.device = device;
    }

    /** Runs {@code command}, one at a time on this core, and returns the id of its event. */
    public int run(String name, Runnable command) {
        return run(name, System.nanoTime(), command);
    }

    private synchronized int run(String name, long queued, Runnable command) {
        long start = System.nanoTime();
        command.run();
        int id = nextEvent;
        events[id % EVENT_WINDOW] = new NeuronEvent(name, queued, start, System.nanoTime());
        nextEvent = (nextEvent + 1) & Integer.MAX_VALUE;
        return id;
    }

    public synchronized Event event(int id) {
        return id < 0 || events[id % EVENT_WINDOW] == null ? new EmptyEvent() : events[id % EVENT_WINDOW];
    }

    public synchronized int lastEvent() {
        return nextEvent - 1;
    }

    public void install(long executionPlanId, String taskId, String method, NeuronInstalledCode installed) {
        plans.add(executionPlanId);
        var previous = code.put(new CodeKey(executionPlanId, taskId, method), installed);
        if (previous != null) {
            previous.invalidate();
        }
    }

    public NeuronInstalledCode installed(long executionPlanId, String taskId, String method) {
        var installed = code.get(new CodeKey(executionPlanId, taskId, method));
        return installed != null && installed.isValid() ? installed : null;
    }

    @Override
    public NeuronTargetDevice getDevice() {
        return device;
    }

    @Override
    public TornadoMemoryProvider getMemoryManager() {
        return RuntimeFlags.DEVICE_MEMORY::get;
    }

    @Override
    public boolean wasReset(long executionPlanId) {
        return resetPlans.contains(executionPlanId);
    }

    @Override
    public void reset(long executionPlanId) {
        code.entrySet().removeIf(entry -> {
            if (entry.getKey().executionPlanId() != executionPlanId) {
                return false;
            }
            entry.getValue().invalidate();
            return true;
        });
        plans.remove(executionPlanId);
        resetPlans.add(executionPlanId);
    }

    @Override
    public void setResetToFalse(long executionPlanId) {
        resetPlans.remove(executionPlanId);
    }

    @Override
    public boolean isFP64Supported() {
        return false;
    }

    @Override
    public boolean isCached(long executionPlanId, String methodName, SchedulableTask task) {
        return installed(executionPlanId, task.getId(), methodName) != null;
    }

    @Override
    public int getDeviceIndex() {
        return device.core();
    }

    @Override
    public int getDevicePlatform() {
        return 0;
    }

    @Override
    public String getDeviceName() {
        return "neuron-0-" + device.core();
    }

    @Override
    public int getDriverIndex() {
        return TornadoCoreRuntime.getTornadoRuntime().getBackendIndex(NeuronBackendImpl.class);
    }

    @Override
    public Set<Long> getRegisteredPlanIds() {
        return plans;
    }
}
