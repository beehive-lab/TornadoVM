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
package uk.ac.manchester.tornado.coreai.provider;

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
import uk.ac.manchester.tornado.coreai.CoreAI;
import uk.ac.manchester.tornado.coreai.CoreAIModel;
import uk.ac.manchester.tornado.coreai.CoreAIModel.Feature;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryInvocation;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;

/**
 * {@link TornadoLibraryProvider} for Apple Core AI. Discovered by the TornadoVM runtime through
 * {@link java.util.ServiceLoader}.
 *
 * <p>
 * A Core AI task is one run of a model, encoded on the execution plan's command queue with TornadoVM's
 * own buffers. A model that Core AI queues ({@link CoreAIModel#isQueued()}) runs between the kernels
 * around the task without the host waiting. For any other model, the kernels before the task are
 * finished first, and the task returns once the run has finished.
 * </p>
 */
public final class CoreAILibraryProvider implements TornadoLibraryProvider {

    /** Set by the Metal backend's {@code -Dtornado.mlx.async=true}: {@code getNativeStream} then does not finish the queue. */
    private static final boolean ASYNC_LIBRARY_DISPATCH = LibraryFlags.MLX_ASYNC.get();

    private static final AtomicLong QUEUED_RUNS = new AtomicLong();
    private static final AtomicLong AWAITED_RUNS = new AtomicLong();

    /** The Core AI streams of one execution plan on one device, by command queue. */
    private static final class Session implements LibraryContext {
        private final Map<Long, Long> streams = new HashMap<>();

        synchronized long stream(long queue) {
            return streams.computeIfAbsent(queue, CoreAINativeLib::newStream);
        }

        synchronized void close() {
            streams.values().forEach(CoreAINativeLib::releaseStream);
            streams.clear();
        }
    }

    /** How many runs were queued on the GPU without waiting, since start-up. */
    public static long queuedRuns() {
        return QUEUED_RUNS.get();
    }

    /** How many runs the host waited for, since start-up. */
    public static long awaitedRuns() {
        return AWAITED_RUNS.get();
    }

    @Override
    public String libraryName() {
        return CoreAI.LIBRARY_NAME;
    }

    @Override
    public boolean canHandle(TornadoXPUDevice device) {
        return device.getTornadoVMBackend() == TornadoVMBackendType.METAL && device instanceof TornadoNativeStreamSupport && CoreAINativeLib.isAvailable();
    }

    @Override
    public LibraryContext createContext(TornadoXPUDevice device, long executionPlanId) {
        CoreAINativeLib.checkAvailable();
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
        checkArguments(modelOf(descriptor.getTuning()), descriptor.getParameters());
    }

    @Override
    public boolean encodesOnStream(LibraryTaskDescriptor descriptor) {
        return descriptor.getTuning() instanceof CoreAIModel model && model.isQueued();
    }

    @Override
    public void dispatch(String functionName, LibraryInvocation invocation) {
        if (!CoreAI.RUN.equals(functionName)) {
            throw new TornadoRuntimeException("[ERROR] Unknown Core AI function: " + functionName);
        }
        if (invocation.isCapturing()) {
            throw new TornadoLibraryTaskNotSupported("Core AI runs cannot be captured");
        }
        CoreAIModel model = modelOf(invocation.getTuning());
        int[] order = model.nativeOrder();
        long[] buffers = new long[order.length];
        long[] offsets = new long[order.length];
        for (int i = 0; i < order.length; i++) {
            buffers[i] = invocation.getNativeBuffer(order[i]);
            offsets[i] = invocation.getNativeOffset(order[i]);
        }
        TornadoNativeStreamSupport streams = (TornadoNativeStreamSupport) invocation.getDevice();
        Session session = (Session) invocation.getContext();
        long planId = invocation.getExecutionPlanId();
        if (model.isQueued()) {
            try {
                CoreAINativeLib.run(model, session.stream(streams.getNativeStreamForEncoding(planId)), buffers, offsets, CoreAINativeLib.NO_WAIT);
            } finally {
                streams.nativeWorkEncoded(planId);
            }
            QUEUED_RUNS.incrementAndGet();
            return;
        }
        CoreAINativeLib.run(model, session.stream(streams.getNativeStream(planId)), buffers, offsets, ASYNC_LIBRARY_DISPATCH ? CoreAINativeLib.DRAIN_AND_WAIT : CoreAINativeLib.WAIT);
        AWAITED_RUNS.incrementAndGet();
    }

    private static CoreAIModel modelOf(Object tuning) {
        if (!(tuning instanceof CoreAIModel model)) {
            throw new TornadoRuntimeException("[ERROR] A Core AI task carries its CoreAIModel; build it with CoreAI::run");
        }
        if (model.isClosed()) {
            throw new TornadoRuntimeException("[ERROR] Core AI model " + model.getPath() + " is closed");
        }
        return model;
    }

    /** Checks that the arrays are the model's inputs, states and outputs, by type and size, and that it writes no array twice. */
    private static void checkArguments(CoreAIModel model, Object[] arrays) {
        List<Feature> features = model.getFeatures();
        for (int i = 0; i < features.size(); i++) {
            Feature feature = features.get(i);
            Class<?> expected = feature.dataType().arrayClass();
            if (!expected.isInstance(arrays[i])) {
                throw new TornadoRuntimeException("[ERROR] Core AI " + feature + " of " + model.getPath() + " takes a " + expected.getSimpleName() + ", not a " + (arrays[i] == null
                        ? "null"
                        : arrays[i].getClass().getSimpleName()));
            }
            long size = ((TornadoNativeArray) arrays[i]).getSizeLong();
            if (size != feature.elements()) {
                throw new TornadoRuntimeException("[ERROR] Core AI " + feature + " of " + model.getPath() + " has " + feature.elements() + " elements; its array has " + size);
            }
            for (int j = 0; j < i; j++) {
                if (arrays[j] == arrays[i] && feature.role() != CoreAIModel.Role.INPUT) {
                    throw new TornadoRuntimeException("[ERROR] Core AI " + feature + " and " + features.get(j) + " of " + model.getPath() + " are the same array");
                }
            }
        }
    }
}
