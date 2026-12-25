.. _tpu:

Google TPUs (experimental)
==========================

The TPU backend runs TornadoVM task graphs on Google TPUs. It compiles each kernel to an XLA HLO module and runs it through a `PJRT <https://openxla.org/xla/pjrt>`_ plugin, normally Google's ``libtpu.so``.

How a kernel becomes a tensor program
-------------------------------------

A TPU has no threads. All work-items of a launch therefore run in lockstep: the grid becomes tensor dimensions, a branch becomes a select, and an array becomes a value that every store replaces. A loop that sums products becomes a ``dot``, which the matrix units of the TPU run. A loop with a trip count that depends on the data becomes a ``while``, which goes on until the last work-item has left the loop. The lanes of a vector are read and written as one more tensor dimension.

An object has no layout on the device: each of its fields is an array of its own, and a primitive field an array of one element. A copy of the object moves them all.

XLA modules have fixed shapes. TornadoVM therefore compiles a module for each combination of grid and array lengths, when it first meets it, and keeps it. Kernels run best when these change rarely.

Installation
------------

On a machine with a TPU, with a JDK, Python and the build requirements of :ref:`installation`:

.. code-block:: bash

   make jdk22plus BACKEND=tpu
   source setvars.sh
   pip install libtpu
   export TPU_LIBRARY_PATH=$(python3 -c 'import libtpu, os; print(os.path.join(os.path.dirname(libtpu.__file__), "libtpu.so"))')
   tornado --devices

``-Dtornado.tpu.plugin=<path>`` names the plugin too, and goes before the environment variable. Only one process at a time can use a TPU: stop JAX, PyTorch or other Java programs that hold it.

Each TPU chip of the machine is one device. ``--printKernel`` prints the HLO.

Example
-------

.. code-block:: java

   static void multiply(KernelContext context, FloatArray a, FloatArray b, FloatArray c, int n) {
       int row = context.globalIdx;
       int column = context.globalIdy;
       if (row < n && column < n) {
           float sum = 0;
           for (int k = 0; k < n; k++) {
               sum += a.get(row * n + k) * b.get(k * n + column);
           }
           c.set(row * n + column, sum);
       }
   }

   WorkerGrid grid = new WorkerGrid2D(n, n); // n is a multiple of 8
   grid.setLocalWork(8, 8, 1);
   TaskGraph graph = new TaskGraph("s")
       .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b)
       .task("t", Example::multiply, new KernelContext(), a, b, c, n)
       .transferToHost(DataTransferMode.EVERY_EXECUTION, c);
   try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
       plan.withGridScheduler(new GridScheduler("s.t", grid)).execute();
   }

Limitations
-----------

A task that uses one of these fails with a message that names it:

- Arrays of arrays, and objects processed in batches. Arguments can be scalars, Java arrays of primitives, TornadoVM's native arrays, vectors (``Float4``), vector collections (``VectorFloat4``), matrices, images, volumes, ``AtomicInteger`` and objects with fields of these types or of other objects.
- An array that a task writes and is also given in another way, as a field of an object and as an argument. The length of an array field must not change during a plan.
- Tensor Core operations (``mma*``), ``printf`` and kernels that launch kernels.
- An atomic operation whose previous value is used, when more than about 8,000 work-items can update the same array: each is compared with all others.
- A loop variable that refers to one of several arrays.
- Java's array bounds checks (``-Dtornado.tc.bounds.check=true``).
- Grids with a global offset, prebuilt and library tasks, device views and execution graphs.

Results can differ from those on the JVM in these ways:

- XLA may round a multiplication and an addition only once, and may flush subnormal numbers to zero, also with ``withStrictFloatingPoint()``. That option only keeps floating-point sums in the order of the program.
- TPUs have no 64-bit floating-point units: ``double`` arithmetic is emulated, slower and less precise.
- When work-items write different values to one element without an atomic operation, any of them can stay.
- Atomic operations take effect as if the work-items made them one after the other, in an order that is the same in every run.

The first difference can change a result a lot where it depends on single roundings, such as the iteration count of a fractal at its border.

The profiler's times are measured on the host, and the dispatch time of data transfers is always zero.

Running without a TPU
---------------------

The tests of the backend run on any machine with a C compiler and a Python that has JAX. They build a small PJRT plugin that gives the modules to XLA's CPU compiler, and compare each kernel with the same Java method run on the JVM:

.. code-block:: bash

   export JAX_PYTHON=/path/to/python
   ./mvnw -Pjdk22plus,tpu-backend -pl tornado-drivers/tpu -am test -DskipTests=false -Dtest=TPUKernelsTest -Dsurefire.failIfNoSpecifiedTests=false

When ``TPU_LIBRARY_PATH`` is set, the same command runs them on the TPU.
