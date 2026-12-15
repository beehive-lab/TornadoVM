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
package uk.ac.manchester.tornado.api.types.mapped.layout;

import java.util.List;

/**
 * A variable-length array of a buffer ({@code arrayLen(...).array(...)}). The {@code j}-th one starts
 * {@code offset} bytes into segment {@code j}. It holds {@code unit} times the product of its length
 * fields' values elements of {@code elementBytes} each, and segment {@code j + 1} starts right after it.
 *
 * @param lengthFields
 *     the names of the buffer's members holding its length, declared before it so that they can be read
 *     before it is
 */
public record VariableArray(String name, long offset, long elementBytes, long unit, List<String> lengthFields) {
    public VariableArray {
        lengthFields = List.copyOf(lengthFields);
    }
}
