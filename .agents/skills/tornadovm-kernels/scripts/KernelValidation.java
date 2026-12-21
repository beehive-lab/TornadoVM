//JAVA 25
//DEPS io.github.beehive-lab:tornado-runtime:8.3.1-jdk22plus
//DEPS io.github.beehive-lab:tornado-drivers-cuda:8.3.1-jdk22plus
//DEPS io.github.beehive-lab:tornado-drivers-opencl:8.3.1-jdk22plus
//DEPS io.github.beehive-lab:tornado-drivers-metal:8.3.1-jdk22plus
//DEPS io.github.beehive-lab:tornado-drivers-hip:8.3.1-jdk22plus
// SPDX-License-Identifier: Apache-2.0
//JAVA_OPTIONS --enable-native-access=ALL-UNNAMED -Dtornado.recover.bailout=false
import java.util.Random;
import uk.ac.manchester.tornado.api.*;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.*;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

public class KernelValidation {
    static void add(IntArray a, IntArray b, IntArray out) {
        for (@Parallel int i = 0; i < out.getSize(); i++)
            out.set(i, a.get(i) + b.get(i));
    }

    static void scale(IntArray a, IntArray out, int factor) {
        for (@Parallel int i = 0; i < out.getSize(); i++)
            out.set(i, factor * a.get(i) + 1);
    }

    static void transpose(IntArray a, IntArray out, int rows, int cols) {
        for (@Parallel int r = 0; r < rows; r++)
            for (@Parallel int c = 0; c < cols; c++)
                out.set(c * rows + r, a.get(r * cols + c));
    }

    static void rowSums(IntArray a, IntArray out, int cols) {
        for (@Parallel int r = 0; r < out.getSize(); r++) {
            int sum = 0;
            for (int c = 0; c < cols; c++) sum += a.get(r * cols + c);
            out.set(r, sum);
        }
    }

    static void stencil(IntArray a, IntArray out, int cols) {
        for (@Parallel int i = 0; i < out.getSize(); i++) {
            int c = i % cols;
            int v = a.get(i);
            if (c > 0 && c < cols - 1)
                v = a.get(i - 1) + 2 * v + a.get(i + 1);
            out.set(i, v);
        }
    }

    static void threshold(IntArray pixels, IntArray out) {
        for (@Parallel int i = 0; i < out.getSize(); i++)
            out.set(i, pixels.get(i) >= 128 ? 255 : 0);
    }

    static void invert(IntArray pixels, IntArray out) {
        for (@Parallel int i = 0; i < out.getSize(); i++)
            out.set(i, 255 - pixels.get(i));
    }

    static void distances(FloatArray a, FloatArray b, FloatArray out) {
        for (@Parallel int i = 0; i < out.getSize(); i++) {
            float dx = a.get(3 * i) - b.get(3 * i);
            float dy = a.get(3 * i + 1) - b.get(3 * i + 1);
            float dz = a.get(3 * i + 2) - b.get(3 * i + 2);
            out.set(i, dx * dx + dy * dy + dz * dz);
        }
    }

    static void polynomial(FloatArray a, FloatArray out) {
        for (@Parallel int i = 0; i < out.getSize(); i++) {
            float x = a.get(i);
            out.set(i, ((2f * x + 3f) * x + 0.5f) * x + 1f);
        }
    }

    static void matmul(FloatArray a, FloatArray b, FloatArray out, int m, int k, int n) {
        for (@Parallel int r = 0; r < m; r++) {
            for (@Parallel int c = 0; c < n; c++) {
                float sum = 0;
                for (int p = 0; p < k; p++) sum += a.get(r * k + p) * b.get(p * n + c);
                out.set(r * n + c, sum);
            }
        }
    }

