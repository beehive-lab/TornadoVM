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
package uk.ac.manchester.tornado.cublas.tests;

import java.util.Random;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.cublas.CuBlas;
import uk.ac.manchester.tornado.cublas.enums.CuBlasOperation;

/**
 * {@code cublasGemmExFP16FP32At}: two weight matrices {@code W0 [n0][k]} and {@code W1 [n1][k]} multiply the same
 * activations {@code X [m][k]} into side-by-side column blocks of one output {@code C [m][n0 + n1]}, the second
 * starting at element {@code n0}. Each block is checked against a sequential Java reference computed from the same
 * FP16 inputs, and the columns of the first block must not be touched by the second GEMM.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado -m tornado.cublas/uk.ac.manchester.tornado.cublas.tests.TestCuBlasGemmExFP16FP32At [m] [k]
 * </code>
 */
public class TestCuBlasGemmExFP16FP32At {

    public static void main(String[] args) throws TornadoExecutionPlanException {
        final int m = (args.length > 0) ? Integer.parseInt(args[0]) : 256;
        final int k = (args.length > 1) ? Integer.parseInt(args[1]) : 512;
        final int n0 = 384;
        final int n1 = 128;
        final int ldc = n0 + n1;

        System.out.println("Testing TornadoVM Hybrid API - cublasGemmExFP16FP32At (m=" + m + ", k=" + k + ", n0=" + n0 + ", n1=" + n1 + ")");

        HalfFloatArray x = new HalfFloatArray(m * k);
        HalfFloatArray w0 = new HalfFloatArray(n0 * k);
        HalfFloatArray w1 = new HalfFloatArray(n1 * k);
        FloatArray c = new FloatArray(m * ldc);

        Random random = new Random(7);
        for (int i = 0; i < m * k; i++) {
            x.set(i, new HalfFloat(random.nextFloat() - 0.5f));
        }
        for (int i = 0; i < n0 * k; i++) {
            w0.set(i, new HalfFloat(random.nextFloat() - 0.5f));
        }
        for (int i = 0; i < n1 * k; i++) {
            w1.set(i, new HalfFloat(random.nextFloat() - 0.5f));
        }

        // Column-major: C^T [ldc x m] = W^T-as-stored (op T) . X (op N); block b starts at row offset n0 of C^T.
        int opT = CuBlasOperation.CUBLAS_OP_T.operation();
        int opN = CuBlasOperation.CUBLAS_OP_N.operation();
        TaskGraph graph = new TaskGraph("gemmExAt") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, w0, w1) //
                .libraryTask("block0", CuBlas::cublasGemmExFP16FP32At, opT, opN, n0, m, k, 1.0f, w0, k, x, k, 0.0f, c, ldc, 0) //
                .libraryTask("block1", CuBlas::cublasGemmExFP16FP32At, opT, opN, n1, m, k, 1.0f, w1, k, x, k, 0.0f, c, ldc, n0) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.execute();
        }

        boolean correct = true;
        for (int r = 0; r < m && correct; r++) {
            for (int col = 0; col < ldc; col++) {
                HalfFloatArray w = col < n0 ? w0 : w1;
                int row = col < n0 ? col : col - n0;
                float expected = 0.0f;
                for (int p = 0; p < k; p++) {
                    expected += x.get(r * k + p).getFloat32() * w.get(row * k + p).getFloat32();
                }
                float actual = c.get(r * ldc + col);
                if (Math.abs(expected - actual) > 1e-3f * Math.max(1.0f, Math.abs(expected))) {
                    System.out.println("Mismatch at row " + r + ", column " + col + ": expected " + expected + ", got " + actual);
                    correct = false;
                    break;
                }
            }
        }
        System.out.println(correct ? "Result is correct" : "Result is wrong");
        if (!correct) {
            System.exit(1);
        }
    }
}
