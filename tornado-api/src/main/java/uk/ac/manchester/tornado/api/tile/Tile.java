/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester.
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
package uk.ac.manchester.tornado.api.tile;

import uk.ac.manchester.tornado.api.types.BFloat16;
import uk.ac.manchester.tornado.api.types.FP8;
import uk.ac.manchester.tornado.api.types.HalfFloat;

/**
 * An immutable, compile-time shaped, dense array of scalars: the unit of work of the tile
 * programming model, and the direct analogue of {@code ct::tile<E, ct::shape<...>>}.
 *
 * <p>
 * On an accelerator a {@link Tile} never exists as a Java object. Every {@link TileContext}
 * call that produces one is intrinsified by the backend, and the value lives in whatever
 * registers, shared memory or tensor-core fragments the tile compiler chooses. The fields
 * below exist so that the same kernel method also runs on the JVM, which keeps kernels
 * debuggable and gives unit tests a reference implementation.
 * </p>
 *
 * <p>
 * Every dimension must be a power of two and known at compile time. The code generator
 * rejects a shape that does not constant-fold rather than bailing out of the sketch.
 * </p>
 */
public final class Tile {

    private final DType dtype;
    private final int[] shape;
    private final double[] data;

    Tile(DType dtype, int[] shape, double[] data) {
        this.dtype = dtype;
        this.shape = shape;
        this.data = data;
    }

    static Tile allocate(DType dtype, int[] shape) {
        int elements = 1;
        for (int dimension : shape) {
            elements *= dimension;
        }
        return new Tile(dtype, shape, new double[elements]);
    }

    public DType getDType() {
        return dtype;
    }

    public int getRank() {
        return shape.length;
    }

    public int getDimension(int axis) {
        return shape[axis];
    }

    int[] getShape() {
        return shape;
    }

    double[] getData() {
        return data;
    }

    /**
     * Reads one element of the JVM-side representation, for tests and host-side debugging. There
     * is no device meaning: on an accelerator a tile has no host-visible elements.
     */
    public double getElement(int index) {
        return data[index];
    }

    /**
     * The value an element of type {@code dtype} holds once {@code value} is stored in it. The
     * JVM path computes in {@code double}, so each operation passes its result through here:
     * floating-point types round, and integers wrap at their width, as on the device.
     */
    static double round(DType dtype, double value) {
        return switch (dtype) {
            case F32, TF32 -> (float) value;
            case F16 -> new HalfFloat((float) value).getFloat32();
            case BF16 -> roundToBFloat16((float) value);
            case FP8_E4M3 -> FP8.e4m3ToFloat(FP8.e4m3FromFloat((float) value));
            case FP8_E5M2 -> FP8.e5m2ToFloat(FP8.e5m2FromFloat((float) value));
            case S32 -> (int) (long) value;
            case S8 -> (byte) (long) value;
            case F64, PRED -> value;
        };
    }

    /**
     * {@code value} as a BF16, with ties to even as on the device. {@link BFloat16#bf16FromFloat}
     * rounds ties away from zero. A BF16 is the upper half of a float.
     */
    private static float roundToBFloat16(float value) {
        if (Float.isNaN(value)) {
            return value;
        }
        int bits = Float.floatToRawIntBits(value);
        int odd = bits >>> 16 & 1;
        return Float.intBitsToFloat(bits + 0x7FFF + odd & 0xFFFF0000);
    }

    /**
     * {@code x * y + z} in a 16-bit floating-point type, rounded once. The product is exact in
     * {@code double}. The sum is first rounded to odd, in {@code double} and then in {@code float},
     * which keeps what the last rounding needs to know.
     */
    static double fusedMultiplyAdd16(DType dtype, double x, double y, double z) {
        double product = x * y;
        double sum = product + z;
        if (!Double.isFinite(sum)) {
            return round(dtype, sum);
        }
        double part = sum - product;
        double error = (product - (sum - part)) + (z - part);
        if (error != 0 && (Double.doubleToRawLongBits(sum) & 1) == 0) {
            sum = error > 0 ? Math.nextUp(sum) : Math.nextDown(sum);
        }
        float narrow = (float) sum;
        if (Float.isFinite(narrow) && narrow != sum && (Float.floatToRawIntBits(narrow) & 1) == 0) {
            narrow = sum > narrow ? Math.nextUp(narrow) : Math.nextDown(narrow);
        }
        return round(dtype, narrow);
    }

    /** {@link #round} of a product. Two ints are multiplied as ints, because a double cannot hold the low bits of a large product. */
    static double multiply(DType dtype, double left, double right) {
        return dtype == DType.S32 ? (int) left * (int) right : round(dtype, left * right);
    }

    int getElementCount() {
        return data.length;
    }

    /**
     * @return the CUDA Tile C++ declaration of this tile, for example
     *     {@code ct::tile<float, ct::shape<64, 64>>}. Used by the code generator and by
     *     diagnostics; on the JVM path it is only ever informational.
     */
    public String toCppType() {
        return DType.tileCppType(dtype, shape);
    }
}
