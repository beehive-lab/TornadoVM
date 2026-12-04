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
package uk.ac.manchester.tornado.examples.valhalla;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/**
 * Mandelbrot written with a value record for the complex numbers. A value object (JEP 401) has no
 * identity, so TC scalarizes {@code Complex} into two floats with no analysis: the generated kernel is
 * the one written by hand over pairs of floats ({@link #mandelbrotScalar}), and so is its speed.
 */
public class ValhallaMandelbrot {

    public value record Complex(float re, float im) {
        Complex add(Complex o) {
            return new Complex(re + o.re, im + o.im);
        }

        Complex square() {
            return new Complex(re * re - im * im, 2f * re * im);
        }

        float abs2() {
            return re * re + im * im;
        }
    }

    public static void mandelbrot(IntArray out, int size, int maxIter) {
        for (@Parallel int i = 0; i < size; i++) {
            for (@Parallel int j = 0; j < size; j++) {
                Complex c = new Complex(-2f + 3f * j / size, -1.5f + 3f * i / size);
                Complex z = new Complex(0f, 0f);
                int n = 0;
                while (n < maxIter && z.abs2() <= 4f) {
                    z = z.square().add(c);
                    n++;
                }
                out.set(i * size + j, n);
            }
        }
    }

    /** The same kernel as TornadoVM code is written today: the complex numbers spelled out as floats. */
    public static void mandelbrotScalar(IntArray out, int size, int maxIter) {
        for (@Parallel int i = 0; i < size; i++) {
            for (@Parallel int j = 0; j < size; j++) {
                float cRe = -2f + 3f * j / size;
                float cIm = -1.5f + 3f * i / size;
                float zRe = 0f;
                float zIm = 0f;
                int n = 0;
                while (n < maxIter && zRe * zRe + zIm * zIm <= 4f) {
                    float re = zRe * zRe - zIm * zIm + cRe;
                    zIm = 2f * zRe * zIm + cIm;
                    zRe = re;
                    n++;
                }
                out.set(i * size + j, n);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        int size = args.length > 0 ? Integer.parseInt(args[0]) : 2048;
        int maxIter = args.length > 1 ? Integer.parseInt(args[1]) : 256;
        var seq = new IntArray(size * size);
        var gpu = new IntArray(size * size);
        var gpuScalar = new IntArray(size * size);

        var graph = new TaskGraph("s0") //
                .task("t0", ValhallaMandelbrot::mandelbrot, gpu, size, maxIter) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, gpu);
        var scalarGraph = new TaskGraph("s1") //
                .task("t0", ValhallaMandelbrot::mandelbrotScalar, gpuScalar, size, maxIter) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, gpuScalar);
        try (var plan = new TornadoExecutionPlan(graph.snapshot()); var scalarPlan = new TornadoExecutionPlan(scalarGraph.snapshot())) {
            plan.withDevice(Common.device());
            scalarPlan.withDevice(Common.device());
            double javaMs = Common.bestMillis(3, () -> mandelbrot(seq, size, maxIter));
            double scalarMs = Common.bestMillis(10, scalarPlan::execute);
            double gpuMs = Common.bestMillis(10, plan::execute);
            int sameAsScalar = 0;
            for (int k = 0; k < size * size; k++) {
                sameAsScalar += gpu.get(k) == gpuScalar.get(k) ? 1 : 0;
            }
            // FMA contraction on the GPU can move a point on the set's boundary by an iteration or two.
            int differ = 0;
            for (int k = 0; k < size * size; k++) {
                if (Math.abs(seq.get(k) - gpu.get(k)) > 2) {
                    differ++;
                }
            }
            System.out.printf("Mandelbrot %dx%d, %d iterations, value record Complex%n", size, size, maxIter);
            System.out.printf("  device      : %s%n", Common.describe(Common.device()));
            System.out.printf("  Java (JIT)  : %8.2f ms%n", javaMs);
            System.out.printf("  TornadoVM   : %8.2f ms  value record Complex (%.1fx vs Java)%n", gpuMs, javaMs / gpuMs);
            System.out.printf("  TornadoVM   : %8.2f ms  hand-written floats%n", scalarMs);
            System.out.printf("  same output : %d of %d pixels identical to the hand-written kernel%n", sameAsScalar, size * size);
            System.out.printf("  check       : %s (%d of %d pixels differ by more than 2 iterations)%n", differ * 1000L < (long) size * size ? "PASS" : "FAIL", differ, size * size);
        }
    }
}
