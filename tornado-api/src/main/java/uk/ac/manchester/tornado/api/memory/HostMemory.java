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
package uk.ac.manchester.tornado.api.memory;

import java.lang.foreign.MemorySegment;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.api.types.collections.TornadoCollectionInterface;
import uk.ac.manchester.tornado.api.types.images.TornadoImagesInterface;
import uk.ac.manchester.tornado.api.types.matrix.TornadoMatrixInterface;
import uk.ac.manchester.tornado.api.types.volumes.TornadoVolumesInterface;

/**
 * Host memory as the target of a copy from the device. A driver takes an address, which does not say
 * that its segment is read-only, so the segment is checked here, where it becomes an address.
 */
public final class HostMemory {

    private HostMemory() {
    }

    /**
     * The address of {@code segment}, for a copy from the device. A copy to the device only reads the
     * segment, and takes {@link MemorySegment#address()}.
     *
     * @throws TornadoRuntimeException
     *     if the segment is read-only
     */
    public static long writableAddress(MemorySegment segment) {
        if (segment.isReadOnly()) {
            throw new TornadoRuntimeException("[ERROR] A read-only array cannot be copied from the device: its memory segment does not allow writes");
        }
        return segment.address();
    }

    /**
     * Checks that a copy from the device may write to {@code object}, if a memory segment backs it.
     *
     * @throws TornadoRuntimeException
     *     if the segment is read-only
     */
    public static void checkWritable(Object object) {
        MemorySegment segment = switch (object) {
            // A device view has no host memory.
            case TornadoNativeArray array when array.isDeviceView() -> null;
            case TornadoNativeArray array -> array.getSegment();
            case TornadoCollectionInterface<?> collection -> collection.getSegment();
            case TornadoImagesInterface<?> image -> image.getSegment();
            case TornadoMatrixInterface<?> matrix -> matrix.getSegment();
            case TornadoVolumesInterface<?> volume -> volume.getSegment();
            case null, default -> null;
        };
        if (segment != null) {
            writableAddress(segment);
        }
    }
}
