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
package uk.ac.manchester.tornado.coreml;

import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.coreml.provider.CoreMLRuntime;

/**
 * The state buffers of a stateful Core ML model (macOS 15 or newer), such as the KV cache of a
 * language model. Core ML owns the buffers and keeps them from one prediction to the next. Create one
 * per independent sequence with {@link CoreMLModel#newState()} and pass it to {@code CoreML::predict}
 * in place of the model. The buffers start as zeros. {@link #close()} the state after the last plan
 * that uses it is closed, and before its model.
 */
public final class CoreMLState implements AutoCloseable {

    private final CoreMLModel model;
    private volatile long handle;

    /** A state of {@code model}; {@code handle} is the retained {@code MLState}. */
    public CoreMLState(CoreMLModel model, long handle) {
        this.model = model;
        this.handle = handle;
    }

    public CoreMLModel getModel() {
        return model;
    }

    /** Sets every state buffer back to zeros, after the prediction that is using it, if any. */
    public void reset() {
        synchronized (model) {
            // Waiting gives up the monitor, so look at the handle only afterwards
            CoreMLRuntime.awaitIdle(model);
            long old = nativeHandle();
            handle = CoreMLRuntime.newStateHandle(model);
            CoreMLRuntime.release(old);
        }
    }

    /** Copies the state buffer {@code name} into a host array, after the prediction that is using it, if any. */
    public void read(String name, TornadoNativeArray destination) {
        CoreMLRuntime.copyState(this, name, destination, false);
    }

    /** Copies a host array into the state buffer {@code name}, after the prediction that is using it, if any. */
    public void write(String name, TornadoNativeArray source) {
        CoreMLRuntime.copyState(this, name, source, true);
    }

    /** The {@code MLState}; fails once the state is closed. */
    public long nativeHandle() {
        long h = handle;
        if (h == 0) {
            throw new IllegalStateException("Core ML state of " + model.getPath() + " is closed");
        }
        return h;
    }

    public boolean isClosed() {
        return handle == 0;
    }

    /** Releases the state buffers, after the prediction that is using them, if any. */
    @Override
    public void close() {
        synchronized (model) {
            if (handle != 0) {
                CoreMLRuntime.awaitIdle(model);
                CoreMLRuntime.release(handle);
                handle = 0;
            }
        }
    }

    @Override
    public String toString() {
        return "CoreMLState[" + model.getPath() + ", " + model.getStates() + "]";
    }
}
