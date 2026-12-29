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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.IrParser;
import uk.ac.manchester.tornado.tc.ir.IrPrinter;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;

/**
 * How ABI lowering addresses arrays: element 0 at the array pointer, whatever reaches it, and a length
 * that does not fold travels with the array.
 *
 * <p>
 * Two arrays swapped around a loop reach the loop's block arguments from the loop itself, so anything
 * decided per block argument means solving a cycle. The length of such an array is a companion block
 * argument, and the cycle must close on it rather than recurse forever.
 * </p>
 */
public class ArrayAddressingTest {

    /** Two arrays carried around a loop and swapped on the backedge; the bound is the first one's length. */
    private static final String SWAP = """
            kernel @K.swap(%a: array<f32>, %b: array<f32>) -> void {
            ^entry:
              %zero = const 0 : i32
              br ^loop(%a, %b, %zero)
            ^loop(%x: array<f32>, %y: array<f32>, %i: i32):
              %n = array.length %x : i32
              %more = icmp.slt %i, %n : i1
              cond_br %more, ^body, ^done
            ^body:
              %v = array.load %x[%i] : f32
              array.store %y[%i], %v
              %one = const 1 : i32
              %i1 = add %i, %one : i32
              br ^loop(%y, %x, %i1)
            ^done:
              ret
            }
            """;

    @Test
    public void elementsAreAddressedFromThePointer() {
        for (var target : List.of(TargetCaps.CUDA_SM89, TargetCaps.OPENCL_GENERIC, TargetCaps.METAL_APPLE, TargetCaps.HIP_GFX942)) {
            var function = IrParser.parseFunction(SWAP);
            var result = AbiLowering.lower(function, target, List.of(), Map.of(0, 64L, 1, 64L), AbiLowering.Mode.KERNEL);
            assertTrue(result.diagnostics().isEmpty(), target.dialect() + ": " + result.diagnostics());
            var text = IrPrinter.print(function);
            assertFalse(text.contains("_data"), target.dialect() + ": no data pointer is derived past a header:\n" + text);
            assertFalse(text.contains("const 16 : i64"), target.dialect() + ": no header offset:\n" + text);
        }
    }

    @Test
    public void aLengthCarriedAroundALoopIsAHiddenParameterPerArray() {
        var function = IrParser.parseFunction(SWAP);
        var result = AbiLowering.lower(function, TargetCaps.CUDA_SM89, List.of(), Map.of(), AbiLowering.Mode.KERNEL);
        assertTrue(result.diagnostics().isEmpty(), result.diagnostics().toString());
        // Either array can be the one whose length is read, so both lengths are passed.
        assertEquals(List.of(0, 1), result.lengthArguments());
        var text = IrPrinter.print(function);
        assertTrue(text.contains("%a_len: i64") && text.contains("%b_len: i64"), text);
        assertTrue(text.contains("%x_len: i64"), "the loop's array carries its length as a block argument:\n" + text);
    }
}
