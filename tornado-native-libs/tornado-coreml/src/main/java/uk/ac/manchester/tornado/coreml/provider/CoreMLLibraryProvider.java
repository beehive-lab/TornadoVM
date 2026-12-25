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
package uk.ac.manchester.tornado.coreml.provider;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoLibraryTaskNotSupported;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.options.LibraryFlags;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.coreml.CoreML;
import uk.ac.manchester.tornado.coreml.CoreMLDataType;
import uk.ac.manchester.tornado.coreml.CoreMLModel;
import uk.ac.manchester.tornado.coreml.CoreMLModel.Feature;
import uk.ac.manchester.tornado.coreml.CoreMLState;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryInvocation;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;

/**
 * {@link TornadoLibraryProvider} for Apple Core ML. Discovered by the TornadoVM runtime through
 * {@link java.util.ServiceLoader}.
 *
 * <p>
 * A Core ML task is one prediction of a whole model, which Core ML schedules on the CPU, the GPU and
 * the Neural Engine itself. The task's arrays are the model's inputs and outputs, read and written in
 * place in TornadoVM's shared-storage Metal buffers ({@link CoreMLRuntime}). The kernels queued before
 * the task are finished first. A {@code predict} task returns when the prediction is done, so the
 * kernels after it see its outputs; a {@code predictAsync} task returns at once, and its outputs are
 * ready after an {@code await} task on them.
 * </p>
 */
public final class CoreMLLibraryProvider implements TornadoLibraryProvider {

    /** Bindings kept per plan before they are all dropped; one per distinct set of buffers of a model. */
    private static final int MAX_BINDINGS = 64;

    /** Set by the Metal backend's {@code -Dtornado.mlx.async=true}: the queue is then flushed, not finished, before a library task. */
    private static final boolean ASYNC_LIBRARY_DISPATCH = LibraryFlags.MLX_ASYNC.get();

    private static final AtomicLong PREDICTIONS = new AtomicLong();

    /** The Core ML objects of one execution plan on one device. */
    static final class Session implements LibraryContext {
        private final Map<CoreMLRuntime.BindingKey, CoreMLRuntime.Binding> bindings = new HashMap<>();
        private final List<CoreMLRuntime.Pending> pending = new ArrayList<>();

        synchronized void predict(CoreMLRuntime.Call call, boolean async) {
            for (CoreMLRuntime.Pending running : pending) {
                if (running.call().conflictsWith(call)) {
                    throw new TornadoRuntimeException("[ERROR] Core ML " + call.model().getPath() + " uses arrays of a prediction of " + running.call().model().getPath()
                            + " that was started with CoreML::predictAsync and not awaited: add a CoreML::await task on its outputs");
                }
            }
            long pool = ObjC.poolPush();
            try {
                CoreMLRuntime.BindingKey key = new CoreMLRuntime.BindingKey(call.model(), call.addresses(), call.types(), call.sizes());
                CoreMLRuntime.Binding binding = bindings.get(key);
                if (binding == null) {
                    if (bindings.size() >= MAX_BINDINGS && pending.isEmpty()) {
                        releaseBindings();
                    }
                    binding = CoreMLRuntime.bind(call.model(), call.types(), call.addresses());
                    bindings.put(key, binding);
                }
                // An MLModel must be used by one thread at a time, and plans can share a model. close()
                // takes the same lock, so it waits for a running prediction.
                synchronized (call.model()) {
                    if (async) {
                        pending.add(CoreMLRuntime.start(call, binding));
                    } else {
                        CoreMLRuntime.predict(call, binding);
                    }
                }
            } finally {
                ObjC.poolPop(pool);
            }
        }

