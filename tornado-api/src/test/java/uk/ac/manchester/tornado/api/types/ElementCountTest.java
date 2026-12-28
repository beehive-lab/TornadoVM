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
package uk.ac.manchester.tornado.api.types;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import uk.ac.manchester.tornado.api.types.collections.VectorFloat4;
import uk.ac.manchester.tornado.api.types.images.ImageFloat3;
import uk.ac.manchester.tornado.api.types.matrix.Matrix2DFloat;
import uk.ac.manchester.tornado.api.types.matrix.Matrix3DInt;
import uk.ac.manchester.tornado.api.types.volumes.VolumeShort2;

/**
 * A data structure with more values than an {@code int} can count is rejected. The product of the dimensions used to
 * overflow, which gave a structure with far less storage than its dimensions say.
 */
public class ElementCountTest {

    private static void assertTooLarge(String dimensions, Executable constructor) {
        var failure = assertThrows(IllegalArgumentException.class, constructor);
        assertTrue(failure.getMessage().contains(dimensions), failure.getMessage());
    }

    @Test
    public void testTooLargeStructuresAreRejected() {
        // Without the check, each of these allocates a few values only.
        assertTooLarge("65536 x 65537", () -> new Matrix2DFloat(65536, 65537));
        assertTooLarge("2048 x 2048 x 1025", () -> new Matrix3DInt(2048, 2048, 1025));
        assertTooLarge("1073741825 x 4", () -> new VectorFloat4((1 << 30) + 1));
        assertTooLarge("65536 x 65536 x 3", () -> new ImageFloat3(65536, 65536));
        assertTooLarge("2048 x 2048 x 512 x 2", () -> new VolumeShort2(2048, 2048, 512));
    }

    @Test
    public void testSizesThatFit() {
        assertEquals(6, new Matrix2DFloat(2, 3).size());
        assertEquals(24, new Matrix3DInt(2, 3, 4).size());
        assertEquals(20, new VectorFloat4(5).getArray().getSize());
    }
}
