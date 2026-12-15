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
package uk.ac.manchester.tornado.unittests.mapped;

import java.util.Arrays;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;

/**
 * Benchmark: NBody over a mapped Universe against the same bytes flattened by hand.
 * {@code tornado -m tornado.unittests/uk.ac.manchester.tornado.unittests.mapped.MappedNBodyBench mapped|flat n iterations}.
 * Prints the median time per execution (the inputs stay on the device).
 */
public class MappedNBodyBench {

    public static void main(String[] args) throws Exception {
        String which = args[0];
        int n = Integer.parseInt(args[1]);
        int iterations = Integer.parseInt(args[2]);
        var in = TestMappedTypes.universe(n);
        var out = TestMappedTypes.Universe.SCHEMA.allocate(n);
        TaskGraph graph;
        FloatArray flatOut = null;
        if (which.equals("mapped")) {
            graph = new TaskGraph("b").transferToDevice(DataTransferMode.FIRST_EXECUTION, in) //
                    .task("t", TestMappedTypes::nBodyMapped, in, out).transferToHost(DataTransferMode.UNDER_DEMAND, out);
        } else {
            FloatArray flatIn = TestMappedTypes.asFloats(in);
            flatOut = new FloatArray(flatIn.getSize());
            graph = new TaskGraph("b").transferToDevice(DataTransferMode.FIRST_EXECUTION, flatIn) //
                    .task("t", TestMappedTypes::nBodyFlat, flatIn, flatOut, n).transferToHost(DataTransferMode.UNDER_DEMAND, flatOut);
        }
        double[] t = new double[iterations];
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            for (int i = 0; i < iterations; i++) {
                long t0 = System.nanoTime();
                plan.execute();
                t[i] = (System.nanoTime() - t0) / 1e6;
            }
        }
        double[] h = Arrays.copyOfRange(t, iterations / 2, iterations);
        Arrays.sort(h);
        System.out.printf("RESULT %s n=%d first_ms=%.2f median_ms=%.4f%n", which, n, t[0], h[h.length / 2]);
    }
}