        /** Finishes the predictions that write these arrays, each once. */
        synchronized void await(long[] addresses, long[] bytes) {
            List<CoreMLRuntime.Pending> awaited = new ArrayList<>();
            for (int i = 0; i < addresses.length; i++) {
                boolean found = false;
                for (CoreMLRuntime.Pending running : pending) {
                    if (running.call().writes(addresses[i], bytes[i])) {
                        found = true;
                        if (!awaited.contains(running)) {
                            awaited.add(running);
                        }
                    }
                }
                if (!found) {
                    throw new TornadoRuntimeException("[ERROR] CoreML::await: argument " + i + " is not an output of a prediction started with CoreML::predictAsync, or was already awaited");
                }
            }
            pending.removeAll(awaited);
            RuntimeException failure = null;
            for (CoreMLRuntime.Pending prediction : awaited) {
                try {
                    prediction.finish();
                } catch (RuntimeException e) {
                    if (failure == null) {
                        failure = e;
                    } else {
                        failure.addSuppressed(e);
                    }
                }
            }
            if (failure != null) {
                throw failure;
            }
        }

        /** Waits for the predictions nobody awaited, which still use the plan's buffers, and releases everything. */
        synchronized void close() {
            for (CoreMLRuntime.Pending prediction : pending) {
                String error = prediction.abandon();
                System.err.println("[TornadoVM-CoreML] a prediction of " + prediction.call().model().getPath() + " started with CoreML::predictAsync was never awaited"
                        + (error == null ? "" : ", and failed: " + error));
            }
            pending.clear();
            releaseBindings();
        }

        private void releaseBindings() {
            bindings.values().forEach(CoreMLRuntime.Binding::release);
            bindings.clear();
        }
    }

    /** Whether Core ML can be used on this host. */
    public static boolean isAvailable() {
        return CoreMLRuntime.isAvailable();
    }

    /** How many Core ML predictions ran as library tasks, since start-up. */
    public static long predictions() {
        return PREDICTIONS.get();
    }

    /** How many outputs Core ML wrote straight into their TornadoVM buffers, since start-up. */
    public static long inPlaceOutputs() {
        return CoreMLRuntime.inPlaceOutputs();
    }

    /** How many outputs were copied into their TornadoVM buffers after the prediction, since start-up. */
    public static long copiedOutputs() {
        return CoreMLRuntime.copiedOutputs();
    }

    @Override
    public String libraryName() {
        return CoreML.LIBRARY_NAME;
    }

    @Override
    public boolean canHandle(TornadoXPUDevice device) {
        return device.getTornadoVMBackend() == TornadoVMBackendType.METAL && isAvailable();
    }

    @Override
    public LibraryContext createContext(TornadoXPUDevice device, long executionPlanId) {
        if (!isAvailable()) {
            throw new TornadoLibraryTaskNotSupported("Core ML (macOS 13 or newer) is not available on this host");
        }
        return new Session();
    }

    @Override
    public void destroyContext(LibraryContext context) {
        if (context instanceof Session session) {
            session.close();
        }
    }

    @Override
    public void prepare(LibraryTaskDescriptor descriptor, LibraryContext context) {
        if (CoreML.AWAIT.equals(descriptor.getFunctionName())) {
            return;
        }
        CoreMLModel model = modelOf(descriptor.getTuning());
        Object[] parameters = descriptor.getParameters();
        checkArguments(model, parameters.length, parameters);
    }

