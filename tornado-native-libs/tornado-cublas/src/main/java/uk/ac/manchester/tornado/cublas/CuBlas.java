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
package uk.ac.manchester.tornado.cublas;

import java.util.Arrays;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.ShortArray;
import uk.ac.manchester.tornado.api.types.arrays.BFloat16Array;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.cublas.enums.CuBlasMathMode;

/**
 * Factory methods for NVIDIA cuBLAS library tasks. Each method builds a
 * {@link LibraryTaskDescriptor} consumed by
 * {@code TaskGraph#libraryTask(String, ...)}:
 *
 * <pre>
 * taskGraph.libraryTask("sgemv", CuBlas::cublasSgemv,
 *         CuBlasOperation.CUBLAS_OP_T.operation(), m, n,
 *         alpha, matrix, lda, vector, incx, beta, output, incy);
 * </pre>
 *
 * <p>
 * Note: cuBLAS assumes column-major storage. For row-major TornadoVM arrays,
 * pass {@code CUBLAS_OP_T} (or swap operands for GEMM) as with any C
 * application using cuBLAS.
 * </p>
 */
public final class CuBlas {

    public static final String LIBRARY_NAME = "nvidia/cublas";

    private CuBlas() {
    }

    /**
     * All arguments are READ_ONLY except the output. When {@code beta != 0} the
     * output operand is also read by cuBLAS (y = ... + beta * y), so it must be
     * READ_WRITE for TornadoVM to keep its device contents valid.
     */
    private static Access[] readOnlyExcept(int numArgs, int outputIndex, float beta) {
        Access[] accesses = new Access[numArgs];
        Arrays.fill(accesses, Access.READ_ONLY);
        accesses[outputIndex] = (beta != 0.0f) ? Access.READ_WRITE : Access.WRITE_ONLY;
        return accesses;
    }

    /**
     * Double-precision counterpart of {@link #readOnlyExcept(int, int, float)}. Comparing the
     * double directly matters: narrowing to float first would round a small non-zero beta to
     * 0.0f and mark an operand WRITE_ONLY that cuBLAS is going to read.
     */
    private static Access[] readOnlyExcept(int numArgs, int outputIndex, double beta) {
        Access[] accesses = new Access[numArgs];
        Arrays.fill(accesses, Access.READ_ONLY);
        accesses[outputIndex] = (beta != 0.0d) ? Access.READ_WRITE : Access.WRITE_ONLY;
        return accesses;
    }

    /**
     * Matrix-vector multiplication: {@code y = alpha * op(A) * x + beta * y}.
     *
     * <p>
     * Full description:
     * {@url https://docs.nvidia.com/cuda/cublas/index.html#cublas-t-gemv}
     * </p>
     *
     * @param operation
     *     Operation on matrix A ({@link uk.ac.manchester.tornado.cublas.enums.CuBlasOperation}).
     * @param m
     *     Number of rows of matrix A (column-major).
     * @param n
     *     Number of columns of matrix A (column-major).
     * @param alpha
     *     Scalar used for multiplication with A.
     * @param matrix
     *     Matrix A of dimensions {@code lda x n}.
     * @param lda
     *     Leading dimension of A.
     * @param vector
     *     Input vector x.
     * @param incx
     *     Stride between consecutive elements of x.
     * @param beta
     *     Scalar used for multiplication with y.
     * @param output
     *     Output vector y.
     * @param incy
     *     Stride between consecutive elements of y.
     * @return {@link LibraryTaskDescriptor}
     */
    /**
     * Dot product {@code result[0] = x . y} over {@code n} elements.
     *
     * <p>The result is written to a device-resident {@link FloatArray} rather than returned, so it
     * never leaves the GPU: a following task can consume it directly. This is what makes the
     * routine usable inside a CUDA Graph. cuBLAS is put into {@code CUBLAS_POINTER_MODE_DEVICE}
     * for the call and restored afterwards; in the default host pointer mode cuBLAS would have to
     * synchronise the stream to deliver the value, which stalls the pipeline and is illegal during
     * graph capture.</p>
     *
     * @param result
     *            single-element device buffer receiving the dot product.
     */
    public static LibraryTaskDescriptor cublasSdot(int n, FloatArray x, int incx, FloatArray y, int incy, FloatArray result) {
        Access[] access = new Access[6];
        Arrays.fill(access, Access.READ_ONLY);
        access[5] = Access.WRITE_ONLY; // result
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("cublasSdot") //
                .withParameters(new Object[] { n, x, incx, y, incy, result }) //
                .withAccess(access);
    }

