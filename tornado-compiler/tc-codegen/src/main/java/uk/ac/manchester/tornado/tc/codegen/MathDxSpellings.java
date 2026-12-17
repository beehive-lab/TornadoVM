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
package uk.ac.manchester.tornado.tc.codegen;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.TileLibrary;
import uk.ac.manchester.tornado.tc.ir.Type.TileType;

/**
 * CUDA Tile C++ for the MathDx Tile operations of a TileContext kernel: the library routines
 * ({@code cusolverdx::tiles}, {@code cublasdx::tiles}, {@code cufftdx::tiles}), the results of a routine
 * with several, the complex product, and the headers and marker line a kernel that calls them starts with.
 */
final class MathDxSpellings {

    private MathDxSpellings() {
    }

    /** The code generation feature of a library: the kernel calls one of its routines. */
    static CDialect.Feature feature(TileLibrary.Library library) {
        return switch (library) {
            case CUSOLVERDX -> CDialect.Feature.MATHDX_CUSOLVERDX;
            case CUBLASDX -> CDialect.Feature.MATHDX_CUBLASDX;
            case CUFFTDX -> CDialect.Feature.MATHDX_CUFFTDX;
        };
    }

    /**
     * The marker line naming the libraries the kernel calls, then their headers; nothing for a kernel that
     * calls none. The runtime reads the marker to link each library's tilelib.
     */
    static List<String> prelude(Set<CDialect.Feature> features) {
        var libraries = java.util.Arrays.stream(TileLibrary.Library.values()).filter(l -> features.contains(feature(l))).toList();
        if (libraries.isEmpty()) {
            return List.of();
        }
        var lines = new ArrayList<String>();
        lines.add(TileLibrary.MARKER + libraries.stream().map(TileLibrary.Library::id).collect(Collectors.joining(" ")));
        libraries.forEach(l -> lines.add("#include \"" + l.header() + "\""));
        return lines;
    }

    /** The C++ of a MathDx operation, or empty if {@code name} is another tile operation. */
    static Optional<String> expression(String name, Inst inst, List<String> ops) {
        var routine = TileLibrary.routine(name);
        if (routine.isPresent()) {
            return Optional.of(call(routine.get(), inst, ops));
        }
        if (name.equals(TileLibrary.GET)) {
            // Several results come back as ct::experimental::multi_outputs, whose fields are F0, F1, ...
            return Optional.of(ops.get(0) + ".F" + TileSpellings.intConstant(inst.operand(1)));
        }
        if (name.equals("tile.complex_mul")) {
            return Optional.of(complexMultiply(((TileType) inst.type()).shape(), ops.get(0), ops.get(1)));
        }
        return Optional.empty();
    }

    /** A routine call: tile operands, then the C++ tag of each mode in the library's namespace. */
    private static String call(TileLibrary.Routine routine, Inst inst, List<String> ops) {
        var namespace = routine.library().id() + "::tiles::";
        var args = new ArrayList<>(ops.subList(0, routine.tiles()));
        for (int i = 0; i < routine.modes().size(); i++) {
            args.add(namespace + routine.modes().get(i).tag((int) TileSpellings.intConstant(inst.operand(routine.tiles() + i))));
        }
        return namespace + routine.cpp() + "(" + String.join(", ", args) + ")";
    }

    /**
     * The complex product of two tiles whose trailing axis of extent 2 holds (real, imaginary), formed
     * from the real and imaginary planes with {@code ct::extract} and joined with {@code ct::cat}.
     */
    private static String complexMultiply(List<Integer> shape, String a, String b) {
        int last = shape.size() - 1;
        var plane = new ArrayList<>(shape);
        plane.set(last, 1);
        var planeType = TileSpellings.shapeType(plane) + "{}";
        var zeros = "0, ".repeat(last);
        String ar = "ct::extract(" + a + ", " + planeType + ", " + zeros + "0)";
        String ai = "ct::extract(" + a + ", " + planeType + ", " + zeros + "1)";
        String br = "ct::extract(" + b + ", " + planeType + ", " + zeros + "0)";
        String bi = "ct::extract(" + b + ", " + planeType + ", " + zeros + "1)";
        return "ct::cat(" + ar + " * " + br + " - " + ai + " * " + bi + ", " + ar + " * " + bi + " + " + ai + " * " + br + ", " + last + "_ic)";
    }
}
