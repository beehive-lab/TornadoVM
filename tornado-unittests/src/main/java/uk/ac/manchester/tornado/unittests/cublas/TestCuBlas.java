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
package uk.ac.manchester.tornado.unittests.cublas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Random;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.BFloat16Array;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.arrays.ShortArray;
import uk.ac.manchester.tornado.cublas.CuBlas;
import uk.ac.manchester.tornado.cublas.CuBlasOptions;
import uk.ac.manchester.tornado.cublas.enums.CuBlasOperation;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;
import uk.ac.manchester.tornado.cublas.provider.CuBlasLibraryProvider;
import uk.ac.manchester.tornado.cublas.provider.HipBlasLibraryProvider;
import uk.ac.manchester.tornado.unittests.common.TornadoVMCUDANotSupported;
import uk.ac.manchester.tornado.unittests.common.TornadoVMHIPNotSupported;

/**
 * Unit tests for cuBLAS library tasks (hybrid API). Skipped (JUnit assumption)
 * unless the default device is on the CUDA backend and libtornado-cublas is
 * loadable.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.cublas.TestCuBlas
 * </code>
 */
public class TestCuBlas extends TornadoTestBase {

    private static final int SIZE = 128;
    private static final Random random = new Random(42);

    /**
     * cuBLAS library tasks require the CUDA backend and cuBLAS, or the HIP backend and hipBLAS.
     * Following the test-infra convention, unavailable configurations throw the
     * typed *NotSupported exceptions that the TornadoTestRunner counts as
     * [UNSUPPORTED] (a JUnit Assume would be silently reported as PASS).
     */
    @BeforeEach
    public void cuBlasMustBeAvailable() {
        TornadoVMBackendType backendType = getTornadoRuntime().getDefaultDevice().getTornadoVMBackend();
        if (backendType == TornadoVMBackendType.HIP) {
            if (!HipBlasLibraryProvider.isAvailable()) {
                throw new TornadoVMHIPNotSupported("hipBLAS is not available on this host");
            }
            return;
        }
        if (backendType != TornadoVMBackendType.CUDA) {
            String message = "cuBLAS library tasks require the CUDA or HIP backend (default device is " + backendType + ")";
            switch (backendType) {
                case OPENCL, METAL -> assertNotBackend(backendType, message);
                default -> throw new TornadoVMCUDANotSupported(message);
            }
        }
        if (!CuBlasLibraryProvider.isAvailable()) {
            throw new TornadoVMCUDANotSupported("cuBLAS is not available on this host");
        }
    }

    private static FloatArray randomArray(int size) {
        FloatArray array = new FloatArray(size);
        for (int i = 0; i < size; i++) {
            array.set(i, random.nextFloat());
        }
        return array;
    }

    private static void matrixVectorJava(FloatArray matrix, FloatArray vector, FloatArray output, int m, int n) {
        for (int i = 0; i < m; i++) {
            float sum = 0.0f;
            for (int j = 0; j < n; j++) {
                sum += matrix.get(i * n + j) * vector.get(j);
            }
            output.set(i, sum);
        }
    }