    static TornadoDevice gpu(String backend, int index) {
        var rt = TornadoRuntimeProvider.getTornadoRuntime();
        int match = 0;
        for (int i = 0; i < rt.getNumBackends(); i++) {
            for (var d : rt.getBackend(i).getAllDevices()) {
                if (d.getDeviceType() == TornadoDeviceType.GPU
                        && backend.equalsIgnoreCase(d.getTornadoVMBackend().toString())
                        && match++ == index) {
                    return d;
                }
            }
        }
        throw new IllegalStateException("No GPU " + index + " for backend " + backend);
    }

    static int size(int rows, int cols) {
        if (rows < 1 || cols < 1) throw new IllegalArgumentException("Positive dimensions required");
        return Math.multiplyExact(rows, cols);
    }

    static long checked;
    static void exact(String name, int i, IntArray out, int expected) {
        int got = out.get(i);
        if (got != expected) throw new AssertionError(name + "[" + i + "] " + got + " != " + expected);
        checked++;
    }

    static double close(String name, int i, FloatArray out, double expected, double rtol) {
        float got = out.get(i);
        double err = Math.abs(got - expected);
        if (!Float.isFinite(got) || !Double.isFinite(expected) || err > 1e-6 + rtol * Math.abs(expected))
            throw new AssertionError(name + "[" + i + "] " + got + " vs " + expected);
        checked++;
        return err;
    }

