package demo.app;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.SplittableRandom;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Consumer;

import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import org.jboss.logging.Logger;
import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid2D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.options.RuntimeFlags;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/** One thread owns the GPU: it builds the plan, runs it, and hands pictures to the pages. */
@ApplicationScoped
public class Pond {

    private static final Logger LOG = Logger.getLogger("Demo");
    private static final long MEMORY = 512L << 20; // bytes of the GPU: leave the rest to others
    private static final long FRAME = 1_000_000_000L / 30; // ns

    public record Status(boolean ready, String problem, String device, double millis) {
    }

    private record Touch(float x, float y, float strength) {
    }

    private final CopyOnWriteArraySet<Consumer<byte[]>> pages = new CopyOnWriteArraySet<>();
    private volatile Status status = new Status(false, "", "", 0);
    private volatile Touch touch;
    private volatile long gpuMillis;
    private volatile boolean open = true;
    private Thread thread;

    void start(@Observes StartupEvent event) {
        thread = Thread.ofPlatform().name("gpu").daemon().start(() -> {
            try {
                run();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Throwable e) { // TornadoVM reports a missing GPU as an Error
                LOG.error("the demo has stopped", e);
                status = new Status(false, String.valueOf(e.getMessage()), "", 0);
            }
        });
    }

    void stop(@Observes ShutdownEvent event) throws InterruptedException {
        open = false;
        if (thread != null) {
            thread.join(2000);
        }
    }

    /** The heights stay on the GPU. Only the finger goes in, and only the picture comes out. */
    static TornadoExecutionPlan plan(FloatArray now, FloatArray before, FloatArray finger, IntArray picture) {
        var context = new KernelContext();
        var graph = new TaskGraph("pond")
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, now, before)
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, finger)
                .task("there", Waves::step, context, now, before, finger)
                .task("back", Waves::step, context, before, now, finger)
                .task("paint", Waves::paint, context, now, picture)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, picture);
        var grid = new GridScheduler();
        for (String task : new String[] {"there", "back", "paint"}) {
            grid.addWorkerGrid("pond." + task, new WorkerGrid2D(Waves.SIDE, Waves.SIDE));
        }
        return new TornadoExecutionPlan(graph.snapshot()).withGridScheduler(grid);
    }

    private void run() throws InterruptedException, TornadoExecutionPlanException {
        TornadoRuntimeProvider.setProperty(RuntimeFlags.DEVICE_MEMORY, MEMORY); // before the first plan
        int dots = Waves.SIDE * Waves.SIDE;
        var random = new SplittableRandom();
        var finger = new FloatArray(3);
        var picture = new IntArray(dots);
        var frame = ByteBuffer.allocate(4 * dots).order(ByteOrder.LITTLE_ENDIAN);
        try (var plan = plan(new FloatArray(dots), new FloatArray(dots), finger, picture)) {
            plan.execute(); // compiles the kernels; later runs replay them
            String device = plan.getDevice(0).getPhysicalDevice().getDeviceName();
            gpuMillis = Start.millis();
            status = new Status(true, "", device, 0);
            LOG.infof("the GPU answers after %d ms: %s", gpuMillis, device);
            while (open) {
                if (pages.isEmpty()) {
                    Thread.sleep(20);
                    continue;
                }
                long start = System.nanoTime();
                Touch now = touch;
                touch = null;
                if (now == null) { // it rains, so that something happens before anybody touches it
                    now = new Touch(random.nextFloat(), random.nextFloat(), random.nextInt(20) == 0 ? 0.6f : 0);
                }
                finger.set(0, now.x * Waves.SIDE);
                finger.set(1, now.y * Waves.SIDE);
                finger.set(2, now.strength);
                plan.execute();
                status = new Status(true, "", device, (System.nanoTime() - start) / 1e6);
                frame.asIntBuffer().put(picture.toHeapArray());
                byte[] copy = frame.array().clone();
                pages.forEach(page -> page.accept(copy));
                Thread.sleep(Math.max(0, (FRAME - (System.nanoTime() - start)) / 1_000_000));
            }
        }
    }

    void touch(float x, float y) {
        if (x >= 0 && x <= 1 && y >= 0 && y <= 1) {
            touch = new Touch(x, y, 0.6f);
        }
    }

    void watch(Consumer<byte[]> page) {
        pages.add(page);
    }

    void leave(Consumer<byte[]> page) {
        pages.remove(page);
    }

    /** From the start of the JVM to the first result of the GPU; 0 until then. */
    long gpuMillis() {
        return gpuMillis;
    }

    Status status() {
        return status;
    }
}
