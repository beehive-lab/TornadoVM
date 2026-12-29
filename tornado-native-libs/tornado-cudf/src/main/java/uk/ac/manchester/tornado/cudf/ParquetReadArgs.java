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
package uk.ac.manchester.tornado.cudf;

/**
 * The row-group range of a {@link Cudf#readParquetColumns} task, as a provider reads it from the
 * task's arguments 1 and 2: two ints captured when the graph was built, or, from the overload that
 * takes a holder, the holder's {@code [start, count]} as they are when the task runs.
 */
public final class ParquetReadArgs {

    private ParquetReadArgs() {
    }

    /** The first row group of the read. */
    public static int rowGroupStart(Object first) {
        return first instanceof int[] holder ? holder[0] : (Integer) first;
    }

    /** The row groups of the read, 0 for every row group from the first. */
    public static int rowGroupCount(Object first, Object second) {
        return first instanceof int[] holder ? holder[1] : (Integer) second;
    }
}
