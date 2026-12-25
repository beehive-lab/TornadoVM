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
import java.util.List;

import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Immediates;
import uk.ac.manchester.tornado.tc.ir.IrBuilder;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;

/**
 * Splits vectors that blocks take as arguments into their lanes, for a target without vector
 * registers: a loop that accumulates a vector then accumulates scalars, which loop analyses recognise.
 */
public final class VectorSplitting implements Pass {

    @Override
    public String name() {
        return "vector-splitting";
    }

    @Override
    public boolean run(Function function) {
        boolean changed = false;
        for (var block : function.blocks()) {
            if (block == function.entry()) {
                continue;
            }
            for (var vector : List.copyOf(block.args())) {
                if (!(vector.type() instanceof Type.VectorType(var element, var length))) {
                    continue;
                }
                int index = vector.index();
                var lanes = new ArrayList<Value>();
                for (int l = 0; l < length; l++) {
                    lanes.add(block.addArg(element, vector.name() + "_" + l));
                }
                for (var from : function.blocks()) {
                    var terminator = from.terminator().orElseThrow();
                    for (int s = 0; s < terminator.successors().size(); s++) {
                        if (terminator.successors().get(s).target() == block) {
                            var args = new ArrayList<>(terminator.successors().get(s).args());
                            var b = IrBuilder.insertingBefore(terminator);
                            for (int l = 0; l < length; l++) {
                                args.add(b.intrinsic("tornado.vector.lane", Immediates.of("lane", l), element, List.of(args.get(index))));
                            }
                            args.remove(index);
                            terminator.setSuccessorArgs(s, args);
                        }
                    }
                }
                var b = IrBuilder.insertingBefore(block.insts().get(0));
                vector.replaceAllUsesWith(b.intrinsic("tornado.vector.make", vector.type(), lanes));
                block.removeArg(vector);
                changed = true;
            }
        }
        return changed;
    }
}
