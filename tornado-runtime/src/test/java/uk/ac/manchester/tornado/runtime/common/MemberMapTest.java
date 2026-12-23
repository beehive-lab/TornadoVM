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
package uk.ac.manchester.tornado.runtime.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

import org.junit.jupiter.api.Test;

public class MemberMapTest {

    public static final class Kernel {
        public static void run() {
        }
    }

    private static final class KernelLoader extends ClassLoader {
        Class<?> load() {
            try (var in = Kernel.class.getResourceAsStream("MemberMapTest$Kernel.class")) {
                byte[] bytes = in.readAllBytes();
                return defineClass(Kernel.class.getName(), bytes, 0, bytes.length);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    @Test
    public void testLookup() throws ReflectiveOperationException {
        var map = new MemberMap<Method, Integer>();
        Method method = Kernel.class.getMethod("run");
        assertNull(map.get(method));
        map.put(method, 3);
        // Reflection returns a new object each time.
        assertEquals(3, map.get(Kernel.class.getMethod("run")));
        assertEquals(3, map.computeIfAbsent(method, m -> 4));
        map.remove(method);
        assertFalse(map.containsKey(method));
        assertFalse(map.containsKey(null));
    }

    @Test
    public void testClassLoaderIsCollected() throws Exception {
        var map = new MemberMap<Method, Method>();
        WeakReference<ClassLoader> loader = putKernelOfNewLoader(map);
        for (int i = 0; i < 100 && loader.get() != null; i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertNull(loader.get(), "the map keeps the class loader alive");
    }

    private static WeakReference<ClassLoader> putKernelOfNewLoader(MemberMap<Method, Method> map) throws ReflectiveOperationException {
        var loader = new KernelLoader();
        Method method = loader.load().getMethod("run");
        map.put(method, method);
        return new WeakReference<>(loader);
    }
}
