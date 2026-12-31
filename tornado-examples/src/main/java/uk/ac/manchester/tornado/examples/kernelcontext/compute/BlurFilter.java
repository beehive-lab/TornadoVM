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

import java.awt.image.BufferedImage;
import java.io.IOException;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid2D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.math.TornadoMath;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.examples.utils.WorkGroups;

/**
 * Blurs a picture with a Gaussian filter. Each colour channel is a task of its own, so the three
 * can run on different devices, for example with {@code -Dblur.green.device=0:1}.
 * <p>
 * Each thread computes one pixel: the average of the pixels around it, weighted by a Gaussian of
 * their distance. Beyond the border, the nearest pixel of the picture is used.
 * </p>
 * <p>
 * How to run? Without arguments it blurs a drawn test picture.
 * </p>
 * <code>
 * tornado --threadInfo -m tornado.examples/uk.ac.manchester.tornado.examples.kernelcontext.compute.BlurFilter [input] [output.png]
 * </code>
 */
public class BlurFilter {

    private static final int RADIUS = 12;
    private static final float SIGMA = 5.0f;

    /** The weights of a square window, {@code 2 * RADIUS + 1} pixels wide, which add up to one. */
    private static FloatArray gaussianWindow() {
        int side = 2 * RADIUS + 1;
        double[] curve = new double[side];
        double sum = 0;
        for (int i = 0; i < side; i++) {
            curve[i] = Math.exp(-(i - RADIUS) * (i - RADIUS) / (2.0 * SIGMA * SIGMA));
            sum += curve[i];
        }
        FloatArray window = new FloatArray(side * side);
        for (int i = 0; i < window.getSize(); i++) {
            window.set(i, (float) (curve[i / side] * curve[i % side] / (sum * sum)));
        }
        return window;
    }

    private static int blurredPixel(int x, int y, IntArray channel, FloatArray window, int width, int height) {
        float sum = 0.5f; // rounds to the nearest integer
        int weight = 0;
        for (int dy = -RADIUS; dy <= RADIUS; dy++) {
            int row = TornadoMath.min(TornadoMath.max(y + dy, 0), height - 1) * width;
            for (int dx = -RADIUS; dx <= RADIUS; dx++) {
                int column = TornadoMath.min(TornadoMath.max(x + dx, 0), width - 1);
                sum += window.get(weight) * channel.get(row + column);
                weight++;
            }
        }
        return TornadoMath.min((int) sum, 255);
    }

    private static void blurKernel(KernelContext context, IntArray channel, IntArray blurred, FloatArray window, int width, int height) {
        blurred.set(context.globalIdy * width + context.globalIdx, blurredPixel(context.globalIdx, context.globalIdy, channel, window, width, height));
    }

    private static void blurSequential(IntArray channel, IntArray blurred, FloatArray window, int width, int height) {
        for (int i = 0; i < channel.getSize(); i++) {
            blurred.set(i, blurredPixel(i % width, i / width, channel, window, width, height));
        }
    }

    private static IntArray channelOf(IntArray pixels, int shift) {
        IntArray channel = new IntArray(pixels.getSize());
        for (int i = 0; i < pixels.getSize(); i++) {
            channel.set(i, pixels.get(i) >> shift & 0xFF);
        }
        return channel;
    }

    public static void main(String[] args) throws IOException, TornadoExecutionPlanException {
        BufferedImage picture = ExampleImages.open(args);
        int width = picture.getWidth();
        int height = picture.getHeight();
        IntArray pixels = ExampleImages.pixels(picture);
        IntArray red = channelOf(pixels, 16);
        IntArray green = channelOf(pixels, 8);
        IntArray blue = channelOf(pixels, 0);
        IntArray blurredRed = new IntArray(pixels.getSize());
        IntArray blurredGreen = new IntArray(pixels.getSize());
        IntArray blurredBlue = new IntArray(pixels.getSize());
        FloatArray window = gaussianWindow();

        KernelContext context = new KernelContext();
        TaskGraph graph = new TaskGraph("blur") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, red, green, blue, window) //
                .task("red", BlurFilter::blurKernel, context, red, blurredRed, window, width, height) //
                .task("green", BlurFilter::blurKernel, context, green, blurredGreen, window, width, height) //
                .task("blue", BlurFilter::blurKernel, context, blue, blurredBlue, window, width, height) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, blurredRed, blurredGreen, blurredBlue);
        GridScheduler grid = new GridScheduler();
        for (String task : new String[] { "blur.red", "blur.green", "blur.blue" }) {
            WorkerGrid2D worker = new WorkerGrid2D(width, height);
            worker.setLocalWork(WorkGroups.sizeFor(width, 16), WorkGroups.sizeFor(height, 16), 1);
            grid.addWorkerGrid(task, worker);
        }

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid).withPreCompilation();
            long start = System.nanoTime();
            plan.execute();
            System.out.printf("TornadoVM : %.3f ms%n", (System.nanoTime() - start) / 1e6);
        }

        IntArray expected = new IntArray(pixels.getSize());
        long start = System.nanoTime();
        blurSequential(red, expected, window, width, height);
        System.out.printf("Sequential: %.3f ms (one of three channels)%n", (System.nanoTime() - start) / 1e6);

        int largest = 0;
        for (int i = 0; i < pixels.getSize(); i++) {
            largest = Math.max(largest, Math.abs(expected.get(i) - blurredRed.get(i)));
            pixels.set(i, pixels.get(i) & 0xFF000000 | blurredRed.get(i) << 16 | blurredGreen.get(i) << 8 | blurredBlue.get(i));
        }
        // Devices may fuse multiply and add, which can round a pixel to the neighbouring value.
        System.out.println("Validation: " + (largest <= 1 ? "passed" : "FAILED, off by up to " + largest));
        ExampleImages.save(pixels, width, height, args, "tornadovm-blur.png");
    }
}
