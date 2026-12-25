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
import java.util.function.Supplier;

import uk.ac.manchester.tornado.tc.codegen.hlo.Affine.Axis;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloModule.Op;

/**
 * A kernel value for every point of the computation at once: a tensor with one dimension per axis it
 * depends on, in axis order. The operation is built on first use, so a product that ends up in a
 * {@code dot} is never computed element by element.
 */
final class Tensor {

    final HloType type;
    final List<Axis> axes;
    /** The value as an affine function of the axes, or null. */
    final Affine affine;
    /** The factors of a floating-point product, or null. */
    final Tensor left;
    final Tensor right;
    /** For a condition that is the negation of another one, that one. */
    final Tensor negationOf;
    private Supplier<Op> make;
    private Op op;

    Tensor(HloType type, List<Axis> axes, Affine affine, Tensor left, Tensor right, Tensor negationOf, Supplier<Op> make) {
        this.type = type;
        this.axes = List.copyOf(axes);
        this.affine = affine;
        this.left = left;
        this.right = right;
        this.negationOf = negationOf;
        this.make = make;
    }

    Op op() {
        if (op == null) {
            op = make.get();
            make = null;
        }
        return op;
    }

    boolean isConstant() {
        return affine != null && affine.isConstant();
    }

    boolean is(long value) {
        return isConstant() && affine.constant() == value;
    }

    long[] shape() {
        return shape(axes);
    }

    static long[] shape(List<Axis> axes) {
        return axes.stream().mapToLong(a -> a.extent).toArray();
    }
}
