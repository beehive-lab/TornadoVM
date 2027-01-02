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
 *
 */
package uk.ac.manchester.tornado.unittests.streams;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Host visibility of device results under intra-plan concurrency on the CUDA backend. Two long,
 * independent kernels write {@code a} and {@code b}, and a third kernel combines them into
 * {@code c}. Before each execution the host arrays are reset to a sentinel; right after
 * {@code execute()} (or after an on-demand {@code transferToHost}) they are compared with a CPU
 * reference, with no other TornadoVM call in between.
 *
 * <p>
 * Run it with {@code -Dtornado.vmflush=false}: {@code execute()} then has no end-of-execution
 * flush, so only the copy-out itself can make the results visible.
 * </p>
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.streams.TestCUDAReadbackOrdering
 * tornado-test -V --jvm="-Dtornado.vmflush=false" uk.ac.manchester.tornado.unittests.streams.TestCUDAReadbackOrdering
 * </code>
 */
public class TestCUDAReadbackOrdering extends TornadoTestBase {

    private static final long PM_A = 48271L;
    private static final long PM_M = 2147483647L;
    private static final int SENTINEL = -777;

    private static final int N = 1 << 20;
    private static final int ITERATIONS = 2048;
    private static final int WARMUP = 2;
    private static final int TRIALS = 20;

    /** A long Park-Miller loop per element, so the kernel is still running when the host looks. */
    public static void delay(IntArray tag, IntArray out, int n, int iterations, int salt) {
        for (@Parallel int i = 0; i < n; i++) {
            long s = (i % 1000) + 1 + salt;
            for (int k = 0; k < iterations; k++) {
                s = (s * PM_A) % PM_M;
            }
            out.set(i, (int) (s & 0xffff) ^ tag.get(0));
        }
    }

    public static void combine(IntArray a, IntArray b, IntArray out, int n) {
        for (@Parallel int i = 0; i < n; i++) {
            out.set(i, a.get(i) + b.get(i));
        }
    }

    private static int[] reference(int salt) {
        int[] expected = new int[N];
        for (int i = 0; i < N; i++) {
            long s = (i % 1000) + 1 + salt;
            for (int k = 0; k < ITERATIONS; k++) {
                s = (s * PM_A) % PM_M;
            }
            expected[i] = (int) (s & 0xffff);
        }
        return expected;
    }

    private void assertCUDA() {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);
        assertNotBackend(TornadoVMBackendType.HIP);
    }

    /**
     * The last copy-out of the graph is the blocking one: when {@code execute()} returns, every
     * output declared with {@code transferToHost} must be on the host.
     */
    @Test
    public void testCopyOutVisibleAfterExecute() throws TornadoExecutionPlanException {
        assertCUDA();
        IntArray tag = new IntArray(1);
        IntArray a = new IntArray(N);
        IntArray b = new IntArray(N);
        IntArray c = new IntArray(N);
        int[] expectedA = reference(1);
        int[] expectedB = reference(2);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, tag) //
                .task("a", TestCUDAReadbackOrdering::delay, tag, a, N, ITERATIONS, 1) //
                .task("b", TestCUDAReadbackOrdering::delay, tag, b, N, ITERATIONS, 2) //
                .task("c", TestCUDAReadbackOrdering::combine, a, b, c, N) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a, b, c);

        long mismatches = 0;
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.withIntraPlanConcurrency();
            for (int t = 0; t < WARMUP + TRIALS; t++) {
                int tg = t + 1;
                tag.set(0, tg);
                a.init(SENTINEL);
                b.init(SENTINEL);
                c.init(SENTINEL);
                plan.execute();
                for (int i = 0; i < N; i++) {
                    int xa = expectedA[i] ^ tg;
                    int xb = expectedB[i] ^ tg;
                    if (a.get(i) != xa || b.get(i) != xb || c.get(i) != xa + xb) {
                        mismatches++;
                    }
                }
            }
        }
        assertEquals(0, mismatches, "elements not on the host when execute() returned");
    }

    /**
     * An on-demand {@code transferToHost} after {@code execute()} must return the data of that
     * execution, even when the kernels that produced it ran on other streams.
     */
    @Test
    public void testOnDemandTransferToHostAfterExecute() throws TornadoExecutionPlanException {
        assertCUDA();
        IntArray tag = new IntArray(1);
        IntArray a = new IntArray(N);
        IntArray b = new IntArray(N);
        IntArray c = new IntArray(N);
        int[] expectedA = reference(1);
        int[] expectedB = reference(2);

        TaskGraph taskGraph = new TaskGraph("s1") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, tag) //
                .task("a", TestCUDAReadbackOrdering::delay, tag, a, N, ITERATIONS, 1) //
                .task("b", TestCUDAReadbackOrdering::delay, tag, b, N, ITERATIONS, 2) //
                .task("c", TestCUDAReadbackOrdering::combine, a, b, c, N);

        long mismatches = 0;
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            plan.withIntraPlanConcurrency();
            for (int t = 0; t < WARMUP + TRIALS; t++) {
                int tg = t + 1;
                tag.set(0, tg);
                c.init(SENTINEL);
                TornadoExecutionResult result = plan.execute();
                result.transferToHost(c);
                for (int i = 0; i < N; i++) {
                    if (c.get(i) != (expectedA[i] ^ tg) + (expectedB[i] ^ tg)) {
                        mismatches++;
                    }
                }
            }
        }
        assertEquals(0, mismatches, "elements of the on-demand transferToHost not from this execution");
    }
}
