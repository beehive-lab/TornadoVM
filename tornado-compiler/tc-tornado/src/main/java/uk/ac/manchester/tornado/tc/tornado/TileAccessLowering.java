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

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Immediates;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type.TileType;
import uk.ac.manchester.tornado.tc.ir.Value;
import uk.ac.manchester.tornado.tc.ir.analysis.Constants;

/**
 * Rewrites of tile memory accesses that need the types {@link TileTypeInference} gave:
 * <ul>
 * <li>a partition load or store becomes its masked form unless every tile lies inside the tensor
 * (CUDA Tile does not bounds-check the unmasked forms);</li>
 * <li>an atomic gains the element pointer operands CUDA Tile needs, as it has no read-modify-write on
 * a partition view;</li>
 * <li>a gather or scatter gains the view's element pointer, offset and row pitch.</li>
 * </ul>
 */
final class TileAccessLowering {

    private final Function function;

    TileAccessLowering(Function function) {
        this.function = function;
    }

    /** Applies every rewrite, or throws the first {@link TileTypeError}. */
    void lower() {
        for (var block : function.blocks()) {
            for (var inst : block.insts()) {
                TileTypes.tileIntrinsic(inst).ifPresent(name -> lower(inst, name));
            }
        }
    }

    private void lower(Inst inst, String name) {
        if (name.startsWith("tile.atomic.")) {
            addAtomicOperands(inst, name);
        } else if (name.startsWith("tile.gather") || name.startsWith("tile.scatter")) {
            addElementOperands(inst, name);
        } else if ((name.equals("tile.load") || name.equals("tile.store")) && !fits(inst.operand(0))) {
            // The masked forms zero-pad reads and drop out-of-bounds writes (PartitionView's contract).
            inst.setOpcode(new Opcode.Intrinsic(name + "_masked"));
        }
    }

    // ---------------------------------------------------------------- masked partition access

    /** Whether every tile of {@code partition} lies inside its tensor: each view extent is a constant the tile shape divides. */
    private static boolean fits(Value partition) {
        if (!(partition instanceof Inst p && p.type() instanceof TileType tile)) {
            return false;
        }
        var view = TensorViewOperands.of(p.operand(0));
        if (view.isEmpty()) {
            return false;
        }
        var extents = view.get().extents();
        var shape = tile.shape();
        if (extents.size() != shape.size()) {
            return false;
        }
        for (int i = 0; i < shape.size(); i++) {
            var extent = Constants.integer(extents.get(i));
            if (extent.isEmpty() || extent.getAsLong() % shape.get(i) != 0) {
                return false;
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- atomics

    /** {@code tile.atomic.<op>(partition, tile, indices...)} gains {@code (buffer[, row extent])}. */
    private void addAtomicOperands(Inst inst, String name) {
        var view = inst.operand(0) instanceof Inst partition ? TensorViewOperands.of(partition.operand(0)) : Optional.<TensorViewOperands>empty();
        if (view.isEmpty() || view.get().strided()) {
            throw new TileTypeError(TileTypeError.UNSUPPORTED, name + " needs a partition of a plain view (view(...), not viewStrided)", function, inst);
        }
        inst.addOperand(view.get().array());
        int rank = ((TileType) inst.operand(0).type()).shape().size();
        if (rank == 2) {
            inst.addOperand(view.get().extents().get(1));
        }
    }

    // ---------------------------------------------------------------- gather and scatter

    /**
     * A gather or scatter addresses single elements: its operands gain {@code (array, offset, row
     * stride)} for a strided view, {@code (array[, column extent])} for a plain one, and its
     * immediates record which ({@code strided}). A scatter's index and value tiles are checked here,
     * as it produces no value for the typing rules to check.
     */
    private void addElementOperands(Inst inst, String name) {
        int rank = inst.immediates().requireInt("rank");
        var view = TensorViewOperands.of(inst.operand(0))
                .orElseThrow(() -> new TileTypeError(TileTypeError.MISMATCH, name.substring(5) + " needs a tensor view (TileContext.view or viewStrided)", function, inst));
        if (view.rank() != rank) {
            throw new TileTypeError(TileTypeError.MISMATCH, name.substring(5) + " with " + rank + " index tile(s) on a rank-" + view.rank() + " view", function, inst);
        }
        if (name.startsWith("tile.scatter")) {
            checkScatter(inst, rank, name.endsWith("masked"));
        }
        inst.setImmediates(Immediates.of("rank", rank, "strided", view.strided() ? 1 : 0));
        inst.addOperand(view.array());
        if (view.strided()) {
            inst.addOperand(view.offset());
            inst.addOperand(view.rowStride());
        } else if (rank == 2) {
            inst.addOperand(view.extents().get(1));
        }
    }

    private void checkScatter(Inst inst, int rank, boolean masked) {
        var operands = new TileTypeRules.Operands(function, inst, "tile.scatter");
        var values = operands.tile(1 + rank).orElseThrow(() -> operands.error(TileTypeError.MISMATCH, "the values of this scatter are not a typed tile"));
        var shapes = new ArrayList<List<Integer>>();
        for (int i = 1; i <= rank; i++) {
            var index = operands.tile(i).orElseThrow(() -> operands.error(TileTypeError.MISMATCH, "a scatter index is not a typed tile"));
            operands.checkIndex(index);
            shapes.add(index.shape());
        }
        if (masked) {
            var mask = operands.tile(2 + rank).orElseThrow(() -> operands.error(TileTypeError.MISMATCH, "the mask of this scatter is not a typed tile"));
            shapes.add(mask.shape());
        }
        shapes.add(values.shape());
        // The element pointers are broadcast to the values' shape: indices or a mask that would widen
        // it address elements the values do not cover.
        var shape = operands.shapes(() -> TileShapes.broadcast(shapes));
        if (!shape.equals(values.shape())) {
            throw operands.error(TileTypeError.MISMATCH, "the scatter indices and mask broadcast to " + shape + ", wider than the values' shape " + values.shape());
        }
    }

    /**
     * The operands of a {@code tile.view} or {@code tile.view_strided}: {@code view(array[, dtype],
     * extents...)} and {@code view_strided(array[, dtype], offset, rows, columns, row stride)} (the
     * dtype operand is absent when the element type is an immediate).
     */
    private record TensorViewOperands(Value array, List<Value> extents, boolean strided, Value offset, Value rowStride) {

        static Optional<TensorViewOperands> of(Value v) {
            if (!(v instanceof Inst view && view.opcode() instanceof Opcode.Intrinsic(var name))) {
                return Optional.empty();
            }
            var ops = view.operands();
            int first = view.immediates().has("elem") ? 1 : 2;
            return switch (name) {
                case "tile.view" -> Optional.of(new TensorViewOperands(ops.get(0), ops.subList(first, ops.size()), false, null, null));
                case "tile.view_strided" -> Optional.of(new TensorViewOperands(ops.get(0), ops.subList(first + 1, first + 3), true, ops.get(first), ops.get(first + 3)));
                default -> Optional.empty();
            };
        }

        int rank() {
            return extents.size();
        }
    }
}
