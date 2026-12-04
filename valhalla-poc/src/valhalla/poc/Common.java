package valhalla.poc;

import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.common.TornadoDevice;

/** Shared helpers for the Valhalla demos: device choice from {@code -Dpoc.device=<backend>:<device>}, and timing. */
final class Common {

    private Common() {
    }

    static TornadoDevice device() {
        var spec = System.getProperty("poc.device", "0:0").split(":");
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
