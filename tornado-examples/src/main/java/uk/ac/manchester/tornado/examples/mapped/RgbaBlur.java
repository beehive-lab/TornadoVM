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
import uk.ac.manchester.tornado.api.WorkerGrid2D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;
import uk.ac.manchester.tornado.api.types.mapped.MappedStruct;
import uk.ac.manchester.tornado.api.types.mapped.MappedUnion;
import uk.ac.manchester.tornado.api.types.mapped.Schema;

/**
 * A 3x3 box blur over RGBA pixels declared as a union: the same four bytes are a packed {@code int} (how the
 * image is loaded and stored) and four {@code byte} channels (how the kernel reads them). Both views are the
 * same memory, at offset 0 of the pixel.
 *
 * <p>
 * How to run:
 * </p>
 *
 * <pre>
 * tornado -m tornado.examples/uk.ac.manchester.tornado.examples.mapped.RgbaBlur 1920 1080
 * </pre>
 */
public class RgbaBlur {

    public interface Image extends MappedBuffer {
        int width();

        int height();

        Pixel pixel(long i);

        interface Pixel extends MappedUnion {
            int packed();

            void packed(int argb);

            Channels channels();

            interface Channels extends MappedStruct {
                byte r();

                byte g();

                byte b();

                byte a();
            }
        }

        Schema<Image> SCHEMA = Schema.of(Image.class, i -> i.arrayLen("width", "height").array("pixel", p -> p //
                .field("packed") //
                .field("channels", c -> c.fields("r", "g", "b", "a"))));
    }

    public static void blur(KernelContext context, Image in, Image out) {
        int x = context.globalIdx;
        int y = context.globalIdy;
        int w = in.width();
        int h = in.height();
        if (x < w && y < h) {
            int r = 0;
            int g = 0;
            int b = 0;
            int n = 0;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx;
                    int ny = y + dy;
                    if (nx >= 0 && nx < w && ny >= 0 && ny < h) {
                        var c = in.pixel((long) ny * w + nx).channels();
                        r += c.r() & 0xff;
                        g += c.g() & 0xff;
                        b += c.b() & 0xff;
                        n++;
                    }
                }
            }
            int a = in.pixel((long) y * w + x).channels().a() & 0xff;
            out.pixel((long) y * w + x).packed((a << 24) | ((b / n) << 16) | ((g / n) << 8) | (r / n));
        }
    }

    public static void main(String[] args) throws TornadoExecutionPlanException {
        int w = args.length > 0 ? Integer.parseInt(args[0]) : 1920;
        int h = args.length > 1 ? Integer.parseInt(args[1]) : 1080;

        Image in = Image.SCHEMA.allocate(w, h);
        Image out = Image.SCHEMA.allocate(w, h);
        var random = new Random(5);
        for (long i = 0; i < (long) w * h; i++) {
            in.pixel(i).packed(random.nextInt());
        }

        var context = new KernelContext();
        var graph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, in) //
                .task("t0", RgbaBlur::blur, context, in, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        var worker = new WorkerGrid2D((w + 15) / 16 * 16, (h + 15) / 16 * 16); // whole work-groups; the kernel skips the extra threads
        worker.setLocalWork(16, 16, 1);
        var grid = new GridScheduler("s0.t0", worker);

        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid).execute();
            int iterations = 20;
            long start = System.nanoTime();
            for (int k = 0; k < iterations; k++) {
                plan.withGridScheduler(grid).execute();
            }
            double ms = (System.nanoTime() - start) / 1e6 / iterations;

            // The JVM reads the packed ints: little-endian, so r is the lowest byte.
            long differ = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int r = 0;
                    int g = 0;
                    int b = 0;
                    int n = 0;
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dx = -1; dx <= 1; dx++) {
                            int nx = x + dx;
                            int ny = y + dy;
                            if (nx >= 0 && nx < w && ny >= 0 && ny < h) {
                                int p = in.pixel((long) ny * w + nx).packed();
                                r += p & 0xff;
                                g += (p >>> 8) & 0xff;
                                b += (p >>> 16) & 0xff;
                                n++;
                            }
                        }
                    }
                    int a = in.pixel((long) y * w + x).packed() >>> 24;
                    int expected = (a << 24) | ((b / n) << 16) | ((g / n) << 8) | (r / n);
                    differ += out.pixel((long) y * w + x).packed() == expected ? 0 : 1;
                }
            }
            System.out.printf("RgbaBlur %dx%d: %.3f ms per frame, %d pixels differ from the JVM %s%n", w, h, ms, differ, differ == 0 ? "(ok)" : "(MISMATCH)");
        }
    }
}
