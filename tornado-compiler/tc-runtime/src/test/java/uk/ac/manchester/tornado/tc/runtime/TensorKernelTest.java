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
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloEmitter;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloKernel;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloType;
import uk.ac.manchester.tornado.tc.frontend.Frontend;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;
import uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact;

/** Kernels as tensor programs: the shape of the HLO module for a launch grid, and what is refused, for each target. */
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

        /** The sum of one row per work-item; the rows have different lengths. */
        public static void raggedSums(KernelContext context, int[] a, int[] starts, int[] r, int n) {
            int row = context.globalIdx;
            if (row < n) {
                int sum = 0;
                for (int k = starts[row]; k < starts[row + 1]; k++) {
                    sum += a[k];
                }
                r[row] = sum;
            }
        }

        public static void repeated(KernelContext context, float[] a, int[] times, int n) {
            int i = context.globalIdx;
            if (i < n) {
                float value = a[i];
                for (int k = 0; k < times[0]; k++) {
                    value = value * 0.5f + 1;
                }
                a[i] = value;
            }
        }

        public static void warpSums(KernelContext context, float[] a, float[] r, int n) {
            int i = context.globalIdx;
            if (i < n) {
                r[i] = context.simdSum(a[i]);
            }
        }

        public static void largest(KernelContext context, int[] a, int[] r, int n) {
            int i = context.globalIdx;
            if (i < n) {
                context.atomicMax(r, 0, a[i]);
            }
        }

        public static void repeat(KernelContext context, float[] a, float[] r, int n) {
            int i = context.globalIdx;
            if (i < n) {
                r[i] = a[i % 5];
            }
        }

        public static void nothing(KernelContext context, float[] a, int n) {
            int i = context.globalIdx;
            if (i < n) {
                float unused = a[i];
            }
        }

        public static void doubles(KernelContext context, double[] a, int n) {
            int i = context.globalIdx;
            if (i < n) {
                a[i] = a[i] * 2;
            }
        }
    }

    private static TcCompiler.TensorKernel compile(TargetCaps target, String method, Fact... facts) {
        return TcCompiler.compileTensorKernel(Frontend.BytecodeSource.classLoader(TensorKernelTest.class.getClassLoader()), Kernels.class.getName(), method, null, target,
                TcOptions.DEFAULTS, List.of(facts), Map.of(), Map.of(), Set.of());
    }

    private static HloKernel program(TcCompiler.TensorKernel kernel, long[] global, long[] local) {
        assertTrue(kernel.succeeded(), () -> kernel.diagnostics().toString());
        return kernel.tensorProgram(global, local, null);
    }

    static List<TargetCaps> targets() {
        return List.of(TargetCaps.NEURON_CORE, TargetCaps.TPU);
    }

    private static Fact length(int length) {
        return new Fact.Length(length);
    }

    @ParameterizedTest
    @MethodSource("targets")
    public void arraysBecomeTensors(TargetCaps target) {
        var kernel = compile(target, "add", new Fact.Unknown(), length(1000), length(1000), length(1000), new Fact.Scalar(1000));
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

    /** The work-items beyond the data are left out instead of being masked. */
    @ParameterizedTest
    @MethodSource("targets")
    public void aBoundsCheckNarrowsTheStore(TargetCaps target) {
        var program = program(compile(target, "add", new Fact.Unknown(), length(1000), length(1000), length(1000), new Fact.Scalar(1000)), new long[] { 1024 }, new long[] { 64 });
        assertFalse(program.text().contains("select("), program.text());
        assertFalse(program.text().contains("compare("), program.text());
    }

    @ParameterizedTest
    @MethodSource("targets")
    public void anUpdatedArrayIsBothInputAndOutput(TargetCaps target) {
        var program = program(compile(target, "increment", new Fact.Unknown(), length(300), new Fact.Scalar(300)), new long[] { 320 }, new long[] { 32 });
        assertEquals(List.of(1), program.inputs().stream().map(HloKernel.Argument::parameter).toList());
        assertEquals(List.of(1), program.outputs().stream().map(HloKernel.Argument::parameter).toList());
    }

    @ParameterizedTest
    @MethodSource("targets")
    public void aReductionLoopOverAProductIsADotProduct(TargetCaps target) {
        var program = program(compile(target, "multiply", new Fact.Unknown(), length(4096), length(4096), length(4096), new Fact.Scalar(64)), new long[] { 64, 64 }, new long[] { 8, 8 });
        assertTrue(program.text().contains(" dot("), program.text());
    }

    @ParameterizedTest
    @MethodSource("targets")
    public void eachGridHasItsOwnProgram(TargetCaps target) {
        var kernel = compile(target, "groupSum", new Fact.Unknown(), length(512), length(8), new Fact.Scalar(64));
        var whole = program(kernel, new long[] { 512 }, new long[] { 64 });
        var half = program(kernel, new long[] { 256 }, new long[] { 64 });
        assertFalse(whole.text().equals(half.text()));
        assertEquals(whole.text(), program(kernel, new long[] { 512 }, new long[] { 64 }).text(), "emission is deterministic");
    }

    /** An int read from a byte array is its four bytes, not one of them converted. */
    @ParameterizedTest
    @MethodSource("targets")
    public void aWordOfAByteArrayIsMadeOfItsBytes(TargetCaps target) {
        var program = program(compile(target, "words", new Fact.Unknown(), length(256), length(64), new Fact.Scalar(64)), new long[] { 64 }, new long[] { 64 });
        assertTrue(program.text().contains("shift-left"), program.text());
        assertEquals(256, program.outputs().get(0).bytes());
    }

    @ParameterizedTest
    @MethodSource("targets")
    public void atomicsUpdateLocalArrays(TargetCaps target) {
        var program = program(compile(target, "localHistogram", new Fact.Unknown(), length(1024), length(16), new Fact.Scalar(16)), new long[] { 1024 }, new long[] { 64 });
        assertEquals(64, program.outputs().get(0).bytes());
    }

    @Test
    public void aLoopWhoseLengthIsDataIsRefused() {
        var kernel = compile(TargetCaps.NEURON_CORE, "firstLarge", new Fact.Unknown(), length(1024), length(16), length(1));
        assertTrue(kernel.succeeded(), () -> kernel.diagnostics().toString());
        var refused = assertThrows(HloEmitter.UnsupportedException.class, () -> kernel.tensorProgram(new long[] { 16 }, new long[] { 16 }, null));
        assertTrue(refused.getMessage().contains("trip count"), refused.getMessage());
    }

    /** The rows end where the data says, but no row reads past the array. */
    @ParameterizedTest
    @MethodSource("targets")
    public void aLoopThatReadsAnArrayIsBoundedByItsLength(TargetCaps target) {
        var program = program(compile(target, "raggedSums", new Fact.Unknown(), length(100), length(17), length(16), new Fact.Scalar(16)), new long[] { 16 }, new long[] { 16 });
        assertEquals(64, program.outputs().get(0).bytes());
    }

    @Test
    public void aLoopWhoseLengthIsDataAndReadsNoArrayIsRefused() {
        var kernel = compile(TargetCaps.NEURON_CORE, "repeated", new Fact.Unknown(), length(16), length(1), new Fact.Scalar(16));
        assertThrows(HloEmitter.UnsupportedException.class, () -> kernel.tensorProgram(new long[] { 16 }, new long[] { 16 }, null));
    }

    @ParameterizedTest
    @MethodSource("targets")
    public void warpOperationsAndAtomicMaximaAreCompiled(TargetCaps target) {
        var sums = program(compile(target, "warpSums", new Fact.Unknown(), length(128), length(128), new Fact.Scalar(128)), new long[] { 128 }, new long[] { 64 });
        assertEquals(512, sums.outputs().get(0).bytes());
        var largest = program(compile(target, "largest", new Fact.Unknown(), length(128), length(1), new Fact.Scalar(128)), new long[] { 128 }, new long[] { 64 });
        assertEquals(4, largest.outputs().get(0).bytes());
    }

    @ParameterizedTest
    @MethodSource("targets")
    public void aGlobalOffsetIsPartOfTheProgram(TargetCaps target) {
        var kernel = compile(target, "increment", new Fact.Unknown(), length(300), new Fact.Scalar(300));
        var moved = kernel.tensorProgram(new long[] { 64 }, new long[] { 64 }, new long[] { 128 });
        assertFalse(moved.text().equals(program(kernel, new long[] { 64 }, new long[] { 64 }).text()));
    }

    @ParameterizedTest
    @MethodSource("targets")
    public void aKernelThatWritesNothingHasNoProgram(TargetCaps target) {
        var program = program(compile(target, "nothing", new Fact.Unknown(), length(16), new Fact.Scalar(16)), new long[] { 16 }, new long[] { 16 });
        assertTrue(program.outputs().isEmpty());
    }

    /** neuronx-cc cannot compile an array index that is an HLO remainder. */
    @Test
    public void anIndexIsNotARemainderInstruction() {
        var program = program(compile(TargetCaps.NEURON_CORE, "repeat", new Fact.Unknown(), length(5), length(64), new Fact.Scalar(64)), new long[] { 64 }, new long[] { 64 });
        assertFalse(program.text().contains("remainder("), program.text());
    }

    @Test
    public void doublesAreRefused() {
        var kernel = compile(TargetCaps.NEURON_CORE, "doubles", new Fact.Unknown(), length(16), new Fact.Scalar(16));
        if (kernel.succeeded()) {
            assertThrows(HloEmitter.UnsupportedException.class, () -> kernel.tensorProgram(new long[] { 16 }, new long[] { 16 }, null));
        } else {
            assertFalse(kernel.diagnostics().isEmpty());
        }
    }

    @Test
    public void aTargetWithLoopsRunsThoseWhoseLengthIsData() {
        var first = program(compile(TargetCaps.TPU, "firstLarge", new Fact.Unknown(), length(1024), length(16), length(1)), new long[] { 16 }, new long[] { 16 });
        assertTrue(first.text().contains(" while("), first.text());
        var repeated = program(compile(TargetCaps.TPU, "repeated", new Fact.Unknown(), length(16), length(1), new Fact.Scalar(16)), new long[] { 16 }, new long[] { 16 });
        assertTrue(repeated.text().contains(" while("), repeated.text());
    }

    @Test
    public void aTargetWithDoublesComputesThem() {
        var program = program(compile(TargetCaps.TPU, "doubles", new Fact.Unknown(), length(16), new Fact.Scalar(16)), new long[] { 16 }, new long[] { 16 });
        assertEquals(HloType.F64, program.outputs().get(0).type());
    }
}
