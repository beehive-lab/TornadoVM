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

import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.common.TornadoDevice;

/** Shared helpers for the Valhalla demos: device choice from {@code -Dvalhalla.device=<backend>:<device>}, and timing. */
final class Common {

    private Common() {
    }

    static TornadoDevice device() {
        var spec = System.getProperty("valhalla.device", "0:0").split(":");
        return TornadoExecutionPlan.getDevice(Integer.parseInt(spec[0]), Integer.parseInt(spec[1]));
    }

    static String describe(TornadoDevice device) {
        return device.getTornadoVMBackend() + " / " + device.getPhysicalDevice().getDeviceName();
    }

    /** Best of {@code runs} timings in milliseconds (after {@code runs} warm-up runs). */
    static double bestMillis(int runs, Runnable body) {
        for (int i = 0; i < runs; i++) {
            body.run();
        }
        long best = Long.MAX_VALUE;
        for (int i = 0; i < runs; i++) {
            long start = System.nanoTime();
            body.run();
            best = Math.min(best, System.nanoTime() - start);
        }
        return best / 1e6;
    }
}
