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
package uk.ac.manchester.tornado.runtime.library;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.ConcurrentHashMap;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;

/**
 * Discovers {@link TornadoLibraryProvider} implementations via
 * {@link ServiceLoader} and caches their native {@link LibraryContext}s per
 * (library, device, execution plan). Library binding modules register
 * themselves with {@code provides TornadoLibraryProvider with ...} in their
 * module descriptor; the core runtime needs no per-library changes.
 *
 * <p>
 * Which provider serves a library (function) on a device is asked once and remembered, per
 * {@link TornadoLibraryProvider#selectionState selection state} of the library's providers.
 */
public final class LibraryRegistry {

    private static volatile List<TornadoLibraryProvider> providers;

    /** One context per provider: a library may have several providers on one device, one per set of functions. */
    private record ContextKey(TornadoLibraryProvider provider, TornadoXPUDevice device, long executionPlanId) {
    }

    private static final Map<ContextKey, LibraryContext> CONTEXTS = new ConcurrentHashMap<>();

    private record SelectionKey(String libraryName, String functionName, TornadoXPUDevice device, List<Object> state) {
    }

    /** The answer for one {@link SelectionKey}; a null provider is remembered too, with why there is none. */
    private record Selection(TornadoLibraryProvider provider, boolean libraryFound, boolean deviceHandled) {
    }

    private static final Map<SelectionKey, Selection> SELECTIONS = new ConcurrentHashMap<>();

    private LibraryRegistry() {
    }

    /**
     * Tests only: replaces the discovered providers (null discovers them again), drops every context
     * and forgets every provider selection.
     */
    static synchronized void useProviders(List<TornadoLibraryProvider> testProviders) {
        CONTEXTS.clear();
        SELECTIONS.clear();
        providers = testProviders == null ? null : List.copyOf(testProviders);
    }

    private static List<TornadoLibraryProvider> getProviders() {
        if (providers == null) {
            synchronized (LibraryRegistry.class) {
                if (providers == null) {
                    List<TornadoLibraryProvider> discovered = new ArrayList<>();
                    for (TornadoLibraryProvider provider : ServiceLoader.load(TornadoLibraryProvider.class, LibraryRegistry.class.getClassLoader())) {
                        discovered.add(provider);
                    }
                    providers = discovered;
                }
            }
        }
        return providers;
    }

    public static TornadoLibraryProvider findProvider(String libraryName, TornadoXPUDevice device) {
        return findProvider(libraryName, null, device);
    }

    /**
     * The provider that runs {@code functionName} of {@code libraryName} on {@code device}: the first,
     * in discovery order, that can handle the device and {@link TornadoLibraryProvider#supports
     * supports} the function. With a null {@code functionName}, the first that can handle the device.
     *
     * <p>When none qualifies, the error says which question failed: no provider of the library can
     * run on the device at all ("is not supported on device"), or some can but none of them serves
     * this function ("has no provider for ... on device").
     */
    public static TornadoLibraryProvider findProvider(String libraryName, String functionName, TornadoXPUDevice device) {
        Selection selection = select(libraryName, functionName, device);
        if (selection.provider() != null) {
            return selection.provider();
        }
        if (selection.deviceHandled()) {
            throw new TornadoRuntimeException("[ERROR] Library `" + libraryName + "` has no provider for " + functionName + " on device: " + device
                    + ". Select a compatible backend/device for this library task.");
        }
        if (selection.libraryFound()) {
            throw new TornadoRuntimeException("[ERROR] Library `" + libraryName + "` is not supported on device: " + device + ". Select a compatible backend/device for this library task.");
        }
        throw new TornadoRuntimeException(
                "[ERROR] No provider found for library `" + libraryName + "`. Ensure the corresponding TornadoVM library module (e.g., tornado-cublas) is on the module path.");
    }

