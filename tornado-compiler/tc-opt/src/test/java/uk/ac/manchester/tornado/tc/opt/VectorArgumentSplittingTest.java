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
package uk.ac.manchester.tornado.tc.opt;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.IrParser;
import uk.ac.manchester.tornado.tc.ir.IrPrinter;
import uk.ac.manchester.tornado.tc.ir.Verifier;

/** A vector that a loop accumulates becomes one accumulation for each lane. */
public class VectorArgumentSplittingTest {

    @Test
    public void aSumOfVectorsIsASumForEachLane() {
        var function = IrParser.parseFunction("""
                kernel @K.sum(%a: array<f32>, %out: array<f32>, %n: i32) -> void {
                ^entry:
                  %zero = const 0 : i32
                  %one = const 1 : i32
                  %f = const 0.0 : f32
                  %start = tornado.vector.make(%f, %f) : vec<2 x f32>
                  br ^loop(%zero, %start)
                ^loop(%i: i32, %sum: vec<2 x f32>):
                  %done = icmp.sge %i, %n : i1
                  cond_br %done, ^end, ^body
                ^body:
                  %x = array.load %a[%i] : f32
                  %s0 = tornado.vector.lane<lane = 0>(%sum) : f32
                  %s1 = tornado.vector.lane<lane = 1>(%sum) : f32
                  %t0 = fadd %s0, %x : f32
                  %t1 = fadd %s1, %s1 : f32
                  %next = tornado.vector.make(%t0, %t1) : vec<2 x f32>
                  %j = add %i, %one : i32
                  br ^loop(%j, %next)
                ^end:
                  array.store %out[%zero], %sum
                  ret
                }
                """);
        PassManager.withoutUnrolling(Verifier.Stage.PRE_ABI).run(function);
        var text = new IrPrinter(false).printFunction(function);
        assertTrue(function.blocks().stream().flatMap(b -> b.args().stream()).noneMatch(a -> a.type().text().startsWith("vec") && a.block() != function.entry()), text);
        // The vector is put together once, after the loop.
        assertFalse(text.contains("vector.lane"), text);
        assertTrue(text.indexOf("vector.make") > text.indexOf("fadd") && text.indexOf("vector.make") == text.lastIndexOf("vector.make"), text);
    }
}
