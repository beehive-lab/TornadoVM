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

import java.util.List;
import java.util.Optional;

import uk.ac.manchester.tornado.tc.ir.ApiTypes;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Type.TileType;
import uk.ac.manchester.tornado.tc.ir.Value;

/** Constructors and queries for tile types and tile instructions, shared by the tile passes. */
final class TileTypes {

    private TileTypes() {
    }

    static TileType tile(String dtype, List<Integer> shape) {
        return new TileType(dtype, shape, false);
    }

    static TileType view(String dtype, List<Integer> shape) {
        return new TileType(dtype, shape, true);
    }

    /** {@code v}'s tile type, empty while it is still an opaque TileContext object. */
    static Optional<TileType> of(Value v) {
        return v.type() instanceof TileType t ? Optional.of(t) : Optional.empty();
    }

    /** A TileContext object the frontend left untyped (a tile, view or partition). */
    static boolean isOpaque(Type type) {
        return ApiTypes.isTileObject(type);
    }

    /** The name of {@code inst} if it is a {@code tile.*} intrinsic. */
    static Optional<String> tileIntrinsic(Inst inst) {
        return inst.opcode() instanceof Opcode.Intrinsic(var name) && name.startsWith("tile.") ? Optional.of(name) : Optional.empty();
    }
}
