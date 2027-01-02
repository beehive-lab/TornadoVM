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

import java.lang.foreign.MemorySegment;
import java.util.Optional;

import uk.ac.manchester.tornado.api.types.arrays.ByteArray;

/**
 * The memory a buffer lives in: a TornadoVM {@link ByteArray} (what tasks and transfers take), or plain FFM
 * memory that only the host reads.
 *
 * @param data
 *     the layout's bytes, from its first member
 */
public record Storage(ByteArray array, MemorySegment data) {

    public static Storage of(ByteArray array) {
        return new Storage(array, array.getSegment());
    }

    public static Storage of(MemorySegment segment) {
        return new Storage(null, segment);
    }

    /** The TornadoVM array, if the memory is one. */
    public Optional<ByteArray> byteArray() {
        return Optional.ofNullable(array);
    }
}
