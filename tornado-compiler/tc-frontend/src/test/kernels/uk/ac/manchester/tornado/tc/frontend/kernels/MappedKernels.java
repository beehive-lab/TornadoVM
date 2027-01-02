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
package uk.ac.manchester.tornado.tc.frontend.kernels;

import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;
import uk.ac.manchester.tornado.api.types.mapped.MappedStruct;

/**
 * Kernels over interface-mapped types. The tests give the frontend their layouts by hand
 * ({@code MappedKernelsTest#TYPES}), as a schema would.
 */
public final class MappedKernels {

    private MappedKernels() {
    }

    /** HAT's F32Array, with a setter on its length field. */
    public interface F32Array extends MappedBuffer {
        int length();

        void length(int n);

        float array(long i);

        void array(long i, float v);
    }

    /** An array of structs. */
    public interface Points extends MappedBuffer {
        int count();

        Point point(long i);

        interface Point extends MappedStruct {
            float x();

            void x(float v);

            float y();

            void y(float v);
        }
    }

    /** Two variable-length arrays: three segments. */
    public interface Mesh extends MappedBuffer {
        int vertexCount();

        float vertex(long i);

        int faceCount();

        int face(long i);

        int checksum();

        void checksum(int v);
    }

    public static void saxpy(float a, F32Array x, F32Array y) {
        for (@Parallel int i = 0; i < x.length(); i++) {
            y.array(i, a * x.array(i) + y.array(i));
        }
    }

    public static void swap(Points p) {
        for (@Parallel int i = 0; i < p.count(); i++) {
            var q = p.point(i);
            float t = q.x();
            q.x(q.y());
            q.y(t);
        }
    }

    public static void checksum(Mesh m) {
        int s = 0;
        for (int i = 0; i < m.faceCount(); i++) {
            s += m.face(i);
        }
        m.checksum(s);
    }

    /** Length fields are fixed by allocation: not an accessor in kernels. */
    public static void resize(F32Array x) {
        x.length(3);
    }

    /** A view passed to a helper escapes: views exist only as offsets. */
    public static void escape(Points p) {
        clear(p.point(0));
    }

    private static void clear(Points.Point q) {
        q.x(0);
    }
}
