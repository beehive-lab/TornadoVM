/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.runtime.library.spi;

import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;

/**
 * A single library-task call with its arguments already resolved by the
 * TornadoVM interpreter: reference arguments (off-heap arrays/tensors) carry
 * the address of their first data element in the TornadoVM-managed buffer,
 * plus the native buffer object and the element's
 * byte offset inside it; primitive arguments carry their boxed value.
 */
public final class LibraryInvocation {

    private final Object[] javaArgs;
    private final long[] devicePointers;
    private final long[] nativeBuffers;
    private final long[] nativeOffsets;
    private final boolean[] isReference;
    private final TornadoXPUDevice device;
    private final long executionPlanId;
    private final LibraryContext context;
    private final Object tuning;
    private final boolean capturing;

    public LibraryInvocation(Object[] javaArgs, long[] devicePointers, long[] nativeBuffers, long[] nativeOffsets, boolean[] isReference, TornadoXPUDevice device, long executionPlanId,
            LibraryContext context, Object tuning, boolean capturing) {
        this.javaArgs = javaArgs;
        this.devicePointers = devicePointers;
        this.nativeBuffers = nativeBuffers;
        this.nativeOffsets = nativeOffsets;
        this.isReference = isReference;
        this.device = device;
        this.executionPlanId = executionPlanId;
        this.context = context;
        this.tuning = tuning;
        this.capturing = capturing;
    }

    public int getNumArgs() {
        return javaArgs.length;
    }

    /**
     * The original Java argument at the given position (boxed primitive, or the
     * host-side array/tensor object for reference arguments).
     */
    public Object getArg(int index) {
        return javaArgs[index];
    }

    /**
     * The address of the first data element of
     * a reference argument: a device pointer on CUDA, and a CPU address of the
     * shared-storage buffer on Metal. See {@code XPUBuffer.libraryAddress()}.
     * 0 for a task whose provider only encodes work
     * ({@link TornadoLibraryProvider#encodesOnStream}).
     */
    public long getDevicePointer(int index) {
        return devicePointers[index];
    }

    /**
     * The backend's native buffer object for a reference argument: the device
     * allocation on CUDA, the MTLBuffer on Metal, or cl_mem on OpenCL. Providers that bind buffers
     * rather than raw addresses (e.g. Metal compute encoders) combine it with
     * {@link #getNativeOffset(int)}. OpenCL providers must use this handle rather
     * than adding an offset to {@link #getDevicePointer(int)}; cl_mem is opaque.
     */
    public long getNativeBuffer(int index) {
        return nativeBuffers[index];
    }

    /**
     * Byte offset of the first data element inside {@link #getNativeBuffer(int)}.
     */
    public long getNativeOffset(int index) {
        return nativeOffsets[index];
    }

    public boolean isReference(int index) {
        return isReference[index];
    }

    public TornadoXPUDevice getDevice() {
        return device;
    }

    public long getExecutionPlanId() {
        return executionPlanId;
    }

    public LibraryContext getContext() {
        return context;
    }

    /**
     * Library-specific tuning options attached via
     * {@link uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor#withTuning(Object)},
     * or null. Opaque to the runtime; interpreted by the provider.
     */
    public Object getTuning() {
        return tuning;
    }

    /**
     * Whether this call is being recorded into a CUDA graph rather than executed
     * immediately. Device allocations, host synchronisation and stream queries are
     * not capture-safe, so a provider that would need one must reject the call
     * instead of performing it. Sizing work of that kind belongs in
     * {@link TornadoLibraryProvider#prepare}, which runs before the capture starts.
     */
    public boolean isCapturing() {
        return capturing;
    }
}
