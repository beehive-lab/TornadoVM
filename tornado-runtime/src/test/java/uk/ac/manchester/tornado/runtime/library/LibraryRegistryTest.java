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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryInvocation;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;

/**
 * Per-function provider selection: several providers may serve one library on one device, each for
 * some of its functions, and each gets its own context.
 */
public class LibraryRegistryTest {

    private static final String LIBRARY = "test/library";

    private static final TornadoXPUDevice DEVICE = (TornadoXPUDevice) Proxy.newProxyInstance(LibraryRegistryTest.class.getClassLoader(), new Class<?>[] { TornadoXPUDevice.class },
            (proxy, method, args) -> deviceMethod(proxy, method.getName(), args));

    private static final TornadoXPUDevice OTHER_DEVICE = (TornadoXPUDevice) Proxy.newProxyInstance(LibraryRegistryTest.class.getClassLoader(), new Class<?>[] { TornadoXPUDevice.class },
            (proxy, method, args) -> deviceMethod(proxy, method.getName(), args));

    private static Object deviceMethod(Object proxy, String method, Object[] args) {
        return switch (method) {
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "test device";
            default -> null;
        };
    }

    private static final class Provider implements TornadoLibraryProvider {
        private final String name;
        private final boolean handles;
        private final Set<String> functions;
        private final List<LibraryContext> destroyed = new ArrayList<>();
        private final AtomicInteger canHandleCalls = new AtomicInteger();
        private final AtomicInteger supportsCalls = new AtomicInteger();
        private volatile Object state;
        private volatile Runnable whileAsked = () -> {
        };

        /** {@code functions} null: the whole library (the default {@link #supports}). */
        Provider(String name, boolean handles, Set<String> functions) {
            this.name = name;
            this.handles = handles;
            this.functions = functions;
        }

        @Override
        public String libraryName() {
            return LIBRARY;
        }

        @Override
        public boolean canHandle(TornadoXPUDevice device) {
            canHandleCalls.incrementAndGet();
            whileAsked.run();
            return state == null ? handles : (Boolean) state;
        }

        @Override
        public boolean supports(String functionName) {
            supportsCalls.incrementAndGet();
            return functions == null || functions.contains(functionName);
        }

        @Override
        public Object selectionState() {
            return state;
        }

        @Override
        public LibraryContext createContext(TornadoXPUDevice device, long executionPlanId) {
            return new LibraryContext() {
                @Override
                public String toString() {
                    return name;
                }
            };
        }

        @Override
        public void dispatch(String functionName, LibraryInvocation invocation) {
        }

        @Override
        public void destroyContext(LibraryContext context) {
            destroyed.add(context);
        }
    }

    @AfterEach
    public void restore() {
        LibraryRegistry.useProviders(null);
    }

    @Test
    public void testEachFunctionGoesToTheProviderThatSupportsIt() {
        Provider declines = new Provider("declines", false, null);
        Provider reads = new Provider("reads", true, Set.of("read", "write"));
        Provider computes = new Provider("computes", true, Set.of("sort", "read"));
        LibraryRegistry.useProviders(List.of(declines, reads, computes));

        assertSame(reads, LibraryRegistry.findProvider(LIBRARY, "read", DEVICE), "first in discovery order wins a function both support");
        assertSame(reads, LibraryRegistry.findProvider(LIBRARY, "write", DEVICE));
        assertSame(computes, LibraryRegistry.findProvider(LIBRARY, "sort", DEVICE));
        assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.findProvider(LIBRARY, "join", DEVICE));
        assertSame(reads, LibraryRegistry.findProvider(LIBRARY, DEVICE), "without a function: the first that handles the device, as before");

