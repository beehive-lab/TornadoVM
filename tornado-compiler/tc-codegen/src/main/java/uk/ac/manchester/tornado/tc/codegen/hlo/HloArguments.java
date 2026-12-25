/*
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
package uk.ac.manchester.tornado.tc.codegen.hlo;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What a kernel's arguments are, by parameter index.
 *
 * @param lengths elements of each array
 * @param fields  the fields of each object, in the objects its fields hold too
 * @param aliases for an array given more than once, the first parameter it is given as
 * @param shared  for each array that a field of an object and something else both hold, all its places. Each has a
 *                copy of its own on the device, so a kernel that writes one must not use another
 */
public record HloArguments(Map<Integer, Long> lengths, Map<Integer, List<Field>> fields, Map<Integer, Integer> aliases, Set<Set<Place>> shared) {

    /** Where an array is given: as a parameter, with an empty {@code field}, or as the field of one. */
    public record Place(int parameter, String field) {
    }

    /** A field of an object as an array: a primitive has one element. {@code path} is {@code storage}, or {@code matrix.storage} in an object of the object. */
    public record Field(String path, HloType type, long length) {
    }

    public static HloArguments of(Map<Integer, Long> lengths) {
        return new HloArguments(lengths, Map.of(), Map.of(), Set.of());
    }
}
