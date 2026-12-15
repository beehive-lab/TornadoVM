/*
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
package uk.ac.manchester.tornado.tc.tornado;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/** The CUDA Tile shape algebra, independent of IR. */
class TileShapesTest {

    @Test
    void broadcastStretchesExtentsOfOne() {
        assertEquals(List.of(32, 64), TileShapes.broadcast(List.of(32, 1), List.of(1, 64)));
        assertEquals(List.of(8, 16), TileShapes.broadcast(List.of(List.of(8, 1), List.of(1, 16), List.of(1, 1))));
        assertThrows(IllegalArgumentException.class, () -> TileShapes.broadcast(List.of(8, 4), List.of(8, 2)));
        assertThrows(IllegalArgumentException.class, () -> TileShapes.broadcast(List.of(8), List.of(8, 1)));
    }

    @Test
    void reductionsKeepTheAxisAsOneUnlessScanning() {
        assertEquals(List.of(32, 1), TileShapes.reduce(List.of(32, 64), 1, false));
        assertEquals(List.of(32, 64), TileShapes.reduce(List.of(32, 64), 1, true));
    }

    @Test
    void permuteAndTranspose() {
        assertEquals(List.of(4, 2, 8), TileShapes.permute(List.of(2, 4, 8), List.of(1, 0, 2)));
        assertEquals(List.of(64, 32), TileShapes.transpose(List.of(32, 64)));
        assertThrows(IllegalArgumentException.class, () -> TileShapes.permute(List.of(2, 4), List.of(0, 0)));
        assertThrows(IllegalArgumentException.class, () -> TileShapes.transpose(List.of(2, 4, 8)));
    }

    @Test
    void matmulShapesAndWidening() {
        assertEquals(List.of(64, 32), TileShapes.matmul(List.of(64, 16), List.of(16, 32)));
        assertThrows(IllegalArgumentException.class, () -> TileShapes.matmul(List.of(64, 16), List.of(32, 32)));
        assertEquals("S32", TileShapes.matmulResult("S8"));
        assertEquals("F16", TileShapes.matmulResult("FP8_E4M3"));
        assertEquals("F32", TileShapes.matmulResult("BF16"));
    }

    @Test
    void concatAndPowersOfTwo() {
        assertEquals(List.of(32, 96), TileShapes.concat(List.of(32, 64), List.of(32, 32), 1));
        assertTrue(TileShapes.isPowerOfTwo(64));
        assertFalse(TileShapes.isPowerOfTwo(48));
        assertFalse(TileShapes.isPowerOfTwo(0));
        assertTrue(TileShapes.isIndexType("S32"));
        assertFalse(TileShapes.isIndexType("F32"));
        assertFalse(TileShapes.isIndexType("S8"));
    }
}
