.. _multi-device:

Multi-Device Execution
==========================================

TornadoVM supports multi-device execution for task-graphs that contain multiple tasks without data dependencies between them.
This feature allows users to better utilize the available hardware and potentially improve the overall execution time of their applications.

TornadoVM executes on multiple devices in two modes:

1) Sequential:
    It will launch each independent task on a different accelerator *sequentially* (i.e., one after the other). This mode is mainly used for debugging.
2) Concurrent:
    It will launch each independent task on a different accelerator *concurrently*. In this mode, a separate Java thread per accelerator is spawned.

Prerequisites
----------------------------------------------

Before using TornadoVM's multi-device execution, make sure that you have one of the supported backends (e.g., OpenCL and CUDA) with at least 2 available devices.

Ensuring that multiple devices are available
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

By running the following command you can obtain the list of the available devices that will be required later on in this tutorial, as well as their unique Tornado device ids.

.. code:: bash

   $ tornado --devices

    Number of Tornado drivers: 1
    Driver: OpenCL
      Total number of OpenCL devices  : 3
      Tornado device=0:0  (DEFAULT)
        OPENCL --  [NVIDIA CUDA] -- NVIDIA GeForce RTX 3070
            Global Memory Size: 7.8 GB
            Local Memory Size: 48.0 KB
            Workgroup Dimensions: 3
            Total Number of Block Threads: [1024]
            Max WorkGroup Configuration: [1024, 1024, 64]
            Device OpenCL C version: OpenCL C 1.2

      Tornado device=0:1
        OPENCL --  [Intel(R) OpenCL] -- 13th Gen Intel(R) Core(TM) i7-13700
            Global Memory Size: 62.5 GB
            Local Memory Size: 32.0 KB
            Workgroup Dimensions: 3
            Total Number of Block Threads: [8192]
            Max WorkGroup Configuration: [8192, 8192, 8192]
            Device OpenCL C version: OpenCL C 3.0

      Tornado device=0:2
        OPENCL --  [Intel(R) OpenCL] -- Intel(R) Core(TM) CPU
            Global Memory Size: 62.5 GB
            Local Memory Size: 256.0 KB
            Workgroup Dimensions: 3
            Total Number of Block Threads: [67108864]
            Max WorkGroup Configuration: [67108864, 67108864, 67108864]
            Device OpenCL C version: OpenCL C 1.2

.. _sequential_execution:

Sequential Execution on Multiple Devices
----------------------------------------------

In the following example we are going to use the `blur filter <https://github.com/beehive-lab/TornadoVM/blob/master/tornado-examples/src/main/java/uk/ac/manchester/tornado/examples/kernelcontext/compute/BlurFilter.java>`__
application that operates on three different color channels (e.g., red, blue, and green). Each colour channel is processed by a separate TornadoVM task, resulting in a TaskGraph (named `blur`) composed of three tasks (named `red`, `green` and `blue`).
Also, from the devices shown above we going to use devices 0:0 (NVIDIA GeForce RTX 3070) and 0:1 (13th Gen Intel(R) Core(TM) i7-13700).

.. code:: bash

    $ tornado --threadInfo  \
            --jvm=" -Dblur.red.device=0:0 -Dblur.green.device=0:1 -Dblur.blue.device=0:0" \
            -m  tornado.examples/uk.ac.manchester.tornado.examples.kernelcontext.compute.BlurFilter

TornadoVM requires the user to explicitly define on which device each task will run; otherwise, TornadoVM will use its default device for the selected backend.
In the given example, we have specified the device assignments for each task of the TaskGraph blur.

* *-Dblur.red.device=0:0* This specifies that the red task of the BlurFilter will run on device 0:0 (NVIDIA GeForce RTX 3070).
* *-Dblur.green.device=0:1* This specifies that the green task of the BlurFilter will run on device 0:1 (Intel Core i7-13700).
* *-Dblur.blue.device=0:0* This specifies that the blue task of the BlurFilter will also run on device 0:0 (NVIDIA GeForce RTX 3070).

The expected output after execution is:

.. code:: bash

        Task info: blur.red
            Backend           : OPENCL
            Device            : NVIDIA GeForce RTX 3070 CL_DEVICE_TYPE_GPU (available)
            Dims              : 2
            Global work offset: [0, 0]
            Global work size  : [4000, 6000]
            Local  work size  : [32, 30, 1]
            Number of workgroups  : [125, 200]

        Task info: blur.blue
            Backend           : OPENCL
            Device            : NVIDIA GeForce RTX 3070 CL_DEVICE_TYPE_GPU (available)
            Dims              : 2
            Global work offset: [0, 0]
            Global work size  : [4000, 6000]
            Local  work size  : [32, 30, 1]
            Number of workgroups  : [125, 200]

        Task info: blur.green
            Backend           : OPENCL
            Device            : 13th Gen Intel(R) Core(TM) i7-13700 CL_DEVICE_TYPE_CPU (available)
            Dims              : 2
            Global work offset: [0, 0]
            Global work size  : [24, 1]
            Local  work size  : null
            Number of workgroups  : [0, 0]

.. _concurrent_execution:

Concurrent Execution on Multiple Devices
----------------------------------------------

In the previous example, although the tasks did not share dependencies, they still ran sequentially.
Thus, one device has been idle, while the tasks were executed one after the other.
To improve performance and run tasks concurrently on multiple devices, use the ``--enableConcurrentDevices`` flag:

