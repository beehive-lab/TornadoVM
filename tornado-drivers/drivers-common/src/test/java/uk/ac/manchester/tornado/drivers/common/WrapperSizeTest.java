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
package uk.ac.manchester.tornado.drivers.common;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.types.vectors.Float4;
import uk.ac.manchester.tornado.api.types.vectors.Half4;
import uk.ac.manchester.tornado.drivers.common.mm.ArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.ByteArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.CharArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.DoubleArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.FloatArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.IntArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.LongArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.ShortArrayWrapper;
import uk.ac.manchester.tornado.drivers.common.mm.VectorWrapper;

/** The device bytes the wrappers ask for, computed before any device is involved. */
public class WrapperSizeTest {

    private static final int LENGTH = 10;

    private static void check(ArrayWrapper<?> wrapper, String type, int elementBytes) {
        assertEquals(elementBytes, wrapper.getSizeOfType());
        assertEquals((long) LENGTH * elementBytes, wrapper.size());
        assertEquals("buffer<" + type + "> " + LENGTH * elementBytes + " B", wrapper.toString());
    }

    @Test
    public void testArrayWrappers() {
        check(new ByteArrayWrapper(new byte[LENGTH], null, 0, Access.READ_ONLY), "byte", Byte.BYTES);
        check(new CharArrayWrapper(new char[LENGTH], null, 0, Access.READ_ONLY), "char", Character.BYTES);
        check(new ShortArrayWrapper(new short[LENGTH], null, 0, Access.READ_ONLY), "short", Short.BYTES);
        check(new IntArrayWrapper(new int[LENGTH], null, 0, Access.READ_ONLY), "int", Integer.BYTES);
        check(new FloatArrayWrapper(new float[LENGTH], null, 0, Access.READ_ONLY), "float", Float.BYTES);
        check(new LongArrayWrapper(new long[LENGTH], null, 0, Access.READ_ONLY), "long", Long.BYTES);
        check(new DoubleArrayWrapper(new double[LENGTH], null, 0, Access.READ_ONLY), "double", Double.BYTES);
    }

    @Test
    public void testVectorWrappers() {
        var float4 = new VectorWrapper(null, new Float4(), 0, Access.READ_ONLY);
        assertEquals(4 * Float.BYTES, float4.size());
        assertEquals("buffer<float> 16 B", float4.toString());
        var half4 = new VectorWrapper(null, new Half4(), 0, Access.READ_ONLY);
        assertEquals(4 * Short.BYTES, half4.size());
        assertEquals("buffer<short> 8 B", half4.toString());
    }
}
