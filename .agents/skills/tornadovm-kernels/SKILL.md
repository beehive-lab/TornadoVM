---
name: tornadovm-kernels
description: Port, debug or measure a Java application's numeric loops and array operations on GPUs with TornadoVM. Use for @Parallel, TaskGraph, KernelContext, TileContext, device selection, transfers or CPU/GPU result checks. For compiler or driver changes use the contributor documentation.
---

# Java kernels on TornadoVM

## Start with correctness

1. Inspect the build, JDK, target device, input shapes and existing tests. Keep the original CPU method as the reference. Decide how to handle empty inputs, mismatched shapes, aliases, overflows, rounding and boundaries before launching a kernel.
2. Look for a large outer loop whose iterations read stable input and write disjoint output elements. Keep inner sums local. If iterations write a shared accumulator, scatter to repeated indices or depend on the previous output, keep the sequential version until you can prove a safe decomposition. For example, a row sum can parallelize rows and accumulate columns sequentially.
3. Move objects, allocation, streams, exceptions, files and logging to the host. Use static methods, primitives and TornadoVM arrays such as `IntArray` or `FloatArray`. Flatten rectangular data in row-major order. Express a stencil with distinct input and output buffers. Validate dimensions on the host before indexing.

## Get a known runtime

Follow the project's version first. For a new project, JDK 25 with TornadoVM `8.3.1-jdk22plus` works on the plain class path. Use the same version for all TornadoVM artifacts. With JDK 21 use `8.3.1-jdk21` and enable preview at compile and run time. Select only the driver jars required by the deployment. Keep SDK modules separate from a Maven class path.

With [JBang](https://www.jbang.dev/download/) and the vendor driver, inspect the [pinned catalog sources](https://github.com/beehive-lab/jbang-catalog/tree/f0cecca32098b257448870510f16ae3728b2c4b5/gpu). JBang may ask whether to trust a remote catalog. In a noninteractive shell use the local Scale.java example below when the catalog has not been reviewed. The first command lists available GPUs. The second creates a Maven project in a new directory.

```sh
jbang doctor@beehive-lab/jbang-catalog/f0cecca32098b257448870510f16ae3728b2c4b5
jbang starter@beehive-lab/jbang-catalog/f0cecca32098b257448870510f16ae3728b2c4b5 my-gpu-app
cd my-gpu-app
mvn -q compile exec:exec
```

For a single-file test save this as `Scale.java` and run `jbang run Scale.java`. This example targets CUDA, which requires NVRTC from the CUDA toolkit. Substitute `tornado-drivers-opencl` for a vendor OpenCL installation, `tornado-drivers-metal` on Apple silicon or `tornado-drivers-hip` for experimental ROCm support. Keep the runtime dependency.

```java
//JAVA 25
//DEPS io.github.beehive-lab:tornado-runtime:8.3.1-jdk22plus
//DEPS io.github.beehive-lab:tornado-drivers-cuda:8.3.1-jdk22plus
//JAVA_OPTIONS --enable-native-access=ALL-UNNAMED -Dtornado.recover.bailout=false
import uk.ac.manchester.tornado.api.*;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.*;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

public class Scale {
    static void scale(IntArray input, IntArray output) {
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            output.set(i, 3 * input.get(i) + 1);
        }
    }

    static TornadoDevice gpu() {
        var rt = TornadoRuntimeProvider.getTornadoRuntime();
        for (int i = 0; i < rt.getNumBackends(); i++) {
            for (var d : rt.getBackend(i).getAllDevices()) {
                if (d.getDeviceType() == TornadoDeviceType.GPU) return d;
            }
        }
        throw new IllegalStateException("No GPU detected");
    }

    public static void main(String[] args) throws Exception {
        int n = 65537;
        var input = new IntArray(n);
        var output = new IntArray(n);
        var device = gpu();
        System.out.println(device.getPhysicalDevice().getDeviceName() + " " + device.getTornadoVMBackend());
        var graph = new TaskGraph("numbers")
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, input)
                .task("scale", Scale::scale, input, output)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, output);
        try (var plan = new TornadoExecutionPlan(graph.snapshot()).withDevice(device)) {
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < n; i++) input.set(i, i - pass);
                plan.execute();
                for (int i = 0; i < n; i++) {
                    if (output.get(i) != 3 * (i - pass) + 1) throw new AssertionError(i);
                }
            }
        }
        System.out.println("PASS");
    }
}
```

## Choose the mapping

- Start with `@Parallel`. Use `KernelContext` for explicit work-item IDs, local memory and barriers. Give the task a matching `GridScheduler` key such as `"numbers.scale"` and check padding guards. Avoid divergent barriers.
- Use `TileContext` when the target supports tile programming and the math has a tile decomposition. Check toolkit and hardware requirements in the [MathDx example](https://github.com/NVIDIA/nvmath-python/discussions/78). Preserve padding, data type and transpose choices.
- Reuse the execution plan. For changing host inputs use `EVERY_EXECUTION`. Use `FIRST_EXECUTION` for data that stays constant or deliberately evolves on the device. Copy back the outputs the host consumes. If any element is left untouched by the kernel, initialize it on the device or include the prefilled buffer in the input transfer.
- Preserve identifiers, shape and transfer direction across dependent tasks. Keep intermediates on the GPU in one graph. Close the plan when the caller finishes.

## Verify before publishing

Compare all output elements on small, awkward and realistic sizes. Test repeated runs with different values. Use exact comparisons for integers. For floats reject unexpected non-finite results and give a justified absolute plus relative tolerance. For unsupported hardware keep a CPU test, report the specific blocker and label GPU verification pending.

Disable sequential bailout for tests. Report the selected device, backend, driver, JDK and library release. Separate the first execution from a median of repeated warm wall-clock times including required transfers. State whether conversion and setup are included and what the CPU implementation does. A profiler's kernel time alone excludes transfer and host costs. Retain results where the CPU wins.

For a regression check, run the included [ten-kernel test](scripts/KernelValidation.java) from the skill directory with `jbang run scripts/KernelValidation.java cuda 0` or `jbang run scripts/KernelValidation.java opencl 0`. The GPU index is per backend. It checks three input shapes, two passes with changed inputs, integer equality and bounded floating-point error.

See the [programming guide](https://tornadovm.readthedocs.io/en/latest/programming.html) and [benchmark method](https://github.com/beehive-lab/jbang-catalog/tree/f0cecca32098b257448870510f16ae3728b2c4b5/challenge).
