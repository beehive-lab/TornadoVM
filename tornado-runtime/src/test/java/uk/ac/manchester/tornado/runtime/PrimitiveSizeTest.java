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
package uk.ac.manchester.tornado.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.common.RuntimeUtilities;

public class PrimitiveSizeTest {

    @Test
    public void testEveryPrimitiveTypeHasItsJavaSize() {
        Map<Class<?>, Integer> sizes = Map.of(boolean.class, 1, byte.class, Byte.BYTES, char.class, Character.BYTES, short.class, Short.BYTES, //
                int.class, Integer.BYTES, float.class, Float.BYTES, long.class, Long.BYTES, double.class, Double.BYTES);
        sizes.forEach((type, bytes) -> assertEquals(bytes, RuntimeUtilities.primitiveSize(type), type.getName()));
    }

    @Test
    public void testOtherTypesHaveNoPrimitiveSize() {
        for (Class<?> type : new Class<?>[] { void.class, Object.class, Integer.class, int[].class }) {
            assertThrows(TornadoRuntimeException.class, () -> RuntimeUtilities.primitiveSize(type), type.getName());
        }
    }
}
