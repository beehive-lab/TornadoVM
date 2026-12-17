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

/**
 * FFTs from cuFFTDx, called inside a tile kernel through MathDx Tile ({@code cufftdx::tiles} in CUDA
 * Tile C++, {@code nvmath.tile.fft} in Python). Obtained with {@link TileContext#fft()}.
 *
 * <p>
 * There is no complex element type: a complex tile is an F32 or F64 tile whose trailing axis has extent
 * 2 and holds (real, imaginary). A transform runs along one axis of the complex dimensions (one to
 * three of them, power-of-two extents) and is applied to every line along the others, so a
 * {@code (Batch, N, 2)} tile transformed along axis 1 is {@code Batch} independent length-{@code N}
 * FFTs. Transforms are unnormalised in both directions: a forward transform followed by an inverse one
 * multiplies by {@code N}. The forward transform uses {@code exp(-2 pi i k n / N)}.
 * </p>
 *
 * <p>
 * Large transforms need enough worker warps per CTA to compile; ask for them with
 * {@link TileContext#hintWorkerWarps(int)}. On the JVM these run a plain-Java DFT.
 * </p>
 */
public final class TileFft {

    TileFft() {
    }

    /**
     * @param data
     *     complex tile {@code (d0, ..., 2)}
     * @param axis
     *     complex axis to transform, a compile-time constant
     * @return the forward transform, shaped like {@code data}
     */
    public Tile fft(Tile data, int axis) {
        return complexTransform(data, axis, -1);
    }

    /**
     * @param data
     *     complex tile {@code (d0, ..., 2)}
     * @param axis
     *     complex axis to transform, a compile-time constant
     * @return the inverse transform (unnormalised), shaped like {@code data}
     */
    public Tile ifft(Tile data, int axis) {
        return complexTransform(data, axis, +1);
    }

    /**
     * @param data
     *     real tile {@code (d0, ...)}
     * @param axis
     *     axis to transform, a compile-time constant
     * @param layout
     *     the spectrum layout
     * @return the complex spectrum {@code (d0, ..., 2)}
     */
    public Tile rfft(Tile data, int axis, FftLayout layout) {
        int[] shape = new int[data.getRank() + 1];
        System.arraycopy(data.getShape(), 0, shape, 0, data.getRank());
        shape[data.getRank()] = 2;
        Tile complex = Tile.allocate(data.getDType(), shape);
        for (int i = 0; i < data.getElementCount(); i++) {
            complex.getData()[2 * i] = data.getData()[i];
        }
        return complexTransform(complex, axis, -1);
    }

    /**
     * The complex-to-real inverse transform (unnormalised). As in cuFFT, only bins {@code 0 .. N/2} are
     * read, as the half of a Hermitian spectrum, and the imaginary parts of bins 0 and {@code N/2} are ignored.
     *
     * @param spectrum
     *     complex tile {@code (d0, ..., 2)}
     * @param axis
     *     complex axis to transform, a compile-time constant
     * @param layout
     *     the spectrum layout
     * @return the real signal {@code (d0, ...)}
     */
    public Tile irfft(Tile spectrum, int axis, FftLayout layout) {
        int rank = checkComplex(spectrum, axis);
        int[] shape = new int[rank];
        System.arraycopy(spectrum.getShape(), 0, shape, 0, rank);
        int n = shape[axis];
        // Rebuild the Hermitian spectrum from bins 0 .. N/2, then take the real part of the inverse.
        Tile hermitian = Tile.allocate(spectrum.getDType(), spectrum.getShape().clone());
        forEachLine(shape, axis, (base, stride) -> {
            for (int k = 0; k < n; k++) {
                int source = k <= n / 2 ? k : n - k;
                double re = spectrum.getData()[2 * (base + source * stride)];
                double im = k <= n / 2 ? spectrum.getData()[2 * (base + source * stride) + 1] : -spectrum.getData()[2 * (base + source * stride) + 1];
                if (k == 0 || 2 * k == n) {
                    im = 0.0;
                }
                hermitian.getData()[2 * (base + k * stride)] = re;
                hermitian.getData()[2 * (base + k * stride) + 1] = im;
            }
        });
        Tile inverse = complexTransform(hermitian, axis, +1);
        Tile real = Tile.allocate(spectrum.getDType(), shape);
        for (int i = 0; i < real.getElementCount(); i++) {
            real.getData()[i] = inverse.getData()[2 * i];
        }
        return MathDxReference.rounded(real);
    }

