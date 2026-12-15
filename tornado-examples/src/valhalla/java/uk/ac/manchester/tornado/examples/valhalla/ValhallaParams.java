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
import uk.ac.manchester.tornado.api.math.TornadoMath;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;

/**
 * A value object as a task parameter: the kernel receives the camera by value (it cannot change it,
 * so nothing is copied back), and uses it like any other value object.
 */
public class ValhallaParams {

    public value record Vec2(float x, float y) {
    }

    /** A camera with a nested value object: the kernel receives both by value. */
    public value record Camera(Vec2 center, float zoom, int samples) {
        float worldX(int px, int width) {
            return center.x() + (px - width / 2f) / zoom;
        }

        float worldY(int py, int height) {
            return center.y() + (py - height / 2f) / zoom;
        }
    }

    public static void render(Camera cam, FloatArray out, int width, int height) {
        for (@Parallel int py = 0; py < height; py++) {
            for (@Parallel int px = 0; px < width; px++) {
                float wx = cam.worldX(px, width);
                float wy = cam.worldY(py, height);
                float acc = 0f;
                for (int s = 1; s <= cam.samples(); s++) {
                    acc += TornadoMath.sin(wx * s) * TornadoMath.cos(wy * s) / s;
                }
                out.set(py * width + px, acc);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        int width = 1024, height = 1024;
        var cam = new Camera(new Vec2(0.5f, -0.25f), 200f, 16);
        var seq = new FloatArray(width * height);
        var gpu = new FloatArray(width * height);
        var graph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, cam) //
                .task("t0", ValhallaParams::render, cam, gpu, width, height) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, gpu);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withDevice(Common.device());
            render(cam, seq, width, height);
            plan.execute();
            double maxAbs = 0;
            for (int k = 0; k < width * height; k++) {
                maxAbs = Math.max(maxAbs, Math.abs(seq.get(k) - gpu.get(k)));
            }
            System.out.printf("Value record task parameter: %s%n", cam);
            System.out.printf("  device      : %s%n", Common.describe(Common.device()));
            System.out.printf("  check       : %s (max abs error %.2e)%n", maxAbs < 1e-3 ? "PASS" : "FAIL", maxAbs);
        }
    }
}
