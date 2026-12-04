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
package uk.ac.manchester.tornado.tc.frontend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.IrParser;
import uk.ac.manchester.tornado.tc.ir.IrPrinter;
import uk.ac.manchester.tornado.tc.ir.Verifier;

/** Value objects split into their fields, on IR text (so on any JDK: no value class is compiled here). */
public class ValueObjectsTest {

    private static final String C = "value<pkg.C{re: f32, im: f32}>";

    private static String split(String text) {
        var f = IrParser.parseFunction(text);
        assertTrue(ValueObjects.uses(f));
        var problems = ValueObjects.run(f);
        assertEquals(java.util.List.of(), problems);
        assertFalse(ValueObjects.uses(f));
        assertEquals(java.util.List.of(), Verifier.verify(f, Verifier.Stage.PRE_ABI));
        var printed = IrPrinter.print(f);
        assertFalse(printed.contains("value<"), printed);
        assertFalse(printed.contains("tornado.value."), printed);
        return printed;
    }

    @Test
    public void valueTypeRoundTrips() {
        var text = """
                device @f(%x: f32) -> f32 {
                ^entry:
                  %v = tornado.value.make(%x, %x) : value<pkg.C{re: f32, im: f32}>
                  %r = tornado.value.get<field = "re">(%v) : f32
                  ret %r
                }
                """;
        assertEquals(text, IrPrinter.print(IrParser.parseFunction(text)));
    }

    @Test
    public void loopCarriedValueBecomesOneArgumentPerField() {
        var printed = split("""
                kernel @K.k(%n: i32) -> void {
                ^entry:
                  %zero = const 0 : i32
                  %f0 = const 0.0 : f32
                  %f1 = const 1.0 : f32
                  %z0 = tornado.value.make(%f0, %f1) : CTYPE
                  br ^head(%z0, %zero)
                ^head(%z: CTYPE, %i: i32) [parallel<iv = 1>]:
                  %more = icmp.slt %i, %n : i1
                  cond_br %more, ^body, ^exit
                ^body:
                  %re = tornado.value.get<field = "re">(%z) : f32
                  %im = tornado.value.get<field = "im">(%z) : f32
                  %sum = fadd %re, %im : f32
                  %z1 = tornado.value.make(%sum, %re) : CTYPE
                  %one = const 1 : i32
                  %i1 = add %i, %one : i32
                  br ^head(%z1, %i1)
                ^exit:
                  %last = tornado.value.get<field = "im">(%z) : f32
                  tornado.printf<format = "%f">(%last)
                  ret
                }
                """.replace("CTYPE", C));
        // The induction variable keeps its @Parallel mark although the value argument before it is gone.
        assertTrue(printed.contains("^head(%i: i32, %z_re: f32, %z_im: f32) [parallel<iv = 0>]"), printed);
        assertTrue(printed.contains("br ^head(%zero, %f0, %f1)"), printed);
        assertTrue(printed.contains("br ^head(%i1, %sum, %z_re)"), printed);
        assertTrue(printed.contains("%sum = fadd %z_re, %z_im : f32"), printed);
    }

    @Test
    public void nestedValueBecomesItsScalarLeaves() {
        var ray = "value<pkg.R{o: value<pkg.V{x: f32, y: f32}>, t: f32}>";
        var printed = split("""
                device @f(%n: i32, %a: f32) -> f32 {
                ^entry:
                  %zero = const 0 : i32
                  %v0 = tornado.value.make(%a, %a) : value<pkg.V{x: f32, y: f32}>
                  %r0 = tornado.value.make(%v0, %a) : RTYPE
                  br ^head(%r0, %zero)
                ^head(%r: RTYPE, %i: i32):
                  %more = icmp.slt %i, %n : i1
                  cond_br %more, ^body, ^exit
                ^body:
                  %o = tornado.value.get<field = "o">(%r) : value<pkg.V{x: f32, y: f32}>
                  %x = tornado.value.get<field = "x">(%o) : f32
                  %t = tornado.value.get<field = "t">(%r) : f32
                  %s = fadd %x, %t : f32
                  %v1 = tornado.value.with<field = "y">(%o, %s) : value<pkg.V{x: f32, y: f32}>
                  %r1 = tornado.value.with<field = "o">(%r, %v1) : RTYPE
                  %one = const 1 : i32
                  %i1 = add %i, %one : i32
                  br ^head(%r1, %i1)
                ^exit:
                  %oe = tornado.value.get<field = "o">(%r) : value<pkg.V{x: f32, y: f32}>
                  %ye = tornado.value.get<field = "y">(%oe) : f32
                  ret %ye
                }
                """.replace("RTYPE", ray));
        assertTrue(printed.contains("^head(%i: i32, %r_o_x: f32, %r_o_y: f32, %r_t: f32)"), printed);
        assertTrue(printed.contains("br ^head(%i1, %r_o_x, %s, %r_t)"), printed);
        assertTrue(printed.contains("ret %r_o_y"), printed);
    }

    @Test
    public void constructorChainFoldsToItsFields() {
        var printed = split("""
                device @f(%x: f32, %y: f32) -> f32 {
                ^entry:
                  %f0 = const 0.0 : f32
                  %a = tornado.value.make(%f0, %f0) : CTYPE
                  %b = tornado.value.with<field = "re">(%a, %x) : CTYPE
                  %c = tornado.value.with<field = "im">(%b, %y) : CTYPE
                  %g = tornado.value.get<field = "im">(%c) : f32
                  ret %g
                }
                """.replace("CTYPE", C));
        assertTrue(printed.contains("ret %y"), printed);
    }

    @Test
    public void selectBetweenValuesSelectsEachField() {
        var printed = split("""
                device @f(%c: i1, %x: f32, %y: f32) -> f32 {
                ^entry:
                  %a = tornado.value.make(%x, %y) : CTYPE
                  %b = tornado.value.make(%y, %x) : CTYPE
                  %s = select %c, %a, %b : CTYPE
                  %g = tornado.value.get<field = "re">(%s) : f32
                  ret %g
                }
                """.replace("CTYPE", C));
        assertTrue(printed.contains("select %c, %x, %y : f32"), printed);
    }

    @Test
    public void returnedValueObjectIsRefused() {
        var f = IrParser.parseFunction("""
                device @f(%x: f32) -> CTYPE {
                ^entry:
                  %v = tornado.value.make(%x, %x) : CTYPE
                  ret %v
                }
                """.replace("CTYPE", C));
        var problems = ValueObjects.run(f);
        assertEquals("TC-E1015", problems.get(0).code(), problems.toString());
    }

    @Test
    public void valueObjectPassedToACallIsRefused() {
        var f = IrParser.parseFunction("""
                device @f(%x: f32) -> f32 {
                ^entry:
                  %v = tornado.value.make(%x, %x) : CTYPE
                  %r = call @g(%v) : f32
                  ret %r
                }
                """.replace("CTYPE", C));
        var problems = ValueObjects.run(f);
        assertEquals("TC-E1015", problems.get(0).code(), problems.toString());
    }
}
