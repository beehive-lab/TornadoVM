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
import java.util.TreeSet;
import java.util.stream.IntStream;

/**
 * The shape and element-type algebra of CUDA Tile, free of IR: each function either returns the
 * result or throws {@link IllegalArgumentException} with the reason, which the typing rules turn
 * into a diagnostic at the instruction.
 */
final class TileShapes {

    private TileShapes() {
    }

    static boolean isPowerOfTwo(long n) {
        return n > 0 && (n & (n - 1)) == 0;
    }

    /** Elementwise broadcasting: equal ranks, and an extent of 1 stretches to the other. */
    static List<Integer> broadcast(List<Integer> a, List<Integer> b) {
        if (a.size() != b.size()) {
            throw new IllegalArgumentException("tile operands of rank " + a.size() + " and " + b.size());
        }
        var shape = new ArrayList<Integer>(a.size());
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).equals(b.get(i)) && a.get(i) != 1 && b.get(i) != 1) {
                throw new IllegalArgumentException("dimension " + i + " does not broadcast: " + a.get(i) + " against " + b.get(i));
            }
            shape.add(Math.max(a.get(i), b.get(i)));
        }
        return shape;
    }

    /** {@code broadcast} folded over several shapes. */
    static List<Integer> broadcast(List<List<Integer>> shapes) {
        var shape = shapes.getFirst();
        for (var other : shapes.subList(1, shapes.size())) {
            shape = broadcast(shape, other);
        }
        return shape;
    }

    /** The result of a reduction: the reduced axis kept as extent 1 (a prefix scan keeps it whole). */
    static List<Integer> reduce(List<Integer> shape, int axis, boolean scan) {
        if (scan) {
            return shape;
        }
        var result = new ArrayList<>(shape);
        result.set(axis, 1);
        return result;
    }

    static List<Integer> transpose(List<Integer> shape) {
        if (shape.size() != 2) {
            throw new IllegalArgumentException("transpose needs a rank-2 tile");
        }
        return List.of(shape.get(1), shape.get(0));
    }

    /** Axis {@code i} of the result is axis {@code order[i]} of the operand; each axis exactly once. */
    static List<Integer> permute(List<Integer> shape, List<Integer> order) {
        int rank = shape.size();
        if (order.size() != rank || !new TreeSet<>(order).equals(new TreeSet<>(IntStream.range(0, rank).boxed().toList()))) {
            throw new IllegalArgumentException("permute needs each of the tile's " + rank + " axes once, got " + order);
        }
        return order.stream().map(shape::get).toList();
    }

    static List<Integer> concat(List<Integer> a, List<Integer> b, int axis) {
        var shape = new ArrayList<>(a);
        shape.set(axis, a.get(axis) + b.get(axis));
        return shape;
    }

    /** {@code (m, k) x (k, n) -> (m, n)}. */
    static List<Integer> matmul(List<Integer> left, List<Integer> right) {
        if (left.size() != 2 || right.size() != 2 || !left.get(1).equals(right.get(0))) {
            throw new IllegalArgumentException("matmul shapes do not fit: " + left + " times " + right);
        }
        return List.of(left.get(0), right.get(1));
    }

    /** matmul's widening of the element type (CUDA Tile mmaf/mmai). */
    static String matmulResult(String dtype) {
        return switch (dtype) {
            case "S8", "S32" -> "S32";
            case "FP8_E4M3", "FP8_E5M2", "F16" -> "F16";
            case "F64" -> "F64";
            default -> "F32";
        };
    }

    /**
     * Gather and scatter index tiles hold element indices, as S32: the device computes
     * {@code rows * pitch + columns} in the index element type, which S8 would wrap past 127.
     */
    static boolean isIndexType(String dtype) {
        return dtype.equals("S32");
    }
}
