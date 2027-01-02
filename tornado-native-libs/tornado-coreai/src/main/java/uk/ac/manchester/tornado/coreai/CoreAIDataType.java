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
package uk.ac.manchester.tornado.coreai;

import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.api.types.arrays.ShortArray;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;

/** Element types of a Core AI model's arrays, and the TornadoVM array that holds each of them. */
public enum CoreAIDataType {
    FLOAT16(HalfFloatArray.class),
    FLOAT32(FloatArray.class),
    FLOAT64(DoubleArray.class),
    INT8(ByteArray.class),
    UINT8(ByteArray.class),
    INT16(ShortArray.class),
    INT32(IntArray.class),
    INT64(LongArray.class),
    /** One byte for each value, 0 or 1. */
    BOOL(ByteArray.class);

    private final Class<? extends TornadoNativeArray> arrayClass;

    CoreAIDataType(Class<? extends TornadoNativeArray> arrayClass) {
        this.arrayClass = arrayClass;
    }

    /** The TornadoVM array a task passes for this type. */
    public Class<? extends TornadoNativeArray> arrayClass() {
        return arrayClass;
    }
}
