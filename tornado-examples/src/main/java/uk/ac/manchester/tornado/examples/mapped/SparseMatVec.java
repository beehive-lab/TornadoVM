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
package uk.ac.manchester.tornado.examples.mapped;

import java.util.Random;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;
import uk.ac.manchester.tornado.api.types.mapped.MappedStruct;
import uk.ac.manchester.tornado.api.types.mapped.Schema;

/**
 * Sparse matrix times vector, with the matrix in compressed sparse row form as <em>one</em> buffer: the row
 * pointers and the (column, value) entries are two variable-length arrays of the same allocation. The
 * entries start wherever the row pointers end, which depends on the matrix; the kernel finds it once, from
 * the stored lengths, and every other access is at a fixed offset.
 *
 * <pre>
 * struct Csr { int rowPointers; int rowPointer[rowPointers];
 *              int nonZeros;    struct { int column; float value; } entry[nonZeros]; }
 * </pre>
 *
 * <p>
 * How to run:
 * </p>
 *
 * <pre>
 * tornado -m tornado.examples/uk.ac.manchester.tornado.examples.mapped.SparseMatVec 100000 32
 * </pre>
 */
public class SparseMatVec {

    public interface Csr extends MappedBuffer {
        /** Rows + 1. */
        int rowPointers();

        int rowPointer(long i);

        void rowPointer(long i, int v);

        int nonZeros();

        Entry entry(long i);

        interface Entry extends MappedStruct {
            int column();

            void column(int c);

            float value();

            void value(float v);
        }

        Schema<Csr> SCHEMA = Schema.of(Csr.class, m -> m //
                .arrayLen("rowPointers").array("rowPointer") //
                .arrayLen("nonZeros").array("entry", e -> e.fields("column", "value")));
    }

    public interface Vector extends MappedBuffer {
        int length();

        float value(long i);

        void value(long i, float v);

        Schema<Vector> SCHEMA = Schema.of(Vector.class, v -> v.arrayLen("length").array("value"));
    }

    public static void spmv(KernelContext context, Csr a, Vector x, Vector y) {
        int row = context.globalIdx;
        if (row < y.length()) {
            float sum = 0;
            for (int k = a.rowPointer(row); k < a.rowPointer(row + 1); k++) {
                var e = a.entry(k);
                sum += e.value() * x.value(e.column());
            }
            y.value(row, sum);
        }
    }

    public static void main(String[] args) throws TornadoExecutionPlanException {
        int rows = args.length > 0 ? Integer.parseInt(args[0]) : 100_000;
        int perRow = args.length > 1 ? Integer.parseInt(args[1]) : 32;
        int iterations = 20;

        var random = new Random(3);
        int[] counts = new int[rows];
        int nonZeros = 0;
        for (int r = 0; r < rows; r++) {
            counts[r] = 1 + random.nextInt(2 * perRow);
            nonZeros += counts[r];
        }
        Csr a = Csr.SCHEMA.allocate(rows + 1, nonZeros);
        int k = 0;
        for (int r = 0; r < rows; r++) {
            a.rowPointer(r, k);
            for (int c = 0; c < counts[r]; c++, k++) {
                var e = a.entry(k);
                e.column(random.nextInt(rows));
                e.value(random.nextFloat() - 0.5f);
            }
        }
        a.rowPointer(rows, k);
        Vector x = Vector.SCHEMA.allocate(rows);
        Vector y = Vector.SCHEMA.allocate(rows);
        for (int i = 0; i < rows; i++) {
            x.value(i, random.nextFloat());
        }

        var context = new KernelContext();
        var graph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, x) //
                .task("t0", SparseMatVec::spmv, context, a, x, y) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, y);
        var worker = new WorkerGrid1D((rows + 255) / 256 * 256); // a whole number of work-groups; the kernel skips the extra threads
        worker.setLocalWork(256, 1, 1);
        var grid = new GridScheduler("s0.t0", worker);

        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid).execute();
            long start = System.nanoTime();
            for (int i = 0; i < iterations; i++) {
                plan.withGridScheduler(grid).execute();
            }
            double ms = (System.nanoTime() - start) / 1e6 / iterations;

            double worst = 0;
            for (int r = 0; r < rows; r++) {
                double sum = 0;
                for (int j = a.rowPointer(r); j < a.rowPointer(r + 1); j++) {
                    sum += a.entry(j).value() * x.value(a.entry(j).column());
                }
                worst = Math.max(worst, Math.abs(sum - y.value(r)));
            }
            System.out.printf("SparseMatVec %d rows, %d non-zeros: %.3f ms per product, max |device - JVM| = %.2e %s%n", rows, nonZeros, ms, worst, worst < 1e-3 ? "(ok)" : "(MISMATCH)");
        }
    }
}
