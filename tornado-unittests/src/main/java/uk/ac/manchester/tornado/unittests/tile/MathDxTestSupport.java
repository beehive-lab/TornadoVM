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
package uk.ac.manchester.tornado.unittests.tile;

import java.util.Random;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;

/** Data, launch and comparison helpers shared by the MathDx Tile tests. */
final class MathDxTestSupport {

    private MathDxTestSupport() {
    }

    /**
     * An execution plan for {@code graph} whose tile task {@code task} ({@code graph.task}) runs
     * {@code blocks} tile blocks, the local work pinned to one as CUDA Tile requires.
     */
    static TornadoExecutionPlan plan(TaskGraph graph, String task, int blocks) {
        WorkerGrid1D worker = new WorkerGrid1D(blocks);
        worker.setLocalWork(1, 1, 1);
        return new TornadoExecutionPlan(graph.snapshot()).withGridScheduler(new GridScheduler(task, worker));
    }

    /** {@code count} values uniform in [-0.5, 0.5). */
    static double[] random(int count, Random random) {
        var v = new double[count];
        for (int i = 0; i < count; i++) {
            v[i] = random.nextDouble() - 0.5;
        }
        return v;
    }

    /** {@code count} floats uniform in [-0.5, 0.5) from a seeded generator. */
    static FloatArray randomFloats(int count, long seed) {
        return floats(random(count, new Random(seed)));
    }

    static FloatArray floats(double[] values) {
        var array = new FloatArray(values.length);
        for (int i = 0; i < values.length; i++) {
            array.set(i, (float) values[i]);
        }
        return array;
    }

    static FloatArray copy(FloatArray source) {
        var array = new FloatArray(source.getSize());
        for (int i = 0; i < source.getSize(); i++) {
            array.set(i, source.get(i));
        }
        return array;
    }

    /** {@code ||actual - expected|| / ||expected||} in the 2-norm. */
    static double relativeError(FloatArray actual, double[] expected) {
        double error = 0;
        double norm = 0;
        for (int i = 0; i < expected.length; i++) {
            error += (actual.get(i) - expected[i]) * (actual.get(i) - expected[i]);
            norm += expected[i] * expected[i];
        }
        return Math.sqrt(error / norm);
    }

    /** The largest {@code |expected - actual|} relative to the largest {@code |expected|}. */
    static double relativeMaxError(FloatArray expected, FloatArray actual) {
        double scale = 0;
        double error = 0;
        for (int i = 0; i < expected.getSize(); i++) {
            scale = Math.max(scale, Math.abs(expected.get(i)));
            error = Math.max(error, Math.abs(expected.get(i) - actual.get(i)));
        }
        return error / scale;
    }
}
