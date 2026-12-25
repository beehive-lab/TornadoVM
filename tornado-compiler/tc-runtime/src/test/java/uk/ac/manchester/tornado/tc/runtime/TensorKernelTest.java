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
package uk.ac.manchester.tornado.tc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloEmitter;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloKernel;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloType;
import uk.ac.manchester.tornado.tc.frontend.Frontend;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;
import uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact;

/** Kernels as tensor programs: the shape of the HLO module for a launch grid, and what is refused. */
public class TensorKernelTest {

    public static final class Kernels {

        public static void add(KernelContext context, float[] a, float[] b, float[] r, int n) {
            int i = context.globalIdx;
            if (i < n) {
                r[i] = a[i] + b[i];
            }
        }

        public static void increment(KernelContext context, int[] a, int n) {
            int i = context.globalIdx;
            if (i < n) {
                a[i]++;
            }
        }

        public static void multiply(KernelContext context, float[] a, float[] b, float[] r, int n) {
            int row = context.globalIdy;
            int column = context.globalIdx;
            if (row < n && column < n) {
                float sum = 0;
                for (int k = 0; k < n; k++) {
                    sum += a[row * n + k] * b[k * n + column];
                }
                r[row * n + column] = sum;
            }
        }

        public static void groupSum(KernelContext context, float[] a, float[] r, int groupSize) {
            float[] local = context.allocateFloatLocalArray(groupSize);
            int id = context.globalIdx;
            if (id < a.length) {
                local[context.localIdx] = a[id];
            }
            context.localBarrier();
            if (context.localIdx == 0) {
                float sum = 0;
                for (int k = 0; k < groupSize; k++) {
                    sum += local[k];
                }
                r[context.groupIdx] = sum;
            }
        }

        public static void words(KernelContext context, ByteArray bytes, IntArray r, int n) {
            int i = context.globalIdx;
            if (i < n) {
                r.set(i, bytes.getInt(4 * i));
            }
        }

        public static void localHistogram(KernelContext context, int[] a, int[] r, int bins) {
            int[] local = context.allocateIntLocalArray(16);
            int id = context.globalIdx;
            if (id < a.length) {
                context.atomicAdd(local, a[id] & 15, 1);
            }
            context.localBarrier();
            if (context.localIdx < bins) {
                context.atomicAdd(r, context.localIdx, local[context.localIdx]);
            }
        }

        public static void firstLarge(KernelContext context, float[] a, int[] r, int[] length) {
            int i = context.globalIdx;
            if (i < r.length) {
                int found = -1;
                for (int k = 0; k < length[0]; k++) {
                    if (a[i + k] > 1) {
                        found = k;
                        break;
                    }
                }
                r[i] = found;
            }
        }

        public static void doubles(KernelContext context, double[] a, int n) {
            int i = context.globalIdx;
            if (i < n) {
                a[i] = a[i] * 2;
            }
        }
    }

    private static TcCompiler.TensorKernel compile(String method, Fact... facts) {
        return TcCompiler.compileTensorKernel(Frontend.BytecodeSource.classLoader(TensorKernelTest.class.getClassLoader()), Kernels.class.getName(), method, null, TargetCaps.NEURON_CORE,
                TcOptions.DEFAULTS, List.of(facts));
    }

    private static HloKernel program(TcCompiler.TensorKernel kernel, long[] global, long[] local) {
        assertTrue(kernel.succeeded(), () -> kernel.diagnostics().toString());
        return kernel.tensorProgram(global, local);
    }

    private static Fact length(int length) {
        return new Fact.Length(length);
    }

    @Test
    public void arraysBecomeTensors() {
        var kernel = compile("add", new Fact.Unknown(), length(1000), length(1000), length(1000), new Fact.Scalar(1000));
        var program = program(kernel, new long[] { 1024 }, new long[] { 64 });
        var output = program.outputs().get(0);
        assertEquals(1, program.outputs().size());
        assertEquals(3, output.parameter(), "parameters count the KernelContext");
        assertEquals(HloType.F32, output.type());
        assertEquals(4000, output.bytes());
        assertTrue(program.inputs().stream().anyMatch(input -> input.parameter() == 1));
        assertTrue(program.inputs().stream().anyMatch(input -> input.parameter() == 2));
        assertTrue(program.proto().length > 0);
    }

    @Test
    public void anUpdatedArrayIsBothInputAndOutput() {
        var program = program(compile("increment", new Fact.Unknown(), length(300), new Fact.Scalar(300)), new long[] { 320 }, new long[] { 32 });
        assertEquals(List.of(1), program.inputs().stream().map(HloKernel.Argument::parameter).toList());
        assertEquals(List.of(1), program.outputs().stream().map(HloKernel.Argument::parameter).toList());
    }

    @Test
    public void aReductionLoopOverAProductIsADotProduct() {
        var program = program(compile("multiply", new Fact.Unknown(), length(4096), length(4096), length(4096), new Fact.Scalar(64)), new long[] { 64, 64 }, new long[] { 8, 8 });
        assertTrue(program.text().contains(" dot("), program.text());
    }

    @Test
    public void eachGridHasItsOwnProgram() {
        var kernel = compile("groupSum", new Fact.Unknown(), length(512), length(8), new Fact.Scalar(64));
        var whole = program(kernel, new long[] { 512 }, new long[] { 64 });
        var half = program(kernel, new long[] { 256 }, new long[] { 64 });
        assertFalse(whole.text().equals(half.text()));
        assertEquals(whole.text(), program(kernel, new long[] { 512 }, new long[] { 64 }).text(), "emission is deterministic");
    }

    /** An int read from a byte array is its four bytes, not one of them converted. */
    @Test
    public void aWordOfAByteArrayIsMadeOfItsBytes() {
        var program = program(compile("words", new Fact.Unknown(), length(256), length(64), new Fact.Scalar(64)), new long[] { 64 }, new long[] { 64 });
        assertTrue(program.text().contains("shift-left"), program.text());
        assertEquals(256, program.outputs().get(0).bytes());
    }

    @Test
    public void atomicsUpdateLocalArrays() {
        var program = program(compile("localHistogram", new Fact.Unknown(), length(1024), length(16), new Fact.Scalar(16)), new long[] { 1024 }, new long[] { 64 });
        assertEquals(64, program.outputs().get(0).bytes());
    }

    @Test
    public void aLoopWhoseLengthIsDataIsRefused() {
        var kernel = compile("firstLarge", new Fact.Unknown(), length(1024), length(16), length(1));
        assertTrue(kernel.succeeded(), () -> kernel.diagnostics().toString());
        var refused = assertThrows(HloEmitter.UnsupportedException.class, () -> kernel.tensorProgram(new long[] { 16 }, new long[] { 16 }));
        assertTrue(refused.getMessage().contains("trip count"), refused.getMessage());
    }

    @Test
    public void doublesAreRefused() {
        var kernel = compile("doubles", new Fact.Unknown(), length(16), new Fact.Scalar(16));
        if (kernel.succeeded()) {
            assertThrows(HloEmitter.UnsupportedException.class, () -> kernel.tensorProgram(new long[] { 16 }, new long[] { 16 }));
        } else {
            assertFalse(kernel.diagnostics().isEmpty());
        }
    }
}
