/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.drivers.metal;

import uk.ac.manchester.tornado.api.TornadoDeviceContext;
import uk.ac.manchester.tornado.api.common.Event;
import uk.ac.manchester.tornado.drivers.common.TornadoBufferProvider;
import uk.ac.manchester.tornado.drivers.metal.mm.MetalMemoryManager;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.tasks.meta.TaskDataContext;

public interface MetalDeviceContextInterface extends TornadoDeviceContext {

    MetalTargetDevice getDevice();

    MetalCodeCache getCodeCache(long executionPlanId);

    boolean isCached(long executionPlanId, String id, String entryPoint);

    MetalInstalledCode getInstalledCode(long executionPlanId, String id, String entryPoint);

    MetalInstalledCode installCode(long executionPlanId, TaskDataContext meta, String id, String entryPoint, byte[] code);


    boolean isKernelAvailable(long executionPlanId);

    void reset(long executionPlanId);

    TornadoXPUDevice toDevice();

    void dumpEvents();

    void flush(long executionPlanId);

    /**
     * Returns once the work the calling thread launched for this plan has finished, for the owner of
     * a borrowed buffer, whom the plan gives nothing to wait on for its queue.
     */
    void finishDeviceViewWork(long executionPlanId);

    MetalMemoryManager getMemoryManager();

    TornadoBufferProvider getBufferProvider();

    void sync(long executionPlanId);

    int enqueueBarrier(long executionPlanId);

    int enqueueBarrier(long executionPlanId, int[] events);

    int enqueueMarker(long executionPlanId);

    int enqueueMarker(long executionPlanId, int[] events);

    Event resolveEvent(long executionPlanId, int event);

    void flushEvents(long executionPlanId);

    MetalContextInterface getPlatformContext();

    long getDeviceId();

    MetalProgram createProgramWithSource(byte[] source, long[] lengths);

    /** As above; {@code strictFloatingPoint} (a plan's withStrictFloatingPoint()) compiles without fast math. */
    default MetalProgram createProgramWithSource(byte[] source, long[] lengths, boolean strictFloatingPoint) {
        return createProgramWithSource(source, lengths);
    }

    MetalProgram createProgramWithBinary(byte[] binary, long[] lengths);

    MetalProgram createProgramWithIL(byte[] binary, long[] lengths);

    /**
     * Raw MTLCommandQueue handle of the execution-plan queue, for external libraries (e.g.
     * Apple MLX kernels) that encode work on TornadoVM's queue.
     */
    long getNativeStream(long executionPlanId);

    /**
     * {@link #getNativeStream} for a library that encodes its work on the queue and does not wait for
     * it: the open batch is committed but not waited for.
     */
    long getNativeStreamForEncoding(long executionPlanId);

    /**
     * Records that a library has committed work on the queue of {@link #getNativeStreamForEncoding}:
     * later host reads and {@code finish} wait for it.
     */
    void nativeWorkEncoded(long executionPlanId);

    /**
     * Raw MTLDevice handle that owns the execution-plan queue.
     */
    long getNativeContext(long executionPlanId);

}
