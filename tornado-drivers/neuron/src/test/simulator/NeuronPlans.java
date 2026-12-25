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
import java.util.Arrays;
import java.util.Random;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.WorkerGrid2D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/** Execution plans on the default device, each compared with the same computation in Java. See the README.md of this module. */
public class NeuronPlans {

    private static final int LOCAL = 64;

    private static int failures;

    static void scale(KernelContext context, FloatArray a, FloatArray r, float factor, int n) {
        int id = context.globalIdx;
        if (id < n) {
            r.set(id, a.get(id) * factor);
        }
    }

    static void add(KernelContext context, FloatArray a, FloatArray b, FloatArray r, int n) {
        int id = context.globalIdx;
        if (id < n) {
            r.set(id, a.get(id) + b.get(id));
        }
    }

    static void increment(KernelContext context, IntArray a, int n) {
        int id = context.globalIdx;
        if (id < n) {
            a.set(id, a.get(id) + 1);
        }
    }

    static void multiply(KernelContext context, FloatArray a, FloatArray b, FloatArray r, int n) {
        int row = context.globalIdy;
        int column = context.globalIdx;
        if (row < n && column < n) {
            float sum = 0;
            for (int k = 0; k < n; k++) {
                sum += a.get(row * n + k) * b.get(k * n + column);
            }
            r.set(row * n + column, sum);
        }
    }

    static void groupSum(KernelContext context, FloatArray a, FloatArray r, int groupSize, int n) {
        float[] local = context.allocateFloatLocalArray(groupSize);
        int id = context.globalIdx;
        if (id < n) {
            local[context.localIdx] = a.get(id);
        }
        context.localBarrier();
        if (context.localIdx == 0) {
            float sum = 0;
            for (int k = 0; k < groupSize; k++) {
                sum += local[k];
            }
            r.set(context.groupIdx, sum);
        }
    }

    private static WorkerGrid grid(int n) {
        var worker = new WorkerGrid1D((n + LOCAL - 1) / LOCAL * LOCAL);
        worker.setLocalWork(LOCAL, 1, 1);
        return worker;
    }

    private static FloatArray random(int n, long seed) {
        var random = new Random(seed);
        var a = new FloatArray(n);
        for (int i = 0; i < n; i++) {
            a.set(i, random.nextFloat());
        }
        return a;
    }

    private static void check(String name, float[] expected, float[] actual) {
        boolean same = expected.length == actual.length;
        for (int i = 0; same && i < expected.length; i++) {
            same = Math.abs(expected[i] - actual[i]) <= 1e-4f * Math.max(1, Math.abs(expected[i]));
        }
        failures += same ? 0 : 1;
        System.out.println((same ? "ok     " : "FAILED ") + name);
    }