    /**
     * Euclidean norm {@code result[0] = ||x||_2} over {@code n} elements, written to a
     * device-resident single-element buffer. See {@link #cublasSdot} for why the result stays on
     * the device.
     */
    public static LibraryTaskDescriptor cublasSnrm2(int n, FloatArray x, int incx, FloatArray result) {
        Access[] access = new Access[4];
        Arrays.fill(access, Access.READ_ONLY);
        access[3] = Access.WRITE_ONLY; // result
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("cublasSnrm2") //
                .withParameters(new Object[] { n, x, incx, result }) //
                .withAccess(access);
    }

    /**
     * Sum of absolute values {@code result[0] = sum(|x_i|)} over {@code n} elements, written to a
     * device-resident single-element buffer. See {@link #cublasSdot} for why the result stays on
     * the device.
     */
    public static LibraryTaskDescriptor cublasSasum(int n, FloatArray x, int incx, FloatArray result) {
        Access[] access = new Access[4];
        Arrays.fill(access, Access.READ_ONLY);
        access[3] = Access.WRITE_ONLY; // result
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("cublasSasum") //
                .withParameters(new Object[] { n, x, incx, result }) //
                .withAccess(access);
    }

    /**
     * Index of the element of {@code x} with the largest absolute value, written to a
     * device-resident single-element {@link IntArray}.
     *
     * <p><b>The index is 1-based</b>, following the BLAS convention that cuBLAS preserves: for a
     * vector whose largest element sits at Java index {@code i}, this writes {@code i + 1}.</p>
     *
     * <p>Like {@link #cublasSdot} the result stays on the device, so a following task can consume
     * it and the call is legal inside a CUDA Graph.</p>
     */
    public static LibraryTaskDescriptor cublasIsamax(int n, FloatArray x, int incx, IntArray result) {
        Access[] access = new Access[4];
        Arrays.fill(access, Access.READ_ONLY);
        access[3] = Access.WRITE_ONLY; // result
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("cublasIsamax") //
                .withParameters(new Object[] { n, x, incx, result }) //
                .withAccess(access);
    }

    /**
     * Index of the element of {@code x} with the smallest absolute value, written to a
     * device-resident single-element {@link IntArray}. <b>1-based</b>, as for
     * {@link #cublasIsamax}.
     */
    public static LibraryTaskDescriptor cublasIsamin(int n, FloatArray x, int incx, IntArray result) {
        Access[] access = new Access[4];
        Arrays.fill(access, Access.READ_ONLY);
        access[3] = Access.WRITE_ONLY; // result
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("cublasIsamin") //
                .withParameters(new Object[] { n, x, incx, result }) //
                .withAccess(access);
    }

    public static LibraryTaskDescriptor cublasSgemv(int operation, //
            int m, //
            int n, //
            float alpha, //
            FloatArray matrix, //
            int lda, //
            FloatArray vector, //
            int incx, //
            float beta, //
            FloatArray output, //
            int incy) {
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("cublasSgemv") //
                .withParameters(new Object[] { operation, m, n, alpha, matrix, lda, vector, incx, beta, output, incy }) //
                .withAccess(readOnlyExcept(11, 9, beta));
    }

    /**
     * Matrix-matrix multiplication: {@code C = alpha * op(A) * op(B) + beta * C}.
     *
     * <p>
     * Full description:
     * {@url https://docs.nvidia.com/cuda/cublas/index.html#cublas-t-gemm}
     * </p>
     *
     * @param transa
     *     Operation on matrix A.
     * @param transb
     *     Operation on matrix B.
     * @param m
     *     Number of rows of op(A) and C.
     * @param n
     *     Number of columns of op(B) and C.
     * @param k
     *     Number of columns of op(A) and rows of op(B).
     * @param alpha
     *     Scalar used for multiplication with op(A) * op(B).
     * @param matrixA
     *     Matrix A.
     * @param lda
     *     Leading dimension of A.
     * @param matrixB
     *     Matrix B.
     * @param ldb
     *     Leading dimension of B.
     * @param beta
     *     Scalar used for multiplication with C.
     * @param matrixC
     *     Output matrix C.
     * @param ldc
     *     Leading dimension of C.
     * @return {@link LibraryTaskDescriptor}
     */
    public static LibraryTaskDescriptor cublasSgemm(int transa, //
            int transb, //
            int m, //
            int n, //
            int k, //
            float alpha, //
            FloatArray matrixA, //
            int lda, //
            FloatArray matrixB, //
            int ldb, //
            float beta, //
            FloatArray matrixC, //
            int ldc) {
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("cublasSgemm") //
                .withParameters(new Object[] { transa, transb, m, n, k, alpha, matrixA, lda, matrixB, ldb, beta, matrixC, ldc }) //
                .withAccess(readOnlyExcept(13, 11, beta));
    }

