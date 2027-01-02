.. _error-codes:

Error Codes
===========

Every TornadoVM exception implements ``uk.ac.manchester.tornado.api.exceptions.TornadoError``, which
gives programs, scripts and coding agents a stable code to act on, instead of the text of the message.
The code of the exception that explains a failure is often further down the chain of causes;
``TornadoError.find`` looks for it:

.. code:: java

    try {
        executionPlan.execute();
    } catch (RuntimeException | TornadoInternalError e) {
        TornadoError.find(e).ifPresent(error -> System.err.println(error.getErrorCode()));
        System.err.println(TornadoError.findContext(e)); // the device, task and execution plan, where known
        throw e;
    }

``TornadoInternalError`` is a Java ``Error``: the compiler raises it for some kernels it cannot compile,
so ``catch (RuntimeException e)`` alone misses those.

Kernels that the TC compiler refuses carry the code of the compiler diagnostic, e.g. ``TC-E1002``.
The other codes are:

.. list-table::
   :header-rows: 1
   :widths: 12 30 58

   * - Code
     - ``TornadoErrorCode``
     - Meaning
   * - TVM-1000
     - ``RUNTIME_ERROR``
     - The TornadoVM runtime cannot do what was asked. The message says why.
   * - TVM-1001
     - ``INVALID_API_USE``
     - The TornadoVM API was called in a way it does not support.
   * - TVM-1002
     - ``INVALID_TASK``
     - A task of the task graph is not valid, e.g. a parameter that is never transferred.
   * - TVM-1003
     - ``EXECUTION_PLAN_ERROR``
     - The execution plan cannot be created, run or closed.
   * - TVM-1004
     - ``INVALID_PLAN_STATE``
     - The execution plan or device is in a state that does not allow the operation.
   * - TVM-1005
     - ``INTERNAL_ERROR``
     - An internal check of TornadoVM failed. Report it, with the stack trace.
   * - TVM-2001
     - ``BACKEND_NOT_FOUND``
     - The backend is not in this TornadoVM installation. Run tornado --devices to list the installed ones.
   * - TVM-2002
     - ``DEVICE_NOT_FOUND``
     - The device does not exist. Run tornado --devices to list the available ones.
   * - TVM-2003
     - ``NO_OPENCL_PLATFORM``
     - No OpenCL platform was found, or its version is too old.
   * - TVM-2004
     - ``NO_METAL_PLATFORM``
     - No Metal device was found.
   * - TVM-2101
     - ``FP8_NOT_SUPPORTED``
     - The device has no 8-bit floating point.
   * - TVM-2102
     - ``FP16_NOT_SUPPORTED``
     - The device has no 16-bit floating point.
   * - TVM-2103
     - ``FP64_NOT_SUPPORTED``
     - The device has no 64-bit floating point. Use float.
   * - TVM-2104
     - ``MMA_NOT_SUPPORTED``
     - The device has no matrix multiply-accumulate instructions.
   * - TVM-2105
     - ``TILE_NOT_SUPPORTED``
     - The device or backend does not support the tile API.
   * - TVM-2106
     - ``DYNAMIC_PARALLELISM_NOT_SUPPORTED``
     - Kernels cannot launch kernels on the device.
   * - TVM-2107
     - ``DEVICE_VIEW_NOT_SUPPORTED``
     - The backend does not support device views.
   * - TVM-2108
     - ``LIBRARY_TASK_NOT_SUPPORTED``
     - The native library of a library task is not available on the device.
   * - TVM-2109
     - ``UNIFIED_MEMORY_NOT_SUPPORTED``
     - The device cannot use the memory as unified memory.
   * - TVM-2110
     - ``ATOMIC64_NOT_SUPPORTED``
     - The device has no atomic operations on 64-bit values.
   * - TVM-3001
     - ``COMPILATION_FAILED``
     - A task could not be compiled. Errors of the TC compiler carry their own TC-E code instead.
   * - TVM-3002
     - ``INLINING_FAILED``
     - A method called by a kernel could not be inlined.
   * - TVM-4000
     - ``BAILOUT``
     - The task graph cannot run on the device. The cause says why.
   * - TVM-4001
     - ``KERNEL_LAUNCH_FAILED``
     - The driver refused a kernel launch, or the launch failed. The cause has the driver error.
   * - TVM-5001
     - ``MEMORY_ERROR``
     - A buffer cannot be allocated or used, e.g. because of the plan's memory limit.
   * - TVM-5002
     - ``OUT_OF_MEMORY``
     - The device is out of memory. Free other plans, use withBatch, or raise -Dtornado.device.memory.

Adding an error
---------------

* Throw a TornadoVM exception, never a plain ``RuntimeException``, and pass the original exception as its cause.
* Say what failed, the values involved, and what the user can change.
* Do not log an exception and also throw it. Log and continue only where the program is still correct
  without the operation, e.g. when releasing a resource.
* If no code fits, add one to ``TornadoErrorCode`` and to this table. Never reuse or renumber a code.