    @Override
    public void dispatch(String functionName, LibraryInvocation invocation) {
        boolean await = CoreML.AWAIT.equals(functionName);
        boolean async = CoreML.PREDICT_ASYNC.equals(functionName);
        if (!await && !async && !CoreML.PREDICT.equals(functionName)) {
            throw new TornadoRuntimeException("[ERROR] Unknown Core ML function: " + functionName);
        }
        if (invocation.isCapturing()) {
            throw new TornadoLibraryTaskNotSupported("Core ML predictions run on the host and cannot be captured");
        }
        int numArgs = invocation.getNumArgs();
        Object[] arrays = new Object[numArgs];
        long[] addresses = new long[numArgs];
        long[] sizes = new long[numArgs];
        for (int i = 0; i < numArgs; i++) {
            if (!invocation.isReference(i) || !(invocation.getArg(i) instanceof TornadoNativeArray array)) {
                throw new TornadoRuntimeException("[ERROR] " + functionName + ": argument " + i + " is not a TornadoVM array");
            }
            arrays[i] = array;
            addresses[i] = invocation.getDevicePointer(i);
            sizes[i] = array.getSizeLong();
        }
        Session session = (Session) invocation.getContext();
        if (await) {
            // The kernels queued since the prediction started run while the host waits for Core ML.
            if (invocation.getDevice() instanceof TornadoNativeStreamSupport streams) {
                streams.getNativeStream(invocation.getExecutionPlanId());
            }
            long[] bytes = new long[numArgs];
            for (int i = 0; i < numArgs; i++) {
                bytes[i] = sizes[i] * CoreMLRuntime.dataTypeOf(arrays[i]).byteSize();
            }
            session.await(addresses, bytes);
            return;
        }

        Object tuning = invocation.getTuning();
        CoreMLModel model = modelOf(tuning);
        CoreMLDataType[] types = checkArguments(model, numArgs, arrays);
        // Core ML reads and writes the buffers on the host: the kernels before this task must be done.
        if (invocation.getDevice() instanceof TornadoNativeStreamSupport streams) {
            long queue = streams.getNativeStream(invocation.getExecutionPlanId());
            if (ASYNC_LIBRARY_DISPATCH) {
                waitForQueue(queue);
            }
        }
        session.predict(new CoreMLRuntime.Call(model, tuning instanceof CoreMLState state ? state : null, types, addresses, sizes), async);
        PREDICTIONS.incrementAndGet();
    }

    /** Waits for everything committed to a command queue, behind an empty command buffer. */
    private static void waitForQueue(long queue) {
        long pool = ObjC.poolPush();
        try {
            long commandBuffer = ObjC.send(queue, "commandBuffer");
            ObjC.send(commandBuffer, "commit");
            ObjC.send(commandBuffer, "waitUntilCompleted");
        } finally {
            ObjC.poolPop(pool);
        }
    }

    private static CoreMLModel modelOf(Object tuning) {
        CoreMLModel model = switch (tuning) {
            case CoreMLModel stateless -> stateless;
            case CoreMLState state when state.isClosed() -> throw new TornadoRuntimeException("[ERROR] Core ML state of " + state.getModel().getPath() + " is closed");
            case CoreMLState state -> state.getModel();
            case null, default -> throw new TornadoRuntimeException("[ERROR] A Core ML task carries its CoreMLModel or CoreMLState; build it with CoreML::predict");
        };
        if (model.isClosed()) {
            throw new TornadoRuntimeException("[ERROR] Core ML model " + model.getPath() + " is closed");
        }
        return model;
    }

    /** Checks that the arrays are the model's inputs then outputs, by type and size; returns their types. */
    static CoreMLDataType[] checkArguments(CoreMLModel model, int numArgs, Object[] arrays) {
        if (numArgs != model.getNumFeatures()) {
            throw new TornadoRuntimeException("[ERROR] Core ML model " + model.getPath() + " takes " + model.getInputs().size() + " inputs " + model.getInputs() + " and " + model.getOutputs().size()
                    + " outputs " + model.getOutputs() + ", not " + numArgs + " arrays");
        }
        CoreMLDataType[] types = new CoreMLDataType[numArgs];
        for (int i = 0; i < numArgs; i++) {
            Feature feature = model.getFeature(i);
            if (!(arrays[i] instanceof TornadoNativeArray array)) {
                throw new TornadoRuntimeException("[ERROR] Core ML " + feature + " of " + model.getPath() + " must be a TornadoVM array, not " + arrays[i]);
            }
            types[i] = CoreMLRuntime.dataTypeOf(array);
            if ((types[i] == CoreMLDataType.INT8) != (feature.dataType() == CoreMLDataType.INT8)) {
                throw new TornadoRuntimeException("[ERROR] Core ML " + feature + " of " + model.getPath() + " cannot take a " + array.getClass().getSimpleName()
                        + ": int8 features take a ByteArray, and only they do");
            }
            if (feature.shape().length > 0 && array.getSizeLong() != feature.elements()) {
                throw new TornadoRuntimeException("[ERROR] Core ML " + feature + " of " + model.getPath() + " has " + feature.elements() + " elements; its array has " + array.getSizeLong());
            }
        }
        return types;
    }
}
