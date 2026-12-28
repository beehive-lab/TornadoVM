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

import java.lang.foreign.MemorySegment;
import java.util.List;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.api.types.collections.TornadoCollectionInterface;
import uk.ac.manchester.tornado.api.types.images.TornadoImagesInterface;
import uk.ac.manchester.tornado.api.types.matrix.TornadoMatrixInterface;
import uk.ac.manchester.tornado.api.types.volumes.TornadoVolumesInterface;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.graph.TornadoExecutionContext;

/**
 * The inputs of one task-graph that the device reads in place, declared with {@code consumeFromUnifiedMemory}, and
 * the checks that nothing else is asked of them.
 */
final class UnifiedMemoryInputs {

    private final TornadoExecutionContext executionContext;
    private final DeclaredTransfers transfers;
    /** Keeps the checks off every graph that never declared such an input. */
    private boolean declared;

    UnifiedMemoryInputs(TornadoExecutionContext executionContext, DeclaredTransfers transfers) {
        this.executionContext = executionContext;
        this.transfers = transfers;
    }

    /** The same inputs in an immutable copy of the graph, which has a context of its own. */
    UnifiedMemoryInputs copyFor(TornadoExecutionContext newContext, DeclaredTransfers newTransfers) {
        UnifiedMemoryInputs copy = new UnifiedMemoryInputs(newContext, newTransfers);
        copy.declared = declared;
        return copy;
    }

    boolean isDeclared() {
        return declared;
    }

    void declare(Object... objects) {
        if (objects == null) {
            throw new TornadoRuntimeException("consumeFromUnifiedMemory requires native arrays");
        }
        for (Object object : objects) {
            if (!(object instanceof TornadoNativeArray)) {
                throw new TornadoRuntimeException("consumeFromUnifiedMemory only supports TornadoNativeArray inputs");
            }
            LocalObjectState state = executionContext.getLocalStateObject(object, Access.READ_ONLY);
            if (transfers.declares(object) || state.isOnDevice() || executionContext.getPersistedObjects().contains(object)) {
                throw new TornadoRuntimeException("consumeFromUnifiedMemory conflicts with transfers and device-buffer sharing");
            }
            state.setUnifiedMemory(true);
            state.getDataObjectState().lockOnEveryDevice();
            declared = true;
        }
    }

    /** Refuses to transfer or share {@code object} if it is one of these inputs. */
    void refuse(Object object) {
        if (!declared) {
            return;
        }
        for (LocalObjectState state : executionContext.getObjectStates()) {
            if (state.getObject() == object && state.isUnifiedMemory()) {
                throw new TornadoRuntimeException("Transfers and device-buffer sharing are not supported for consumeFromUnifiedMemory inputs");
            }
        }
    }

    /**
     * Checks the execution modes, the device and the memory of these inputs before the graph is compiled.
     *
     * @param plan
     *     the inputs of every task-graph of the execution plan, this one included
     */
    void validate(List<UnifiedMemoryInputs> plan) {
        for (LocalObjectState state : executionContext.getObjectStates()) {
            if (!state.isUnifiedMemory()) {
                continue;
            }
            if (executionContext.getBatchSize() != TornadoExecutionContext.INIT_VALUE) {
                throw new TornadoRuntimeException("consumeFromUnifiedMemory does not support withBatch memory chunking");
            }
            if (executionContext.isExecutionGraphEnabled()) {
                throw new TornadoRuntimeException("consumeFromUnifiedMemory does not support execution-graph capture");
            }
            if (executionContext.isIntraPlanConcurrencyEnabled()) {
                throw new TornadoRuntimeException("consumeFromUnifiedMemory does not support intra-plan concurrency");
            }
            for (TornadoXPUDevice device : executionContext.getDevices()) {
                if (device != null && !device.equals(executionContext.meta().getXPUDevice())) {
                    throw new TornadoRuntimeException("consumeFromUnifiedMemory requires one device per task graph");
                }
            }
            executionContext.meta().getXPUDevice().checkOnUnifiedMemory(state.getObject());
            MemorySegment segment = ((TornadoNativeArray) state.getObject()).getSegment();
            for (UnifiedMemoryInputs graph : plan) {
                graph.checkOverlap(segment);
            }
        }
    }

    private void checkOverlap(MemorySegment imported) {
        for (LocalObjectState state : executionContext.getObjectStates()) {
            if (!state.isUnifiedMemory()) {
                MemorySegment other = switch (state.getObject()) {
                    // A device view has no host segment to compare. This proves nothing about the
                    // buffer bound to it, whose overlap with an import is the caller's to rule out.
                    case TornadoNativeArray array when array.isDeviceView() -> null;
                    case TornadoNativeArray array -> array.getSegment();
                    case TornadoCollectionInterface<?> collection -> collection.getSegment();
                    case TornadoImagesInterface<?> image -> image.getSegment();
                    case TornadoMatrixInterface<?> matrix -> matrix.getSegment();
                    case TornadoVolumesInterface<?> volume -> volume.getSegment();
                    case MemorySegment segment -> segment;
                    default -> null;
                };
                if (other != null && other.isNative() && imported.address() < Math.addExact(other.address(), other.byteSize())
                        && other.address() < Math.addExact(imported.address(), imported.byteSize())) {
                    throw new TornadoRuntimeException("consumeFromUnifiedMemory input overlaps an ordinary buffer in task graph " + executionContext.getId());
                }
            }
        }
    }
}
