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

import uk.ac.manchester.tornado.tc.ir.Diagnostic;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Loc;
import uk.ac.manchester.tornado.tc.ir.Type.TileType;

/** Whether a device can run a tile kernel: CUDA Tile needs sm_80+, and FP8 tiles sm_90+. */
final class TileTarget {

    private TileTarget() {
    }

    /** {@code computeCapability} as 89 for 8.9. */
    static List<Diagnostic> check(Function function, int computeCapability) {
        int major = computeCapability / 10;
        int minor = computeCapability % 10;
        if (major < 8) {
            return List.of(new Diagnostic("TC-E4010", "CUDA Tile requires compute capability 8.0 or higher (Ampere and newer); device reports " + major + "." + minor,
                    "@" + function.name(), Loc.UNKNOWN));
        }
        if (major >= 9) {
            return List.of();
        }
        for (var block : function.blocks()) {
            for (var inst : block.insts()) {
                var name = TileTypes.tileIntrinsic(inst);
                if (name.isPresent() && inst.type() instanceof TileType t && t.dtype().startsWith("FP8")) {
                    return List.of(new Diagnostic("TC-E4011", "the tile operation '" + name.get().substring(5) + "' uses " + t.dtype()
                            + ", and CUDA Tile supports FP8 tiles only from compute capability 9.0 (Hopper) onwards; device reports " + major + "." + minor, "@" + function.name(),
                            inst.loc()));
                }
            }
        }
        return List.of();
    }
}
