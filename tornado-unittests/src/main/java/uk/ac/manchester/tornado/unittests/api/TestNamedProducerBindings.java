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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoBackend;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;
import uk.ac.manchester.tornado.unittests.common.TornadoVMMultiDeviceNotSupported;

/**
 * A graph that consumes objects from a named producer of the same plan reuses the buffer bindings
 * it resolved on earlier executions. These tests change what the bindings depend on between
 * executions and check that the consumer still reads the producer's current buffer.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.api.TestNamedProducerBindings
 * </code>
 */
public class TestNamedProducerBindings extends TornadoTestBase {

    private static final int SIZE = 8192;

    private static final String REUSE_BUFFERS = "tornado.reuse.device.buffers";

    public static void scale(FloatArray a, FloatArray b, float factor) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            b.set(i, a.get(i) * factor);
        }
    }

    public static void addOne(FloatArray b, FloatArray c) {
        for (@Parallel int i = 0; i < b.getSize(); i++) {
            c.set(i, b.get(i) + 1.0f);
        }
    }

    public static void fill(FloatArray d, float value) {
        for (@Parallel int i = 0; i < d.getSize(); i++) {
            d.set(i, value);
        }
    }

    /** b = factor * a, kept on the device. */
    private static TaskGraph producer(String name, FloatArray a, FloatArray b, float factor) {
        return new TaskGraph(name) //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a) //
                .task("scale", TestNamedProducerBindings::scale, a, b, factor) //
                .persistOnDevice(b);
    }

    /** c = b + 1, with b taken from the graph named producer. */
    private static TaskGraph namedConsumer(FloatArray b, FloatArray c) {
        return new TaskGraph("consumer") //
                .consumeFromDevice("producer", b) //
                .task("add", TestNamedProducerBindings::addOne, b, c) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);
    }

    private static void check(FloatArray a, float factor, FloatArray c) {
        for (int i = 0; i < SIZE; i++) {
            assertEquals(a.get(i) * factor + 1.0f, c.get(i), 0.001f, "index " + i);
        }
    }

    private static FloatArray ramp(float offset) {
        FloatArray a = new FloatArray(SIZE);
        for (int i = 0; i < SIZE; i++) {
            a.set(i, (i % 512) + offset);
        }
        return a;
    }

    /** A graph that shares no object with the others: running it in between makes it the previously executed graph. */
    private static TaskGraph unrelated(FloatArray d) {
        return new TaskGraph("unrelated") //
                .task("fill", TestNamedProducerBindings::fill, d, 9.0f) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, d);
    }

    /**
     * The producer's buffer is released and allocated again (freeDeviceMemory, then a new run): the
     * consumer must read the new buffer, not the one it bound first. An unrelated graph runs between
     * them, so the consumer binds b only through the producer's name.
     */
    @Test
    public void testProducerBufferReallocated() throws TornadoExecutionPlanException {
        FloatArray a = ramp(0.0f);
        FloatArray b = new FloatArray(SIZE);
        FloatArray c = new FloatArray(SIZE);
        FloatArray d = new FloatArray(SIZE);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(producer("producer", a, b, 2.0f).snapshot(), namedConsumer(b, c).snapshot(), unrelated(d).snapshot())) {
            for (int run = 0; run < 3; run++) {
                plan.withGraph(0).execute();
                plan.withGraph(2).execute();
                plan.withGraph(1).execute();
                check(a, 2.0f, c);
            }
            plan.freeDeviceMemory();
            for (int i = 0; i < SIZE; i++) {
                a.set(i, (i % 512) + 7.0f);
            }
            for (int run = 0; run < 2; run++) {
                plan.withGraph(0).execute();
                plan.withGraph(2).execute();
                plan.withGraph(1).execute();
                check(a, 2.0f, c);
            }
        }
    }

    /**
     * The named producer releases its buffer, and the consumer then runs after another graph that
     * holds b: with no buffer to bind from the named producer, the consumer takes b from the
     * previously executed graph, as it does when the named producer has not run yet. A binding to
     * the released buffer must not be applied instead.
     */
    @Test
    public void testProducerFreed() throws TornadoExecutionPlanException {
        FloatArray a = ramp(0.0f);
        FloatArray b = new FloatArray(SIZE);
        FloatArray c = new FloatArray(SIZE);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(producer("producer", a, b, 2.0f).snapshot(), producer("other", a, b, 3.0f).snapshot(), namedConsumer(b, c).snapshot())) {
            for (int run = 0; run < 2; run++) {
                plan.withGraph(0).execute();
                plan.withGraph(2).execute();
                check(a, 2.0f, c);
            }
            plan.freeDeviceMemory();
            plan.withGraph(1).execute();
            plan.withGraph(2).execute();
            check(a, 3.0f, c);
        }
    }

    private static TornadoDevice anotherDevice(TornadoDevice current) {
        var runtime = TornadoRuntimeProvider.getTornadoRuntime();
        for (int backendIndex = 0; backendIndex < runtime.getNumBackends(); backendIndex++) {
            TornadoBackend backend = runtime.getBackend(backendIndex);
            for (int deviceIndex = 0; deviceIndex < backend.getNumDevices(); deviceIndex++) {
                TornadoDevice device = backend.getDevice(deviceIndex);
                if (device != current && !device.equals(current)) {
                    return device;
                }
            }
        }
        throw new TornadoVMMultiDeviceNotSupported("This test needs a second device");
    }

    /**
     * The consumer moves to another device after its bindings were made, and its producer does not:
     * the consumer must report that b is not on its device, as it does on a first binding, instead
     * of applying the bindings made for the previous device.
     */
    @Test
    public void testWithDeviceChange() throws TornadoExecutionPlanException {
        TornadoDevice first = TornadoRuntimeProvider.getTornadoRuntime().getDefaultDevice();
        TornadoDevice second = anotherDevice(first);
        FloatArray a = ramp(0.0f);
        FloatArray b = new FloatArray(SIZE);
        FloatArray c = new FloatArray(SIZE);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(producer("producer", a, b, 2.0f).snapshot(), namedConsumer(b, c).snapshot())) {
            for (int run = 0; run < 2; run++) {
                plan.withGraph(0).execute();
                plan.withGraph(1).execute();
                check(a, 2.0f, c);
            }
            plan.withGraph(1).withDevice(second);
            TornadoRuntimeException error = assertThrows(TornadoRuntimeException.class, () -> plan.withGraph(1).execute());
            assertTrue(error.getMessage().contains("is not on the same device"), error.getMessage());
        }
    }

    /**
     * The producer moves to another device after the consumer's bindings were made, and the
     * consumer does not: the consumer must report that b is not on its device, as it does on a
     * first binding. With buffer reuse off and b uploaded before it is persisted, b's buffer is not
     * locked, so the move leaves it allocated on the previous device: the cached binding would
     * still find a buffer there.
     */
    @Test
    public void testProducerWithDeviceChange() throws TornadoExecutionPlanException {
        TornadoDevice first = TornadoRuntimeProvider.getTornadoRuntime().getDefaultDevice();
        TornadoDevice second = anotherDevice(first);
        String reuse = System.getProperty(REUSE_BUFFERS);
        System.setProperty(REUSE_BUFFERS, "false");
        try {
            FloatArray a = ramp(0.0f);
            FloatArray b = new FloatArray(SIZE);
            FloatArray c = new FloatArray(SIZE);
            TaskGraph producer = new TaskGraph("producer") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b) //
                    .task("scale", TestNamedProducerBindings::scale, a, b, 2.0f) //
                    .persistOnDevice(b);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(producer.snapshot(), namedConsumer(b, c).snapshot())) {
                // Without buffer reuse, the producer allocates b on each run: run it once.
                plan.withGraph(0).execute();
                for (int run = 0; run < 2; run++) {
                    plan.withGraph(1).execute();
                    check(a, 2.0f, c);
                }
                plan.withGraph(0).withDevice(second);
                TornadoRuntimeException error = assertThrows(TornadoRuntimeException.class, () -> plan.withGraph(1).execute());
                assertTrue(error.getMessage().contains("is not on the same device"), error.getMessage());
            }
        } finally {
            if (reuse == null) {
                System.clearProperty(REUSE_BUFFERS);
            } else {
                System.setProperty(REUSE_BUFFERS, reuse);
            }
        }
    }

    /**
     * The consumer takes b without naming its producer. Its first run, after the graph named
     * "producer", records that graph as b's producer, which adds a named entry to the consumer after
     * its bindings were made. Later runs that follow an unrelated graph must still bind b from
     * "producer", also after that producer's buffer changed.
     */
    @Test
    public void testConsumeFromDeviceAddedLate() throws TornadoExecutionPlanException {
        FloatArray a = ramp(0.0f);
        FloatArray b = new FloatArray(SIZE);
        FloatArray c = new FloatArray(SIZE);
        FloatArray d = new FloatArray(SIZE);
        TaskGraph consumer = new TaskGraph("consumer") //
                .consumeFromDevice(b) //
                .task("add", TestNamedProducerBindings::addOne, b, c) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(producer("producer", a, b, 2.0f).snapshot(), consumer.snapshot(), unrelated(d).snapshot())) {
            plan.withGraph(0).execute();
            plan.withGraph(1).execute();
            check(a, 2.0f, c);

            plan.freeDeviceMemory();
            for (int i = 0; i < SIZE; i++) {
                a.set(i, (i % 512) + 5.0f);
            }
            for (int run = 0; run < 2; run++) {
                plan.withGraph(0).execute();
                plan.withGraph(2).execute();
                plan.withGraph(1).execute();
                check(a, 2.0f, c);
            }
        }
    }
}
