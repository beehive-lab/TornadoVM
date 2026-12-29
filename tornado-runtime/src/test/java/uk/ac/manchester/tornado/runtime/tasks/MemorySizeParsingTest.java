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
package uk.ac.manchester.tornado.runtime.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The sizes that {@code withBatch} and {@code withMemoryLimit} accept. */
public class MemorySizeParsingTest {

    @Test
    public void testUnitsInAnyCase() {
        for (String size : new String[] { "512MB", "512mb", "512Mb", "512 MB", " 512MB " }) {
            assertEquals(512_000_000L, TornadoTaskGraph.parseSizeToBytes(size), size);
        }
        for (String size : new String[] { "8GB", "8gb", "8 Gb" }) {
            assertEquals(8_000_000_000L, TornadoTaskGraph.parseSizeToBytes(size), size);
        }
    }

    /** "1.5GB" used to be read as 5 GB, and "12mg" passed the pattern only to fail later. */
    @Test
    public void testInvalidSizesAreRejected() {
        for (String size : new String[] { "", "MB", "512", "1.5GB", "-1GB", "12mg", "1GBx", "99999999999GB", "99999999999999999999MB" }) {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> TornadoTaskGraph.parseSizeToBytes(size), size);
            assertTrue(failure.getMessage().contains("\"" + size + "\""), failure.getMessage());
        }
    }
}
