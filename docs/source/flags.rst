.. _flags:

TornadoVM Flags
===============

TornadoVM provides runtime and compiler flags to enable experimental features, tuning, and profiling. These flags fall into two categories:

1. **JVM Flags** (passed with the `-D` prefix via the `--jvm` option)
2. **TornadoVM CLI Flags** (passed directly to the `tornado` Python wrapper)

.. note::
   In the examples below, ``s0`` refers to a task graph and ``t0`` to a specific task within that graph.

Example Usage
-------------

.. code-block:: bash

   $ tornado --jvm "-Dtornado.debug.full=true" -m tornado.examples/uk.ac.manchester.tornado.examples.kernelcontext.compute.Montecarlo 1024

To list every flag with its type, its default and the value it is currently set to:

.. code-block:: bash

   $ tornado --list-flags          # supported flags
   $ tornado --list-flags --all    # also internal and experimental flags

TornadoVM CLI Flags
-------------------

The ``tornado`` wrapper maps these flags to JVM flags for ease of use. For example, ``--printKernel`` passes ``-Dtornado.print.kernel=true``.

.. table::
   :align: left

   ==============================  ============================================================================
   Flag                            Description
   ==============================  ============================================================================
   ``--debug``                     Enables basic debug output such as compilation status and device info.
   ``--fullDebug``                 Enables full debug mode (maps to ``-Dtornado.debug.full=true``).
   ``--printKernel``               Prints the generated kernels.
   ``--threadInfo``                Displays the number of threads used.
   ``--printBytecodes[=STYLE]``    Prints the TornadoVM bytecodes, as a table (``pretty``, the default) or in the ``legacy`` one-line-per-bytecode format.
   ``--dumpBC DIR``                Prints the TornadoVM bytecodes and writes them to a file in ``DIR``.
   ``--enableConcurrentDevices``   Runs the tasks of a task graph concurrently on their devices.
   ``--devices``                   Lists available hardware devices.
   ``--list-flags``                Lists the JVM flags; add ``--all`` for internal ones.
   ``--enableProfiler console``    Prints profiling metrics as JSON to stdout.
   ``--enableProfiler silent``     Collects profiling metrics internally (see TornadoVM Profiler API).
   ``--dumpProfiler FILENAME``     Saves profiling output to the specified file.
   ==============================  ============================================================================

JVM Flags
---------

JVM flags are read, in order of precedence, from:

1. ``-D`` options on the command line, or set at run time with ``TornadoRuntimeProvider.setProperty``;
2. the properties file named by ``-Dtornado.options.file``, for applications that use TornadoVM without
   ``TORNADOVM_HOME`` (from Maven, for example);
3. ``$TORNADOVM_HOME/etc/tornado.properties``, if you create one: a standard Java properties file, for flags you want
   set on every run.

Otherwise a flag takes its default. The properties files are read by TornadoVM only: their entries are not copied
into the JVM's system properties, so ``System.getProperty`` in your own code does not see them.

Values are checked when TornadoVM starts. Boolean flags accept ``true`` or ``false`` in any letter case; a flag that
takes one of a fixed set of words (such as ``tornado.cuda.sched``) accepts only those words, in any letter case. A
value a flag cannot take stops the program with a message naming the flag.

When TornadoVM starts, it also warns about every ``-Dtornado.*`` flag that does not exist, suggesting the closest
existing one, and about every flag that was removed. If your application reads ``tornado.*`` keys of its own, list
them in ``-Dtornado.options.allow`` so they are not reported. A flag that was renamed keeps working under its former
name until the release shown in the tables below, with a warning naming the new one; setting both names to different
values is reported too.

Per-task flags (``-Ds0.t0.device=1:0``) are checked when their task graph is first compiled: a suffix that no
per-task flag has, or a task the graph does not have, is reported, and a bad value stops the program.

Most flags are read once, the first time TornadoVM needs them. Setting one at run time after that, with
``TornadoRuntimeProvider.setProperty``, has no effect and prints a warning: set such flags on the command line, or
before TornadoVM first uses them. The typed ``TornadoRuntimeProvider.setProperty(Option, value)`` checks the value
when it is set.

The tables below are generated from the flag declarations in ``tornado-api``
(``uk.ac.manchester.tornado.api.options``).

.. BEGIN GENERATED OPTIONS (OptionsDocTool --rst-update; do not edit by hand)

Runtime and device selection
~~~~~~~~~~~~~~~~~~~~~~~~~~~~

