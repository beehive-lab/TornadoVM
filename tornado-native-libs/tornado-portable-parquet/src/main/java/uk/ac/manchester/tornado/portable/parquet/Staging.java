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
package uk.ac.manchester.tornado.portable.parquet;

import java.lang.foreign.Arena;

/**
 * Host memory for the copies of one call. Closing it synchronises the stream before the memory is
 * freed, on every path out of the call: a copy still in flight must never read freed memory.
 */
final class Staging implements AutoCloseable {

    final Arena arena = Arena.ofConfined();
    private final DeviceCopy copy;
    private final long stream;

    Staging(DeviceCopy copy, long stream) {
        this.copy = copy;
        this.stream = stream;
    }

    @Override
    public void close() {
        try {
            copy.synchronize(stream);
        } finally {
            arena.close();
        }
    }
}