    /**
     * FP64 matrix-matrix product via {@code cublasDgemm}:
     * C = alpha * op(A) * op(B) + beta * C, with all operands {@link DoubleArray}.
     *
     * <p>The double-precision counterpart of {@link #cublasSgemm}. cuBLAS is column-major, so a
     * row-major C = A * B is expressed by swapping the operands (C_cm = B_cm * A_cm), exactly as
     * for the FP32 form.</p>
     */
    public static LibraryTaskDescriptor cublasDgemm(int transa, int transb, int m, int n, int k, //
            double alpha, DoubleArray matrixA, int lda, DoubleArray matrixB, int ldb, //
            double beta, DoubleArray matrixC, int ldc) {
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("cublasDgemm") //
                .withParameters(new Object[] { transa, transb, m, n, k, alpha, matrixA, lda, matrixB, ldb, beta, matrixC, ldc }) //
                .withAccess(readOnlyExcept(13, 11, beta));
    }

    /**
     * Same as {@link #cublasSgemm} but executed with TF32 Tensor Cores
     * ({@code CUBLAS_TF32_TENSOR_OP_MATH}): FP32 inputs/outputs, ~10-bit
     * mantissa in the multiply, FP32 accumulation. Large speedup on Ampere and
     * newer at a small, usually acceptable precision cost.
     */
    public static LibraryTaskDescriptor cublasSgemmTF32(int transa, //
            int transb, //
            int m, //
            int n, //
            int k, //
            float alpha, //
            FloatArray matrixA, //
            int lda, //
            FloatArray matrixB, //
            int ldb, //
            float beta, //
            FloatArray matrixC, //
            int ldc) {
        return cublasSgemm(transa, transb, m, n, k, alpha, matrixA, lda, matrixB, ldb, beta, matrixC, ldc) //
                .withTuning(new CuBlasOptions().withMathMode(CuBlasMathMode.CUBLAS_TF32_TENSOR_OP_MATH));
    }

    /**
     * Strided-batched matrix-matrix multiplication:
     * {@code C[i] = alpha * op(A[i]) * op(B[i]) + beta * C[i]} for
     * {@code i in [0, batchCount)}, where each operand {@code X[i]} lives at
     * {@code X + i * strideX} inside one flat array. One call launches the
     * whole batch - the standard shape for transformer attention.
     *
     * <p>
     * Full description:
     * {@url https://docs.nvidia.com/cuda/cublas/index.html#cublas-t-gemmstridedbatched}
     * </p>
     */
    public static LibraryTaskDescriptor cublasSgemmStridedBatched(int transa, //
            int transb, //
            int m, //
            int n, //
            int k, //
            float alpha, //
            FloatArray matrixA, //
            int lda, //
            long strideA, //
            FloatArray matrixB, //
            int ldb, //
            long strideB, //
            float beta, //
            FloatArray matrixC, //
            int ldc, //
            long strideC, //
            int batchCount) {
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("cublasSgemmStridedBatched") //
                .withParameters(new Object[] { transa, transb, m, n, k, alpha, matrixA, lda, strideA, matrixB, ldb, strideB, beta, matrixC, ldc, strideC, batchCount }) //
                .withAccess(readOnlyExcept(17, 13, beta));
    }

    /**
     * Mixed-precision matrix-matrix multiplication via {@code cublasGemmEx}:
     * FP16 inputs and output, FP32 accumulation
     * ({@code CUBLAS_COMPUTE_32F}) on Tensor Cores. The standard inference
     * configuration: half the memory traffic of SGEMM with FP32-quality
     * accumulation.
     */
    public static LibraryTaskDescriptor cublasGemmExFP16(int transa, //
            int transb, //
            int m, //
            int n, //
            int k, //
            float alpha, //
            HalfFloatArray matrixA, //
            int lda, //
            HalfFloatArray matrixB, //
            int ldb, //
            float beta, //
            HalfFloatArray matrixC, //
            int ldc) {
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("cublasGemmExFP16") //
                .withParameters(new Object[] { transa, transb, m, n, k, alpha, matrixA, lda, matrixB, ldb, beta, matrixC, ldc }) //
                .withAccess(readOnlyExcept(13, 11, beta));
    }

    /**
     * Mixed-precision matrix-matrix multiplication via {@code cublasGemmEx}:
     * FP16 inputs, FP32 output, FP32 accumulation on Tensor Cores.
     */
    public static LibraryTaskDescriptor cublasGemmExFP16FP32(int transa, //
            int transb, //
            int m, //
            int n, //
            int k, //
            float alpha, //
            HalfFloatArray matrixA, //
            int lda, //
            HalfFloatArray matrixB, //
            int ldb, //
            float beta, //
            FloatArray matrixC, //
            int ldc) {
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("cublasGemmExFP16FP32") //
                .withParameters(new Object[] { transa, transb, m, n, k, alpha, matrixA, lda, matrixB, ldb, beta, matrixC, ldc }) //
                .withAccess(readOnlyExcept(13, 11, beta));
    }

