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

import java.lang.foreign.Arena;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.mapped.Mapped;
import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;
import uk.ac.manchester.tornado.api.types.mapped.MappedStruct;
import uk.ac.manchester.tornado.api.types.mapped.Schema;

/**
 * A mapped type's layout is plain FFM. Code that knows nothing about TornadoVM (here, a loop that takes
 * offsets from the schema's {@code GroupLayout}, as a native library binding would) fills memory from an {@link Arena} using the
 * schema's {@code GroupLayout}; the same bytes, copied into a TornadoVM buffer, are what the kernel reads
 * through accessors.
 *
 * <p>
 * How to run:
 * </p>
 *
 * <pre>
 * tornado -m tornado.examples/uk.ac.manchester.tornado.examples.mapped.FfmInterop 1000000
 * </pre>
 */
public class FfmInterop {

    public interface Samples extends MappedBuffer {
        int length();

        Sample sample(long i);

        interface Sample extends MappedStruct {
            long timestamp();

            void timestamp(long t);

            float value();

            void value(float v);

            float scaled();

            void scaled(float v);
        }

        Schema<Samples> SCHEMA = Schema.of(Samples.class, s -> s.arrayLen("length").pad(4).array("sample", e -> e.fields("timestamp", "value", "scaled")));
    }

    public static void scale(KernelContext context, Samples samples, float factor) {
        int i = context.globalIdx;
        if (i < samples.length()) {
            var s = samples.sample(i);
            s.scaled(s.value() * factor);
        }
    }

    public static void main(String[] args) throws TornadoExecutionPlanException {
        int n = args.length > 0 ? Integer.parseInt(args[0]) : 1_000_000;
        var layout = Samples.SCHEMA.layout(n);
        System.out.println("FFM layout: " + Samples.SCHEMA.layout(2));

        try (var arena = Arena.ofConfined()) {
            // 1. Plain FFM, through the schema's GroupLayout: offsets from its paths, values with ValueLayouts.
            MemorySegment memory = arena.allocate(layout);
            long sample0 = layout.byteOffset(PathElement.groupElement("sample"), PathElement.sequenceElement(0));
            long stride = layout.select(PathElement.groupElement("sample"), PathElement.sequenceElement()).byteSize();
            long timestamp = layout.select(PathElement.groupElement("sample"), PathElement.sequenceElement()).byteOffset(PathElement.groupElement("timestamp"));
            long value = layout.select(PathElement.groupElement("sample"), PathElement.sequenceElement()).byteOffset(PathElement.groupElement("value"));
            memory.set(ValueLayout.JAVA_INT, layout.byteOffset(PathElement.groupElement("length")), n);
            for (long i = 0; i < n; i++) {
                memory.set(ValueLayout.JAVA_LONG, sample0 + i * stride + timestamp, 1_000L * i);
                memory.set(ValueLayout.JAVA_FLOAT, sample0 + i * stride + value, (float) Math.sin(i * 1e-3));
            }

            // 2. The same bytes, read through the accessors on the host...
            Samples view = Samples.SCHEMA.wrap(memory);
            System.out.printf("host view: %d samples, sample 3 at t=%d is %.4f%n", view.length(), view.sample(3).timestamp(), view.sample(3).value());

            // 3. ...and copied into a TornadoVM buffer for a task.
            Samples samples = Samples.SCHEMA.allocate(n);
            MemorySegment.copy(memory, 0, Mapped.segment(samples), 0, memory.byteSize());

            var context = new KernelContext();
            var graph = new TaskGraph("s0") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, samples) //
                    .task("t0", FfmInterop::scale, context, samples, 2.5f) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, samples);
            var worker = new WorkerGrid1D((n + 255) / 256 * 256); // a whole number of work-groups; the kernel skips the extra threads
            worker.setLocalWork(256, 1, 1);
            try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
                plan.withGridScheduler(new GridScheduler("s0.t0", worker)).execute();
            }

            long differ = 0;
            for (long i = 0; i < n; i++) {
                var s = samples.sample(i);
                differ += s.scaled() == s.value() * 2.5f && s.timestamp() == 1_000L * i ? 0 : 1;
            }
            System.out.printf("FfmInterop n=%d: %d samples differ from the JVM %s%n", n, differ, differ == 0 ? "(ok)" : "(MISMATCH)");
        }
    }
}
