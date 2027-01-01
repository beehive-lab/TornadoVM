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
package uk.ac.manchester.tornado.api.math;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.types.HalfFloat;

/** {@code min} and {@code max} of two half floats order them by value, as {@link Math} does for the other types. */
public class TornadoMathHalfFloatTest {

    private static final float[] VALUES = { 0f, -0f, 1f, -1f, 2f, -2f, 0.5f, -65504f, 65504f, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, Float.NaN };

    @Test
    public void testMinAndMax() {
        for (float a : VALUES) {
            for (float b : VALUES) {
                var x = new HalfFloat(a);
                var y = new HalfFloat(b);
                assertEquals(Math.min(a, b), TornadoMath.min(x, y).getFloat32(), "min of " + a + " and " + b);
                assertEquals(Math.max(a, b), TornadoMath.max(x, y).getFloat32(), "max of " + a + " and " + b);
            }
        }
    }
}