.. code:: bash

    $ tornado --threadInfo \
        --enableConcurrentDevices \
        --jvm=" -Dblur.red.device=0:0 -Dblur.green.device=0:1 -Dblur.blue.device=0:0" \
        -m  tornado.examples/uk.ac.manchester.tornado.examples.kernelcontext.compute.BlurFilter

By adding the --enableConcurrentDevices flag, one instance of the TornadoVM Interpreter per device will be spawned through a Java thread-pool, allowing all devices to run concurrently.

The expected output after execution is:

.. code:: bash

        Task info: blur.red
        Backend           : OPENCL
        Device            : NVIDIA GeForce RTX 3070 CL_DEVICE_TYPE_GPU (available)
        Dims              : 2
        Global work offset: [0, 0]
        Global work size  : [4000, 6000]
        Local  work size  : [32, 30, 1]
        Number of workgroups  : [125, 200]

    Task info: blur.green
        Backend           : OPENCL
        Device            : 13th Gen Intel(R) Core(TM) i7-13700 CL_DEVICE_TYPE_CPU (available)
        Dims              : 2
        Global work offset: [0, 0]
        Global work size  : [24, 1]
        Local  work size  : null
        Number of workgroups  : [0, 0]

    Task info: blur.blue
        Backend           : OPENCL
        Device            : NVIDIA GeForce RTX 3070 CL_DEVICE_TYPE_GPU (available)
        Dims              : 2
        Global work offset: [0, 0]
        Global work size  : [4000, 6000]
        Local  work size  : [32, 30, 1]
        Number of workgroups  : [125, 200]



How to debug
----------------------------------------------

Previously, we enabled debug information solely to display the thread and device configuration for each task.
TornadoVM can dump additional information to help developers to trace where the code is executed.

To access this information, you need to include the ``--printBytecodes`` flag. The run below places the two tasks of ``TestConcurrentBackends#testTwoBackendsConcurrent`` on the CUDA and the OpenCL backends of one machine and runs them concurrently:

.. code:: bash

    $ tornado --printBytecodes \
        --enableConcurrentDevices \
        --jvm="-Ds0.t0.device=1:0 -Ds0.t1.device=0:1" \
        -m tornado.unittests/uk.ac.manchester.tornado.unittests.tools.TornadoTestRunner \
        --params "uk.ac.manchester.tornado.unittests.vm.concurrency.TestConcurrentBackends#testTwoBackendsConcurrent"

Each TornadoVM interpreter prints a table of the bytecodes it ran:

.. code:: bash

    ╭─ TornadoVM bytecodes · plan 1 · s0 · [Intel(R) OpenCL Graphics] -- Intel(R) UHD Graphics 770 · thread pool-1-thread-2 ──╮
    │ pc  bytecode             operand                size  detail                                                            │
    │  2  + ALLOC              #0 IntArray[8192]  32.0 KiB                                                                    │
    │  3  ⇡ COPY_IN_ONCE       #0 IntArray[8192]  32.0 KiB                                                                    │
    │  5  ▶ LAUNCH             s0.t1                        task1Multiplication                                               │
    │  7  ⇣ COPY_OUT_BLOCKING  #0 IntArray[8192]  32.0 KiB                                                                    │
    │ 10  − DEALLOC            #0 IntArray[8192]            kept for reuse                                                    │
    ╰─ 6 bytecodes · ⇡ 1 copy in, 32.0 KiB · ⇣ 1 copy out, 32.0 KiB · ▶ 1 launch ─────────────────────────────────────────────╯
    ╭─ TornadoVM bytecodes · plan 1 · s0 · [NVIDIA CUDA] -- NVIDIA GeForce RTX 4090 · thread pool-1-thread-1 ──╮
    │ pc  bytecode             operand                size  detail                                             │
    │  0  + ALLOC              #1 IntArray[8192]  32.0 KiB                                                     │
    │  1  ⇡ COPY_IN_ONCE       #1 IntArray[8192]  32.0 KiB                                                     │
    │  3  ▶ LAUNCH             s0.t0                        task0Initialization                                │
    │  7  ⇣ COPY_OUT_BLOCKING  #1 IntArray[8192]  32.0 KiB                                                     │
    │ 10  − DEALLOC            #1 IntArray[8192]            kept for reuse                                     │
    ╰─ 6 bytecodes · ⇡ 1 copy in, 32.0 KiB · ⇣ 1 copy out, 32.0 KiB · ▶ 1 launch ──────────────────────────────╯

The title of each table names the task graphs that ran, the device and the Java thread of the interpreter. A ``LAUNCH`` row names the task, and its ``detail`` column the Java method the task runs.

This reveals details about the TornadoVM interpreter's operation. We observe that we have two separate instances of the TornadoVM interpreter, each running independently within distinct Java threads. One instance operates within pool-1-thread-1, while the other operates in pool-1-thread-2.
In the sequential execution scenario showcased earlier in this tutorial (:ref:`sequential_execution`), we would expect all instances of the TornadoVM interpreter to run from the main Java thread.

The objects are named by their index in the execution plan, their type and their length. When a bytecode waits for the events of earlier ones, a ``waits on`` column lists the program counters (``pc``) of the bytecodes it waits for.
``--printBytecodes=legacy`` prints the one-line-per-bytecode ``bc:`` format of earlier releases.

By comprehending these details, developers gain valuable information on how TornadoVM efficiently harnesses multi-threading capabilities.
The feature of running multiple tasks on multiple devices results in enhanced performance and overall system efficiency.

Not Supported
----------------------------------------------

* Tasks that share data dependencies can run only on a single device.
* Batch processing can run only on a single device.
* Dynamic reconfiguration only explores single device execution.
