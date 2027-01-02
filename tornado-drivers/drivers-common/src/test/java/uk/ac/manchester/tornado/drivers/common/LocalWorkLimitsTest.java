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

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

public class LocalWorkLimitsTest {

    @Test
    public void testDefaultBlockSizeDividesTheGrid() {
        assertEquals(256, LocalWorkLimits.defaultBlockSize(1024, 256));
        assertEquals(240, LocalWorkLimits.defaultBlockSize(1920, 256));
        assertEquals(200, LocalWorkLimits.defaultBlockSize(400, 256));
        assertEquals(100, LocalWorkLimits.defaultBlockSize(100, 256));
        assertEquals(1, LocalWorkLimits.defaultBlockSize(1009, 256));
        assertEquals(1, LocalWorkLimits.defaultBlockSize(1, 256));
        assertEquals(1, LocalWorkLimits.defaultBlockSize(0, 256));
    }
}
