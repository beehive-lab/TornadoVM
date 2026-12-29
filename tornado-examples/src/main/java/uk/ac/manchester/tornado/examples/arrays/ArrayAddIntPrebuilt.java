/*
 * Copyright (c) 2013-2023, APT Group, Department of Computer Science,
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

package uk.ac.manchester.tornado.examples.arrays;

import java.io.IOException;
import java.nio.file.Files;

import uk.ac.manchester.tornado.api.AccessorParameters;
import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/**
 * Example using the Prebuilt API of TornadoVM.
 *
 * <p>
 * <code>
 * $ tornado -m tornado.examples/uk.ac.manchester.tornado.examples.arrays.ArrayAddIntPrebuilt
 * </code>
 * </p>
 */
public class ArrayAddIntPrebuilt {

    /**
     * The following method represents the prebuilt code. It performs a vector
     * addition using three parameters.
     */
    public static void add(IntArray a, IntArray b, IntArray c) {
        for (@Parallel int i = 0; i < c.getSize(); i++) {
            c.set(i, a.get(i) + b.get(i));
        }
    }

    /**
     * The prebuilt kernel: the code above, written by hand for the device. Every TornadoVM kernel
     * takes four runtime pointers first, then the task's parameters in order. {@code %d} is the
     * array length, filled in by {@link #kernelSource}.
     */
    private static final String CUDA_KERNEL = """
            extern "C" __global__ void add(long long *_kernel_context, unsigned char *_constant_region, unsigned char *_local_region, int *_atomics,
                                           int *a, int *b, int *c)
            {
              for (int i = blockIdx.x * blockDim.x + threadIdx.x; i < %d; i += gridDim.x * blockDim.x) {
                c[i] = a[i] + b[i];
              }
            }
            """;

    private static final String OPENCL_KERNEL = """
            __kernel void add(__global long *_kernel_context, __constant uchar *_constant_region, __local uchar *_local_region, __global int *_atomics,
                              __global int *a, __global int *b, __global int *c)
            {
              for (int i = get_global_id(0); i < %d; i += get_global_size(0)) {
                c[i] = a[i] + b[i];
              }
            }
            """;

    /** Metal: the four runtime buffers, the task's parameters, then the thread positions and the global sizes buffer. */
    private static final String METAL_KERNEL = """
            #include <metal_stdlib>
            using namespace metal;

            kernel void add(device long *_kernel_context [[buffer(0)]], constant uchar *_constant_region [[buffer(1)]],
                            threadgroup uchar *_local_region [[threadgroup(2)]], device int *_atomics [[buffer(3)]],
                            device int *a [[buffer(4)]], device int *b [[buffer(5)]], device int *c [[buffer(6)]],
                            uint3 _thread_position_in_grid [[thread_position_in_grid]], uint3 _thread_position_in_threadgroup [[thread_position_in_threadgroup]],
                            uint3 _threadgroup_position_in_grid [[threadgroup_position_in_grid]], uint3 _local_size [[threads_per_threadgroup]],
                            device uint *_global_sizes [[buffer(7)]])
            {
              for (int i = _thread_position_in_grid.x; i < %d; i += _global_sizes[0]) {
                c[i] = a[i] + b[i];
              }
            }
            """;

    /** The kernel for {@code backend}, over {@code length} elements. */
    private static String kernelSource(TornadoVMBackendType backend, int length) {
        var kernel = switch (backend) {
            case CUDA, HIP -> CUDA_KERNEL;
            case OPENCL -> OPENCL_KERNEL;
            case METAL -> METAL_KERNEL;
            default -> throw new IllegalStateException("this example has no " + backend + " kernel");
        };
        return kernel.formatted(length);
    }

    public static void main(String[] args) throws IOException {

        final int numElements = 8;
        IntArray a = new IntArray(numElements);
        IntArray b = new IntArray(numElements);
        IntArray c = new IntArray(numElements);

        a.init(1);
        b.init(2);
        c.init(0);

        TornadoDevice device = TornadoRuntimeProvider.getTornadoRuntime().getDefaultDevice();
        var backend = device.getTornadoVMBackend();
        var extension = switch (backend) {
            case CUDA -> ".cu";
            case HIP -> ".hip";
            case OPENCL -> ".cl";
            case METAL -> ".metal";
            default -> throw new IllegalStateException("this example has no " + backend + " kernel");
        };
        var kernelFile = Files.createTempFile("add", extension);
        kernelFile.toFile().deleteOnExit();
        Files.writeString(kernelFile, kernelSource(backend, numElements));
        String filePath = kernelFile.toString();

        AccessorParameters accessorParameters = new AccessorParameters(3);
        accessorParameters.set(0, a, Access.READ_ONLY);
        accessorParameters.set(1, b, Access.READ_ONLY);
        accessorParameters.set(2, c, Access.WRITE_ONLY);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                .prebuiltTask("t0", "add", filePath, accessorParameters) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

        WorkerGrid workerGrid = new WorkerGrid1D(numElements);
        GridScheduler gridScheduler = new GridScheduler("s0.t0", workerGrid);

        try (TornadoExecutionPlan executor = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executor.withDevice(device) //
                    .withGridScheduler(gridScheduler) //
                    .execute();
        } catch (TornadoExecutionPlanException e) {
            e.printStackTrace();
        }

        boolean correct = true;
        for (int i = 0; i < numElements; i++) {
            correct &= c.get(i) == a.get(i) + b.get(i);
        }
        System.out.println(correct ? "Result is correct" : "Result is wrong: " + c);
    }
}