    private static void matrixMultiplyJava(FloatArray a, FloatArray b, FloatArray c, int size) {
        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) {
                float sum = 0.0f;
                for (int p = 0; p < size; p++) {
                    sum += a.get(i * size + p) * b.get(p * size + j);
                }
                c.set(i * size + j, sum);
            }
        }
    }

    public static void addOne(FloatArray array) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, array.get(i) + 1.0f);
        }
    }

    @Test
    public void testSgemv() throws TornadoExecutionPlanException {
        FloatArray matrix = randomArray(SIZE * SIZE);
        FloatArray vector = randomArray(SIZE);
        FloatArray output = new FloatArray(SIZE);
        FloatArray expected = new FloatArray(SIZE);

        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrix, vector) //
                .libraryTask("sgemv", CuBlas::cublasSgemv, //
                        CuBlasOperation.CUBLAS_OP_T.operation(), SIZE, SIZE, 1.0f, matrix, SIZE, vector, 1, 0.0f, output, 1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }

        matrixVectorJava(matrix, vector, expected, SIZE, SIZE);
        for (int i = 0; i < SIZE; i++) {
            assertEquals(expected.get(i), output.get(i), 0.01f);
        }
    }

    @Test
    public void testSgemvBeta() throws TornadoExecutionPlanException {
        FloatArray matrix = randomArray(SIZE * SIZE);
        FloatArray vector = randomArray(SIZE);
        FloatArray output = randomArray(SIZE);
        FloatArray expected = new FloatArray(SIZE);
        final float beta = 0.5f;

        FloatArray initialOutput = new FloatArray(SIZE);
        for (int i = 0; i < SIZE; i++) {
            initialOutput.set(i, output.get(i));
        }

        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrix, vector, output) //
                .libraryTask("sgemv", CuBlas::cublasSgemv, //
                        CuBlasOperation.CUBLAS_OP_T.operation(), SIZE, SIZE, 1.0f, matrix, SIZE, vector, 1, beta, output, 1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }

        matrixVectorJava(matrix, vector, expected, SIZE, SIZE);
        for (int i = 0; i < SIZE; i++) {
            assertEquals(expected.get(i) + beta * initialOutput.get(i), output.get(i), 0.01f);
        }
    }

    @Test
    public void testSgemm() throws TornadoExecutionPlanException {
        FloatArray matrixA = randomArray(SIZE * SIZE);
        FloatArray matrixB = randomArray(SIZE * SIZE);
        FloatArray matrixC = new FloatArray(SIZE * SIZE);
        FloatArray expected = new FloatArray(SIZE * SIZE);

        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrixA, matrixB) //
                .libraryTask("sgemm", CuBlas::cublasSgemm, //
                        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                        SIZE, SIZE, SIZE, 1.0f, matrixB, SIZE, matrixA, SIZE, 0.0f, matrixC, SIZE) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, matrixC);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }

        matrixMultiplyJava(matrixA, matrixB, expected, SIZE);
        for (int i = 0; i < SIZE * SIZE; i++) {
            assertEquals(expected.get(i), matrixC.get(i), 0.01f * Math.max(1.0f, Math.abs(expected.get(i))));
        }
    }

    @Test
    public void testSgemmTF32() throws TornadoExecutionPlanException {
        FloatArray matrixA = randomArray(SIZE * SIZE);
        FloatArray matrixB = randomArray(SIZE * SIZE);
        FloatArray matrixC = new FloatArray(SIZE * SIZE);
        FloatArray expected = new FloatArray(SIZE * SIZE);

        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrixA, matrixB) //
                .libraryTask("sgemmTF32", CuBlas::cublasSgemmTF32, //
                        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                        SIZE, SIZE, SIZE, 1.0f, matrixB, SIZE, matrixA, SIZE, 0.0f, matrixC, SIZE) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, matrixC);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }

        matrixMultiplyJava(matrixA, matrixB, expected, SIZE);
        for (int i = 0; i < SIZE * SIZE; i++) {
            // TF32: 10-bit mantissa multiply, relaxed tolerance
            assertEquals(expected.get(i), matrixC.get(i), 0.05f * Math.max(1.0f, Math.abs(expected.get(i))));
        }
    }

    @Test
    public void testSgemmWorkspace() throws TornadoExecutionPlanException {
        FloatArray matrixA = randomArray(SIZE * SIZE);
        FloatArray matrixB = randomArray(SIZE * SIZE);
        FloatArray matrixC = new FloatArray(SIZE * SIZE);
        FloatArray expected = new FloatArray(SIZE * SIZE);
        final CuBlasOptions options = new CuBlasOptions().withWorkspace(32L * 1024 * 1024);

        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrixA, matrixB) //
                .libraryTask("sgemm", (Integer ta, Integer tb, Integer m, Integer n, Integer k, Float alpha, FloatArray a, Integer lda, FloatArray b, Integer ldb, Float beta, FloatArray c,
                        Integer ldc) -> CuBlas.cublasSgemm(ta, tb, m, n, k, alpha, a, lda, b, ldb, beta, c, ldc).withTuning(options), //
                        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                        SIZE, SIZE, SIZE, 1.0f, matrixB, SIZE, matrixA, SIZE, 0.0f, matrixC, SIZE) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, matrixC);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            for (int i = 0; i < 3; i++) {
                plan.execute();
            }
        }

        matrixMultiplyJava(matrixA, matrixB, expected, SIZE);
        for (int i = 0; i < SIZE * SIZE; i++) {
            assertEquals(expected.get(i), matrixC.get(i), 0.01f * Math.max(1.0f, Math.abs(expected.get(i))));
        }
    }

    @Test
    public void testGemmExFP16() throws TornadoExecutionPlanException {
        HalfFloatArray matrixA = new HalfFloatArray(SIZE * SIZE);
        HalfFloatArray matrixB = new HalfFloatArray(SIZE * SIZE);
        HalfFloatArray matrixC = new HalfFloatArray(SIZE * SIZE);
        for (int i = 0; i < SIZE * SIZE; i++) {
            matrixA.set(i, new HalfFloat(random.nextFloat()));
            matrixB.set(i, new HalfFloat(random.nextFloat()));
        }

        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrixA, matrixB) //
                .libraryTask("gemmEx", CuBlas::cublasGemmExFP16, //
                        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                        SIZE, SIZE, SIZE, 1.0f, matrixB, SIZE, matrixA, SIZE, 0.0f, matrixC, SIZE) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, matrixC);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }

        for (int i = 0; i < SIZE; i++) {
            for (int j = 0; j < SIZE; j++) {
                float sum = 0.0f;
                for (int p = 0; p < SIZE; p++) {
                    sum += matrixA.get(i * SIZE + p).getFloat32() * matrixB.get(p * SIZE + j).getFloat32();
                }
                assertEquals(sum, matrixC.get(i * SIZE + j).getFloat32(), 2e-3f * Math.max(1.0f, Math.abs(sum)));
            }
        }
    }

    @Test
    public void testGemmExBF16() throws TornadoExecutionPlanException {
        BFloat16Array matrixA = new BFloat16Array(SIZE * SIZE);
        BFloat16Array matrixB = new BFloat16Array(SIZE * SIZE);
        BFloat16Array matrixC = new BFloat16Array(SIZE * SIZE);
        for (int i = 0; i < SIZE * SIZE; i++) {
            matrixA.setFloat(i, random.nextFloat());
            matrixB.setFloat(i, random.nextFloat());
        }

        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrixA, matrixB) //
                .libraryTask("gemmEx", CuBlas::cublasGemmExBF16, //
                        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                        SIZE, SIZE, SIZE, 1.0f, matrixB, SIZE, matrixA, SIZE, 0.0f, matrixC, SIZE) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, matrixC);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }

        // bfloat16 inputs, FP32 Tensor Core accumulation: 7 mantissa bits give a looser bound.
        for (int i = 0; i < SIZE; i++) {
            for (int j = 0; j < SIZE; j++) {
                float sum = 0.0f;
                for (int p = 0; p < SIZE; p++) {
                    sum += matrixA.getFloat(i * SIZE + p) * matrixB.getFloat(p * SIZE + j);
                }
                assertEquals(sum, matrixC.getFloat(i * SIZE + j), 6e-2f * Math.max(1.0f, Math.abs(sum)));
            }
        }
    }

    @Test
    public void testGemmExFP16FP32() throws TornadoExecutionPlanException {
        HalfFloatArray matrixA = new HalfFloatArray(SIZE * SIZE);
        HalfFloatArray matrixB = new HalfFloatArray(SIZE * SIZE);
        FloatArray matrixC = new FloatArray(SIZE * SIZE);
        for (int i = 0; i < SIZE * SIZE; i++) {
            matrixA.set(i, new HalfFloat(random.nextFloat()));
            matrixB.set(i, new HalfFloat(random.nextFloat()));
        }

        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrixA, matrixB) //
                .libraryTask("gemmEx", CuBlas::cublasGemmExFP16FP32, //
                        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                        SIZE, SIZE, SIZE, 1.0f, matrixB, SIZE, matrixA, SIZE, 0.0f, matrixC, SIZE) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, matrixC);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }

        for (int i = 0; i < SIZE; i++) {
            for (int j = 0; j < SIZE; j++) {
                float sum = 0.0f;
                for (int p = 0; p < SIZE; p++) {
                    sum += matrixA.get(i * SIZE + p).getFloat32() * matrixB.get(p * SIZE + j).getFloat32();
                }
                assertEquals(sum, matrixC.get(i * SIZE + j), 1e-3f * Math.max(1.0f, Math.abs(sum)));
            }
        }
    }

    private static HalfFloatArray randomHalfArray(int size) {
        HalfFloatArray array = new HalfFloatArray(size);
        for (int i = 0; i < size; i++) {
            array.set(i, new HalfFloat(random.nextFloat() - 0.5f));
        }
        return array;
    }

    /** Checks row-major {@code c[r][offset + j] = x[r] . w[j]} for {@code j < n}. */
    private static void assertBlock(HalfFloatArray x, HalfFloatArray w, FloatArray c, int m, int n, int k, int ldc, int offset) {
        for (int r = 0; r < m; r++) {
            for (int j = 0; j < n; j++) {
                float expected = 0.0f;
                for (int p = 0; p < k; p++) {
                    expected += x.get(r * k + p).getFloat32() * w.get(j * k + p).getFloat32();
                }
                assertEquals(expected, c.get(r * ldc + offset + j), 1e-3f * Math.max(1.0f, Math.abs(expected)));
            }
        }
    }

    /**
     * Two GEMMs fill side-by-side column blocks of one output: {@code C [m][n0 + n1] = X . [W0 | W1]^T}.
     */
    @Test
    public void testGemmExFP16FP32At() throws TornadoExecutionPlanException {
        final int m = SIZE;
        final int k = SIZE;
        final int n0 = 192;
        final int n1 = 64;
        final int ldc = n0 + n1;
        HalfFloatArray x = randomHalfArray(m * k);
        HalfFloatArray w0 = randomHalfArray(n0 * k);
        HalfFloatArray w1 = randomHalfArray(n1 * k);
        FloatArray c = new FloatArray(m * ldc);

        int opT = CuBlasOperation.CUBLAS_OP_T.operation();
        int opN = CuBlasOperation.CUBLAS_OP_N.operation();
        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, w0, w1) //
                .libraryTask("block0", CuBlas::cublasGemmExFP16FP32At, opT, opN, n0, m, k, 1.0f, w0, k, x, k, 0.0f, c, ldc, 0) //
                .libraryTask("block1", CuBlas::cublasGemmExFP16FP32At, opT, opN, n1, m, k, 1.0f, w1, k, x, k, 0.0f, c, ldc, n0) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }

        assertBlock(x, w0, c, m, n0, k, ldc, 0);
        assertBlock(x, w1, c, m, n1, k, ldc, n0);
    }

    /**
     * A single block GEMM with {@code beta == 0} must leave the rest of {@code C} as the host set it.
     */
    @Test
    public void testGemmExFP16FP32AtKeepsOtherColumns() throws TornadoExecutionPlanException {
        final int m = SIZE;
        final int k = SIZE;
        final int n0 = 64;
        final int n1 = 64;
        final int ldc = n0 + n1;
        final float sentinel = 42.0f;
        HalfFloatArray x = randomHalfArray(m * k);
        HalfFloatArray w1 = randomHalfArray(n1 * k);
        FloatArray c = new FloatArray(m * ldc);
        c.init(sentinel);

        int opT = CuBlasOperation.CUBLAS_OP_T.operation();
        int opN = CuBlasOperation.CUBLAS_OP_N.operation();
        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, w1, c) //
                .libraryTask("block1", CuBlas::cublasGemmExFP16FP32At, opT, opN, n1, m, k, 1.0f, w1, k, x, k, 0.0f, c, ldc, n0) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }

        for (int r = 0; r < m; r++) {
            for (int j = 0; j < n0; j++) {
                assertEquals(sentinel, c.get(r * ldc + j), 0.0f);
            }
        }
        assertBlock(x, w1, c, m, n1, k, ldc, n0);
    }

    @Test
    public void testGemmExFP16FP32AtRejectsBadOffset() {
        final int m = 16;
        final int k = 16;
        final int n = 16;
        final int ldc = 2 * n;
        HalfFloatArray x = new HalfFloatArray(m * k);
        HalfFloatArray w = new HalfFloatArray(n * k);
        FloatArray c = new FloatArray(m * ldc);
        int opT = CuBlasOperation.CUBLAS_OP_T.operation();
        int opN = CuBlasOperation.CUBLAS_OP_N.operation();

        assertThrows(IllegalArgumentException.class, () -> CuBlas.cublasGemmExFP16FP32At(opT, opN, n, m, k, 1.0f, w, k, x, k, 0.0f, c, ldc, -1));
        assertThrows(IllegalArgumentException.class, () -> CuBlas.cublasGemmExFP16FP32At(opT, opN, n, m, k, 1.0f, w, k, x, k, 0.0f, c, ldc, n + 1));
        assertThrows(IllegalArgumentException.class, () -> CuBlas.cublasGemmExFP16FP32At(opT, opN, n, m, k, 1.0f, w, k, x, k, 0.0f, c, n - 1, 0));
    }

    /** A float rounded to bfloat16 (nearest even), as its raw 16 bits. */
    private static short toBFloat16Bits(float f) {
        int bits = Float.floatToRawIntBits(f);
        return (short) ((bits + 0x7FFF + ((bits >>> 16) & 1)) >>> 16);
    }

    private static float fromBFloat16Bits(short b) {
        return Float.intBitsToFloat((b & 0xFFFF) << 16);
    }

    @Test
    public void testGemmExBF16FP32() throws TornadoExecutionPlanException {
        ShortArray matrixA = new ShortArray(SIZE * SIZE);
        ShortArray matrixB = new ShortArray(SIZE * SIZE);
        FloatArray matrixC = new FloatArray(SIZE * SIZE);
        for (int i = 0; i < SIZE * SIZE; i++) {
            matrixA.set(i, toBFloat16Bits(random.nextFloat()));
            matrixB.set(i, toBFloat16Bits(random.nextFloat()));
        }

        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrixA, matrixB) //
                .libraryTask("gemmEx", CuBlas::cublasGemmExBF16FP32, //
                        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                        SIZE, SIZE, SIZE, 1.0f, matrixB, SIZE, matrixA, SIZE, 0.0f, matrixC, SIZE) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, matrixC);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }

        // the inputs are exact bfloat16 values and the result is FP32: only the accumulation order differs
        for (int i = 0; i < SIZE; i++) {
            for (int j = 0; j < SIZE; j++) {
                float sum = 0.0f;
                for (int p = 0; p < SIZE; p++) {
                    sum += fromBFloat16Bits(matrixA.get(i * SIZE + p)) * fromBFloat16Bits(matrixB.get(p * SIZE + j));
                }
                assertEquals(sum, matrixC.get(i * SIZE + j), 1e-3f * Math.max(1.0f, Math.abs(sum)));
            }
        }
    }

    @Test
    public void testSgemmStridedBatched() throws TornadoExecutionPlanException {
        final int batch = 8;
        final long stride = (long) SIZE * SIZE;
        FloatArray matrixA = randomArray(batch * SIZE * SIZE);
        FloatArray matrixB = randomArray(batch * SIZE * SIZE);
        FloatArray matrixC = new FloatArray(batch * SIZE * SIZE);

        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrixA, matrixB) //
                // Row-major batched C = A * B: column-major C_cm = B_cm * A_cm per batch
                .libraryTask("batched", CuBlas::cublasSgemmStridedBatched, //
                        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                        SIZE, SIZE, SIZE, 1.0f, matrixB, SIZE, stride, matrixA, SIZE, stride, 0.0f, matrixC, SIZE, stride, batch) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, matrixC);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }

        for (int b = 0; b < batch; b++) {
            int base = b * SIZE * SIZE;
            for (int i = 0; i < SIZE; i++) {
                for (int j = 0; j < SIZE; j++) {
                    float sum = 0.0f;
                    for (int p = 0; p < SIZE; p++) {
                        sum += matrixA.get(base + i * SIZE + p) * matrixB.get(base + p * SIZE + j);
                    }
                    assertEquals(sum, matrixC.get(base + i * SIZE + j), 0.01f * Math.max(1.0f, Math.abs(sum)));
                }
            }
        }
    }

    @Test
    public void testMixedPrePostTasks() throws TornadoExecutionPlanException {
        FloatArray matrix = randomArray(SIZE * SIZE);
        FloatArray vector = randomArray(SIZE);
        FloatArray output = new FloatArray(SIZE);
        FloatArray matrixCopy = new FloatArray(SIZE * SIZE);
        for (int i = 0; i < SIZE * SIZE; i++) {
            matrixCopy.set(i, matrix.get(i));
        }

        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrix, vector) //
                .task("pre", TestCuBlas::addOne, matrix) //
                .libraryTask("sgemv", CuBlas::cublasSgemv, //
                        CuBlasOperation.CUBLAS_OP_T.operation(), SIZE, SIZE, 1.0f, matrix, SIZE, vector, 1, 0.0f, output, 1) //
                .task("post", TestCuBlas::addOne, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }

        // Reference: (matrix + 1) * vector + 1
        FloatArray expected = new FloatArray(SIZE);
        for (int i = 0; i < SIZE * SIZE; i++) {
            matrixCopy.set(i, matrixCopy.get(i) + 1.0f);
        }
        matrixVectorJava(matrixCopy, vector, expected, SIZE, SIZE);
        for (int i = 0; i < SIZE; i++) {
            assertEquals(expected.get(i) + 1.0f, output.get(i), 0.01f * Math.max(1.0f, Math.abs(expected.get(i))));
        }
    }

    /**
     * Shared-buffers pattern (see
     * {@link uk.ac.manchester.tornado.unittests.api.TestSharedBuffers}): the
     * first task graph produces the matrix on the device and persists it; the
     * second graph consumes the persisted device buffer with a cuBLAS library
     * task — the matrix never returns to the host between the two graphs.
     */
    @Test
    public void testSharedBufferAcrossTaskGraphs() throws TornadoExecutionPlanException {
        FloatArray matrix = randomArray(SIZE * SIZE);
        FloatArray vector = randomArray(SIZE);
        FloatArray output = new FloatArray(SIZE);
        FloatArray matrixOriginal = new FloatArray(SIZE * SIZE);
        for (int i = 0; i < SIZE * SIZE; i++) {
            matrixOriginal.set(i, matrix.get(i));
        }

        TaskGraph tg1 = new TaskGraph("producer") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, matrix) //
                .task("mutate", TestCuBlas::addOne, matrix) //
                .persistOnDevice(matrix);

        TaskGraph tg2 = new TaskGraph("consumer") //
                .consumeFromDevice(tg1.getTaskGraphName(), matrix) //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, vector) //
                .libraryTask("sgemv", CuBlas::cublasSgemv, //
                        CuBlasOperation.CUBLAS_OP_T.operation(), SIZE, SIZE, 1.0f, matrix, SIZE, vector, 1, 0.0f, output, 1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(tg1.snapshot(), tg2.snapshot())) {
            plan.withGraph(0).execute();
            plan.withGraph(1).execute();
        }

        // Reference: (matrix + 1) * vector, matrix mutated only on the device
        FloatArray mutated = new FloatArray(SIZE * SIZE);
        for (int i = 0; i < SIZE * SIZE; i++) {
            mutated.set(i, matrixOriginal.get(i) + 1.0f);
        }
        FloatArray expected = new FloatArray(SIZE);
        matrixVectorJava(mutated, vector, expected, SIZE, SIZE);
        for (int i = 0; i < SIZE; i++) {
            assertEquals(expected.get(i), output.get(i), 0.01f * Math.max(1.0f, Math.abs(expected.get(i))));
        }
    }

    @Test
    public void testMixedTasksWithCudaGraph() throws TornadoExecutionPlanException {
        FloatArray matrix = randomArray(SIZE * SIZE);
        FloatArray vector = randomArray(SIZE);
        FloatArray output = new FloatArray(SIZE);
        FloatArray matrixOriginal = new FloatArray(SIZE * SIZE);
        for (int i = 0; i < SIZE * SIZE; i++) {
            matrixOriginal.set(i, matrix.get(i));
        }

        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrix, vector) //
                .task("pre", TestCuBlas::addOne, matrix) //
                .libraryTask("sgemv", CuBlas::cublasSgemv, //
                        CuBlasOperation.CUBLAS_OP_T.operation(), SIZE, SIZE, 1.0f, matrix, SIZE, vector, 1, 0.0f, output, 1) //
                .task("post", TestCuBlas::addOne, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        FloatArray expected = new FloatArray(SIZE);
        FloatArray matrixPlusOne = new FloatArray(SIZE * SIZE);
        for (int i = 0; i < SIZE * SIZE; i++) {
            matrixPlusOne.set(i, matrixOriginal.get(i) + 1.0f);
        }
        matrixVectorJava(matrixPlusOne, vector, expected, SIZE, SIZE);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.withCUDAGraph();
            // Iteration 0 captures, the rest replay
            for (int it = 0; it < 5; it++) {
                for (int i = 0; i < SIZE * SIZE; i++) {
                    matrix.set(i, matrixOriginal.get(i));
                }
                plan.execute();
                for (int i = 0; i < SIZE; i++) {
                    assertEquals(expected.get(i) + 1.0f, output.get(i), 0.01f * Math.max(1.0f, Math.abs(expected.get(i))), "iteration " + it);
                }
            }
        }
    }

    /**
     * A library task whose weight matrix is placed on the device by an explicit upload rather than
     * by an execution, and swapped for another one between executions. The matrix is declared
     * {@code FIRST_EXECUTION}, so without the upload the second result would repeat the first.
     */
    @Test
    public void testSgemmWithAdHocWeightUpload() throws TornadoExecutionPlanException {
        FloatArray matrixA = randomArray(SIZE * SIZE);
        FloatArray weights = randomArray(SIZE * SIZE);
        FloatArray matrixC = new FloatArray(SIZE * SIZE);
        FloatArray expected = new FloatArray(SIZE * SIZE);

        TaskGraph taskGraph = new TaskGraph("gemmUpload") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, weights) //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrixA) //
                .libraryTask("sgemm", CuBlas::cublasSgemm, //
                        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                        SIZE, SIZE, SIZE, 1.0f, weights, SIZE, matrixA, SIZE, 0.0f, matrixC, SIZE) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, matrixC);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            // The weights reach the device without the plan running.
            plan.transferToDevice(weights);
            plan.execute();

            matrixMultiplyJava(matrixA, weights, expected, SIZE);
            for (int i = 0; i < SIZE * SIZE; i++) {
                assertEquals(expected.get(i), matrixC.get(i), 0.01f * Math.max(1.0f, Math.abs(expected.get(i))));
            }

            // Swap the weights for new ones, mid-run.
            FloatArray newWeights = randomArray(SIZE * SIZE);
            for (int i = 0; i < SIZE * SIZE; i++) {
                weights.set(i, newWeights.get(i));
            }
            plan.transferToDevice(weights);
            plan.execute();

            matrixMultiplyJava(matrixA, weights, expected, SIZE);
            for (int i = 0; i < SIZE * SIZE; i++) {
                assertEquals(expected.get(i), matrixC.get(i), 0.01f * Math.max(1.0f, Math.abs(expected.get(i))));
            }
        }
    }

    /**
     * A library task in a pipeline: the GEMM result stays on the device and a second graph reads
     * it, with the whole plan's inputs uploaded up front.
     */
    @Test
    public void testSgemmPipelineWithUpFrontUpload() throws TornadoExecutionPlanException {
        FloatArray matrixA = randomArray(SIZE * SIZE);
        FloatArray matrixB = randomArray(SIZE * SIZE);
        FloatArray matrixC = new FloatArray(SIZE * SIZE);
        FloatArray output = new FloatArray(SIZE * SIZE);
        FloatArray expected = new FloatArray(SIZE * SIZE);

        TaskGraph producer = new TaskGraph("gemmProducer") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, matrixA, matrixB) //
                .libraryTask("sgemm", CuBlas::cublasSgemm, //
                        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                        SIZE, SIZE, SIZE, 1.0f, matrixB, SIZE, matrixA, SIZE, 0.0f, matrixC, SIZE) //
                .persistOnDevice(matrixC);

        TaskGraph consumer = new TaskGraph("gemmConsumer") //
                .consumeFromDevice("gemmProducer", matrixC) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, output) //
                .task("scale", TestCuBlas::scaleByTwo, matrixC, output) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(producer.snapshot(), consumer.snapshot())) {
            plan.transferToDevice();
            plan.withGraph(0).execute();
            plan.withGraph(1).execute();
        }

        matrixMultiplyJava(matrixA, matrixB, expected, SIZE);
        for (int i = 0; i < SIZE * SIZE; i++) {
            assertEquals(2.0f * expected.get(i), output.get(i), 0.02f * Math.max(1.0f, Math.abs(expected.get(i))));
        }
    }

    public static void scaleByTwo(FloatArray input, FloatArray output) {
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            output.set(i, 2.0f * input.get(i));
        }
    }

    // ---- FP64 ----

    /** C = A * B in FP64, validated against a double-precision CPU reference. */
    @Test
    public void testDgemm() throws TornadoExecutionPlanException {
        final int size = 128;
        DoubleArray matrixA = new DoubleArray(size * size);
        DoubleArray matrixB = new DoubleArray(size * size);
        DoubleArray matrixC = new DoubleArray(size * size);
        for (int i = 0; i < size * size; i++) {
            matrixA.set(i, random.nextDouble() - 0.5);
            matrixB.set(i, random.nextDouble() - 0.5);
        }

        // Column-major cuBLAS: row-major C = A * B is C_cm = B_cm * A_cm.
        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrixA, matrixB) //
                .libraryTask("dgemm", CuBlas::cublasDgemm, //
                        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                        size, size, size, 1.0, matrixB, size, matrixA, size, 0.0, matrixC, size) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, matrixC);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }

        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) {
                double sum = 0.0;
                for (int p = 0; p < size; p++) {
                    sum += matrixA.get(i * size + p) * matrixB.get(p * size + j);
                }
                assertEquals(sum, matrixC.get(i * size + j), 1e-10 * Math.max(1.0, Math.abs(sum)));
            }
        }
    }

    // ---- scalar-output level-1 routines (device pointer mode) ----

    /** Scales every element by the value a preceding library task left on the device. */
    public static void scaleByDeviceScalar(FloatArray data, FloatArray scalar) {
        for (@Parallel int i = 0; i < data.getSize(); i++) {
            data.set(i, data.get(i) * scalar.get(0));
        }
    }

    @Test
    public void testSdot() throws TornadoExecutionPlanException {
        final int n = 1024;
        FloatArray x = randomArray(n);
        FloatArray y = randomArray(n);
        FloatArray result = new FloatArray(1);

        TaskGraph g = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, y) //
                .libraryTask("dot", CuBlas::cublasSdot, n, x, 1, y, 1, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.execute();
        }

        float expected = 0.0f;
        for (int i = 0; i < n; i++) {
            expected += x.get(i) * y.get(i);
        }
        assertEquals(expected, result.get(0), 1e-3f * Math.max(1.0f, Math.abs(expected)));
    }

    @Test
    public void testSnrm2() throws TornadoExecutionPlanException {
        final int n = 1024;
        FloatArray x = randomArray(n);
        FloatArray result = new FloatArray(1);

        TaskGraph g = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x) //
                .libraryTask("nrm2", CuBlas::cublasSnrm2, n, x, 1, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.execute();
        }

        double sum = 0.0;
        for (int i = 0; i < n; i++) {
            sum += (double) x.get(i) * x.get(i);
        }
        float expected = (float) Math.sqrt(sum);
        assertEquals(expected, result.get(0), 1e-3f * Math.max(1.0f, Math.abs(expected)));
    }

    @Test
    public void testSasum() throws TornadoExecutionPlanException {
        final int n = 1024;
        FloatArray x = randomArray(n);
        FloatArray result = new FloatArray(1);

        TaskGraph g = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x) //
                .libraryTask("asum", CuBlas::cublasSasum, n, x, 1, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.execute();
        }

        double expected = 0.0;
        for (int i = 0; i < n; i++) {
            expected += Math.abs(x.get(i));
        }
        assertEquals((float) expected, result.get(0), 1e-3f * Math.max(1.0f, Math.abs((float) expected)));
    }

    /**
     * The result never leaves the device: a JIT task consumes it directly. In the default host
     * pointer mode this composition is not expressible, because the value would have to come back
     * to the host before it could be used as a kernel argument.
     */
    @Test
    public void testNrm2ResultFeedsJitTaskOnDevice() throws TornadoExecutionPlanException {
        final int n = 512;
        FloatArray x = randomArray(n);
        FloatArray data = randomArray(n);
        FloatArray norm = new FloatArray(1);

        float[] dataOriginal = new float[n];
        for (int i = 0; i < n; i++) {
            dataOriginal[i] = data.get(i);
        }

        TaskGraph g = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, data) //
                .libraryTask("nrm2", CuBlas::cublasSnrm2, n, x, 1, norm) //
                .task("scale", TestCuBlas::scaleByDeviceScalar, data, norm) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, data);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.execute();
        }

        double sum = 0.0;
        for (int i = 0; i < n; i++) {
            sum += (double) x.get(i) * x.get(i);
        }
        float expectedNorm = (float) Math.sqrt(sum);
        for (int i = 0; i < n; i++) {
            float expected = dataOriginal[i] * expectedNorm;
            assertEquals(expected, data.get(i), 1e-3f * Math.max(1.0f, Math.abs(expected)));
        }
    }

    /**
     * beta != 0 makes C an input as well as an output. This is the case that fails if the
     * output is marked WRITE_ONLY, because its prior device contents would not be kept live.
     */
    @Test
    public void testDgemmBetaReadsC() throws TornadoExecutionPlanException {
        final int size = 64;
        final double alpha = 1.0;
        final double beta = 2.0;
        DoubleArray matrixA = new DoubleArray(size * size);
        DoubleArray matrixB = new DoubleArray(size * size);
        DoubleArray matrixC = new DoubleArray(size * size);
        double[] priorC = new double[size * size];
        for (int i = 0; i < size * size; i++) {
            matrixA.set(i, random.nextDouble() - 0.5);
            matrixB.set(i, random.nextDouble() - 0.5);
            double c = random.nextDouble() - 0.5;
            matrixC.set(i, c);
            priorC[i] = c;
        }

        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrixA, matrixB, matrixC) //
                .libraryTask("dgemm", CuBlas::cublasDgemm, //
                        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                        size, size, size, alpha, matrixB, size, matrixA, size, beta, matrixC, size) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, matrixC);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }

        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) {
                double sum = 0.0;
                for (int p = 0; p < size; p++) {
                    sum += matrixA.get(i * size + p) * matrixB.get(p * size + j);
                }
                double expected = alpha * sum + beta * priorC[i * size + j];
                assertEquals(expected, matrixC.get(i * size + j), 1e-10 * Math.max(1.0, Math.abs(expected)));
            }
        }
    }

    /**
     * FP64 must actually be double precision. The product below is exact in FP64 and not
     * representable in FP32, so an accidental single-precision path fails here.
     */
    @Test
    public void testDgemmIsTrulyDoublePrecision() throws TornadoExecutionPlanException {
        final int size = 32;
        // 1 + 2^-30 is representable in FP64 and rounds to exactly 1.0f in FP32.
        final double epsilon = Math.pow(2.0, -30);
        DoubleArray matrixA = new DoubleArray(size * size);
        DoubleArray matrixB = new DoubleArray(size * size);
        DoubleArray matrixC = new DoubleArray(size * size);
        for (int i = 0; i < size * size; i++) {
            matrixA.set(i, 0.0);
            matrixB.set(i, 0.0);
        }
        for (int i = 0; i < size; i++) {
            matrixA.set(i * size + i, 1.0 + epsilon); // diagonal
            matrixB.set(i * size + i, 1.0);
        }

        TaskGraph taskGraph = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrixA, matrixB) //
                .libraryTask("dgemm", CuBlas::cublasDgemm, //
                        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                        size, size, size, 1.0, matrixB, size, matrixA, size, 0.0, matrixC, size) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, matrixC);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.execute();
        }

        for (int i = 0; i < size; i++) {
            double got = matrixC.get(i * size + i);
            assertEquals(1.0 + epsilon, got, 0.0); // exact: FP32 would give 1.0
        }
    }

    /**
     * Captured into a CUDA Graph and replayed. Under the default host pointer mode cuBLAS would
     * have to synchronise the stream to deliver the scalar, which is illegal inside a capture
     * region, so this composition only works because the result is device-resident.
     */
    @Test
    public void testSdotUnderCudaGraph() throws TornadoExecutionPlanException {
        final int n = 1024;
        FloatArray x = randomArray(n);
        FloatArray y = randomArray(n);
        FloatArray result = new FloatArray(1);

        float expected = 0.0f;
        for (int i = 0; i < n; i++) {
            expected += x.get(i) * y.get(i);
        }

        TaskGraph g = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, x, y) //
                .libraryTask("dot", CuBlas::cublasSdot, n, x, 1, y, 1, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.withCUDAGraph();
            for (int it = 0; it < 5; it++) {
                plan.execute();
                assertEquals(expected, result.get(0), 1e-3f * Math.max(1.0f, Math.abs(expected)));
            }
        }
    }

    /**
     * cuBLAS returns a 1-based index, following the BLAS convention. A planted maximum at a known
     * position pins that down: an off-by-one in the binding would show here rather than in a
     * random-data test where any plausible index looks right.
     */
    @Test
    public void testIsamaxReturnsOneBasedIndex() throws TornadoExecutionPlanException {
        final int n = 512;
        final int peakAt = 300; // Java index
        FloatArray x = new FloatArray(n);
        for (int i = 0; i < n; i++) {
            x.set(i, 0.5f);
        }
        x.set(peakAt, -42.0f); // largest by absolute value, and negative on purpose
        IntArray result = new IntArray(1);

        TaskGraph g = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x) //
                .libraryTask("amax", CuBlas::cublasIsamax, n, x, 1, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.execute();
        }
        assertEquals(peakAt + 1, result.get(0));
    }

    @Test
    public void testIsaminReturnsOneBasedIndex() throws TornadoExecutionPlanException {
        final int n = 512;
        final int troughAt = 117;
        FloatArray x = new FloatArray(n);
        for (int i = 0; i < n; i++) {
            x.set(i, 5.0f);
        }
        x.set(troughAt, 0.001f);
        IntArray result = new IntArray(1);

        TaskGraph g = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x) //
                .libraryTask("amin", CuBlas::cublasIsamin, n, x, 1, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.execute();
        }
        assertEquals(troughAt + 1, result.get(0));
    }

    /** The int result is device-resident too, so it survives CUDA Graph capture and replay. */
    @Test
    public void testIsamaxUnderCudaGraph() throws TornadoExecutionPlanException {
        final int n = 256;
        final int peakAt = 200;
        FloatArray x = new FloatArray(n);
        for (int i = 0; i < n; i++) {
            x.set(i, 1.0f);
        }
        x.set(peakAt, 99.0f);
        IntArray result = new IntArray(1);

        TaskGraph g = new TaskGraph("g") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, x) //
                .libraryTask("amax", CuBlas::cublasIsamax, n, x, 1, result) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, result);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(g.snapshot())) {
            plan.withCUDAGraph();
            for (int it = 0; it < 5; it++) {
                plan.execute();
                assertEquals(peakAt + 1, result.get(0));
            }
        }
    }

    /** Writes {@code value[0]} to every element, slowly, so a library call that does not wait for it reads stale data. */
    public static void slowFill(KernelContext context, FloatArray a, FloatArray value, int spins) {
        int i = context.globalIdx;
        if (i < a.getSize()) {
            float v = value.get(0);
            float x = v;
            for (int s = 0; s < spins; s++) {
                x = x * 1.0000001f - v * 0.0000001f;
            }
            a.set(i, x);
        }
    }

    /**
     * The same plan run from a second thread: TornadoVM gives each thread its own stream, and the
     * GEMM must follow the kernel that produces its input on that thread's stream, not on the
     * stream of the thread that first ran the plan.
     */
    @Test
    public void testGemmFollowsKernelOnAnotherThread() throws Exception {
        final int n = 256;
        FloatArray a = new FloatArray(n * n);
        FloatArray identity = new FloatArray(n * n);
        FloatArray c = new FloatArray(n * n);
        for (int i = 0; i < n; i++) {
            identity.set(i * n + i, 1.0f);
        }
        FloatArray value = new FloatArray(1);
        value.set(0, 1.0f);

        TaskGraph taskGraph = new TaskGraph("streamPerThread") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, identity) //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, value) //
                .task("fill", TestCuBlas::slowFill, new KernelContext(), a, value, 200000) //
                .libraryTask("sgemm", CuBlas::cublasSgemm, //
                        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                        n, n, n, 1.0f, identity, n, a, n, 0.0f, c, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        WorkerGrid worker = new WorkerGrid1D(n * n);
        worker.setLocalWork(256, 1, 1);
        GridScheduler scheduler = new GridScheduler("streamPerThread.fill", worker);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.withGridScheduler(scheduler).execute();
            for (int i = 0; i < n * n; i++) {
                assertEquals(1.0f, c.get(i), 1e-3f);
            }
            // The same plan from another thread, with a new value: a GEMM that does not wait for
            // the kernel on this thread's stream reads the first one.
            value.set(0, 2.0f);
            c.init(0.0f);
            Throwable[] failure = new Throwable[1];
            Thread other = new Thread(() -> {
                try {
                    plan.execute();
                } catch (Throwable t) {
                    failure[0] = t;
                }
            });
            other.start();
            other.join();
            if (failure[0] != null) {
                throw new AssertionError(failure[0]);
            }
            for (int i = 0; i < n * n; i++) {
                assertEquals(2.0f, c.get(i), 1e-3f, "element " + i);
            }
        }
    }

    /** One plan of {@link #testTwoThreadsRunLibraryPlansAtOnce}: a slow kernel fills {@code a}, then a GEMM copies it to {@code c}. */
    private record PooledPlan(TornadoExecutionPlan plan, FloatArray value, FloatArray c) {
    }

    private static PooledPlan pooledPlan(String name, boolean tf32, boolean cudaGraph) {
        final int n = 256;
        FloatArray a = new FloatArray(n * n);
        FloatArray identity = new FloatArray(n * n);
        FloatArray c = new FloatArray(n * n);
        for (int i = 0; i < n; i++) {
            identity.set(i * n + i, 1.0f);
        }
        FloatArray value = new FloatArray(1);
        TaskGraph taskGraph = new TaskGraph(name) //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, identity) //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, value) //
                .task("fill", TestCuBlas::slowFill, new KernelContext(), a, value, 20000);
        if (tf32) {
            taskGraph.libraryTask("sgemm", CuBlas::cublasSgemmTF32, CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                    n, n, n, 1.0f, identity, n, a, n, 0.0f, c, n);
        } else {
            taskGraph.libraryTask("sgemm", CuBlas::cublasSgemm, CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(), //
                    n, n, n, 1.0f, identity, n, a, n, 0.0f, c, n);
        }
        taskGraph.transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        WorkerGrid worker = new WorkerGrid1D(n * n);
        worker.setLocalWork(256, 1, 1);
        TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot());
        plan.withGridScheduler(new GridScheduler(name + ".fill", worker));
        if (cudaGraph) {
            plan.withCUDAGraph();
        }
        return new PooledPlan(plan, value, c);
    }

    /** The values the plans are filled with: low mantissa bits that TF32 drops, so a GEMM run in the other plan's math mode gives other bits. */
    private static float pooledValue(int iteration) {
        return (1.0f + 0x1.0p-20f) * (1 + iteration % 4);
    }

    /**
     * Two threads run plans with cuBLAS calls at once, one in FP32 and one in TF32 math mode, each
     * after a slow kernel on its own stream. The plans borrow cuBLAS handles from one pool (unless
     * {@code -Dtornado.lib.context.pool=false}): each result must still be bit for bit what the plan
     * gives when it runs alone, as with a handle per plan. A call issued on the other plan's stream
     * reads its input before the kernel has written it, and a call that runs in the other plan's
     * math mode gives other low bits. Eager; replayed as CUDA graphs captured on one thread (both
     * graphs point at one handle: their runs take turns); and replayed as CUDA graphs captured by
     * the threads that run them (one handle each: they run at once).
     */
    @Test
    public void testTwoThreadsRunLibraryPlansAtOnce() throws Exception {
        if (getTornadoRuntime().getDefaultDevice().getTornadoVMBackend() == TornadoVMBackendType.HIP) {
            throw new TornadoVMHIPNotSupported("TF32 math mode and pooled handles are CUDA only");
        }
        // {cudaGraph, captured by the worker threads}
        for (boolean[] mode : new boolean[][] { { false, false }, { true, false }, { true, true } }) {
            final boolean cudaGraph = mode[0];
            final boolean onWorkers = mode[1];
            final String label = "cudaGraph=" + cudaGraph + (cudaGraph ? ", captured " + (onWorkers ? "by each worker" : "on one thread") : "");
            final int before = cublasHandles();
            PooledPlan[] plans = { pooledPlan("pooledFp32" + cudaGraph + onWorkers, false, cudaGraph), pooledPlan("pooledTf32" + cudaGraph + onWorkers, true, cudaGraph) };
            try {
                // each plan alone, one value after the other: here, or on its worker thread, one worker after the other
                float[][][] alone = new float[2][4][];
                java.util.concurrent.Semaphore[] turn = { new java.util.concurrent.Semaphore(onWorkers ? 1 : 0), new java.util.concurrent.Semaphore(0) };
                if (!onWorkers) {
                    for (int p = 0; p < 2; p++) {
                        runAlone(plans[p], alone[p]);
                    }
                }
                final int iterations = 60;
                java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
                String[] failures = new String[2];
                Thread[] threads = new Thread[2];
                for (int p = 0; p < 2; p++) {
                    final int index = p;
                    threads[p] = new Thread(() -> {
                        try {
                            if (onWorkers) {
                                turn[index].acquire();
                                try {
                                    runAlone(plans[index], alone[index]);
                                } finally {
                                    if (index == 0) {
                                        turn[1].release();
                                    }
                                }
                            }
                            start.await();
                            for (int it = 0; it < iterations && failures[index] == null; it++) {
                                plans[index].value().set(0, pooledValue(it));
                                plans[index].plan().execute();
                                float[] got = plans[index].c().toHeapArray();
                                if (!java.util.Arrays.equals(alone[index][it % 4], got)) {
                                    int mismatches = 0;
                                    for (int i = 0; i < got.length; i++) {
                                        mismatches += Float.floatToRawIntBits(got[i]) == Float.floatToRawIntBits(alone[index][it % 4][i]) ? 0 : 1;
                                    }
                                    failures[index] = (index == 0 ? "FP32" : "TF32") + " plan, iteration " + it + ": " + mismatches + " elements differ from the plan run alone";
                                }
                            }
                        } catch (Throwable t) {
                            failures[index] = t.toString();
                            start.reset();
                        }
                    });
                    threads[p].start();
                }
                for (Thread thread : threads) {
                    thread.join();
                }
                for (int v = 0; v < 4; v++) {
                    assertEquals(false, java.util.Arrays.equals(alone[0][v], alone[1][v]), "TF32 and FP32 must give other bits, or the test cannot see a leaked math mode");
                }
                java.util.Map<String, Integer> pools = uk.ac.manchester.tornado.runtime.library.LibraryRegistry.contextPoolSizes();
                System.out.println("testTwoThreadsRunLibraryPlansAtOnce " + label + ": context pools " + pools);
                assertEquals(null, failures[0], label);
                assertEquals(null, failures[1], label);
                int cublas = cublasHandles();
                if (Boolean.parseBoolean(System.getProperty("tornado.lib.context.pool", "true"))) {
                    // pooled handles of plans other tests left open may serve these plans too
                    int most = before + (cudaGraph && !onWorkers ? 1 : 2);
                    assertEquals(true, cublas >= (onWorkers ? 2 : 1) && cublas <= most, label + ": one handle per capturing thread or call in flight, " + cublas + " (" + before + " before)");
                }
            } finally {
                for (PooledPlan plan : plans) {
                    plan.plan().close();
                }
            }
        }
    }

    private static int cublasHandles() {
        return uk.ac.manchester.tornado.runtime.library.LibraryRegistry.contextPoolSizes().entrySet().stream().filter(e -> e.getKey().startsWith(CuBlas.LIBRARY_NAME + "@"))
                .mapToInt(java.util.Map.Entry::getValue).sum();
    }

    private static void runAlone(PooledPlan plan, float[][] results) throws TornadoExecutionPlanException {
        for (int v = 0; v < results.length; v++) {
            plan.value().set(0, pooledValue(v));
            plan.plan().execute();
            results[v] = plan.c().toHeapArray();
        }
    }
}