    /**
     * The remembered {@link #scan} of the providers. Not {@code computeIfAbsent}: a provider's
     * {@code canHandle} may itself ask the registry.
     */
    private static Selection select(String libraryName, String functionName, TornadoXPUDevice device) {
        SelectionKey key = new SelectionKey(libraryName, functionName, device, selectionState(libraryName));
        Selection selection = SELECTIONS.get(key);
        if (selection == null) {
            selection = scan(libraryName, functionName, device);
            // Not remembered if the state changed while the providers were being asked
            if (key.state().equals(selectionState(libraryName))) {
                SELECTIONS.put(key, selection);
            }
        }
        return selection;
    }

    private static List<Object> selectionState(String libraryName) {
        List<Object> states = List.of();
        for (TornadoLibraryProvider provider : getProviders()) {
            if (provider.libraryName().equals(libraryName)) {
                Object state = provider.selectionState();
                if (state != null) {
                    if (states.isEmpty()) {
                        states = new ArrayList<>(2);
                    }
                    states.add(state);
                }
            }
        }
        return states;
    }

    private static Selection scan(String libraryName, String functionName, TornadoXPUDevice device) {
        boolean libraryFound = false;
        boolean deviceHandled = false;
        for (TornadoLibraryProvider provider : getProviders()) {
            if (provider.libraryName().equals(libraryName)) {
                libraryFound = true;
                if (provider.canHandle(device)) {
                    deviceHandled = true;
                    if (functionName == null || provider.supports(functionName)) {
                        return new Selection(provider, true, true);
                    }
                }
            }
        }
        return new Selection(null, libraryFound, deviceHandled);
    }

    /**
     * Whether a provider of {@code libraryName} can run on {@code device}: the question
     * {@link #findProvider} answers by throwing, asked without the exception, so that a caller can
     * choose between a library task and another implementation before it builds a task graph.
     * Device-neutral: it asks the providers, never the backend.
     *
     * @param libraryName
     *     e.g. {@code "rapids/cudf"}, as {@code LibraryTaskDescriptor#getLibraryName()} returns.
     * @param device
     *     a device from {@code TornadoExecutionPlan.getDevice} or {@code TornadoRuntime}.
     */
    public static boolean isSupported(String libraryName, uk.ac.manchester.tornado.api.common.TornadoDevice device) {
        if (!(device instanceof TornadoXPUDevice xpu)) {
            return false;
        }
        return isSupported(libraryName, null, device);
    }

    /**
     * {@link #isSupported(String, uk.ac.manchester.tornado.api.common.TornadoDevice)} for one function:
     * whether some provider of {@code libraryName} runs {@code functionName} on {@code device}. With a
     * null {@code functionName}, whether some provider can handle the device at all.
     */
    public static boolean isSupported(String libraryName, String functionName, uk.ac.manchester.tornado.api.common.TornadoDevice device) {
        if (!(device instanceof TornadoXPUDevice xpu)) {
            return false;
        }
        return select(libraryName, functionName, xpu).provider() != null;
    }

    /**
     * Returns the native context of a library for the given device and plan, creating it on first
     * use. The device's native context is made current first, so both the creation and the
     * {@code prepare}/{@code dispatch} calls that follow target that device.
     */
    public static LibraryContext getOrCreateContext(TornadoLibraryProvider provider, TornadoXPUDevice device, long executionPlanId) {
        makeCurrent(device);
        return CONTEXTS.computeIfAbsent(new ContextKey(provider, device, executionPlanId), key -> provider.createContext(device, executionPlanId));
    }

    /**
     * Destroys all native library contexts created for the given execution plan.
     */
    public static void destroyContexts(long executionPlanId) {
        Iterator<Map.Entry<ContextKey, LibraryContext>> iterator = CONTEXTS.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<ContextKey, LibraryContext> entry = iterator.next();
            if (entry.getKey().executionPlanId() == executionPlanId) {
                // The provider that created the context
                makeCurrent(entry.getKey().device());
                entry.getKey().provider().destroyContext(entry.getValue());
                iterator.remove();
            }
        }
    }

    private static void makeCurrent(TornadoXPUDevice device) {
        if (device instanceof TornadoNativeStreamSupport nativeDevice) {
            nativeDevice.makeNativeContextCurrent();
        }
    }
}
