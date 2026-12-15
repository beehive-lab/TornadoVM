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
package uk.ac.manchester.tornado.api.types.mapped.internal;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.mapped.MappedSchemaException;

/** New memory for a layout: zero-filled, exactly its size, with the length fields written. */
public final class Allocations {

    private Allocations() {
    }

    /** A TornadoVM {@link ByteArray}, which tasks and transfers take. */
    public static Storage byteArray(PlannedLayout layout, long... lengths) {
        var array = new ByteArray(layout.byteSize(lengths));
        var data = array.getSegment();
        data.fill((byte) 0);
        writeLengths(layout, data, lengths);
        return Storage.of(array);
    }

    /** Plain FFM memory from {@code arena}, aligned as TornadoVM aligns array data. */
    public static Storage segment(PlannedLayout layout, Arena arena, long... lengths) {
        var data = arena.allocate(layout.byteSize(lengths), Math.max(layout.alignment(), LayoutPlanner.BASE_ALIGNMENT));
        data.fill((byte) 0);
        writeLengths(layout, data, lengths);
        return Storage.of(data);
    }

    /**
     * Existing FFM memory. Off-heap memory must be aligned as the layout needs; host accessors read heap
     * memory at any alignment.
     */
    public static Storage wrap(PlannedLayout layout, MemorySegment data) {
        if (data.isNative() && data.address() % layout.alignment() != 0) {
            throw new MappedSchemaException(layout.root().getName() + " needs " + layout.alignment() + "-byte aligned memory, but the segment is at 0x" + Long.toHexString(data.address()));
        }
        return Storage.of(data);
    }

    private static void writeLengths(PlannedLayout layout, MemorySegment data, long... lengths) {
        var bases = layout.bases(layout.counts(lengths));
        int k = 0;
        for (var v : layout.variables()) {
            for (var field : v.lengthFields()) {
                long at = bases[field.member().segment()] + field.member().offset();
                if (field.type() == int.class) {
                    data.set(ValueLayout.JAVA_INT_UNALIGNED, at, Math.toIntExact(lengths[k++]));
                } else {
                    data.set(ValueLayout.JAVA_LONG_UNALIGNED, at, lengths[k++]);
                }
            }
        }
    }
}
