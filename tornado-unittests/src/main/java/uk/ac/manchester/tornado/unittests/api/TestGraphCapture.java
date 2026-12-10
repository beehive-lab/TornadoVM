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
package uk.ac.manchester.tornado.unittests.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoBackend;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.plan.types.WithCUDAGraph;
import uk.ac.manchester.tornado.api.plan.types.WithGraphCapture;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;
import uk.ac.manchester.tornado.unittests.tools.Exceptions.UnsupportedConfigurationException;

/**
 * Graph capture is a performance option: a plan that asks for it must run, with the same results,
 * on every backend. CUDA and HIP capture and replay the plan; Metal, OpenCL and SPIR-V run it
 * without capture after one warning. These tests run on every backend.
 *
 * <p>
 * How to run?
 * </p>
 *
 * <p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.api.TestGraphCapture
 * </code>
 * </p>
 */
public class TestGraphCapture extends TornadoTestBase {

    private static final int SIZE = 4096;

    private static void saxpy(float alpha, FloatArray x, FloatArray y, FloatArray out) {
        for (@Parallel int i = 0; i < out.getSize(); i++) {
            out.set(i, alpha * x.get(i) + y.get(i));
        }
    }

    private static TaskGraph saxpyGraph(String name, FloatArray x, FloatArray y, FloatArray out) {
        return new TaskGraph(name) //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, y) //
                .task("saxpy", TestGraphCapture::saxpy, 2.0f, x, y, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
    }

    /**
     * Runs the plan with new input values, then checks every output element. The inputs change on
     * every run, so a replayed graph that did not upload them again would fail.
     */
    private static void runAndCheck(TornadoExecutionPlan plan, FloatArray x, FloatArray y, FloatArray out, float seed) {
        for (int i = 0; i < SIZE; i++) {
            x.set(i, seed + i);
            y.set(i, seed * 0.5f);
        }
        out.init(0.0f);
        plan.execute();
        for (int i = 0; i < SIZE; i++) {
            assertEquals(2.0f * (seed + i) + seed * 0.5f, out.get(i), DELTA, "element " + i + " of run with seed " + seed);
        }
    }

    @Test
    public void testWithGraphCaptureRunsOnEveryBackend() throws TornadoExecutionPlanException {
        FloatArray x = new FloatArray(SIZE);
        FloatArray y = new FloatArray(SIZE);
        FloatArray out = new FloatArray(SIZE);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(saxpyGraph("capture", x, y, out).snapshot())) {
            assertInstanceOf(WithGraphCapture.class, plan.withGraphCapture());
            // The first run captures (CUDA, HIP), the others replay; elsewhere every run is uncaptured.
            for (int run = 0; run < 4; run++) {
                runAndCheck(plan, x, y, out, 1.0f + run);
            }
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    public void testDeprecatedWithCUDAGraphStillWorks() throws TornadoExecutionPlanException {
        FloatArray x = new FloatArray(SIZE);
        FloatArray y = new FloatArray(SIZE);
        FloatArray out = new FloatArray(SIZE);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(saxpyGraph("alias", x, y, out).snapshot())) {
            assertInstanceOf(WithCUDAGraph.class, plan.withCUDAGraph());
            for (int run = 0; run < 3; run++) {
                runAndCheck(plan, x, y, out, 3.0f + run);
            }
        }
    }

    @Test
    public void testWithoutGraphCaptureAfterRuns() throws TornadoExecutionPlanException {
        FloatArray x = new FloatArray(SIZE);
        FloatArray y = new FloatArray(SIZE);
        FloatArray out = new FloatArray(SIZE);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(saxpyGraph("toggle", x, y, out).snapshot())) {
            plan.withGraphCapture();
            runAndCheck(plan, x, y, out, 1.0f);
            runAndCheck(plan, x, y, out, 2.0f);
            // Turned off after the graph was captured: the plan compiles again, uncaptured.
            plan.withoutGraphCapture();
            runAndCheck(plan, x, y, out, 3.0f);
            runAndCheck(plan, x, y, out, 4.0f);
            // And on again: a new capture.
            plan.withGraphCapture();
            runAndCheck(plan, x, y, out, 5.0f);
            runAndCheck(plan, x, y, out, 6.0f);
        }
    }

    /** The first device, over all backends, that does ({@code capture}) or does not capture graphs, or null. */
    private static TornadoDevice findDevice(boolean capture) {
        for (int b = 0; b < getTornadoRuntime().getNumBackends(); b++) {
            TornadoBackend backend = getTornadoRuntime().getBackend(b);
            for (int d = 0; d < backend.getNumDevices(); d++) {
                TornadoDevice device = backend.getDevice(d);
                if (device.supportsGraphCapture() == capture) {
                    return device;
                }
            }
        }
        return null;
    }

