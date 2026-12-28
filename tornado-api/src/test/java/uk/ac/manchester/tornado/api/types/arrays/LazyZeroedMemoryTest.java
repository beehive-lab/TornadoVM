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
package uk.ac.manchester.tornado.api.types.arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

import org.junit.jupiter.api.Test;

/** Large segments come from {@code calloc}; they have to behave like those of an arena. */
class LazyZeroedMemoryTest {

    private static void assertZeros(MemorySegment segment) {
        MemorySegment zeros = MemorySegment.ofArray(new byte[1 << 16]);
        for (long at = 0; at < segment.byteSize(); at += zeros.byteSize()) {
            long length = Math.min(zeros.byteSize(), segment.byteSize() - at);
            assertEquals(-1, segment.asSlice(at, length).mismatch(zeros.asSlice(0, length)));
        }
    }

    @Test
    void segmentsOfEverySizeAreZeroAndAligned() {
        for (long bytes : new long[] { 0, 1, 100, LazyZeroedMemory.MIN_BYTES - 1, LazyZeroedMemory.MIN_BYTES, LazyZeroedMemory.MIN_BYTES + 3, 40_000_001 }) {
            MemorySegment segment = new TornadoMemorySegment(bytes).getSegment();
            assertEquals(bytes, segment.byteSize());
            assertEquals(0, segment.address() % TornadoMemorySegment.ALIGNMENT);
            assertZeros(segment);
        }
    }

    /** The C library may hand out a block again that a program has written to. */
    @Test
    void reusedMemoryIsZeroAgain() {
        for (int i = 0; i < 200; i++) {
            MemorySegment segment = new TornadoMemorySegment(LazyZeroedMemory.MIN_BYTES + 8L * i).getSegment();
            assertZeros(segment);
            segment.fill((byte) -1);
            if (i % 20 == 19) {
                System.gc();
            }
        }
    }

    @Test
    void smallBlocksAreLeftToTheArena() {
        assertNull(LazyZeroedMemory.allocate(LazyZeroedMemory.MIN_BYTES - 1));
    }

    @Test
    void blocksPastTheLimitAreLeftToTheArena() {
        assertNull(LazyZeroedMemory.allocate(Long.MAX_VALUE));
    }

    @Test
    void droppedArraysAreFreed() throws InterruptedException {
        assumeTrue(LazyZeroedMemory.isAvailable(), "no native access for this module");
        FloatArray kept = new FloatArray(1 << 20);
        long before = LazyZeroedMemory.outstanding();
        for (int i = 0; i < 10; i++) {
            new FloatArray(1 << 20).set(0, i);
        }
        for (int i = 0; i < 100 && LazyZeroedMemory.outstanding() > before; i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertTrue(LazyZeroedMemory.outstanding() <= before, "dropped arrays still hold memory");
        assertTrue(LazyZeroedMemory.outstanding() >= 4L << 20);
        assertEquals(0f, kept.get(12345));
        kept.getSegment().set(ValueLayout.JAVA_FLOAT, 0, 1f);
    }

    @Test
    void sizesAreReadAsTheJvmDoes() {
        assertEquals(1000, LazyZeroedMemory.parseSize("1000"));
        assertEquals(64L << 10, LazyZeroedMemory.parseSize("64k"));
        assertEquals(512L << 20, LazyZeroedMemory.parseSize("512M"));
        assertEquals(24L << 30, LazyZeroedMemory.parseSize("24g"));
    }
}
