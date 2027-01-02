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
 * Service-provider interface for external native library bindings (e.g.,
 * NVIDIA cuBLAS, cuDNN, cuFFT). Library binding modules implement this
 * interface and register it via {@link java.util.ServiceLoader}
 * ({@code provides} in their module descriptor), so new libraries plug in
 * without changes to the TornadoVM core runtime.
 *
 * <p>
 * A provider is responsible for loading its native binding, creating an opaque
 * per-(device, execution-plan) {@link LibraryContext} (e.g., a cuBLAS handle
 * bound to the device's native stream), and dispatching function calls with
 * arguments already resolved to device pointers by the interpreter.
 * </p>
 */
public interface TornadoLibraryProvider {

    /**
     * Unique library identifier matched against
     * {@link uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor#getLibraryName()},
     * e.g. {@code "nvidia/cublas"}.
     */
    String libraryName();

    /**
     * Returns true if this provider can execute on the given device (e.g.,
     * requires a CUDA backend device).
     */
    boolean canHandle(TornadoXPUDevice device);

    /**
     * Whether this provider implements {@code functionName} of its library. Several providers may
     * serve one library on one device, each for some of its functions; the registry picks, per
     * library task, the first provider (in discovery order) that can handle the device and supports
     * the function. A provider that implements its whole library keeps this default.
     *
     * @param functionName
     *     as {@link uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor#getFunctionName()} returns
     */
    default boolean supports(String functionName) {
        return true;
    }

    /**
     * Whether one context of this provider may serve several execution plans, one plan at a time.
     * The runtime then keeps a pool of contexts per (provider, device) instead of one context per
     * plan: a plan borrows a free context for each call (a plan replayed as a CUDA graph keeps the
     * context it captured with, and its runs take it in turn with the other plans that captured
     * with it), and the pool creates another context only when none is free. Device work is
     * ordered by fences, so two plans never use one context's workspace on the device at once.
     *
     * <p>
     * A provider opts in when (1) {@link #bindStream} binds the borrowing plan's stream, or every
     * call passes the stream explicitly; (2) per-call settings (a math mode, say) are restored
     * after the call; (3) a workspace that grows is never freed before {@link #destroyContext},
     * since a CUDA graph captured earlier may still point at it; (4) the context holds no state
     * that belongs to one plan (a random generator's sequence and seed, a communicator's
     * collective order). The default, false, keeps one context per plan.
     * </p>
     */
    default boolean poolable() {
        return false;
    }

    /**
     * What {@link #canHandle} and {@link #supports} read, besides their argument, that may change while
     * the program runs: the values of dynamic options and system properties. The registry asks those two
     * once per (library, function, device) and value of this state, not at every launch, so anything
     * they depend on that changes later must be part of it. Asked at every launch: keep it cheap, and
     * do not load native code or touch the file system here.
     *
     * @return a value with {@code equals} and {@code hashCode}; null (the default) when the answers do
     *     not change for a given device and function
     */
    default Object selectionState() {
        return null;
    }

    /**
     * Creates the native execution context for the given device and execution
     * plan (e.g., creates a cuBLAS handle and binds it to the device's stream).
     * A {@link #poolable} provider's context then serves other plans as well.
     */
    LibraryContext createContext(TornadoXPUDevice device, long executionPlanId);

    /**
     * Binds a pooled context ({@link #poolable}) to the stream of the plan that borrows it. Called
     * before every {@link #prepare} and {@link #dispatch} on a pooled context: the stream it was
     * last bound to belongs to another plan, which may have been closed since (its stream
     * destroyed), and a {@code prepare} that runs work on the handle's stream (cuDNN's plan
     * finalisation, say) must not use it. A provider whose calls take the stream explicitly keeps
     * this no-op.
     */
    default void bindStream(LibraryContext context, TornadoXPUDevice device, long executionPlanId) {
    }

    /**
     * Detaches a pooled context from the stream of a plan that is being closed (its streams are
     * destroyed next), typically by binding the device's default stream. The next borrower binds
     * its own stream with {@link #bindStream}.
     */
    default void unbindStream(LibraryContext context) {
    }

    /**
     * Optional hook invoked before every launch region, after the context
     * exists - in particular BEFORE CUDA graph capture starts on the first
     * execution. Providers whose per-shape plans allocate device memory (e.g.,
     * cuFFT work areas, cuDNN convolution workspaces) create them here so the
     * later {@link #dispatch} is capture-safe. Called repeatedly:
     * implementations must be idempotent (typically a plan-cache lookup).
     */
    default void prepare(uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor descriptor, LibraryContext context) {
    }

    /**
     * Whether {@link #dispatch} only encodes work on the device's native stream for this task, and never
     * uses its arrays on the host. The interpreter then does not wait for the kernels that still use
     * them, and {@link LibraryInvocation#getDevicePointer} is 0 for every argument: the provider binds
     * {@link LibraryInvocation#getNativeBuffer} and {@link LibraryInvocation#getNativeOffset}, on
     * {@link TornadoNativeStreamSupport#getNativeStreamForEncoding}. Default: false.
     */
    default boolean encodesOnStream(uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor descriptor) {
        return false;
    }

    /**
     * Executes the given library function. Arguments are provided resolved to
     * device pointers via the {@link LibraryInvocation}.
     */
    void dispatch(String functionName, LibraryInvocation invocation);

    /**
     * Releases native resources held by a context previously returned by
     * {@link #createContext}.
     */
    void destroyContext(LibraryContext context);
}