    private static void twoTasks() throws Exception {
        int n = 1000;
        var context = new KernelContext();
        var a = random(n, 1);
        var scaled = new FloatArray(n);
        var r = new FloatArray(n);
        var graph = new TaskGraph("two").transferToDevice(DataTransferMode.EVERY_EXECUTION, a) //
                .task("scale", NeuronPlans::scale, context, a, scaled, 3f, n) //
                .task("add", NeuronPlans::add, context, a, scaled, r, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, r);
        var scheduler = new GridScheduler("two.scale", grid(n));
        scheduler.addWorkerGrid("two.add", grid(n));
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            for (int run = 0; run < 3; run++) {
                a.set(run, 100 + run);
                plan.withGridScheduler(scheduler).execute();
                var expected = a.toHeapArray();
                for (int i = 0; i < n; i++) {
                    expected[i] *= 4;
                }
                check("two tasks, run " + run, expected, r.toHeapArray());
            }
        }
    }

    private static void inPlace() throws Exception {
        int n = 300;
        var a = new IntArray(n);
        a.init(5);
        var graph = new TaskGraph("inplace").transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("increment", NeuronPlans::increment, new KernelContext(), a, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            for (int run = 0; run < 5; run++) {
                plan.withGridScheduler(new GridScheduler("inplace.increment", grid(n))).execute();
            }
        }
        var expected = new float[n];
        var actual = new float[n];
        Arrays.fill(expected, 10);
        for (int i = 0; i < n; i++) {
            actual[i] = a.get(i);
        }
        check("an array updated in place, 5 runs", expected, actual);
    }

    private static void matrices() throws Exception {
        int n = 64;
        var a = random(n * n, 2);
        var b = random(n * n, 3);
        var r = new FloatArray(n * n);
        var graph = new TaskGraph("matrix").transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .task("multiply", NeuronPlans::multiply, new KernelContext(), a, b, r, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, r);
        var worker = new WorkerGrid2D(n, n);
        worker.setLocalWork(8, 8, 1);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(new GridScheduler("matrix.multiply", worker)).execute();
        }
        var expected = new float[n * n];
        for (int i = 0; i < n * n; i++) {
            for (int k = 0; k < n; k++) {
                expected[i] += a.get(i / n * n + k) * b.get(k * n + i % n);
            }
        }
        check("matrix multiplication on a 2D grid", expected, r.toHeapArray());
    }

    private static void localMemory() throws Exception {
        int n = 512;
        var a = random(n, 4);
        var r = new FloatArray(n / LOCAL);
        var graph = new TaskGraph("group").transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("sum", NeuronPlans::groupSum, new KernelContext(), a, r, LOCAL, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, r);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(new GridScheduler("group.sum", grid(n))).execute();
        }
        var expected = new float[n / LOCAL];
        for (int i = 0; i < n; i++) {
            expected[i / LOCAL] += a.get(i);
        }
        check("work-group sums through local memory", expected, r.toHeapArray());
    }

    /** An object with an array that can be replaced. */
    public static class Signal {
        FloatArray samples;
        float gain = 2;

        Signal(FloatArray samples) {
            this.samples = samples;
        }
    }

    public static void amplify(KernelContext context, Signal signal, FloatArray given, int n) {
        int id = context.globalIdx;
        if (id < n) {
            signal.samples.set(id, given.get(id) * signal.gain);
        }
    }

    private static void refuses(String name, String reason, TornadoExecutionPlan plan) {
        String message = "no exception";
        try {
            plan.execute();
        } catch (RuntimeException e) {
            Throwable cause = e;
            while (cause.getCause() != null) {
                cause = cause.getCause();
            }
            message = String.valueOf(cause.getMessage());
        }
        boolean refused = message.contains(reason);
        failures += refused ? 0 : 1;
        System.out.println((refused ? "ok     " : "FAILED ") + name + (refused ? "" : ": " + message));
    }

    private static void objects() throws Exception {
        int n = 64;
        var a = random(n, 5);
        var signal = new Signal(new FloatArray(n));
        var graph = new TaskGraph("object").transferToDevice(DataTransferMode.EVERY_EXECUTION, signal, a) //
                .task("amplify", NeuronPlans::amplify, new KernelContext(), signal, a, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, signal);
        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(new GridScheduler("object.amplify", grid(n))).execute();
            var expected = new float[n];
            for (int i = 0; i < n; i++) {
                expected[i] = 2 * a.get(i);
            }
            check("an array in an object", expected, signal.samples.toHeapArray());
            signal.samples = new FloatArray(2 * n);
            refuses("an array in an object that gets another length", "another length", plan);
        }
        var shared = new Signal(a);
        var twice = new TaskGraph("twice").transferToDevice(DataTransferMode.EVERY_EXECUTION, shared, a) //
                .task("amplify", NeuronPlans::amplify, new KernelContext(), shared, a, n) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, shared);
        try (var plan = new TornadoExecutionPlan(twice.snapshot())) {
            plan.withGridScheduler(new GridScheduler("twice.amplify", grid(n)));
            refuses("an array written as a field and read as an argument", "given twice", plan);
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Device: " + TornadoExecutionPlan.getDevice(0, 0).getDescription());
        twoTasks();
        inPlace();
        matrices();
        localMemory();
        objects();
        System.exit(failures == 0 ? 0 : 1);
    }
}
