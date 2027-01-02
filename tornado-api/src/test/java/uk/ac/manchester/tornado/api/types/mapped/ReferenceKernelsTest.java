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
package uk.ac.manchester.tornado.api.types.mapped;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.foreign.ValueLayout;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Kernels written against mapped types are ordinary Java: run on the JVM through the host accessors, they
 * compute what the same kernel over hand-flattened arrays computes, bit for bit. This is the reference the
 * device tests compare against.
 */
class ReferenceKernelsTest {

    /** NBody bodies, array of structs: HAT's Universe with a mass. */
    interface Universe extends MappedBuffer {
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

    static void nBody(Universe in, Universe out, float dt) {
        for (int i = 0; i < in.length(); i++) {
            var bi = in.body(i);
            float ax = 0;
            float ay = 0;
            float az = 0;
            for (int j = 0; j < in.length(); j++) {
                var bj = in.body(j);
                float dx = bj.x() - bi.x();
                float dy = bj.y() - bi.y();
                float dz = bj.z() - bi.z();
                float inv = 1.0f / (float) Math.sqrt(dx * dx + dy * dy + dz * dz + 0.01f);
                float s = bj.m() * inv * inv * inv;
                ax += s * dx;
                ay += s * dy;
                az += s * dz;
            }
            var bo = out.body(i);
            bo.vx(bi.vx() + dt * ax);
            bo.vy(bi.vy() + dt * ay);
            bo.vz(bi.vz() + dt * az);
            bo.x(bi.x() + dt * bo.vx());
            bo.y(bi.y() + dt * bo.vy());
            bo.z(bi.z() + dt * bo.vz());
            bo.m(bi.m());
        }
    }

    /** The same kernel over the bytes as floats: one header int, then 7 floats per body. */
    static void nBodyFlat(float[] in, float[] out, int n, float dt) {
        for (int i = 0; i < n; i++) {
            int bi = 1 + 7 * i;
            float ax = 0;
            float ay = 0;
            float az = 0;
            for (int j = 0; j < n; j++) {
                int bj = 1 + 7 * j;
                float dx = in[bj] - in[bi];
                float dy = in[bj + 1] - in[bi + 1];
                float dz = in[bj + 2] - in[bi + 2];
                float inv = 1.0f / (float) Math.sqrt(dx * dx + dy * dy + dz * dz + 0.01f);
                float s = in[bj + 3] * inv * inv * inv;
                ax += s * dx;
                ay += s * dy;
                az += s * dz;
            }
            int bo = 1 + 7 * i;
            out[bo + 4] = in[bi + 4] + dt * ax;
            out[bo + 5] = in[bi + 5] + dt * ay;
            out[bo + 6] = in[bi + 6] + dt * az;
            out[bo] = in[bi] + dt * out[bo + 4];
            out[bo + 1] = in[bi + 1] + dt * out[bo + 5];
            out[bo + 2] = in[bi + 2] + dt * out[bo + 6];
            out[bo + 3] = in[bi + 3];
        }
    }

    static void saxpy(float alpha, HatSchemas.F32Array x, HatSchemas.F32Array y) {
        for (int i = 0; i < x.length(); i++) {
            y.array(i, alpha * x.array(i) + y.array(i));
        }
    }

    @Test
    void nBodyOverMappedBodiesIsNBodyOverFloats() {
        int n = 64;
        var in = Universe.SCHEMA.allocate(n);
        var out = Universe.SCHEMA.allocate(n);
        var random = new Random(7);
        for (int i = 0; i < n; i++) {
            var b = in.body(i);
            b.x(random.nextFloat());
            b.y(random.nextFloat());
            b.z(random.nextFloat());
            b.m(random.nextFloat() + 0.5f);
        }
        float[] flatIn = Mapped.segment(in).toArray(ValueLayout.JAVA_FLOAT);
        float[] flatOut = new float[flatIn.length];
        nBody(in, out, 0.01f);
        nBodyFlat(flatIn, flatOut, n, 0.01f);
        float[] mapped = Mapped.segment(out).toArray(ValueLayout.JAVA_FLOAT);
        mapped[0] = 0; // the length field, which nBodyFlat does not write
        assertArrayEquals(flatOut, mapped);
    }

    @Test
    void saxpyOverF32Array() {
        var x = HatSchemas.F32Array.schema.allocate(100);
        var y = HatSchemas.F32Array.schema.allocate(100);
        for (int i = 0; i < 100; i++) {
            x.array(i, i);
            y.array(i, 1);
        }
        saxpy(2f, x, y);
        for (int i = 0; i < 100; i++) {
            assertEquals(2f * i + 1, y.array(i));
        }
    }
}
