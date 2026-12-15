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

import java.util.Optional;

import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;

/**
 * Makes the host objects of mapped interfaces. Kernels never run them, so how they are made is free to
 * change: {@link ProxyHostAccessors} works on every JDK TornadoVM supports, and a class generated with the
 * Class-File API (JDK 24+) can replace it here without changing anything else.
 */
public interface HostAccessors {

    /** The implementation in use. */
    static HostAccessors get() {
        return ProxyHostAccessors.INSTANCE;
    }

    /**
     * The buffer of {@code layout} over {@code storage}, whose bytes are the layout, length fields included.
     * Checks that the storage holds the whole layout.
     */
    <T extends MappedBuffer> T buffer(PlannedLayout layout, Class<T> type, Storage storage);

    /** The storage of a buffer or struct view made here. */
    Optional<Storage> storage(Object object);

    /** Whether {@code object} is a buffer made here (and not a struct view). */
    boolean isBuffer(Object object);
}
