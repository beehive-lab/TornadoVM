/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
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
 */
package uk.ac.manchester.tornado.api.types.matrix;

/**
 * A 16 x 16 tile of the B operand of a matrix-fragment multiply-accumulate (row k, column j), with FP16 data.
 * <p>
 * On a device this is an opaque register fragment held by a fragment group (see
 * {@code KernelContext.fragmentGroupSize()}): each lane holds part of the tile in a layout the backend chooses, so
 * kernels reach its values only through the {@code KernelContext} fragment methods. On the JVM (sequential
 * execution) every lane holds the whole tile in {@link #values}.
 */
public final class MatrixFragmentB {

    /** Rows and columns of the tile. */
    public static final int SIZE = 16;

    /** 16 x 16 values, row-major (k, column j); only materialised for JVM (sequential) execution. */
    public final float[] values;

    public MatrixFragmentB() {
        this.values = new float[SIZE * SIZE];
    }

    public float get(int row, int col) {
        return values[row * SIZE + col];
    }

    public void set(int row, int col, float value) {
        values[row * SIZE + col] = value;
    }
}
