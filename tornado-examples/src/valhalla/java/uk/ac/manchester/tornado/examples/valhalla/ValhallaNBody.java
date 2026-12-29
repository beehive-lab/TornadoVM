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
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;

/** All-pairs gravitational acceleration with a value class for 3D vectors and its helper methods. */
public class ValhallaNBody {

    public static value class Vec3 {
        final float x, y, z;

        Vec3(float x, float y, float z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        static Vec3 load(FloatArray a, int i) {
            return new Vec3(a.get(3 * i), a.get(3 * i + 1), a.get(3 * i + 2));
        }

        void store(FloatArray a, int i) {
            a.set(3 * i, x);
            a.set(3 * i + 1, y);
            a.set(3 * i + 2, z);
        }

        Vec3 plus(Vec3 o) {
            return new Vec3(x + o.x, y + o.y, z + o.z);
        }

        Vec3 minus(Vec3 o) {
            return new Vec3(x - o.x, y - o.y, z - o.z);
        }

        Vec3 times(float s) {
            return new Vec3(x * s, y * s, z * s);
        }

        float dot(Vec3 o) {
            return x * o.x + y * o.y + z * o.z;
        }
    }

    public static void accelerations(FloatArray pos, FloatArray acc, int n, float softening) {
        for (@Parallel int i = 0; i < n; i++) {
            Vec3 p = Vec3.load(pos, i);
            Vec3 a = new Vec3(0f, 0f, 0f);
            for (int j = 0; j < n; j++) {
                Vec3 d = Vec3.load(pos, j).minus(p);
                float r2 = d.dot(d) + softening;
                a = a.plus(d.times(1f / (r2 * (float) Math.sqrt(r2))));
            }
            a.store(acc, i);
        }
    }

    public static void main(String[] args) throws Exception {
        int n = args.length > 0 ? Integer.parseInt(args[0]) : 16384;
        var pos = new FloatArray(3 * n);
        var random = new java.util.Random(42);
        for (int k = 0; k < 3 * n; k++) {
            pos.set(k, random.nextFloat());
        }
        var seq = new FloatArray(3 * n);
        var gpu = new FloatArray(3 * n);
        var graph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, pos) //
                .task("t0", ValhallaNBody::accelerations, pos, gpu, n, 0.01f) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, gpu);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withDevice(Common.device());
            double javaMs = Common.bestMillis(1, () -> accelerations(pos, seq, n, 0.01f));
            double gpuMs = Common.bestMillis(5, plan::execute);
            double maxRel = 0;
            for (int k = 0; k < 3 * n; k++) {
                maxRel = Math.max(maxRel, Math.abs(seq.get(k) - gpu.get(k)) / Math.max(1e-3, Math.abs(seq.get(k))));
            }
            System.out.printf("N-body accelerations, %d bodies, value class Vec3%n", n);
            System.out.printf("  device      : %s%n", Common.describe(Common.device()));
            System.out.printf("  Java (JIT)  : %8.2f ms%n", javaMs);
            System.out.printf("  TornadoVM   : %8.2f ms  (%.1fx)%n", gpuMs, javaMs / gpuMs);
            System.out.printf("  check       : %s (max relative error %.2e)%n", maxRel < 1e-3 ? "PASS" : "FAIL", maxRel);
        }
    }
}
