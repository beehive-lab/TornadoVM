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
package uk.ac.manchester.tornado.api;

import java.lang.ref.Cleaner;
import java.util.function.Consumer;

import uk.ac.manchester.tornado.api.options.DebugFlags;

/**
 * Reports execution plans that the garbage collector finds without {@link TornadoExecutionPlan#close()} having
 * been called. It only reports: the device memory of such a plan stays allocated, because the thread of the
 * cleaner cannot know whether another plan still uses the buffers.
 */
final class PlanLeakDetector {

    /** Created on first use, so that programs that do not look for leaks have no extra thread. */
    private static final class Holder {
        private static final Cleaner CLEANER = Cleaner.create();
    }

    /** What is known about a plan. It must not refer to the plan, which would then never be collected. */
    static final class Watch implements Runnable {
        private static final Watch NONE = new Watch(null, null, null);

        private final String plan;
        private final Throwable creation;
        private final Consumer<String> report;
        private volatile boolean closed;

        private Watch(String plan, Throwable creation, Consumer<String> report) {
            this.plan = plan;
            this.creation = creation;
            this.report = report;
        }

        void closed() {
            closed = true;
        }

        @Override
        public void run() {
            if (closed) {
                return;
            }
            var message = new StringBuilder("[TornadoVM] WARNING: ").append(plan) //
                    .append(" was not closed: its device memory stays allocated until the JVM exits. It was created at:");
            for (StackTraceElement element : creation.getStackTrace()) {
                message.append("\n\tat ").append(element);
            }
            report.accept(message.toString());
        }
    }

    private PlanLeakDetector() {
    }

    /** Watches the plan that {@code owner} belongs to, if {@link DebugFlags#PLAN_LEAKS} is set. */
    static Watch watch(Object owner, long executionPlanId) {
        return DebugFlags.PLAN_LEAKS.get() ? watch(owner, "Execution plan " + executionPlanId, System.err::println) : Watch.NONE;
    }

    static Watch watch(Object owner, String plan, Consumer<String> report) {
        var watch = new Watch(plan, new Throwable(), report);
        Holder.CLEANER.register(owner, watch);
        return watch;
    }
}
