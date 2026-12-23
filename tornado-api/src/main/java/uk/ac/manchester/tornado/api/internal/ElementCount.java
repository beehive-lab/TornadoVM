/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.api.internal;

/**
 * Computes how many elements the storage of a vector collection, matrix, image or volume needs.
 */
public final class ElementCount {

    private ElementCount() {
    }

    /**
     * Multiplies the dimensions of a data structure.
     *
     * @param dimensions
     *     the size of each dimension, with the number of values per element as the last one if it is not 1
     * @return the number of values to store
     * @throws IllegalArgumentException
     *     if the result does not fit in an {@code int}, which is the index type of the TornadoVM arrays
     */
    public static int of(int... dimensions) {
        long count = 1;
        for (int dimension : dimensions) {
            count *= dimension;
            if (count != (int) count) {
                throw new IllegalArgumentException("Too many elements: " + describe(dimensions) + " is more than the maximum of " + Integer.MAX_VALUE + " that a TornadoVM array can hold");
            }
        }
        return (int) count;
    }

    private static String describe(int[] dimensions) {
        var text = new StringBuilder();
        for (int dimension : dimensions) {
            text.append(text.isEmpty() ? "" : " x ").append(dimension);
        }
        return text.toString();
    }
}
