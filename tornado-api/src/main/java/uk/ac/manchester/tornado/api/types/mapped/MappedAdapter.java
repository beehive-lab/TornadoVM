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
package uk.ac.manchester.tornado.api.types.mapped;

import uk.ac.manchester.tornado.api.ObjectAdapter;

/**
 * Mapped buffers in tasks and transfers: the runtime sees the {@link uk.ac.manchester.tornado.api.types.arrays.ByteArray}
 * that holds each one, so residency, transfer modes and batching work as for any array. The compiler
 * finds the layout from the kernel parameter's interface type.
 */
public final class MappedAdapter implements ObjectAdapter {

    @Override
    public Object adapt(Object object) {
        return object instanceof MappedBuffer buffer && Mapped.isBuffer(object) ? Mapped.byteArray(buffer) : null;
    }
}
