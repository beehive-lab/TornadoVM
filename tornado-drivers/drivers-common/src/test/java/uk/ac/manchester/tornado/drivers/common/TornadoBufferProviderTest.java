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
package uk.ac.manchester.tornado.drivers.common;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TornadoDeviceContext;
import uk.ac.manchester.tornado.api.TornadoTargetDevice;
import uk.ac.manchester.tornado.api.common.Access;

/** The buffer lists of a device, which all execution plans on the device share. */
public class TornadoBufferProviderTest {

    private static final long SIZE = 1024;

    /** Hands out numbers instead of device memory. */
    private static final class CountingProvider extends TornadoBufferProvider {
        private final AtomicLong nextBuffer = new AtomicLong(1);

        private CountingProvider() {
            super(fake(TornadoDeviceContext.class, fake(TornadoTargetDevice.class, Long.MAX_VALUE)));
        }

        @Override
        protected long allocateBuffer(long size, Access access) {
            return nextBuffer.getAndIncrement();
        }

        @Override
        protected void releaseBuffer(long buffer) {
        }
    }

    /** An implementation of an interface whose methods all return the same value. */
    private static <T> T fake(Class<T> type, Object result) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (proxy, method, arguments) -> result));
    }

    @Test
    public void testReuseNeedsABufferOfTheSameSize() {
        var provider = new CountingProvider();
        assertFalse(provider.reuseBufferForBatchProcessing(SIZE, Access.READ_ONLY, 1));
        long buffer = provider.getOrAllocateBufferWithSize(SIZE, Access.READ_ONLY);
        assertTrue(provider.reuseBufferForBatchProcessing(SIZE, Access.READ_ONLY, 1));
        assertFalse(provider.reuseBufferForBatchProcessing(2 * SIZE, Access.READ_ONLY, 1));
        provider.markBufferReleased(buffer, Access.READ_ONLY);
        assertFalse(provider.reuseBufferForBatchProcessing(SIZE, Access.READ_ONLY, 1));
        assertTrue(provider.isNumFreeBuffersAvailable(1, Access.READ_ONLY));
    }

    /** A plan in batches searches the list of used buffers while another plan allocates and releases. */
    @Test
    public void testSearchWhileAnotherPlanAllocates() throws InterruptedException {
        var provider = new CountingProvider();
        for (int i = 0; i < 64; i++) {
            provider.getOrAllocateBufferWithSize(SIZE, Access.READ_ONLY);
        }
        var failure = new AtomicReference<Throwable>();
        Thread searching = new Thread(() -> {
            try {
                for (int i = 0; i < 50_000; i++) {
                    provider.reuseBufferForBatchProcessing(SIZE, Access.READ_ONLY, 1);
                }
            } catch (Throwable e) {
                failure.set(e);
            }
        });
        searching.start();
        while (searching.isAlive()) {
            provider.markBufferReleased(provider.getOrAllocateBufferWithSize(SIZE, Access.READ_ONLY), Access.READ_ONLY);
            provider.deallocate(Access.READ_ONLY);
        }
        searching.join();
        assertNull(failure.get());
    }
}