    // Each graph is compiled for one shape and executed twice with new values.
    static void integers(TornadoDevice gpu, int rows, int cols) throws Exception {
        int n = size(rows, cols);
        var a = new IntArray(n);
        var b = new IntArray(n);
        var sums = new IntArray(n);
        var scaled = new IntArray(n);
        var transposed = new IntArray(n);
        var totals = new IntArray(rows);
        var filtered = new IntArray(n);
        var mask = new IntArray(n);
        var inverted = new IntArray(n);
        var graph = new TaskGraph("integers" + n)
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b)
                .task("add", KernelValidation::add, a, b, sums)
                .task("scale", KernelValidation::scale, a, scaled, -3)
                .task("transpose", KernelValidation::transpose, a, transposed, rows, cols)
                .task("rowSums", KernelValidation::rowSums, a, totals, cols)
                .task("stencil", KernelValidation::stencil, a, filtered, cols)
                .task("threshold", KernelValidation::threshold, b, mask)
                .task("invert", KernelValidation::invert, b, inverted)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, sums, scaled, transposed,
                        totals, filtered, mask, inverted);

        int[] x = new int[n], pixels = new int[n];
        var rng = new Random(102);
        try (var plan = new TornadoExecutionPlan(graph.snapshot()).withDevice(gpu)) {
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < n; i++) {
                    x[i] = i == 0 ? pass * 10 - 3 : rng.nextInt(2001) - 1000;
                    pixels[i] = i == 0 ? 127 + pass : rng.nextInt(256);
                    a.set(i, x[i]);
                    b.set(i, pixels[i]);
                }
                plan.execute();
                // CPU checks use original Java arrays. A row never reads its neighbors.
                for (int r = 0; r < rows; r++) {
                    int base = r * cols;
                    int rowTotal = 0;
                    for (int c = 0; c < cols; c++) {
                        int i = base + c;
                        rowTotal += x[i];
                        int edge = c == 0 || c == cols - 1 ? x[i] : x[i-1] + x[i] + x[i] + x[i+1];
                        exact("add", i, sums, x[i] + pixels[i]);
                        exact("scale", i, scaled, 1 - 3 * x[i]);
                        exact("stencil", i, filtered, edge);
                        exact("threshold", i, mask, pixels[i] < 128 ? 0 : 255);
                        exact("invert", i, inverted, 255 - pixels[i]);
                    }
                    exact("rowSums", r, totals, rowTotal);
                }
                for (int i = 0; i < n; i++)
                    exact("transpose", i, transposed, x[(i % rows) * cols + i / rows]);
                System.out.printf("PASS 7 integer kernels %dx%d pass %d%n", rows, cols, pass + 1);
            }
        }
    }

    static float[] fill(FloatArray input, Random rng) {
        float[] values = new float[input.getSize()];
        for (int i = 0; i < values.length; i++) {
            values[i] = rng.nextFloat();
            input.set(i, values[i]);
        }
        return values;
    }

    static void vectors(TornadoDevice gpu, int n) throws Exception {
        var a = new FloatArray(size(n, 3));
        var b = new FloatArray(size(n, 3));
        var squared = new FloatArray(n);
        var values = new FloatArray(n);
        var graph = new TaskGraph("vectors" + n)
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b)
                .task("distances", KernelValidation::distances, a, b, squared)
                .task("polynomial", KernelValidation::polynomial, a, values)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, squared, values);
        var rng = new Random(103);
        try (var plan = new TornadoExecutionPlan(graph.snapshot()).withDevice(gpu)) {
            for (int pass = 0; pass < 2; pass++) {
                float[] x = fill(a, rng), y = fill(b, rng);
                plan.execute();
                double maxD = 0, maxP = 0;
                for (int i = 0; i < n; i++) {
                    double d = 0;
                    for (int j = 3 * i; j < 3 * i + 3; j++) {
                        double delta = (double) x[j] - y[j];
                        d += delta * delta;
                    }
                    double t = x[i];
                    double p = 2 * t*t*t + 3 * t*t + t/2 + 1;
                    maxD = Math.max(maxD, close("distances", i, squared, d, 1e-6));
                    maxP = Math.max(maxP, close("polynomial", i, values, p, 1e-6));
                }
                System.out.printf("PASS vectors n=%d pass %d max abs error distance %.3g polynomial %.3g%n",
                        n, pass + 1, maxD, maxP);
            }
        }
    }

    static void matrices(TornadoDevice gpu, int m, int k, int n) throws Exception {
        var a = new FloatArray(size(m, k));
        var b = new FloatArray(size(k, n));
        var c = new FloatArray(size(m, n));
        var graph = new TaskGraph("matrices" + m)
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b)
                .task("matmul", KernelValidation::matmul, a, b, c, m, k, n)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);
        var rng = new Random(104);
        try (var plan = new TornadoExecutionPlan(graph.snapshot()).withDevice(gpu)) {
            for (int pass = 0; pass < 2; pass++) {
                float[] x = fill(a, rng), y = fill(b, rng);
                plan.execute();
                // Accumulate outer products in double precision as the CPU reference.
                double[] ref = new double[m * n];
                for (int p = 0; p < k; p++)
                    for (int r = 0; r < m; r++)
                        for (int col = 0; col < n; col++)
                            ref[r * n + col] += (double) x[r * k + p] * y[p * n + col];
                double maxErr = 0;
                for (int i = 0; i < ref.length; i++)
                    maxErr = Math.max(maxErr, close("matmul", i, c, ref[i], 2e-5));
                System.out.printf("PASS matmul %dx%dx%d pass %d max abs error %.3g%n",
                        m, k, n, pass + 1, maxErr);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (!"false".equals(System.getProperty("tornado.recover.bailout")))
            throw new IllegalStateException("Disable sequential bailout before testing");
        if (args.length != 2) {
            throw new IllegalArgumentException("Usage: jbang run KernelValidation.java <cuda|opencl|metal|hip> <gpu-index>");
        }
        var gpu = gpu(args[0], Integer.parseInt(args[1]));
        System.out.printf("JDK %s | device %s | backend %s | tornado.recover.bailout=false%n",
                Runtime.version(), gpu.getPhysicalDevice().getDeviceName(), gpu.getTornadoVMBackend());
        for (int[] shape : new int[][]{{1, 1}, {7, 19}, {513, 1025}}) {
            integers(gpu, shape[0], shape[1]);
            vectors(gpu, size(shape[0], shape[1]));
        }
        matrices(gpu, 1, 1, 1);
        matrices(gpu, 7, 19, 5);
        matrices(gpu, 257, 129, 193);
        System.out.printf("PASS 10 kernels x 3 shapes x 2 passes, %d element checks%n", checked);
    }
}
