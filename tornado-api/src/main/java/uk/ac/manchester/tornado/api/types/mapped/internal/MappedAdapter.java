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

import uk.ac.manchester.tornado.api.ObjectAdapter;
import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;

/**
 * Hands the runtime the {@link uk.ac.manchester.tornado.api.types.arrays.ByteArray} holding a mapped buffer,
 * so tasks, transfers and residency treat it as that array. Struct views and buffers over plain FFM memory
 * are not adapted: the runtime then rejects them as it rejects any unknown object.
 */
public final class MappedAdapter implements ObjectAdapter {

    @Override
    public Object adapt(Object object) {
        if (!(object instanceof MappedBuffer) || !HostAccessors.get().isBuffer(object)) {
            return null;
        }
        return HostAccessors.get().storage(object).flatMap(Storage::byteArray).orElse(null);
    }
}
