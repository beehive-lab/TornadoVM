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
package uk.ac.manchester.tornado.examples.kernelcontext.compute;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.examples.utils.WorkGroups;

/**
 * Estimates pi by sampling points in the unit square: the share that falls inside the quarter
 * circle of radius one tends to pi / 4.
 * <p>
 * Each thread takes one sample. Its coordinates come from hashing the thread's index with the
 * SplitMix64 mixing function (Steele, Lea and Flood, "Fast Splittable Pseudorandom Number
 * Generators", OOPSLA 2014), so no generator state is shared and every run gives the same answer.
 * </p>
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado -m tornado.examples/uk.ac.manchester.tornado.examples.kernelcontext.compute.Montecarlo [samples]
 * </code>
 */
public class Montecarlo {

    private static final long GOLDEN_GAMMA = 0x9E3779B97F4A7C15L;

    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /** The {@code n}-th pseudo-random number, uniform in [0, 1): the top 24 bits of the hash. */
    private static float uniform(long n) {
        return (int) (mix((n + 1) * GOLDEN_GAMMA) >>> 40) * 0x1p-24f;
    }

    private static int insideCircle(int sample) {
        float x = uniform(2L * sample);
        float y = uniform(2L * sample + 1);
        return x * x + y * y < 1.0f ? 1 : 0;
    }

    private static void sampleKernel(KernelContext context, IntArray hits) {
        hits.set(context.globalIdx, insideCircle(context.globalIdx));
    }

    private static void sampleSequential(IntArray hits) {
        for (int i = 0; i < hits.getSize(); i++) {
            hits.set(i, insideCircle(i));
        }
    }

    private static double estimatePi(IntArray hits) {
        long inside = 0;
        for (int i = 0; i < hits.getSize(); i++) {
            inside += hits.get(i);
        }
        return 4.0 * inside / hits.getSize();
    }

    public static void main(String[] args) throws TornadoExecutionPlanException {
        int samples = args.length > 0 ? Integer.parseInt(args[0]) : 1 << 24;
        IntArray deviceHits = new IntArray(samples);
        IntArray hostHits = new IntArray(samples);

        TaskGraph graph = new TaskGraph("montecarlo") //
                .task("sample", Montecarlo::sampleKernel, new KernelContext(), deviceHits) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, deviceHits);
        WorkerGrid1D worker = new WorkerGrid1D(samples);
        worker.setLocalWork(WorkGroups.sizeFor(samples, 256), 1, 1);
        GridScheduler grid = new GridScheduler("montecarlo.sample", worker);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid).withPreCompilation();
            long start = System.nanoTime();
            plan.execute();
            long deviceTime = System.nanoTime() - start;

            start = System.nanoTime();
            sampleSequential(hostHits);
            long hostTime = System.nanoTime() - start;

            double devicePi = estimatePi(deviceHits);
            double hostPi = estimatePi(hostHits);
            System.out.printf("TornadoVM : pi = %.6f in %.3f ms%n", devicePi, deviceTime / 1e6);
            System.out.printf("Sequential: pi = %.6f in %.3f ms%n", hostPi, hostTime / 1e6);
            // A point on the circle's edge may round differently on the device.
            System.out.println("Validation: " + (Math.abs(devicePi - hostPi) < 1e-3 ? "passed" : "FAILED"));
        }
    }
}
