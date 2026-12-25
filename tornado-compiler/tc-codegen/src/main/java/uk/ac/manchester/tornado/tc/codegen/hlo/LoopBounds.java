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

import uk.ac.manchester.tornado.tc.ir.BlockArg;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;
import uk.ac.manchester.tornado.tc.ir.analysis.CountedLoop;
import uk.ac.manchester.tornado.tc.ir.analysis.DominatorTree;
import uk.ac.manchester.tornado.tc.ir.analysis.LoopForest;

/**
 * Moves what a loop's exit test reads from arrays ({@code j < lengths.get(0)}) before the loop, when the loop
 * does not write those arrays. The bound is then one value, which {@link HloEmitter} needs to know.
 */
final class LoopBounds {

    private LoopBounds() {
    }

    static void hoist(Function function, HloArguments arguments) {
        for (var loop : new LoopForest(function, new DominatorTree(function)).loops()) {
            var entries = function.predecessors().get(loop.header()).stream().filter(b -> !loop.contains(b)).toList();
            if (entries.size() != 1) {
                continue;
            }
            // The header runs whenever the block before it does, if that block goes nowhere else.
            var before = entries.get(0).terminator().orElseThrow();
            if (before.successors().size() != 1) {
                continue;
            }
            for (var inst : List.copyOf(loop.header().insts())) {
                boolean moves = switch (inst.opcode()) {
                    case Opcode.ArrayLoad load -> !written(function, loop, arguments, inst.operand(0));
                    case Opcode.ConstInt c -> true;
                    case Opcode.Convert c -> true;
                    case Opcode.Binary(var op) -> op == Opcode.BinaryOp.ADD || op == Opcode.BinaryOp.SUB || op == Opcode.BinaryOp.MUL;
                    default -> false;
                };
                if (moves && inst.operands().stream().allMatch(o -> CountedLoop.isInvariant(o, loop))) {
                    inst.moveBefore(before);
                }
            }
        }
    }

    /** Whether the loop may write the array {@code array}, which has to be a parameter to be told from others. */
    private static boolean written(Function function, LoopForest.Loop loop, HloArguments arguments, Value array) {
        int read = parameter(function, arguments, array);
        if (read < 0) {
            return true;
        }
        for (var block : loop.body()) {
            for (var inst : block.insts()) {
                boolean writes = switch (inst.opcode()) {
                    case Opcode.ArrayStore s -> true;
                    case Opcode.Store s -> true;
                    case Opcode.Intrinsic i -> true;
                    default -> false;
                };
                if (writes && inst.operands().stream().anyMatch(o -> isMemory(o) && mayBe(function, arguments, o, read))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isMemory(Value value) {
        return !(value.type() instanceof Type.IntType || value.type() instanceof Type.FloatType || value.type() instanceof Type.VectorType);
    }

    private static boolean mayBe(Function function, HloArguments arguments, Value memory, int parameter) {
        if (memory instanceof Inst inst) {
            return switch (inst.opcode()) {
                case Opcode.Alloca a -> false;
                case Opcode.PointerIndex p -> mayBe(function, arguments, inst.operand(0), parameter);
                default -> true;
            };
        }
        int other = parameter(function, arguments, memory);
        return other < 0 || other == parameter;
    }

    /** The first parameter that {@code array} is passed as, or -1 when it is not a parameter. */
    private static int parameter(Function function, HloArguments arguments, Value array) {
        int index = array instanceof BlockArg arg ? function.params().indexOf(arg) : -1;
        return index < 0 ? -1 : arguments.aliases().getOrDefault(index, index);
    }
}
