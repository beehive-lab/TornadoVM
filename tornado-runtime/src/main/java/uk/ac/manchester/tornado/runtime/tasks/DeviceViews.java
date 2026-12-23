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

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.runtime.graph.TornadoExecutionContext;

/**
 * Checks for native arrays that are views of device memory TornadoVM does not own.
 */
final class DeviceViews {

    static final String REFUSE_BATCH = "Device views do not support withBatch memory chunking: bind one view per batch instead";
    static final String REFUSE_CUDA_GRAPH = "Device views do not support withCUDAGraph: a captured graph would ignore a rebinding, and replay it without checking the binding";

    private DeviceViews() {
    }

    static boolean existIn(TornadoExecutionContext executionContext) {
        for (Object object : executionContext.getObjects()) {
            if (object instanceof TornadoNativeArray array && array.isDeviceView()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Refuses the execution modes that cannot honour a device view's binding, before any bytecode for
     * them exists. A batch splits an allocation TornadoVM does not own. A captured CUDA graph keeps the
     * address it was captured with and replays without allocating, so a rebinding would be ignored and
     * its binding would not be checked again. {@code withBatch} and {@code withCUDAGraph} refuse a
     * graph that has its views by then; this covers views the graph got afterwards.
     */
    static void validate(TornadoExecutionContext executionContext) {
        if (!existIn(executionContext)) {
            return;
        }
        if (executionContext.getBatchSize() != TornadoExecutionContext.INIT_VALUE) {
            throw new TornadoRuntimeException(REFUSE_BATCH);
        }
        if (executionContext.isExecutionGraphEnabled()) {
            throw new TornadoRuntimeException(REFUSE_CUDA_GRAPH);
        }
    }
}
