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
package uk.ac.manchester.tornado.tc.tornado;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.IrParser;
import uk.ac.manchester.tornado.tc.ir.IrPrinter;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;
import uk.ac.manchester.tornado.tc.ir.Verifier;

/** Parameters that wrap one array become that array. */
public class ArrayParametersTest {

    @Test
    public void vectorsAndObjectsWithOneArrayAreUnwrapped() {
        var function = IrParser.parseFunction("""
                kernel @K.scale(%v: vec<4 x f32>, %a: obj<VectorFloat4>, %o: obj<Pair>) -> void {
                ^entry:
                  %zero = const 0 : i32
                  %s = field.load %a, "storage" : array<f32>
                  %x = array.load %s[%zero] : f32
                  %l = tornado.vector.lane<lane = 1>(%v) : f32
                  %y = fmul %x, %l : f32
                  array.store %s[%zero], %y
                  %w = tornado.vector.insert<lane = 0>(%v, %y) : vec<4 x f32>
                  tornado.vector.store_param(%v, %w)
                  %p = field.load %o, "first" : array<f32>
                  %q = field.load %o, "second" : array<f32>
                  %z = array.load %p[%zero] : f32
                  array.store %q[%zero], %z
                  ret
                }
                """);
        ArrayParameters.run(function);
        var text = new IrPrinter(false).printFunction(function);
        assertEquals(List.of(), Verifier.verify(function, Verifier.Stage.PRE_ABI), text);
        var floats = new Type.ArrayType(Type.F32);
        // The last one has two arrays, which one array cannot stand for.
        assertEquals(List.of(floats, floats, new Type.ObjectType("Pair")), function.params().stream().map(Value::type).toList());
        assertTrue(text.contains("array.load %v[") && text.contains("array.store %v[") && !text.contains("store_param") && !text.contains("\"storage\""), text);
    }
}
