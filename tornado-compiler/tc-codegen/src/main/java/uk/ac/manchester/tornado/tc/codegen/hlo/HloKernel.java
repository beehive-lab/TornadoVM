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

/**
 * A kernel compiled for one launch grid and one set of array lengths.
 *
 * @param proto   the serialised {@code HloModuleProto}
 * @param text    the module as HLO text, for reading
 * @param inputs  the module's parameters, in order
 * @param outputs the elements of the module's result tuple, in order: the new contents of every array the kernel writes
 */
public record HloKernel(String name, byte[] proto, String text, List<Argument> inputs, List<Argument> outputs) {

    /** Kernel parameter {@code parameter}, or the field {@code field} of that object: an array of {@code count} elements, or a scalar. */
    public record Argument(int parameter, String field, HloType type, long count, boolean scalar) {
        public long bytes() {
            return count * type.bytes();
        }
    }
}