.. list-table::
   :header-rows: 1
   :widths: 35 15 50

   * - Flag
     - Default
     - Description
   * - ``-Dtornado.backend``
     - ``0``
     - Index of the default backend, as numbered by ``tornado --devices``.
   * - ``-Dtornado.device``
     - ``0``
     - Index of the default device within the default backend.
   * - ``-Dtornado.enabled.backends``
     - *empty*
     - Comma-separated backends to load (``opencl``, ``cuda``, ``metal``); empty loads every installed backend. A backend left out is not initialised, which shortens start-up. Backend indices count only the loaded backends.
   * - ``-Dtornado.device.memory``
     - 4GB
     - Maximum device memory TornadoVM allocates per device, e.g. ``512MB``, ``8GB``.
   * - ``-Dtornado.concurrent.devices``
     - ``false``
     - Run the tasks of a task graph concurrently on several devices, in one or several backends.
   * - ``-Dtornado.ooo.execution.enable``
     - ``false``
     - Create device command queues that may run commands out of order. Formerly ``-Dtornado.ooo-execution.enable`` (until 8.4.0).
   * - ``-Dtornado.recover.bailout``
     - ``false``
     - When a task fails to compile or launch, run it as sequential Java on the host instead of failing. Off by default: the fallback is silent, so a broken device path looks like a working one.
   * - ``-Dtornado.reuse.device.buffers``
     - ``true``
     - Keep device buffers between executions of a task graph instead of allocating them every time.
   * - ``-Dtornado.deallocate.buffers``
     - ``true``
     - Free every device buffer of an execution plan when the plan is closed.
   * - ``-Dtornado.tvm.max.bytecode.size``
     - ``4096``
     - Size in bytes of the buffer that holds the TornadoVM bytecodes of a task graph. Formerly ``-Dtornado.tvm.maxbytecodesize`` (until 8.4.0).
   * - ``-Dtornado.home``
     - $TORNADOVM_HOME, else ~/.tornadovm
     - Root directory of TornadoVM's settings file (``etc/tornado.properties``) and on-disk code caches, for an application that uses TornadoVM from Maven with no SDK installed. Only read from the command line (``-D``).
   * - ``-Dtornado.options.file``
     - unset
     - Properties file of flags to apply to every run, such as for an application that uses TornadoVM from Maven without ``TORNADOVM_HOME``. Only read from the command line (``-D``). Its flags take precedence over ``$TORNADOVM_HOME/etc/tornado.properties``; ``-D`` takes precedence over both.
   * - ``-Dtornado.options.allow``
     - unset
     - Comma-separated ``tornado.*`` keys that the application itself reads, so the start-up check does not report them as unknown. A key ending in ``.`` allows every key it starts. Example: ``-Dtornado.options.allow=tornado.backend.name``.

Debugging and logging
~~~~~~~~~~~~~~~~~~~~~

.. list-table::
   :header-rows: 1
   :widths: 35 15 50

   * - Flag
     - Default
     - Description
   * - ``-Dtornado.debug``
     - ``false``
     - Print basic debug information.
   * - ``-Dtornado.debug.full``
     - ``false``
     - Print detailed debug information; more verbose than ``tornado.debug``. Formerly ``-Dtornado.fullDebug`` (until 8.4.0).
   * - ``-Dtornado.debug.plan.leaks``
     - ``false``
     - Report execution plans that are garbage collected without having been closed, with the stack trace of their creation.
   * - ``-Dtornado.thread.info``
     - ``false``
     - Print the thread configuration (global and local work sizes) of every kernel launch. Formerly ``-Dtornado.threadInfo`` (until 8.4.0).
   * - ``-Dtornado.print.kernel``
     - ``false``
     - Print the source of every generated kernel (OpenCL C, CUDA C or Metal Shading Language). Formerly ``-Dtornado.printKernel`` (until 8.4.0).
   * - ``-Dtornado.print.kernel.dir``
     - *empty*
     - File the generated kernels are appended to; empty prints them on standard output.
   * - ``-Dtornado.print.bytecodes``
     - ``false``
     - Print the TornadoVM bytecodes of every task graph as it runs.
   * - ``-Dtornado.print.bytecodes.style``
     - ``pretty``
     - How ``tornado.print.bytecodes`` and ``tornado.dump.bytecodes.dir`` show the bytecodes: ``pretty`` (a table) or ``legacy`` (one ``bc:`` line per bytecode). Another value is reported and the table is used.
   * - ``-Dtornado.print.bytecodes.color``
     - true unless NO_COLOR is set
     - Colour the bytecode table. Off by default when the ``NO_COLOR`` environment variable is set.
   * - ``-Dtornado.dump.bytecodes.dir``
     - *empty*
     - File the TornadoVM bytecodes are written to; empty does not write them.

Profiling
~~~~~~~~~

