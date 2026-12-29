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

import java.util.Optional;

import uk.ac.manchester.tornado.tc.ir.BlockArg;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.Type.TileType;

/**
 * Gives every tile value its static type by applying {@link TileTypeRules} until nothing changes.
 * Instructions are visited in block order; a block argument (a loop-carried tile) takes the type of
 * the first incoming value that is known, and the loop body is revisited with it. A value that is
 * still untyped at the end is an error.
 */
final class TileTypeInference {

    /** Enough for any nest of loop-carried tiles: each round types at least one more value. */
    private static final int MAX_ROUNDS = 16;

    private final Function function;

    TileTypeInference(Function function) {
        this.function = function;
    }

    /** Types every tile value of the function, or throws the first {@link TileTypeError}. */
    void infer() {
        boolean changed = true;
        for (int round = 0; changed && round < MAX_ROUNDS; round++) {
            changed = false;
            for (var block : function.blocks()) {
                for (var arg : block.args()) {
                    changed |= typeBlockArg(arg);
                }
                for (var inst : block.insts()) {
                    changed |= typeInst(inst);
                }
            }
        }
        requireAllTyped();
    }

    private boolean typeBlockArg(BlockArg arg) {
        if (!TileTypes.isOpaque(arg.type())) {
            return false;
        }
        var incoming = incomingTile(arg);
        incoming.ifPresent(arg::setType);
        return incoming.isPresent();
    }

    private boolean typeInst(Inst inst) {
        var name = TileTypes.tileIntrinsic(inst);
        if (name.isEmpty() || !inst.producesValue() || !TileTypes.isOpaque(inst.type())) {
            return false;
        }
        var rule = TileTypeRules.lookup(name.get())
                .orElseThrow(() -> new TileTypeError(TileTypeError.UNSUPPORTED, "tile operation " + name.get() + " is not compiled by TC yet", function, inst));
        var type = rule.apply(new TileTypeRules.Operands(function, inst, name.get()));
        type.ifPresent(inst::setType);
        return type.isPresent();
    }

    /** The type of the first value a branch passes to {@code arg} that is already a typed tile. */
    private Optional<TileType> incomingTile(BlockArg arg) {
        int index = arg.block().args().indexOf(arg);
        for (var block : function.blocks()) {
            var terminator = block.terminator();
            if (terminator.isEmpty()) {
                continue;
            }
            for (var successor : terminator.get().successors()) {
                if (successor.target() == arg.block() && index < successor.args().size() && successor.args().get(index).type() instanceof TileType t) {
                    return Optional.of(t);
                }
            }
        }
        return Optional.empty();
    }

    private void requireAllTyped() {
        for (var block : function.blocks()) {
            for (var inst : block.insts()) {
                var name = TileTypes.tileIntrinsic(inst);
                if (name.isPresent() && inst.producesValue() && TileTypes.isOpaque(inst.type())) {
                    throw new TileTypeError(TileTypeError.MISMATCH, "the type of this tile value cannot be determined (" + name.get() + ")", function, inst);
                }
            }
        }
    }
}
