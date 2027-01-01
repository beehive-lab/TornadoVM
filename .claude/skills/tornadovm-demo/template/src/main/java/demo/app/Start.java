package demo.app;

import java.lang.management.ManagementFactory;

/** How long this start took, counted from the start of the JVM. */
final class Start {

    private static final long BEGIN = ManagementFactory.getRuntimeMXBean().getStartTime();
    /** run.sh starts with it. */
    static final boolean AOT_CACHE = ManagementFactory.getRuntimeMXBean().getInputArguments().stream().anyMatch(a -> a.startsWith("-XX:AOTCache="));

    private Start() {
    }

    static long millis() {
        return System.currentTimeMillis() - BEGIN;
    }
}
