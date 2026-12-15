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
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;
import uk.ac.manchester.tornado.api.types.mapped.MappedStruct;
import uk.ac.manchester.tornado.api.types.mapped.Schema;
import uk.ac.manchester.tornado.api.types.vectors.Float4;

/**
 * Charged particles in a uniform field, with vector and half-precision members: each particle is a
 * {@link Float4} position and velocity (16-byte aligned, as OpenCL and CUDA align {@code float4}), a
 * {@link HalfFloat} charge and a {@code short} species tag. The schema says where the padding goes; a
 * misplaced member is an error naming the {@code pad(n)} to add.
 *
 * <p>
 * How to run:
 * </p>
 *
 * <pre>
 * tornado -m tornado.examples/uk.ac.manchester.tornado.examples.mapped.Particles 1000000 50
 * </pre>
 */
public class Particles {

    public interface Cloud extends MappedBuffer {
        int count();

        Particle particle(long i);

        interface Particle extends MappedStruct {
            Float4 position();

            void position(Float4 v);

            Float4 velocity();

            void velocity(Float4 v);

            HalfFloat charge();

            void charge(HalfFloat q);

            short species();

            void species(short s);
        }

        /** count, 12 bytes to align the particles; 16 + 16 + 2 + 2 bytes, 12 to round each particle up to 48. */
        Schema<Cloud> SCHEMA = Schema.of(Cloud.class, c -> c.arrayLen("count").pad(12).array("particle", p -> p.fields("position", "velocity", "charge", "species").pad(12)));
    }

    private static final float DT = 0.01f;

    public static void push(KernelContext context, Cloud cloud, float ex, float ey, float ez) {
        int i = context.globalIdx;
        if (i < cloud.count()) {
            var p = cloud.particle(i);
            float q = p.charge().getFloat32();
            var v = Float4.add(p.velocity(), new Float4(DT * q * ex, DT * q * ey, DT * q * ez, 0f));
            p.velocity(v);
            p.position(Float4.add(p.position(), Float4.mult(v, DT)));
        }
    }

    public static void main(String[] args) throws TornadoExecutionPlanException {
        int n = args.length > 0 ? Integer.parseInt(args[0]) : 1_000_000;
        int steps = args.length > 1 ? Integer.parseInt(args[1]) : 50;

        Cloud cloud = Cloud.SCHEMA.allocate(n);
        float[] reference = new float[n * 6];
        var random = new Random(11);
        for (int i = 0; i < n; i++) {
            var p = cloud.particle(i);
            p.position(new Float4(random.nextFloat(), random.nextFloat(), random.nextFloat(), 1f));
            short species = (short) random.nextInt(3);
            p.species(species);
            p.charge(new HalfFloat(species - 1f));
            reference[6 * i] = p.position().getX();
            reference[6 * i + 1] = p.position().getY();
            reference[6 * i + 2] = p.position().getZ();
        }

        var context = new KernelContext();
        var graph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, cloud) //
                .task("t0", Particles::push, context, cloud, 0.5f, -1f, 2f) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, cloud);
        var worker = new WorkerGrid1D((n + 255) / 256 * 256); // a whole number of work-groups; the kernel skips the extra threads
        worker.setLocalWork(256, 1, 1);
        var grid = new GridScheduler("s0.t0", worker);

        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid);
            long start = System.nanoTime();
            uk.ac.manchester.tornado.api.TornadoExecutionResult last = null;
            for (int s = 0; s < steps; s++) {
                last = plan.execute();
            }
            last.transferToHost(cloud);
            double ms = (System.nanoTime() - start) / 1e6 / steps;

            // The same steps on the JVM, in plain floats.
            float worst = 0;
            for (int i = 0; i < n; i++) {
                float q = cloud.particle(i).species() - 1f;
                float vx = 0;
                float vy = 0;
                float vz = 0;
                float x = reference[6 * i];
                float y = reference[6 * i + 1];
                float z = reference[6 * i + 2];
                for (int s = 0; s < steps; s++) {
                    vx += DT * q * 0.5f;
                    vy += DT * q * -1f;
                    vz += DT * q * 2f;
                    x += vx * DT;
                    y += vy * DT;
                    z += vz * DT;
                }
                var p = cloud.particle(i).position();
                worst = Math.max(worst, Math.max(Math.abs(p.getX() - x), Math.max(Math.abs(p.getY() - y), Math.abs(p.getZ() - z))));
            }
            System.out.printf("Particles n=%d, %d steps: %.3f ms per step, max |device - JVM| = %.2e %s%n", n, steps, ms, worst, worst < 1e-3f ? "(ok)" : "(MISMATCH)");
        }
    }
}
