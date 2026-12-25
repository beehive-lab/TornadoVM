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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.IrParser;

public class HloEmitterTest {

    private static final String INCREMENT = """
            kernel @K.increment(%a: array<i8>, %i: i64) -> void {
            ^entry:
              %v = array.load %a[%i] : i8
              %one = const 1 : i8
              %w = add %v, %one : i8
              array.store %a[%i], %w
              ret
            }
            """;

    private static String increment(long length) {
        var one = new long[] { 1, 1, 1 };
        return HloEmitter.emit(IrParser.parseFunction(INCREMENT), "increment", one, one, Map.of(0, length), Map.of(), true).text();
    }

    /** The index stays 64 bits wide where the array has elements that 32 bits do not reach. */
    @Test
    public void indicesOfALongArrayAreNotNarrowed() {
        assertFalse(increment((1L << 31) + 64).contains("s32"), increment((1L << 31) + 64));
        assertFalse(increment(1L << 31).contains("s32"));
        assertTrue(increment(1024).contains("s32"));
    }
}
