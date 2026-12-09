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
package uk.ac.manchester.tornado.drivers.cuda;

/**
 * Failure injection for the CUDA graph tests, which run in another module and reach the driver
 * only through system properties. Each hook is read on a cold path only (capture begin, graph
 * retirement), never per launch or per transfer. A property that is not set disables its hook.
 *
 * <ul>
 * <li>{@value #FAIL_RETIRE_WAITS}: the number of following retirements of graphs that own host
 * memory whose completion wait fails, as if both the event and the stream wait had failed.</li>
 * <li>{@value #BEGIN_CAPTURE_TWICE}: the number of following successful capture begins that try a
 * second begin on the same thread straight away. A refused second begin increments
 * {@value #REFUSED_CAPTURE_BEGINS}, if set.</li>
 * <li>{@value #RETIRED}: when set, counts the graphs whose retirement completed.</li>
 * </ul>
 */
final class CUDAGraphTestHooks {

    static final String FAIL_RETIRE_WAITS = "tornado.cuda.graph.test.failRetireWaits";
    static final String BEGIN_CAPTURE_TWICE = "tornado.cuda.graph.test.beginCaptureTwice";
    static final String REFUSED_CAPTURE_BEGINS = "tornado.cuda.graph.test.refusedCaptureBegins";
    static final String RETIRED = "tornado.cuda.graph.test.retired";

    private CUDAGraphTestHooks() {
    }

    /** Consumes one unit of the counter {@code key}: true if it was set and positive. */
    static synchronized boolean take(String key) {
        String value = System.getProperty(key);
        if (value == null) {
            return false;
        }
        int remaining = Integer.parseInt(value.trim());
        if (remaining <= 0) {
            return false;
        }
        System.setProperty(key, Integer.toString(remaining - 1));
        return true;
    }

    /** Increments the counter {@code key}, if it is set. */
    static synchronized void count(String key) {
        String value = System.getProperty(key);
        if (value != null) {
            System.setProperty(key, Integer.toString(Integer.parseInt(value.trim()) + 1));
        }
    }
}
