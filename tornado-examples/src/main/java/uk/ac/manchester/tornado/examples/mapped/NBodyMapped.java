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
 * N-body over an array of structs. The bodies are declared as an interface, the way HAT declares its
 * {@code Universe}: the kernel reads {@code in.body(j).x()} and the compiler turns each accessor into a load
 * at a fixed offset. There are no objects on the device, and the memory is one TornadoVM array.
 *
 * <p>
 * How to run:
 * </p>
 *
 * <pre>
 * tornado -m tornado.examples/uk.ac.manchester.tornado.examples.mapped.NBodyMapped 16384 10
 * </pre>
 */
public class NBodyMapped {

    public interface Universe extends MappedBuffer {
        int length();

        Body body(long i);

        interface Body extends MappedStruct {
            float x();

            void x(float v);

            float y();

            void y(float v);

            float z();

            void z(float v);

            float m();

            void m(float v);

            float vx();

            void vx(float v);

            float vy();

            void vy(float v);

            float vz();

            void vz(float v);
        }

        Schema<Universe> SCHEMA = Schema.of(Universe.class, u -> u.arrayLen("length").array("body", b -> b.fields("x", "y", "z", "m", "vx", "vy", "vz")));
    }

    private static final float DT = 0.005f;
    private static final float SOFTENING = 0.01f;

    /**
     * One step: the force of every body on body {@code i}, then its velocity and position. Accessors are
     * called in the kernel itself: a mapped buffer passed to a helper method is refused (TC-E1019).
     */
    public static void nBody(KernelContext context, Universe in, Universe out) {
        int i = context.globalIdx;
        if (i < in.length()) {
            var bi = in.body(i);
            float px = bi.x();
            float py = bi.y();
            float pz = bi.z();
            float ax = 0;
            float ay = 0;
            float az = 0;
            for (int j = 0; j < in.length(); j++) {
                var bj = in.body(j);
                float dx = bj.x() - px;
                float dy = bj.y() - py;
                float dz = bj.z() - pz;
                float inv = 1.0f / (float) Math.sqrt(dx * dx + dy * dy + dz * dz + SOFTENING);
                float s = bj.m() * inv * inv * inv;
                ax += s * dx;
                ay += s * dy;
                az += s * dz;
            }
            var bo = out.body(i);
            float vx = bi.vx() + DT * ax;
            float vy = bi.vy() + DT * ay;
            float vz = bi.vz() + DT * az;
            bo.vx(vx);
            bo.vy(vy);
            bo.vz(vz);
            bo.x(px + DT * vx);
            bo.y(py + DT * vy);
            bo.z(pz + DT * vz);
            bo.m(bi.m());
        }
    }

    /** The same step on the JVM, through the same accessors. */
    static void nBodyOnJvm(Universe in, Universe out) {
        for (int i = 0; i < in.length(); i++) {
            var bi = in.body(i);
            float px = bi.x();
            float py = bi.y();
            float pz = bi.z();
            float ax = 0;
            float ay = 0;
            float az = 0;
            for (int j = 0; j < in.length(); j++) {
                var bj = in.body(j);
                float dx = bj.x() - px;
                float dy = bj.y() - py;
                float dz = bj.z() - pz;
                float inv = 1.0f / (float) Math.sqrt(dx * dx + dy * dy + dz * dz + SOFTENING);
                float s = bj.m() * inv * inv * inv;
                ax += s * dx;
                ay += s * dy;
                az += s * dz;
            }
            var bo = out.body(i);
            float vx = bi.vx() + DT * ax;
            float vy = bi.vy() + DT * ay;
            float vz = bi.vz() + DT * az;
            bo.vx(vx);
            bo.vy(vy);
            bo.vz(vz);
            bo.x(px + DT * vx);
            bo.y(py + DT * vy);
            bo.z(pz + DT * vz);
            bo.m(bi.m());
        }
    }

    public static void main(String[] args) throws TornadoExecutionPlanException {
        int n = args.length > 0 ? Integer.parseInt(args[0]) : 16384;
        int iterations = args.length > 1 ? Integer.parseInt(args[1]) : 10;

        Universe in = Universe.SCHEMA.allocate(n);
        Universe out = Universe.SCHEMA.allocate(n);
        var random = new Random(42);
        for (int i = 0; i < n; i++) {
            var b = in.body(i);
            b.x(random.nextFloat());
            b.y(random.nextFloat());
            b.z(random.nextFloat());
            b.m(random.nextFloat() + 0.5f);
        }

        var context = new KernelContext();
        var graph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, in) //
                .task("t0", NBodyMapped::nBody, context, in, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        var worker = new WorkerGrid1D((n + 127) / 128 * 128); // a whole number of work-groups; the kernel skips the extra threads
        worker.setLocalWork(128, 1, 1);
        var grid = new GridScheduler("s0.t0", worker);

        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid).execute();
            long start = System.nanoTime();
            for (int k = 0; k < iterations; k++) {
                plan.withGridScheduler(grid).execute();
            }
            double ms = (System.nanoTime() - start) / 1e6 / iterations;

            Universe expected = Universe.SCHEMA.allocate(n);
            nBodyOnJvm(in, expected);
            float worst = 0;
            for (int i = 0; i < n; i++) {
                worst = Math.max(worst, Math.abs(out.body(i).x() - expected.body(i).x()));
                worst = Math.max(worst, Math.abs(out.body(i).vz() - expected.body(i).vz()));
            }
            System.out.printf("NBodyMapped n=%d: %.3f ms per step, max |device - JVM| = %.2e %s%n", n, ms, worst, worst < 1e-3f ? "(ok)" : "(MISMATCH)");
        }
    }
}
