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
package uk.ac.manchester.tornado.coreai;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import uk.ac.manchester.tornado.coreai.provider.CoreAINativeLib;

/**
 * A function of a Core AI model loaded by {@link CoreAI#load(String, CoreAIOptions)}, with the arrays a
 * task passes to it. It can be used by any number of tasks and execution plans, also from several
 * threads: its runs are encoded one at a time, and a run on the CPU or the Neural Engine is over once it
 * is encoded. Load the model once per plan to overlap such runs. {@link #close()} it after the last plan
 * that uses it is closed.
 */
public final class CoreAIModel implements AutoCloseable {

    /** What a model does with an array. */
    public enum Role {
        INPUT,
        /** Read and updated by every run: a KV cache, say. */
        STATE,
        OUTPUT
    }

    /** An input, state or output of a model. */
    public record Feature(Role role, String name, CoreAIDataType dataType, long[] shape) {

        /** The number of elements of the array. */
        public long elements() {
            return Arrays.stream(shape).reduce(1, (a, b) -> a * b);
        }

        @Override
        public String toString() {
            return name + ":" + dataType.name().toLowerCase() + Arrays.toString(shape);
        }
    }

    private final String path;
    private final CoreAIOptions options;
    private final List<Feature> features;
    private final int[] order;
    private final boolean queued;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private long handle;

    /**
     * A loaded model. {@code described} are its features as the native library orders them,
     * {@code handle} its model there.
     */
    public CoreAIModel(String path, CoreAIOptions options, List<Feature> described, boolean queued, long handle) {
        this.path = path;
        this.options = options;
        this.queued = queued;
        this.handle = handle;
        List<Feature> ordered = new ArrayList<>();
        addInOrder(ordered, described, Role.INPUT, options.getInputs());
        addInOrder(ordered, described, Role.STATE, options.getStates());
        addInOrder(ordered, described, Role.OUTPUT, options.getOutputs());
        this.features = List.copyOf(ordered);
        this.order = described.stream().mapToInt(ordered::indexOf).toArray();
    }

    private void addInOrder(List<Feature> ordered, List<Feature> described, Role role, List<String> names) {
        List<Feature> own = described.stream().filter(f -> f.role() == role).toList();
        if (names.isEmpty()) {
            ordered.addAll(own);
            return;
        }
        List<String> known = own.stream().map(Feature::name).toList();
        if (names.size() != known.size() || !names.containsAll(known)) {
            throw new IllegalArgumentException("Core AI model " + path + " has the " + role.name().toLowerCase() + "s " + known + ", not " + names);
        }
        names.forEach(name -> ordered.add(own.get(known.indexOf(name))));
    }

    /** The path the model was loaded from. */
    public String getPath() {
        return path;
    }

    public CoreAIOptions getOptions() {
        return options;
    }

    /** The arrays a task passes, in order: the inputs, then the states, then the outputs. */
    public List<Feature> getFeatures() {
        return features;
    }

    /** The inputs, in the order a task passes them. */
    public List<Feature> getInputs() {
        return withRole(Role.INPUT);
    }

    /** The states, in the order a task passes them, after the inputs. */
    public List<Feature> getStates() {
        return withRole(Role.STATE);
    }

    /** The outputs, in the order a task passes them, after the inputs and states. */
    public List<Feature> getOutputs() {
        return withRole(Role.OUTPUT);
    }

    private List<Feature> withRole(Role role) {
        return features.stream().filter(f -> f.role() == role).toList();
    }

    /**
     * Whether a task only queues the model on the GPU, between the kernels before and after it. If not,
     * the host waits for the kernels before the task, and for the model itself: Core AI does not order
     * its work on the CPU and the Neural Engine with the kernels.
     */
    public boolean isQueued() {
        return queued;
    }

    /** For each feature in the order of the native library, its position among a task's arrays. */
    public int[] nativeOrder() {
        return order.clone();
    }

    /** Uses the native model, which stays open meanwhile; fails once the model is closed. */
    public void withHandle(java.util.function.LongConsumer use) {
        lock.readLock().lock();
        try {
            if (handle == 0) {
                throw new IllegalStateException("Core AI model " + path + " is closed");
            }
            use.accept(handle);
        } finally {
            lock.readLock().unlock();
        }
    }

    public boolean isClosed() {
        lock.readLock().lock();
        try {
            return handle == 0;
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Releases the model. */
    @Override
    public void close() {
        lock.writeLock().lock();
        try {
            if (handle != 0) {
                CoreAINativeLib.releaseModel(handle);
                handle = 0;
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public String toString() {
        return "CoreAIModel[" + path + ", inputs=" + getInputs() + ", states=" + getStates() + ", outputs=" + getOutputs() + ", " + options.getComputeUnit() + (queued ? ", queued" : "") + "]";
    }
}