        assertTrue(LibraryRegistry.isSupported(LIBRARY, "sort", DEVICE));
        assertFalse(LibraryRegistry.isSupported(LIBRARY, "join", DEVICE));
        assertTrue(LibraryRegistry.isSupported(LIBRARY, DEVICE));
        assertFalse(LibraryRegistry.isSupported("other/library", DEVICE));
    }

    @Test
    public void testAWholeLibraryProviderKeepsTheDefault() {
        Provider whole = new Provider("whole", true, null);
        LibraryRegistry.useProviders(List.of(whole));
        assertSame(whole, LibraryRegistry.findProvider(LIBRARY, "anything", DEVICE));
        assertTrue(LibraryRegistry.isSupported(LIBRARY, "anything", DEVICE));
    }

    /**
     * No provider of the library runs on the device (a CUDA library on Metal, say): that is a device
     * the library does not support, whatever the function, and the error must say so rather than
     * suggest that only this function is missing.
     */
    @Test
    public void testNoProviderHandlesTheDevice() {
        LibraryRegistry.useProviders(List.of(new Provider("cuda-only", false, null), new Provider("cuda-reads", false, Set.of("read"))));
        String message = assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.findProvider(LIBRARY, "read", DEVICE)).getMessage();
        assertTrue(message.contains("is not supported on device"), message);
        message = assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.findProvider(LIBRARY, DEVICE)).getMessage();
        assertTrue(message.contains("is not supported on device"), message);
    }

    /**
     * Some provider runs on the device but none serves this function: the device is supported, the
     * function is not.
     */
    @Test
    public void testNoProviderServesTheFunctionOnTheDevice() {
        LibraryRegistry.useProviders(List.of(new Provider("elsewhere", false, null), new Provider("reads", true, Set.of("read"))));
        String message = assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.findProvider(LIBRARY, "join", DEVICE)).getMessage();
        assertTrue(message.contains("has no provider for join on device"), message);
    }

    @Test
    public void testNoProviderOfTheLibrary() {
        LibraryRegistry.useProviders(List.of());
        assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
        assertFalse(LibraryRegistry.isSupported(LIBRARY, "read", DEVICE));
    }

    @Test
    public void testEachProviderHasItsOwnContextAndDestroysIt() {
        Provider reads = new Provider("reads", true, Set.of("read"));
        Provider computes = new Provider("computes", true, Set.of("sort"));
        LibraryRegistry.useProviders(List.of(reads, computes));
        long plan = 42;

        LibraryContext readContext = LibraryRegistry.getOrCreateContext(reads, DEVICE, plan);
        LibraryContext sortContext = LibraryRegistry.getOrCreateContext(computes, DEVICE, plan);
        assertNotSame(readContext, sortContext, "two providers of one library on one device and plan");
        assertSame(readContext, LibraryRegistry.getOrCreateContext(reads, DEVICE, plan));

        LibraryRegistry.destroyContexts(plan);
        assertEquals(List.of(readContext), reads.destroyed);
        assertEquals(List.of(sortContext), computes.destroyed);
    }

    @Test
    public void testProvidersAreAskedOncePerFunctionAndDevice() {
        Provider reads = new Provider("reads", true, Set.of("read", "write"));
        LibraryRegistry.useProviders(List.of(reads));

        for (int i = 0; i < 3; i++) {
            assertSame(reads, LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
            assertTrue(LibraryRegistry.isSupported(LIBRARY, "read", DEVICE));
        }
        assertEquals(1, reads.canHandleCalls.get());
        assertEquals(1, reads.supportsCalls.get());

        LibraryRegistry.findProvider(LIBRARY, "write", DEVICE);
        assertEquals(2, reads.canHandleCalls.get(), "another function is another question");
        LibraryRegistry.findProvider(LIBRARY, "read", OTHER_DEVICE);
        assertEquals(3, reads.canHandleCalls.get(), "so is another device");
        LibraryRegistry.findProvider(LIBRARY, DEVICE);
        LibraryRegistry.findProvider(LIBRARY, DEVICE);
        assertEquals(4, reads.canHandleCalls.get(), "and no function at all");
    }

    @Test
    public void testHavingNoProviderIsRememberedToo() {
        Provider declines = new Provider("declines", false, null);
        LibraryRegistry.useProviders(List.of(declines));

        String first = assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.findProvider(LIBRARY, "read", DEVICE)).getMessage();
        assertEquals(first, assertThrows(TornadoRuntimeException.class, () -> LibraryRegistry.findProvider(LIBRARY, "read", DEVICE)).getMessage());
        assertFalse(LibraryRegistry.isSupported(LIBRARY, "read", DEVICE));
        assertEquals(1, declines.canHandleCalls.get());
    }

    @Test
    public void testAProviderThatThrowsIsAskedAgain() {
        Provider reads = new Provider("reads", true, null);
        reads.whileAsked = () -> {
            throw new IllegalStateException("not yet");
        };
        LibraryRegistry.useProviders(List.of(reads));
        assertThrows(IllegalStateException.class, () -> LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
        reads.whileAsked = () -> {
        };
        assertSame(reads, LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
    }

    /** A dynamic option (e.g. {@code tornado.lib.tier}) changes which provider answers. */
    @Test
    public void testTheSelectionFollowsTheSelectionState() {
        Provider vendor = new Provider("vendor", true, null);
        Provider portable = new Provider("portable", true, null);
        LibraryRegistry.useProviders(List.of(vendor, portable));

        vendor.state = true;
        assertSame(vendor, LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
        vendor.state = false;
        assertSame(portable, LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
        vendor.state = true;
        assertSame(vendor, LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
        assertEquals(2, vendor.canHandleCalls.get(), "each state is asked about once");
    }

    @Test
    public void testAnAnswerGivenWhileTheStateChangedIsNotRemembered() {
        Provider vendor = new Provider("vendor", true, null);
        vendor.state = true;
        vendor.whileAsked = () -> vendor.state = false;
        LibraryRegistry.useProviders(List.of(vendor));

        assertFalse(LibraryRegistry.isSupported(LIBRARY, "read", DEVICE));
        vendor.whileAsked = () -> {
        };
        vendor.state = true;
        assertTrue(LibraryRegistry.isSupported(LIBRARY, "read", DEVICE));
    }

    /** As the portable cuDF provider does: {@code canHandle} asks the registry about the same library. */
    @Test
    public void testCanHandleMayAskTheRegistry() {
        Provider nativeTier = new Provider("native", false, null);
        Provider portableTier = new Provider("portable", true, null);
        portableTier.whileAsked = () -> assertFalse(LibraryRegistry.isSupported("other/library", DEVICE));
        LibraryRegistry.useProviders(List.of(nativeTier, portableTier));
        assertSame(portableTier, LibraryRegistry.findProvider(LIBRARY, "read", DEVICE));
    }
}
