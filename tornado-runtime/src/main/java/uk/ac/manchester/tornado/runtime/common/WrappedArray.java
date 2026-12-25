/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.runtime.common;

import java.lang.reflect.Field;
import java.util.Arrays;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.api.types.common.PrimitiveStorage;

/**
 * The array that holds the elements of a vector, a vector collection, an image, a matrix or a volume:
 * a TornadoVM native array or a Java array of primitives.
 */
public final class WrappedArray {

    private static final ClassValue<Field> FIELDS = new ClassValue<>() {
        @Override
        protected Field computeValue(Class<?> type) {
            return Arrays.stream(FieldLayout.of(type).fields(true)) //
                    .filter(f -> f.getType().isArray() || TornadoNativeArray.class.isAssignableFrom(f.getType())) //
                    .findFirst().orElseThrow(() -> new TornadoRuntimeException("[ERROR] " + type.getName() + " holds no array"));
        }
    };

    private WrappedArray() {
    }

    public static Object of(PrimitiveStorage<?> object) {
        return FieldLayout.get(FIELDS.get(object.getClass()), object);
    }
}