    /**
     * Capture is decided per device. Each task of this plan runs on its own device, one that captures
     * (CUDA, HIP) and one that does not, so the plan captures on the first and runs uncaptured on the
     * second, whichever device the plan reaches first. Each device gets its own inputs: inputs shared
     * between the devices of a plan are not uploaded again to the second device after the first run,
     * with or without graph capture.
     */
    @Test
    public void testMixedDevicePlanCapturesPerDevice() throws TornadoExecutionPlanException {
        TornadoDevice capturing = findDevice(true);
        TornadoDevice uncaptured = findDevice(false);
        if (capturing == null || uncaptured == null) {
            throw new UnsupportedConfigurationException("Needs a CUDA or HIP device and a device of another backend");
        }
        FloatArray x = new FloatArray(SIZE);
        FloatArray y = new FloatArray(SIZE);
        FloatArray x1 = new FloatArray(SIZE);
        FloatArray y1 = new FloatArray(SIZE);
        FloatArray out0 = new FloatArray(SIZE);
        FloatArray out1 = new FloatArray(SIZE);
        TaskGraph graph = new TaskGraph("mixed") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, y, x1, y1) //
                .task("t0", TestGraphCapture::saxpy, 2.0f, x, y, out0) //
                .task("t1", TestGraphCapture::saxpy, 2.0f, x1, y1, out1) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out0, out1);
        for (TornadoDevice[] order : new TornadoDevice[][] { { uncaptured, capturing }, { capturing, uncaptured } }) {
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
                plan.withDevice("mixed.t0", order[0]).withDevice("mixed.t1", order[1]).withGraphCapture();
                for (int run = 0; run < 3; run++) {
                    for (int i = 0; i < SIZE; i++) {
                        x1.set(i, 1.0f + run + i);
                        y1.set(i, (1.0f + run) * 0.5f);
                    }
                    runAndCheck(plan, x, y, out0, 1.0f + run);
                    for (int i = 0; i < SIZE; i++) {
                        assertEquals(out0.get(i), out1.get(i), DELTA, "element " + i + " of the second device");
                    }
                }
            }
        }
    }

    /**
     * A plan that has run on two devices and turns capture off compiles again on each device it goes
     * back to, not only on the device it runs on when capture is turned off.
     */
    @Test
    public void testWithoutGraphCaptureReachesEveryDevice() throws TornadoExecutionPlanException {
        TornadoDevice first = getTornadoRuntime().getDefaultDevice();
        TornadoDevice second = null;
        for (int b = 0; b < getTornadoRuntime().getNumBackends() && second == null; b++) {
            TornadoBackend backend = getTornadoRuntime().getBackend(b);
            for (int d = 0; d < backend.getNumDevices() && second == null; d++) {
                if (!backend.getDevice(d).equals(first)) {
                    second = backend.getDevice(d);
                }
            }
        }
        if (second == null) {
            throw new UnsupportedConfigurationException("Needs two devices");
        }
        FloatArray x = new FloatArray(SIZE);
        FloatArray y = new FloatArray(SIZE);
        FloatArray out = new FloatArray(SIZE);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(saxpyGraph("devices", x, y, out).snapshot())) {
            plan.withGraphCapture();
            plan.withDevice(first);
            runAndCheck(plan, x, y, out, 1.0f);
            runAndCheck(plan, x, y, out, 2.0f);
            plan.withDevice(second);
            runAndCheck(plan, x, y, out, 3.0f);
            plan.withoutGraphCapture();
            runAndCheck(plan, x, y, out, 4.0f);
            // Back on the first device, compiled while capture was on.
            plan.withDevice(first);
            runAndCheck(plan, x, y, out, 5.0f);
            runAndCheck(plan, x, y, out, 6.0f);
            // Off and on again before a run: the captured mode is the one compiled on this device.
            plan.withGraphCapture();
            plan.withoutGraphCapture();
            plan.withGraphCapture();
            runAndCheck(plan, x, y, out, 7.0f);
            runAndCheck(plan, x, y, out, 8.0f);
        }
    }

    @Test
    public void testSupportsGraphCaptureMatchesBackend() {
        TornadoDevice device = getTornadoRuntime().getDefaultDevice();
        TornadoVMBackendType backend = device.getTornadoVMBackend();
        boolean expected = backend == TornadoVMBackendType.CUDA || backend == TornadoVMBackendType.HIP;
        assertEquals(expected, device.supportsGraphCapture(), "supportsGraphCapture() on " + backend);
    }
}