    /**
     * {@link #cublasGemmExFP16FP32} writing {@code C} from element {@code offsetC} on: one GEMM of
     * several into column blocks of a shared output, as when separate weight matrices fill
     * side-by-side slices of each output row ({@code ldc} the full row width).
     *
     * <p>
     * The call writes only its own block, so {@code C} is always accessed {@code READ_WRITE},
     * whatever {@code beta} is: elements outside the block keep their device contents. To keep
     * host values there, transfer {@code C} to the device as well.
     * </p>
     *
     * <p>
     * The library is fastest when the output pointer is well aligned. An {@code offsetC} that is a
     * multiple of 64 elements (256 bytes) keeps the block as aligned as the start of {@code C}; any
     * other offset still gives correct results, possibly more slowly.
     * </p>
     *
     * @throws IllegalArgumentException
     *     if {@code offsetC} is negative, {@code ldc < m}, or the block does not fit in {@code C}.
     */
    public static LibraryTaskDescriptor cublasGemmExFP16FP32At(int transa, //
            int transb, //
            int m, //
            int n, //
            int k, //
            float alpha, //
            HalfFloatArray matrixA, //
            int lda, //
            HalfFloatArray matrixB, //
            int ldb, //
            float beta, //
            FloatArray matrixC, //
            int ldc, //
            int offsetC) {
        checkOutputBlock(m, n, matrixC.getSize(), ldc, offsetC);
        Access[] accesses = readOnlyExcept(14, 11, beta);
        accesses[11] = Access.READ_WRITE;
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("cublasGemmExFP16FP32At") //
                .withParameters(new Object[] { transa, transb, m, n, k, alpha, matrixA, lda, matrixB, ldb, beta, matrixC, ldc, offsetC }) //
                .withAccess(accesses);
    }

    /**
     * Checks that the column-major {@code m x n} block written from element {@code offsetC} with
     * leading dimension {@code ldc} lies inside an output of {@code size} elements.
     */
    private static void checkOutputBlock(int m, int n, long size, int ldc, int offsetC) {
        if (offsetC < 0) {
            throw new IllegalArgumentException("offsetC must not be negative: " + offsetC);
        }
        if (m <= 0 || n <= 0) {
            return;
        }
        if (ldc < m) {
            throw new IllegalArgumentException("ldc (" + ldc + ") must be at least m (" + m + ")");
        }
        long end = offsetC + (long) (n - 1) * ldc + m;
        if (end > size) {
            throw new IllegalArgumentException("Output block [" + offsetC + ", " + end + ") does not fit in C of " + size + " elements");
        }
    }

    /**
     * Mixed-precision matrix-matrix multiplication via {@code cublasGemmEx}:
     * bfloat16 inputs and output, FP32 accumulation ({@code CUBLAS_COMPUTE_32F})
     * on Tensor Cores. BF16 keeps FP32's exponent range (no {@code +-65504}
     * overflow boundary), which is why LLM inference/training favours it over FP16.
     */
    public static LibraryTaskDescriptor cublasGemmExBF16(int transa, //
            int transb, //
            int m, //
            int n, //
            int k, //
            float alpha, //
            BFloat16Array matrixA, //
            int lda, //
            BFloat16Array matrixB, //
            int ldb, //
            float beta, //
            BFloat16Array matrixC, //
            int ldc) {
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("cublasGemmExBF16") //
                .withParameters(new Object[] { transa, transb, m, n, k, alpha, matrixA, lda, matrixB, ldb, beta, matrixC, ldc }) //
                .withAccess(readOnlyExcept(13, 11, beta));
    }

    /**
     * Mixed-precision matrix-matrix multiplication via {@code cublasGemmEx}: bfloat16 inputs held
     * as their raw 16-bit patterns in {@link ShortArray}s (the upper half of the FP32 bits), FP32
     * output, FP32 accumulation ({@code CUBLAS_COMPUTE_32F}) on Tensor Cores. For code that keeps
     * bfloat16 data as bits, as mixed-precision training does; {@link #cublasGemmExBF16} takes
     * {@link BFloat16Array}s and writes bfloat16.
     */
    public static LibraryTaskDescriptor cublasGemmExBF16FP32(int transa, //
            int transb, //
            int m, //
            int n, //
            int k, //
            float alpha, //
            ShortArray matrixA, //
            int lda, //
            ShortArray matrixB, //
            int ldb, //
            float beta, //
            FloatArray matrixC, //
            int ldc) {
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("cublasGemmExBF16FP32") //
                .withParameters(new Object[] { transa, transb, m, n, k, alpha, matrixA, lda, matrixB, ldb, beta, matrixC, ldc }) //
                .withAccess(readOnlyExcept(13, 11, beta));
    }
}