.. list-table::
   :header-rows: 1
   :widths: 35 15 50

   * - Flag
     - Default
     - Description
   * - ``-Dtornado.profiler``
     - ``false``
     - Enable the TornadoVM profiler and print its report on standard output after each execution.
   * - ``-Dtornado.log.profiler``
     - ``false``
     - Keep the profiler report instead of printing it, so it can be read with the execution result or written to ``tornado.profiler.dump.dir``.
   * - ``-Dtornado.profiler.dump.dir``
     - *empty*
     - File the profiler report is written to, as JSON.
   * - ``-Dtornado.ns.time``
     - ``true``
     - Report profiler times in nanoseconds; ``false`` reports them in milliseconds.
   * - ``-Dtornado.chrome.event.tracer.enabled``
     - ``false``
     - Record runtime events in the Chrome trace format (open in ``chrome://tracing`` or Perfetto).
   * - ``-Dtornado.chrome.event.tracer.filename``
     - ``chrome.json``
     - File the Chrome trace is written to.

Thread scheduling
~~~~~~~~~~~~~~~~~

.. list-table::
   :header-rows: 1
   :widths: 35 15 50

   * - Flag
     - Default
     - Description
   * - ``-Dtornado.scheduler.block``
     - ``false``
     - Split the iteration space into blocks, one per visible CPU core, when running on CPUs.
   * - ``-D<id>.device``
     - unset
     - Device a task graph or task runs on, as ``<backend>:<device>``, e.g. ``-Ds0.t0.device=1:0``.
   * - ``-D<id>.global.workgroup.size``
     - unset
     - Global work size of a task, comma-separated per dimension, e.g. ``-Ds0.t0.global.workgroup.size=1024,1024``.
   * - ``-D<id>.local.workgroup.size``
     - unset
     - Local work size of a task, comma-separated per dimension, e.g. ``-Ds0.t0.local.workgroup.size=16,16``.
   * - ``-D<id>.coarseness``
     - unset
     - Thread coarsening factors of a task, comma-separated per dimension.
   * - ``-D<id>.opencl.gpu.block.x`` or ``-Dtornado.opencl.gpu.block.x``
     - ``512``
     - Work-group size of one-dimensional kernels on AMD GPUs, capped by the device's maximum.
   * - ``-D<id>.opencl.gpu.block2d.x`` or ``-Dtornado.opencl.gpu.block2d.x``
     - ``4``
     - Work-group size in x of two- and three-dimensional kernels on AMD GPUs, capped by the device's maximum.
   * - ``-D<id>.opencl.gpu.block2d.y`` or ``-Dtornado.opencl.gpu.block2d.y``
     - ``4``
     - Work-group size in y and z of two- and three-dimensional kernels on AMD GPUs, capped by the device's maximum.

OpenCL backend
~~~~~~~~~~~~~~

.. list-table::
   :header-rows: 1
   :widths: 35 15 50

   * - Flag
     - Default
     - Description
   * - ``-Dtornado.opencl.compiler.flags``
     - ``-cl-mad-enable -cl-fast-relaxed-math -w``
     - OpenCL build options for every kernel. A plan's ``withCompilerFlags(...)`` is added to them: an option given there replaces a default of the same name.
   * - ``-Dtornado.opencl.priority``
     - ``10``
     - Priority of the OpenCL backend when choosing the default backend; the highest priority comes first.
   * - ``-Dtornado.opencl.profiling.enable``
     - ``true``
     - Create OpenCL command queues with profiling enabled, which the TornadoVM profiler needs for kernel times.
   * - ``-Dtornado.opencl.codecache.enable``
     - ``false``
     - Write the binary of every compiled kernel to ``tornado.opencl.codecache.dir`` (OpenCL and CUDA backends; not on Apple platforms).
   * - ``-Dtornado.opencl.codecache.dump``
     - ``false``
     - Same as ``tornado.opencl.codecache.enable``: write the binary of every compiled kernel to ``tornado.opencl.codecache.dir``.
   * - ``-Dtornado.opencl.codecache.dir``
     - ``/var/opencl-codecache``
     - Directory, under ``$TORNADOVM_HOME``, the kernel binaries are written to.
   * - ``-Dtornado.opencl.source.dump``
     - ``false``
     - Write the source of every generated kernel to ``tornado.opencl.source.dir`` (OpenCL and CUDA backends).
   * - ``-Dtornado.opencl.source.dir``
     - ``/var/opencl-compiler``
     - Directory, under ``$TORNADOVM_HOME``, the generated kernel sources are written to.
   * - ``-Dtornado.opencl.log.dir``
     - ``/var/opencl-logs``
     - Directory, under ``$TORNADOVM_HOME``, the kernel compiler logs are written to.

CUDA backend
~~~~~~~~~~~~

.. list-table::
   :header-rows: 1
   :widths: 35 15 50

   * - Flag
     - Default
     - Description
   * - ``-Dtornado.cuda.compile.profile``
     - ``default``
     - Named NVRTC option bundle: ``default`` (none), ``fast`` (``--use_fast_math --extra-device-vectorization``), ``debug`` (``-lineinfo``, so Nsight can attribute samples to the generated CUDA C) or ``repro`` (``--fmad=false``).
   * - ``-Dtornado.cuda.compiler.flags``
     - *empty*
     - Options passed to NVRTC, added to those of ``tornado.cuda.compile.profile`` and a plan's ``withCompilerFlags(...)``; an option of the same name replaces the profile's (NVRTC rejects an option given twice).
   * - ``-Dtornado.cuda.priority``
     - ``0``
     - Priority of the CUDA backend when choosing the default backend; the highest priority comes first.
   * - ``-Dtornado.cuda.codecache.enable``
     - ``true``
     - Keep compiled CUDA modules on disk and reuse them in later runs, so a kernel goes through NVRTC once per source, device, options and toolkit.
   * - ``-Dtornado.cuda.codecache.dir``
     - ``/var/cuda-codecache``
     - Directory, under ``$TORNADOVM_HOME``, of the CUDA module cache.
   * - ``-Dtornado.cuda.sched``
     - ``yield``
     - How a host thread waits for the device: ``yield``, ``spin``, ``blocking`` (sleeps until signalled) or ``auto``.
   * - ``-Dtornado.cuda.compute.streams``
     - ``4``
     - CUDA streams per execution plan that independent kernels are spread over, so they can run concurrently.
   * - ``-Dtornado.cuda.host.pinning``
     - ``true``
     - Pin the host memory of buffers transferred on every execution; ``false`` uses pageable transfers.
   * - ``-Dtornado.cuda.host.pinning.all``
     - ``false``
     - Pin the host memory of every device buffer, not only of those transferred on every execution.
   * - ``-Dtornado.cuda.nvcc``
     - found from the CUDA toolkit
     - Path of the ``nvcc`` used to compile CUDA Tile kernels.
   * - ``-Dtornado.cuda.mathdx.home``
     - none
     - Directory of the unpacked MathDx Tile package, with its headers in ``include/`` and its tilelibs in ``lib/``. Tile kernels that call MathDx Tile routines (the solver, BLAS and FFT of ``TileContext``) need it to compile.
   * - ``-Dtornado.cuda.devrt.path``
     - searched under $CUDA_PATH, $CUDA_HOME, $CUDA_ROOT and /usr/local/cuda*
     - Path of the CUDA device runtime (``libcudadevrt.a``), linked into kernels that launch kernels (``KernelContext.launch``).
   * - ``-Dtornado.cuda.dp.pending.launch.count``
     - driver default (2048)
     - Maximum device-side kernel launches outstanding at once (``CU_LIMIT_DEV_RUNTIME_PENDING_LAUNCH_COUNT``); a launch beyond it fails. A plan's ``withCUDAPendingLaunchCount(n)`` takes precedence. Formerly ``-Dtornado.cuda.dp.pendingLaunchCount`` (until 8.4.0).
   * - ``-Dtornado.staged.transfers``
     - ``false``
     - Experimental: upload large one-shot transfers through a ring of pinned staging buffers, overlapping the host copy with the DMA.

HIP backend
~~~~~~~~~~~

.. list-table::
   :header-rows: 1
   :widths: 35 15 50

   * - Flag
     - Default
     - Description
   * - ``-Dtornado.hip.compile.profile``
     - ``default``
     - Named hipRTC option bundle: ``default`` (none), ``fast`` (``-ffast-math``), ``debug`` (``-gline-tables-only``, so profilers can attribute samples to the generated HIP C++) or ``repro`` (``-ffp-contract=off``).
   * - ``-Dtornado.hip.compiler.flags``
     - *empty*
     - Options passed to hipRTC, added to those of ``tornado.hip.compile.profile`` and a plan's ``withCompilerFlags(...)``; an option of the same name replaces the profile's. Kernels are compiled with ``-mllvm -disable-lsr`` (no loop strength reduction); ``-mllvm -disable-lsr=false`` turns that pass back on.
   * - ``-Dtornado.hip.priority``
     - ``0``
     - Priority of the HIP backend when choosing the default backend; the highest priority comes first.
   * - ``-Dtornado.hip.codecache.enable``
     - ``true``
     - Keep compiled HIP code objects on disk and reuse them in later runs, so a kernel goes through hipRTC once per source, device, options and toolkit.
   * - ``-Dtornado.hip.codecache.dir``
     - ``/var/hip-codecache``
     - Directory, under ``$TORNADOVM_HOME``, of the HIP code object cache.
   * - ``-Dtornado.hip.sched``
     - ``yield``
     - How a host thread waits for the device: ``yield``, ``spin``, ``blocking`` (sleeps until signalled) or ``auto``.
   * - ``-Dtornado.hip.compute.streams``
     - ``4``
     - HIP streams per execution plan that independent kernels are spread over, so they can run concurrently.
   * - ``-Dtornado.hip.host.pinning``
     - ``true``
     - Pin the host memory of buffers transferred on every execution; ``false`` uses pageable transfers.
   * - ``-Dtornado.hip.host.pinning.all``
     - ``false``
     - Pin the host memory of every device buffer, not only of those transferred on every execution.

Metal backend
~~~~~~~~~~~~~

.. list-table::
   :header-rows: 1
   :widths: 35 15 50

   * - Flag
     - Default
     - Description
   * - ``-Dtornado.metal.compiler.flags``
     - *empty*
     - Options passed to the Metal compiler.
   * - ``-Dtornado.metal.priority``
     - ``0``
     - Priority of the Metal backend when choosing the default backend; the highest priority comes first.
   * - ``-Dtornado.metal.profiling.enable``
     - ``true``
     - Record Metal command-buffer timestamps, which the TornadoVM profiler needs for kernel times.
   * - ``-Dtornado.metal.fast.math``
     - ``false``
     - Compile Metal kernels with fast, relaxed math (``MTLMathModeFast``), trading some floating-point precision for speed. Formerly ``-Dtornado.metal.fastmath`` (until 8.4.0).
   * - ``-Dtornado.metal.codecache.enable``
     - ``false``
     - Load a kernel's Metal library from ``tornado.metal.codecache.dir`` when it is there instead of compiling it, and write the compiled ones there.
   * - ``-Dtornado.metal.codecache.dump``
     - ``false``
     - Write the Metal library of every compiled kernel to ``tornado.metal.codecache.dir``, without loading from it.
   * - ``-Dtornado.metal.codecache.dir``
     - ``/var/metal-codecache``
     - Directory, under ``$TORNADOVM_HOME``, of the Metal library cache.
   * - ``-Dtornado.metal.source.dump``
     - ``false``
     - Write the generated Metal Shading Language sources to ``tornado.metal.source.dir``.
   * - ``-Dtornado.metal.source.dir``
     - ``/var/metal-compiler``
     - Directory, under ``$TORNADOVM_HOME``, the generated Metal sources are written to.
   * - ``-Dtornado.metal.log.dir``
     - ``/var/metal-logs``
     - Directory, under ``$TORNADOVM_HOME``, the Metal compiler logs are written to.

TornadoVM compiler (TC)
~~~~~~~~~~~~~~~~~~~~~~~

.. list-table::
   :header-rows: 1
   :widths: 35 15 50

   * - Flag
     - Default
     - Description
   * - ``-Dtornado.enable.fma``
     - ``true``
     - Fuse multiplies and adds into ``fma``. ``false`` keeps the two roundings of the host, also in NVRTC (``--fmad=false``). For one execution plan only, use ``TornadoExecutionPlan.withStrictFloatingPoint()``.
   * - ``-Dtornado.enable.math.optimizations``
     - ``true``
     - Rewrite math calls into faster equivalents, such as ``1/sqrt(x)`` into ``rsqrt(x)``. Formerly ``-Dtornado.enable.mathOptimizations`` (until 8.4.0).
   * - ``-Dtornado.experimental.partial.unroll``
     - ``false``
     - Experimental: partially unroll loops.
   * - ``-Dtornado.tc.dump``
     - ``none``
     - Compiler stages whose IR is written to ``tornado.tc.dump.dir``: ``none``, ``all`` or a comma-separated list.
   * - ``-Dtornado.tc.dump.dir``
     - ``tc-dumps``
     - Directory of the compiler IR dumps and reports. Formerly ``-Dtornado.tc.dumpDir`` (until 8.4.0).
   * - ``-Dtornado.tc.verify``
     - ``end``
     - When the compiler verifies its IR: ``end`` of the pipeline or after ``each`` stage.
   * - ``-Dtornado.tc.divergence``
     - ``warn``
     - A barrier or warp operation that only some threads reach (TC-W4020): ``warn`` prints it, ``error`` refuses the kernel, ``off`` ignores it.
   * - ``-Dtornado.tc.only``
     - *empty*
     - Dump and report only the functions whose name contains this text; empty selects every function.
   * - ``-Dtornado.tc.report``
     - ``none``
     - ``html`` writes an HTML report of every compilation to ``tornado.tc.dump.dir``; ``none`` writes none.
   * - ``-Dtornado.tc.verbose``
     - ``false``
     - Print one line per compiled kernel.
   * - ``-Dtornado.tc.stats``
     - ``false``
     - Print a summary of the compilations at exit.
   * - ``-Dtornado.tc.compile.times``
     - ``false``
     - With the profiler on, print the compiler's and the driver's compilation time of every task. Formerly ``-Dtornado.tc.compileTimes`` (until 8.4.0).
   * - ``-Dtornado.tc.java.math``
     - ``false``
     - Java-exact math: ``Math.sin``, ``exp``, ``pow`` and the other functions ``StrictMath`` specifies are compiled from the JDK's FdLibm code instead of the device library, so their results are bit-identical to ``StrictMath``'s. Implies strict floating point (no fused multiply-adds). Formerly ``-Dtornado.tc.javaMath`` (until 8.4.0).
   * - ``-Dtornado.tc.bounds.check``
     - ``false``
     - Java's array bounds checks in kernels: an index outside an array makes the task throw ``ArrayIndexOutOfBoundsException`` with Java's message after the launch, instead of reading or writing out of bounds. Indices proven in range (loop bounds, explicit guards) are not checked; only arrays passed to the kernel are. Under CUDA graphs an out-of-bounds access is skipped but not reported.
   * - ``-Dtornado.fragment.portable``
     - ``false``
     - Lower matrix fragments portably on every device, even where it has matrix units, to compare the two.
   * - ``-Dtornado.cuda.tile.unroll.k.loop``
     - ``false``
     - Unroll the loops of CUDA Tile kernels that load or multiply tiles, which are kept rolled by default. Straight-line k-loops can be faster for 128x128x64 tiles on compute capability 8.x. Formerly ``-Dtornado.cuda.tile.unrollKLoop`` (until 8.4.0).

Native libraries
~~~~~~~~~~~~~~~~

.. list-table::
   :header-rows: 1
   :widths: 35 15 50

   * - Flag
     - Default
     - Description
   * - ``-Dtornado.mlx.async``
     - ``false``
     - Commit MLX library tasks without waiting for the GPU; library calls only encode GPU work.
   * - ``-Dtornado.mlx.metallib``
     - the mlx.metallib installed next to libmlx
     - Path of MLX's compiled kernel library (``mlx.metallib``).
   * - ``-Dtornado.cudnn.deterministic``
     - ``false``
     - Choose only deterministic cuDNN algorithms.
   * - ``-Dtornado.cudnn.fp32.math``
     - ``default``
     - FP32 convolutions: ``fma`` runs them in FP32 arithmetic; ``default`` lets cuDNN use TF32 where the device has it. For one program, use ``CuDnn.setStrictFp32``. Formerly ``-Dtornado.cudnn.fp32Math`` (until 8.4.0).
   * - ``-Dtornado.lib.tier``
     - ``auto``
     - Library tier: ``auto`` uses the vendor library (cuDF, cuVS, ...) where it loads; ``portable`` hands every call to the portable TornadoVM kernels on every device.
   * - ``-Dtornado.cudf.library``
     - ``auto``
     - Library behind the cuDF bindings: ``cudf``, ``hipdf``, or ``auto`` for cuDF where it loads, else hipDF.
   * - ``-Dtornado.cuvs.library``
     - ``auto``
     - Library behind the cuVS bindings: ``cuvs``, ``hipvs``, or ``auto`` to choose by the backend.
   * - ``-Dtornado.nccl.library``
     - ``auto``
     - Collective library: ``nccl``, ``rccl``, or ``auto`` for RCCL on HIP devices and NCCL elsewhere.
   * - ``-Dtornado.hipcomp.library``
     - the bundled libhipcomp.so
     - Path or name of the hipCOMP library that decompresses Parquet pages on AMD GPUs.

Internal and experimental options
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

For TornadoVM developers. They may change or disappear without a deprecation period.

.. list-table::
   :header-rows: 1
   :widths: 35 15 50

   * - Flag
     - Default
     - Description
   * - ``-Dtornado.load.api.implementation``
     - ``uk.ac.manchester.tornado.runtime.tasks.TornadoTaskGraph``
     - Class implementing the task-graph API.
   * - ``-Dtornado.load.runtime.implementation``
     - ``uk.ac.manchester.tornado.runtime.TornadoCoreRuntime``
     - Class implementing the TornadoVM runtime.
   * - ``-Dtornado.load.tornado.implementation``
     - ``uk.ac.manchester.tornado.runtime.common.Tornado``
     - Class implementing the TornadoVM settings access.
   * - ``-Dtornado.fuzz.gen.dir``
     - temporary directory
     - Directory the TornadoVM fuzzer writes its generated kernel classes to. Formerly ``-Dtornado.fuzz.genDir`` (until 8.4.0).
   * - ``-Dtornado.cuda.graph.async.launch``
     - ``false``
     - Launch a CUDA graph that copies nothing back to the host without waiting for it. Formerly ``-Dtornado.cuda.graph.asyncLaunch`` (until 8.4.0).
   * - ``-Dtornado.staged.chunk.size``
     - ``16777216``
     - Size in bytes of each pinned staging buffer of ``tornado.staged.transfers``.
   * - ``-Dtornado.staged.ring.depth``
     - ``4``
     - Number of pinned staging buffers of ``tornado.staged.transfers``.
   * - ``-Dtornado.staged.min.size``
     - ``16777216``
     - Smallest transfer in bytes that ``tornado.staged.transfers`` stages.
   * - ``-Dtornado.staged.fill.threads``
     - half the cores, at most 8
     - Threads that fill a staging buffer of ``tornado.staged.transfers``.
   * - ``-Dtornado.hip.graph.async.launch``
     - ``false``
     - Launch a HIP graph that copies nothing back to the host without waiting for it. Formerly ``-Dtornado.hip.graph.asyncLaunch`` (until 8.4.0).
   * - ``-Dtornado.metal.dispatch.batch``
     - ``true``
     - Encode kernels into shared command buffers committed in batches, instead of committing and waiting for every kernel.
   * - ``-Dtornado.metal.dispatch.batch.size``
     - ``2``
     - Kernels per command buffer before it is committed, with ``tornado.metal.dispatch.batch``. Formerly ``-Dtornado.metal.dispatch.batchSize`` (until 8.4.0).
   * - ``-Dtornado.metal.dispatch.spin.wait``
     - ``true``
     - Wait for a command buffer by polling the shared event it signals, instead of ``waitUntilCompleted``. Formerly ``-Dtornado.metal.dispatch.spinWait`` (until 8.4.0).
   * - ``-Dtornado.tc.memoize``
     - ``true``
     - Reuse a compilation for a task with the same method and facts as an earlier one.
   * - ``-Dtornado.tc.varying.scalars``
     - ``3``
     - A scalar argument that took this many different values across the tasks of one kernel is compiled as a runtime value from then on; 0 specialises every value. Formerly ``-Dtornado.tc.varyingScalars`` (until 8.4.0).
   * - ``-Dtornado.tc.dynamic.shapes``
     - ``false``
     - Compile every task as with ``withDynamicShapes()``: a kernel that never reads an array length is shared by tasks over arrays of any size. Formerly ``-Dtornado.tc.dynamicShapes`` (until 8.4.0).
   * - ``-Dtornado.tc.native.half``
     - ``true``
     - Compute half-precision arithmetic in half; ``false`` computes it through float. Formerly ``-Dtornado.tc.nativeHalf`` (until 8.4.0).
   * - ``-Dtornado.tc.signed.overflow.undefined``
     - ``false``
     - Emit int and long arithmetic as plain C, where signed overflow is undefined: faster where the driver compiler exploits it, wrong where Java code relies on wrapping. Formerly ``-Dtornado.tc.signedOverflowUndefined`` (until 8.4.0).
   * - ``-Dtornado.cuda.tile.range.loops``
     - ``auto``
     - Emit counted CUDA Tile loops as ``ct::irange`` loops: ``auto`` when they multiply 16-bit or narrower tiles, ``always`` or ``never``. Formerly ``-Dtornado.cuda.tile.rangeLoops`` (until 8.4.0).
   * - ``-Dtornado.cuda.tile.hints``
     - *empty*
     - CUDA Tile compiler hints for every tile kernel, as ``key=value`` pairs separated by commas (for example ``occupancy=2,num_worker_warps_per_cta=4``), for the keys a kernel does not set with ``TileContext.hintWorkerWarps`` or ``hintOccupancy``. Emitted as one ``[[using cutile : hint(0, ...)]]`` attribute; the tile compiler does not validate the keys.
   * - ``-Dtornado.tc.frontend``
     - ``auto``
     - What TC reads kernels from: ``auto`` takes code models for HAT kernels only, ``babylon`` for every kernel that has one, ``bytecode`` for none.
   * - ``-Dtornado.babylon.dump.models``
     - ``false``
     - Print each lowered code model as TC reads it.
   * - ``-Dtornado.hat.strict.fp``
     - ``false``
     - Run HAT kernels with strict floating point: IEEE division and square root, and no contraction.
   * - ``-Dtornado.hat.cuda.graph``
     - ``false``
     - Launch the plan of each HAT kernel through a CUDA graph.
   * - ``-Dtornado.hat.resident``
     - ``true``
     - Keep HAT buffers on the device across compute calls; ``false`` copies every buffer on every dispatch.
   * - ``-Dtornado.hat.warm.up``
     - ``true``
     - Initialise the device in the background when the HAT backend is created; ``false`` does it on the first dispatch.
   * - ``-Dtornado.hat.zero.copy``
     - ``true``
     - Wrap the memory of HAT buffers in place; ``false`` copies them into TornadoVM arrays on every dispatch.
   * - ``-Dtornado.hat.trace.residency``
     - ``false``
     - Print every upload, copy back and host write of HAT buffers.
   * - ``-Dtornado.hat.member.copies``
     - ``true``
     - Copy back only the member the host reads when it is a scalar; ``false`` copies the whole buffer.
   * - ``-Dtornado.hat.shared``
     - ``true``
     - Use one plan for all HAT kernels, so that they share device memory; ``false`` makes a plan per kernel.
   * - ``-Dtornado.hat.plans``
     - ``64``
     - The most plans kept for HAT kernels; the least recently used one is closed first.
   * - ``-Dtornado.nccl.spin.wait.micros``
     - ``1000``
     - Microseconds NCCL rank threads and the caller spin before parking; 0 parks at once. Formerly ``-Dtornado.nccl.spinWaitMicros`` (until 8.4.0).
   * - ``-Dtornado.lib.context.pool``
     - ``true``
     - Share library contexts (cuBLAS, cuDNN, cuFFT, ... handles and workspaces) between execution plans through a pool per library and device; ``false`` gives every plan contexts of its own.
   * - ``-Dtornado.lib.context.pool.log``
     - ``false``
     - Print a line to stderr when a library context pool grows, and each pool's size and waits at shutdown.
   * - ``-Dtornado.lib.gpu.target.check``
     - ``true``
     - Use a ROCm library only on AMD GPUs it has code for; ``false`` skips the check. Formerly ``-Dtornado.lib.gpuTargetCheck`` (until 8.4.0).
   * - ``-Dtornado.lib.cudf.gpu.targets``
     - the architectures in the loaded library
     - Comma-separated AMD GPU architectures hipDF is taken to have code for, instead of those read from the library. Formerly ``-Dtornado.lib.cudf.gpuTargets`` (until 8.4.0).
   * - ``-Dtornado.lib.cuvs.gpu.targets``
     - the architectures in the loaded library
     - Comma-separated AMD GPU architectures hipVS is taken to have code for, instead of those read from the library. Formerly ``-Dtornado.lib.cuvs.gpuTargets`` (until 8.4.0).
   * - ``-Dtornado.portable.dense.group.by``
     - ``true``
     - Group small integer keys by direct indexing in the portable tier; ``false`` always sorts. Formerly ``-Dtornado.portable.denseGroupBy`` (until 8.4.0).
   * - ``-Dtornado.parquet.prefetch``
     - ``4``
     - Parquet reads the prefetcher prepares or runs at once.
   * - ``-Dtornado.parquet.prefetch.upload``
     - ``true``
     - Upload a prefetched Parquet read ahead, on a stream of its own; ``false`` lets the read upload it. Formerly ``-Dtornado.parquet.prefetchUpload`` (until 8.4.0).
   * - ``-Dtornado.parquet.stage2``
     - ``true``
     - Decompress the pages of a Parquet read without nulls in parallel and parse them on the device.
   * - ``-Dtornado.parquet.gpu.verbose``
     - ``false``
     - Print why a Parquet read falls back to the host decoder.
   * - ``-Dtornado.parquet.decode.all``
     - ``true``
     - Decode all columns of a Parquet read in one launch; ``false`` decodes a column a launch. Formerly ``-Dtornado.parquet.decodeAll`` (until 8.4.0).

Removed options
~~~~~~~~~~~~~~~

Setting one of these prints a warning and has no effect. The warning is printed until the release shown.

.. list-table::
   :header-rows: 1
   :widths: 35 50 15

   * - Flag
     - Reason
     - Reported until
   * - ``-Dtornado.check.parameters``
     - TornadoVM always behaves as with its default (true).
     - 8.4.0
   * - ``-Dtornado.circularevents``
     - TornadoVM always behaves as with its default (true).
     - 8.4.0
   * - ``-Dtornado.clean.atomics.space``
     - TornadoVM always behaves as with its default (false).
     - 8.4.0
   * - ``-Dtornado.cuda.batchGlobalLoads``
     - It had no effect. Its reader went with the Graal compiler.
     - 8.4.0
   * - ``-Dtornado.cuda.payload.alignment``
     - Native arrays have no header, and their device buffers start at the allocation.
     - 8.4.0
   * - ``-Dtornado.cuda.payloadAlignment``
     - Native arrays have no header, and their device buffers start at the allocation.
     - 8.4.0
   * - ``-Dtornado.debug.executionTime``
     - It had no effect. Use tornado.profiler.
     - 8.4.0
   * - ``-Dtornado.device.desc``
     - The virtual device was removed: headless compilation replaces it.
     - 8.4.0
   * - ``-Dtornado.driver``
     - It had no effect. Use tornado.backend.
     - 8.4.0
   * - ``-Dtornado.dump.to.ip``
     - Sending profiler logs over a socket was removed. Use tornado.profiler.dump.dir.
     - 8.4.0
   * - ``-Dtornado.enable.fastMathOptimizations``
     - It had no effect. Use tornado.enable.math.optimizations.
     - 8.4.0
   * - ``-Dtornado.enable.ip.logging``
     - Sending profiler logs over a socket was removed.
     - 8.4.0
   * - ``-Dtornado.enable.nativeFunctions``
     - It had no effect.
     - 8.4.0
   * - ``-Dtornado.enable.streamOut.blocking``
     - TornadoVM always behaves as with its default (true).
     - 8.4.0
   * - ``-Dtornado.eventpool.maxwaitevents``
     - TornadoVM always behaves as with its default (64).
     - 8.4.0
   * - ``-Dtornado.eventpool.size``
     - TornadoVM always behaves as with its default (1024).
     - 8.4.0
   * - ``-Dtornado.events.dump``
     - TornadoVM always behaves as with its default (false).
     - 8.4.0
   * - ``-Dtornado.events.log``
     - It had no effect.
     - 8.4.0
   * - ``-Dtornado.experimental.reduce``
     - TornadoVM always behaves as with its default (true).
     - 8.4.0
   * - ``-Dtornado.feature.extraction``
     - Kernel feature extraction was removed.
     - 8.4.0
   * - ``-Dtornado.features.dump.dir``
     - Kernel feature extraction was removed.
     - 8.4.0
   * - ``-Dtornado.hip.payload.alignment``
     - Native arrays have no header, and their device buffers start at the allocation.
     - 8.4.0
   * - ``-Dtornado.hip.payloadAlignment``
     - Native arrays have no header, and their device buffers start at the allocation.
     - 8.4.0
   * - ``-Dtornado.kernels.parallelise``
     - It had no effect.
     - 8.4.0
   * - ``-Dtornado.load.annotation.implementation``
     - It had no effect.
     - 8.4.0
   * - ``-Dtornado.load.annotation.parallel``
     - It had no effect.
     - 8.4.0
   * - ``-Dtornado.logger.buildlir``
     - It had no effect.
     - 8.4.0
   * - ``-Dtornado.logger.codegen``
     - It had no effect.
     - 8.4.0
   * - ``-Dtornado.max.events``
     - TornadoVM always behaves as with its default (32768).
     - 8.4.0
   * - ``-Dtornado.metal.threadgroupHint``
     - It had no effect.
     - 8.4.0
   * - ``-Dtornado.metal.threads.per.threadgroup.x``
     - It had no effect.
     - 8.4.0
   * - ``-Dtornado.metal.threads.per.threadgroup.y``
     - It had no effect.
     - 8.4.0
   * - ``-Dtornado.metal.threads.per.threadgroup.z``
     - It had no effect.
     - 8.4.0
   * - ``-Dtornado.nccl.benchmark.cudaGraph``
     - Pass --cuda-graph to the NCCL benchmark instead.
     - 8.4.0
   * - ``-Dtornado.opencl.print``
     - It had no effect. Use tornado.print.kernel.
     - 8.4.0
   * - ``-Dtornado.opencl.syncflush``
     - TornadoVM always behaves as with its default (false).
     - 8.4.0
   * - ``-Dtornado.panama.objectHeader``
     - Native arrays have no header, and their device buffers start at the allocation.
     - 8.4.0
   * - ``-Dtornado.platform``
     - It had no effect. Use tornado.backend.
     - 8.4.0
   * - ``-Dtornado.unroll.factor``
     - It had no effect.
     - 8.4.0
   * - ``-Dtornado.vectors.enable``
     - It had no effect.
     - 8.4.0
   * - ``-Dtornado.virtual.device``
     - The virtual device was removed: headless compilation replaces it.
     - 8.4.0
   * - ``-Dtornado.vm.deps``
     - TornadoVM always behaves as with its default (false).
     - 8.4.0
   * - ``-Dtornado.vmflush``
     - TornadoVM always behaves as with its default (true).
     - 8.4.0
.. END GENERATED OPTIONS

Adding a Flag
-------------

For TornadoVM developers:

1. Declare the flag as a constant of the catalog class of its area in ``uk.ac.manchester.tornado.api.options``
   (``RuntimeFlags``, ``DebugFlags``, ``ProfilerFlags``, ``TaskFlags``, ``OpenCLFlags``, ``CudaFlags``,
   ``MetalFlags``, ``TcFlags`` or ``LibraryFlags``), with its key, default, description and category. Mark
   developer-only flags with ``.internal()``.
2. Read it with ``Flags.NAME.get()`` (or ``find()`` for a flag without a default). Never call
   ``System.getProperty("tornado.…")``: a unit test rejects it.
3. Regenerate this page with ``make flags-doc``.
4. A flag whose value is one of a fixed set of words is ``Option.choice(key, words...)`` (or ``choiceList`` for
   several), not a free string, so that a typo fails instead of selecting the default behaviour.
5. Add the flag and its default to ``OptionDefaultsTest``: a default never changes without that list changing.
6. To rename a flag, change its key and add the former one with ``.deprecatedKey(oldKey, NEXT_RELEASE)``. To remove
   one, delete it and add it to ``RemovedFlags`` (in ``uk.ac.manchester.tornado.api.internal.options``) with the
   reason. Both are kept until their deadline; ``DeprecationDeadlineTest`` fails once the project version reaches it,
   as a reminder to delete them.