    /**
     * The elementwise complex product of two complex tiles of one shape {@code (..., 2)}, for example a
     * spectrum times a filter's spectrum in an FFT convolution. Pairs are multiplied as complex numbers,
     * not as independent reals.
     *
     * @param a
     *     complex tile
     * @param b
     *     complex tile of the same shape
     * @return {@code a * b}
     */
    public Tile complexMul(Tile a, Tile b) {
        if (a.getRank() != b.getRank() || a.getDimension(a.getRank() - 1) != 2 || a.getElementCount() != b.getElementCount()) {
            throw new IllegalArgumentException("complexMul takes two complex tiles of one shape (..., 2)");
        }
        Tile out = Tile.allocate(a.getDType(), a.getShape().clone());
        for (int i = 0; i < a.getElementCount(); i += 2) {
            double ar = a.getData()[i];
            double ai = a.getData()[i + 1];
            double br = b.getData()[i];
            double bi = b.getData()[i + 1];
            out.getData()[i] = ar * br - ai * bi;
            out.getData()[i + 1] = ar * bi + ai * br;
        }
        return MathDxReference.rounded(out);
    }

    // ------------------------------------------------------------------ reference DFT

    @FunctionalInterface
    private interface Line {
        void at(int base, int stride);
    }

    /** Calls {@code line} for every line of {@code shape} along {@code axis}: its first element's index and its stride, in elements. */
    private static void forEachLine(int[] shape, int axis, Line line) {
        int stride = 1;
        for (int d = axis + 1; d < shape.length; d++) {
            stride *= shape[d];
        }
        int count = 1;
        for (int extent : shape) {
            count *= extent;
        }
        int span = stride * shape[axis];
        for (int outer = 0; outer < count / span; outer++) {
            for (int inner = 0; inner < stride; inner++) {
                line.at(outer * span + inner, stride);
            }
        }
    }

    private static int checkComplex(Tile data, int axis) {
        int rank = data.getRank() - 1;
        if (rank < 1 || rank > 3 || data.getDimension(rank) != 2 || axis < 0 || axis >= rank) {
            throw new IllegalArgumentException("expected a complex tile (d0, ..., 2) of one to three dimensions and an axis among them");
        }
        return rank;
    }

    /** A DFT along {@code axis} of a complex tile, with {@code exp(sign 2 pi i k n / N)}. */
    private static Tile complexTransform(Tile data, int axis, int sign) {
        int rank = checkComplex(data, axis);
        int[] shape = new int[rank];
        System.arraycopy(data.getShape(), 0, shape, 0, rank);
        int n = shape[axis];
        Tile out = Tile.allocate(data.getDType(), data.getShape().clone());
        forEachLine(shape, axis, (base, stride) -> {
            for (int k = 0; k < n; k++) {
                double re = 0;
                double im = 0;
                for (int j = 0; j < n; j++) {
                    double angle = sign * 2 * Math.PI * ((long) k * j % n) / n;
                    double xr = data.getData()[2 * (base + j * stride)];
                    double xi = data.getData()[2 * (base + j * stride) + 1];
                    re += xr * Math.cos(angle) - xi * Math.sin(angle);
                    im += xr * Math.sin(angle) + xi * Math.cos(angle);
                }
                out.getData()[2 * (base + k * stride)] = re;
                out.getData()[2 * (base + k * stride) + 1] = im;
            }
        });
        return MathDxReference.rounded(out);
    }
}
