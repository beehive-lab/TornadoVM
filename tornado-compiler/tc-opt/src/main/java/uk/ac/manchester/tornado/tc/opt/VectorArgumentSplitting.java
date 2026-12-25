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

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import uk.ac.manchester.tornado.tc.ir.Block;
import uk.ac.manchester.tornado.tc.ir.BlockArg;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Immediates;
import uk.ac.manchester.tornado.tc.ir.IrBuilder;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;

/**
 * Passes the lanes of a vector to a block instead of the vector: {@code sum = Float4.add(sum, x)} in a
 * loop becomes four scalar sums, which are recognised as reductions like any other.
 */
public final class VectorArgumentSplitting implements Pass {

    @Override
    public String name() {
        return "split-vector-arguments";
    }

    @Override
    public boolean run(Function function) {
        boolean changed = false;
        for (var block : function.blocks()) {
            if (block == function.entry()) {
                continue;
            }
            for (var arg : List.copyOf(block.args())) {
                if (arg.type() instanceof Type.VectorType vector) {
                    split(function, block, arg, vector);
                    changed = true;
                }
            }
        }
        return changed;
    }

    private static void split(Function function, Block block, BlockArg arg, Type.VectorType vector) {
        int index = block.args().indexOf(arg);
        for (var predecessor : function.blocks()) {
            var terminator = predecessor.terminator().orElse(null);
            if (terminator == null) {
                continue;
            }
            for (int s = 0; s < terminator.successors().size(); s++) {
                var successor = terminator.successors().get(s);
                if (successor.target() != block) {
                    continue;
                }
                var values = new ArrayList<Value>(successor.args());
                var passed = values.remove(index);
                var b = IrBuilder.insertingBefore(terminator);
                for (int l = 0; l < vector.length(); l++) {
                    values.add(b.intrinsic("tornado.vector.lane", Immediates.of("lane", l), vector.element(), List.of(passed)));
                }
                terminator.setSuccessorArgs(s, values);
            }
        }
        var lanes = new ArrayList<Value>();
        for (int l = 0; l < vector.length(); l++) {
            lanes.add(block.addArg(vector.element(), arg.name().isEmpty() ? "" : arg.name() + "_" + l));
        }
        // The vector is put together at each use, not in the block: in a loop, that would be one more use of its lanes.
        for (var user : new LinkedHashSet<>(arg.users())) {
            var whole = IrBuilder.insertingBefore(user).intrinsic("tornado.vector.make", vector, lanes);
            for (int i = 0; i < user.operandCount(); i++) {
                if (user.operand(i) == arg) {
                    user.setOperand(i, whole);
                }
            }
            for (int s = 0; s < user.successors().size(); s++) {
                var passed = user.successors().get(s).args();
                if (passed.contains(arg)) {
                    user.setSuccessorArgs(s, passed.stream().map(v -> v == arg ? whole : v).toList());
                }
            }
        }
        block.removeArg(arg);
    }
}
