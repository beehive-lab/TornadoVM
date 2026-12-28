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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IrModule;
import uk.ac.manchester.tornado.tc.ir.IrParser;

/** The inliner gives the same kernel in every run, and tells recursion from a large call graph. */
public class InlinerTest {

    /** A chain of helpers {@code @f0 .. @f<levels - 1>}; each calls the next one {@code fan} times. */
    private static IrModule chain(int levels, int fan) {
        var text = new StringBuilder("kernel @k(%x: f32) -> void {\n^entry:\n  %r = call @f0(%x) : f32\n  ret\n}\n");
        for (int level = 0; level < levels; level++) {
            text.append("device @f").append(level).append("(%v0: f32) -> f32 {\n^entry:\n");
            for (int i = 0; i < fan; i++) {
                text.append("  %v").append(i + 1).append(level + 1 < levels ? " = call @f" + (level + 1) + "(%v" + i + ") : f32\n" : " = fadd %v" + i + ", %v0 : f32\n");
            }
            text.append("  ret %v").append(fan).append("\n}\n");
        }
        return IrParser.parseModule(text.toString());
    }

    @Test
    public void usersAreInProgramOrder() {
        // A helper's parameter with 64 users: in hash order they would come out shuffled.
        var module = chain(1, 64);
        var kernel = module.functions().get(0);
        assertEquals(List.of(), Inliner.run(module, kernel));
        var program = kernel.blocks().stream().flatMap(b -> b.insts().stream()).toList();
        var positions = kernel.params().get(0).users().stream().map((Inst user) -> program.indexOf(user)).toList();
        assertTrue(positions.size() >= 64, positions.toString());
        assertEquals(positions.stream().sorted().toList(), positions);
    }

    @Test
    public void manyCallsAreNotRecursion() {
        // 1 + 11 + 121 + 1331 calls, more than the 1024 that were once taken for recursion.
        var module = chain(4, 11);
        assertEquals(List.of(), Inliner.run(module, module.functions().get(0)));
    }

    @Test
    public void tooManyCallsSaySo() {
        // 1 + 21 + 441 + 9261 calls.
        var module = chain(4, 21);
        var problems = Inliner.run(module, module.functions().get(0));
        assertEquals("TC-E1020", problems.get(0).code());
    }

    @Test
    public void recursionIsRejected() {
        var module = IrParser.parseModule("""
                kernel @k(%x: f32) -> void {
                ^entry:
                  %r = call @a(%x) : f32
                  ret
                }
                device @a(%x: f32) -> f32 {
                ^entry:
                  %r = call @b(%x) : f32
                  ret %r
                }
                device @b(%x: f32) -> f32 {
                ^entry:
                  %r = call @a(%x) : f32
                  ret %r
                }
                """);
        var problems = Inliner.run(module, module.functions().get(0));
        assertEquals("TC-E1009", problems.get(0).code());
        assertTrue(problems.get(0).message().contains("@a calls itself"), problems.get(0).message());
    }
}
