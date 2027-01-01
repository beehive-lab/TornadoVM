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

import uk.ac.manchester.tornado.tc.ir.Attribute;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.analysis.IntRanges;

/**
 * Marks int and long additions, subtractions and multiplications that cannot overflow {@code nsw}. The
 * emitter prints this arithmetic with Java's wrap-around unless it is marked, and arithmetic that may wrap
 * hides from the device compiler that consecutive indices are consecutive addresses. AMD's compiler then
 * neither combines the loads of a stencil nor strength-reduces the index of a matrix product, which made
 * these kernels 2.4 and 1.6 times slower than signed C; a wrapping loop increment also hides the trip count
 * (euler on CUDA: 9.5% slower).
 *
 * <p>The proof is by {@link IntRanges}: the exact result fits the type for all operands that can reach the
 * instruction. In {@code for (int i = 0; i < n; i++)} the index is below {@code n} in the body, so
 * {@code i + 1} is at most {@code MAX_VALUE} for any {@code n}; {@code i * 512 + k} needs constant bounds,
 * which most kernels have by the time TC compiles them.</p>
 *
 * <p>The mark holds where the instruction is. A pass that moves arithmetic has to run before this one.</p>
 */
public final class NoWrapInference implements Pass {

    @Override
    public String name() {
        return "no-wrap";
    }

    @Override
    public boolean run(Function function) {
        IntRanges ranges = null;
        boolean changed = false;
        for (var block : function.blocks()) {
            for (var inst : block.insts()) {
                if (!(inst.opcode() instanceof Opcode.Binary(var op)) || op != Opcode.BinaryOp.ADD && op != Opcode.BinaryOp.SUB && op != Opcode.BinaryOp.MUL
                        || !inst.type().equals(Type.I32) && !inst.type().equals(Type.I64) || inst.hasAttribute("nsw")) {
                    continue;
                }
                if (ranges == null) {
                    ranges = new IntRanges(function);
                }
                if (ranges.cannotOverflow(inst)) {
                    inst.addAttribute(Attribute.of("nsw"));
                    changed = true;
                }
            }
        }
        return changed;
    }
}
