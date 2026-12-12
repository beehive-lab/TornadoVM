.. _mapped-types:

Interface-Mapped Types
======================

A kernel parameter can be a Java *interface* that describes memory. Its accessor methods name the members,
and a ``Schema`` gives their layout in one block of off-heap memory. The vocabulary is HAT's (Project
Babylon), so a HAT buffer declaration ports with ``MappedBuffer``/``MappedStruct``/``MappedUnion`` in place
of ``Buffer``/``Struct``/``Union``.

.. code-block:: java

   public interface Universe extends MappedBuffer {
       int length();
       Body body(long i);
       interface Body extends MappedStruct {
           float x();  void x(float v);  /* ... */  float vz();  void vz(float v);
       }
       Schema<Universe> SCHEMA = Schema.of(Universe.class,
               u -> u.arrayLen("length").array("body", b -> b.fields("x", "y", "z", "m", "vx", "vy", "vz")));
   }

   public static void nBody(KernelContext context, Universe in, Universe out) {
       int i = context.globalIdx;
       if (i < in.length()) {
           var bi = in.body(i);   // a view: an offset, not an object
           // ...
       }
   }

   Universe in = Universe.SCHEMA.allocate(n);   // a TornadoVM ByteArray underneath
   new TaskGraph("s0").transferToDevice(DataTransferMode.FIRST_EXECUTION, in)
                      .task("t0", NBodyMapped::nBody, context, in, out)
                      .transferToHost(DataTransferMode.EVERY_EXECUTION, out);

Architecture
------------

::

     user code                 tornado-api  (types.mapped)                          compiler (TC)
   ─────────────          ─────────────────────────────────────────          ─────────────────────────────
   interface X              Schema.of(X, builder)                              tc-frontend
     extends MappedBuffer        │                                               MappedTypes  (policy:
   Schema<X> SCHEMA ────────►   internal: SchemaBuilder → LayoutPlanner          LENGTH, length setters)
                                 │            │                                    │
                                 │            ▼                                    ▼
                                 │       PlannedLayout ──► LayoutDescriptor ──► MappedType ──► MappedAccessors
                                 │       (+ SchemaRegistry)   (types.mapped.layout:            (accessors → array
                                 │                            names, descriptors,               loads/stores at
                                 ▼                            offsets; no reflection)           fixed offsets)
                          allocate(long...) ──► ByteArray                         drivers-common/TcSources
                          allocate(Arena,..)/wrap(MemorySegment)                    (descriptor → MappedType)
                                 │                                                         │
                                 ▼                                                         ▼
                          HostAccessors (Proxy today;                              tc-tornado AbiLowering
                          Class-File API later)                                    (byte array read as one
                                 │                                                  type → typed pointer)
                                 ▼
                          MappedAdapter (ObjectAdapter SPI) ──► runtime sees a ByteArray:
                                                                transfers, residency, DataTransferMode unchanged

* **A mapped buffer is a** ``ByteArray``. The ``ObjectAdapter`` SPI hands the runtime that array, so there
  is no new buffer kind and no backend change.
* **The layout is plain FFM.** ``Schema.layout(lengths...)`` is the ``GroupLayout``; a buffer can also live
  in memory from an ``Arena`` (``allocate(Arena, ...)``, ``wrap(MemorySegment)``) for host code and native
  libraries, and be copied into a TornadoVM buffer for tasks.
* **The compiler reads a descriptor, not the schema.** ``LayoutDescriptor`` holds names, JVM descriptors and
  numbers only, so any source of layouts can feed TC: TornadoVM schemas today, HAT schemas read from code
  models (the Babylon frontend) later.
* **Kernels contain no objects.** Views are offsets in the frontend; a view that escapes (stored, passed to a
  helper, returned, merged) is refused with ``TC-E1019`` rather than miscompiled.

Layout rules
------------

* Members are placed in schema order with **no padding added**. A misaligned member is an error that names
  the ``pad(n)`` to add, so layouts are byte-identical to HAT's.
* ``MappedUnion``: every member at offset 0.
* Variable-length arrays (``arrayLen(...).stride(k).array(...)``) may be anywhere among the buffer's own
  members. They cut the buffer into *segments*; members after an array are placed from where it ends, and
  kernels compute where each segment starts once, from the stored lengths.
* Length fields are written by ``allocate`` and cannot be changed afterwards.
* When a buffer ends in its only variable-length array and that array has one length field, its getter is
  compiled from the allocation size, so ``i < in.length()`` is a constant bound like ``FloatArray.getSize()``.
* Member types: primitives (including ``boolean``), ``HalfFloat``, and the vector types of 2, 4, 8 or 16
  lanes, aligned to their whole size as OpenCL and CUDA align them. Three-lane vectors are refused (12 bytes
  in Java, 16 on devices). TornadoVM array data is 16-byte aligned, so members needing more (``Double8``) are
  refused.
* ``atomic(name)`` declares an ``int`` counter, laid out like ``field``. HAT's ``nameInc()`` convention is not
  compiled in kernels yet.

Examples
--------

``tornado-examples/.../examples/mapped``:

=================  ==================================================================
``NBodyMapped``    array of structs (HAT's ``Universe``)
``GameOfLife``     HAT's ``CellGrid``: two length fields and a stride of 2
``SparseMatVec``   a CSR matrix as one buffer: two variable-length arrays (segments)
``Particles``      ``Float4`` and ``HalfFloat`` members, explicit padding
``RgbaBlur``       a ``MappedUnion`` pixel: a packed ``int`` and four ``byte`` channels
``FfmInterop``     memory written through the schema's FFM ``GroupLayout``, then a task
=================  ==================================================================

.. code-block:: bash

   tornado -m tornado.examples/uk.ac.manchester.tornado.examples.mapped.SparseMatVec 100000 32

Tests
-----

* ``mvn -Pjdk22plus -pl tornado-api test``: layouts, host accessors, FFM interop, descriptors, registry,
  and HAT compatibility (HAT's own schemas laid out byte for byte as HAT's ``BoundSchema`` lays them out).
  No device needed.
* ``tc-frontend`` ``MappedKernelsTest`` and ``tc-runtime`` ``MappedCompileTest``: accessor lowering, segment
  starts, ``TC-E1019``, and CUDA/OpenCL source, without a device.
* ``tornado-test -V uk.ac.manchester.tornado.unittests.mapped.TestMappedTypes`` and ``TestMappedSchemas``:
  kernels on a device, checked against the same method on the JVM.
