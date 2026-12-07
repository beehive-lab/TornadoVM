.. _value_classes:

Value Classes in Kernels (JEP 401, Preview)
###########################################

TornadoVM's compiler (TC) compiles **value classes** (`JEP 401 <https://openjdk.org/jeps/401>`_,
a preview feature in JDK 28) inside kernels. A value object has no identity: it is completely
described by its field values. TC therefore replaces it with those values (scalarization), and the
OpenCL, CUDA, Metal and HIP code is the same code a hand-written kernel over plain floats would get.

.. code-block:: java

   public value record Complex(float re, float im) {
       Complex add(Complex o)  { return new Complex(re + o.re, im + o.im); }
       Complex square()        { return new Complex(re * re - im * im, 2f * re * im); }
       float abs2()            { return re * re + im * im; }
   }

   public static void mandelbrot(IntArray out, int size, int maxIter) {
       for (@Parallel int i = 0; i < size; i++) {
           for (@Parallel int j = 0; j < size; j++) {
               Complex c = new Complex(-2f + 3f * j / size, -1.5f + 3f * i / size);
               Complex z = new Complex(0f, 0f);
               int n = 0;
               while (n < maxIter && z.abs2() <= 4f) {
                   z = z.square().add(c);
                   n++;
               }
               out.set(i * size + j, n);
           }
       }
   }

TC turns ``z`` into the two floats ``z_re`` and ``z_im`` carried around the loop: the kernel
counterpart of what the JEP calls reference scalarization. Without value
classes the same kernel is rejected: an identity object allocated in a kernel needs escape analysis
to show it can be scalarized, and a value object never does.

What you need
*************

- A JDK 28 (or later) build. Value classes are a preview feature: compile the classes that declare
  or use them with ``javac --release 28 --enable-preview``, and run with
  ``tornado --jvm="--enable-preview"``.
- Any TornadoVM SDK built for JDK 22 or later (``jdk22plus``). TC detects value classes in the
  class files it reads (a preview class file whose class is not marked ``ACC_IDENTITY``), so no
  build option is needed. For ordinary class files nothing changes.

Value-class examples
********************

``tornado-examples/src/valhalla`` contains four device examples and a host benchmark. They are not
part of the Maven build, because preview class files only run on the JDK release they target. CI
compiles them, and compiles their kernels with TC for every backend, in ``ValhallaExamplesTest``
on JDK 28.

.. code-block:: bash

   make jdk22plus BACKEND=opencl          # with JAVA_HOME set to a JDK 28 build
   source setvars.sh
   tornado-examples/src/valhalla/run.sh                     # all examples on device 0:0
   tornado-examples/src/valhalla/run.sh ValhallaNBody 1:0   # one example on device 1:0
   PRINT_KERNEL=1 tornado-examples/src/valhalla/run.sh ValhallaMandelbrot
   tornado-examples/src/valhalla/bench.sh                   # host-side benchmark (no device)

.. list-table::
   :header-rows: 1
   :widths: 25 75

   * - Example
     - What it shows
   * - ``ValhallaMandelbrot``
     - A ``value record Complex`` carried around a loop; compared with the same kernel written over
       floats.
   * - ``ValhallaNBody``
     - A ``value class Vec3`` with helper methods that return new value objects.
   * - ``ValhallaParams``
     - A value object as a task parameter, holding a nested value object
       (``Camera(Vec2 center, ...)``).
   * - ``ValhallaConformance``
     - Runs each kernel rule TC compiles (``==`` on field bits including NaN and -0.0, nested values
       and recursive ``==``, merges at ``?:``, a strictly-initialized constructor prologue before an
       explicit ``super()``, ``Float4``/``HalfFloat`` fields, sub-int fields, ``this(...)``, a
       ``KernelContext`` kernel) with strict floating point and checks every result bit-exact against
       the JVM; also checks that the value-class kernel matches its hand-split twin. Exits 1 on any
       difference. December 2026, JDK 28 EA (``28+26``), Linux: all 11 cases bit-exact on an RTX 4090
       (CUDA and OpenCL) and an Intel UHD 770 (OpenCL). Without ``withStrictFloatingPoint()`` TC fuses
       multiply-adds (``tornado.enable.fma``, on by default), and the Mandelbrot case then differs from
       the JVM in 66 of 65536 pixels, identically for the value-class kernel and the plain-float one.
   * - ``HostBench``
     - Host-side cost of TornadoVM's ``Float4``/``HalfFloat`` against identity and value records.

JEP 401 rules and what TC does
******************************

Each rule of the value-class model, how TC treats it in a kernel, and the test that covers it.
Tests in ``ValhallaKernelsTest``, ``ValhallaExamplesTest`` (both ``tc-runtime``) and
``ValueObjectArgumentsTest`` (``tornado-runtime``) run on JDK 28 and later and are skipped on
older JDKs. ``ValueObjectsTest`` (``tc-frontend``) works on IR text and runs on every JDK.

.. list-table::
   :header-rows: 1
   :widths: 28 44 28

   * - JEP 401 rule
     - TC in a kernel
     - Covered by
   * - A **value class** declares instances without **identity**. In the class file it is a preview
       class without ``ACC_IDENTITY``.
     - ``ClassFile.isValueClass`` recognises it. Strictly-initialized fields alone do not mark a value class,
       because under preview identity records have them too. An identity record goes through
       escape analysis instead.
     - every ``ValhallaKernelsTest`` case; ``identityRecordsGoThroughEscapeAnalysis``;
       ``classFilesHaveTheJep401And539Shape`` (javac's class files: preview minor ``0xFFFF``, no
       ``ACC_IDENTITY``, every field ``final`` and ``ACC_STRICT_INIT``)
   * - A **value object** is fully described by its field values, so it can be copied freely.
     - **Scalarization:** after inlining, each value object becomes its fields, and a value carried
       around a loop or merged at a branch becomes one block argument per field. No struct, pointer
       or allocation reaches the device code.
     - ``loopCarriedValueObject``, ``valueObjectsMergedAtBranches``, ``kernelContextKernel``;
       ``ValueObjectsTest``
   * - The fields of a value class are final and **strictly initialized** (JEP 539,
       ``ACC_STRICT_INIT``). They are assigned in the constructor before ``super()`` and can never
       change afterwards.
     - A value constructor is compiled as a function of its arguments that returns the new object.
       ``this(...)`` delegates. A field assignment anywhere else is refused (``TC-E1015``).
     - ``constructorDelegation``, ``chainedFieldAssignment``, ``fieldAssignedAcrossBranches``,
       ``constructorArgumentAcrossBranches``, ``explicitSuperAfterTheFields`` (JEP 513 prologue);
       ``constructorsWriteStrictFieldsBeforeSuper`` (``putfield`` before the super ``<init>``)
   * - A value class can have instance and static methods.
     - Inlined like any helper method. Sub-int fields keep Java's narrowing.
     - ``helperMethodsReturningValueObjects``, ``subIntFields``
   * - A field of a value class may hold another value object.
     - Nested value objects are scalarized recursively (``r.origin.x`` becomes ``r_origin_x``).
     - ``nestedValueObjects``
   * - ``==`` tests whether two value objects are **indistinguishable**: they are instances of the
       same value class, "their primitive-typed fields store the same bit patterns", and their
       reference-typed fields are indistinguishable, applying ``==`` recursively. (``equals`` is
       for *interchangeable* instances.)
     - Primitive fields are compared by their bits, so ``NaN == NaN`` holds for the same NaN and
       ``0.0f`` is not ``-0.0f``. Nested value objects are compared recursively. Objects of
       different classes are never ``==``.
     - ``equalityComparesFieldBits``, ``nestedValueObjects``
   * - ... a reference field that holds an **identity object** is compared by identity.
     - TornadoVM's vector types (``Float4``, ...) and ``HalfFloat`` are identity classes, and a
       kernel holds a *copy* of them, so their identity is lost. ``==`` on a value class that holds
       one, directly or nested, is refused (``TC-E1015``) rather than answered differently from Java.
     - ``equalityRefusedForVectorFields``, ``equalityRefusedForHalfFloatFields``,
       ``equalityRefusedForNestedVectorFields``
   * - A value object that holds a mutable identity object shares it: a change through any
       reference is seen through the value object.
     - The kernel's copy would not see the change, so changing (``setX``, ...) a vector that a
       value object holds is refused (``TC-E1015``). That includes a vector that reaches the change
       through a loop, a ``?:`` or a merge. A vector of the kernel's own, next to a value object,
       can change freely.
     - ``vectorChangedWhileAValueObjectHoldsIt``, ``heldVectorChangedInALoop``,
       ``heldVectorChangedAfterAConditional``, ``ownVectorChangedNextToAValueObject``
   * - A variable or field of a value-class type may be ``null``. Null-restricted types are a
       separate, draft JEP.
     - Kernels have no null value objects. ``null`` in kernel code is refused (``TC-E1002``). A
       **null value-object task argument, or a null field inside one** (nested value object,
       vector, ``HalfFloat``, enum), is refused on the host when the task is defined, before
       anything is allocated on the device. The message names the parameter and the field path.
     - ``nullValueObjectInAKernel``; ``ValueObjectArgumentsTest``
   * - A value class may have a field of its own type (it must be nullable).
     - Refused (``TC-E1015``): a scalarized value object must be finite.
     - ``valueClassContainingItself``
   * - A value object can be used as ``Object`` or through an interface. Record ``equals``,
       ``hashCode`` and ``toString`` are generated through ``invokedynamic``.
     - Refused (``TC-E1015``): a scalarized value has no object header to dispatch on.
     - ``valueObjectAsObject``, ``recordEqualsIsNotCompiled``
   * - Under preview, 30 Java Platform classes are value classes, including the boxes
       (``Integer``, ``Float``, ...) and ``LocalDate``.
     - Boxes keep the treatment TC always gave them in kernels (a box is its primitive), whatever
       their identity. JDK classes are never looked up as kernel value classes.
     - existing box handling (no new case)
   * - A concrete value class is final. Its superclass is ``Object``, ``Record`` or an abstract
       value class.
     - Abstract value superclasses are not supported yet (``TC-E1015``).
     - ``valueClassWithAValueSuperclass``
   * - Identity-sensitive operations (``synchronized``, ``System.identityHashCode``, weak
       references) fail on value objects.
     - Kernels cannot use any of these, for any object.
     - (no new case)
   * - The JVM may apply **reference flattening** (fields and array elements stored inline) and
       **reference scalarization** (locals and arguments as their fields).
     - Arrays of value objects are not supported in kernels: data moves in TornadoVM's off-heap
       arrays. On the host, see the measurements below.
     - ``bench.sh``
   * - A value object passed to a method is passed by value.
     - A value-class **task parameter** is copied to the device and read field by field. It is
       read-only, and TC folds its fields into the kernel as constants, which is always sound for
       an object whose fields cannot change.
     - ``ValhallaExamplesTest`` (``ValhallaParams.render``); ``ValhallaParams`` on a device

Measured results
****************

Device kernels (``run.sh``), best of 5-10 runs including the output transfer:

.. list-table::
   :header-rows: 1
   :widths: 40 20 20 20

   * - Example
     - RTX 4090, CUDA
     - RTX 4090, OpenCL
     - Apple M3 Pro, Metal
   * - Mandelbrot 2048², 256 iterations, ``value record Complex``
     - 1.09 ms
     - 1.34 ms
     - 1.7-2.3 ms
   * - Mandelbrot, hand-written floats
     - 1.10 ms
     - 1.37 ms
     - 1.8 ms
   * - N-body accelerations, 16384 bodies, ``value class Vec3``
     - 2.08 ms
     - 39.2 ms
     - 2.2 ms

The value-record Mandelbrot is bit-identical to the hand-written float version and runs at the same
speed. Its output agrees with Java's to within 2 iterations on 99.9% of pixels; the remaining
difference is FMA contraction. N-body agrees with Java to a relative error of 1e-4, and the
value-object task parameter to an absolute error of 5e-6. RTX 4090 numbers: Temurin 28+26 EA,
December 2026. M3 Pro numbers: JDK 28 EA (``28-ea+21``), December 2026. The N-body example has no
hand-written counterpart, and its OpenCL time on the RTX 4090 has not been investigated yet.

Host-side cost (``bench.sh``, Temurin 28+26 EA on Linux, 4M elements, best of 8, ns and bytes
allocated per element). ``VectorFloat4.get(i)`` returns a new ``Float4`` over a new ``float[4]``, and
``HalfFloatArray.get(i)`` returns a new ``HalfFloat``:

.. list-table::
   :header-rows: 1
   :widths: 40 15 15 15 15

   * - Workload
     - inlined: ns
     - inlined: B
     - out of line: ns
     - out of line: B
   * - ``Float4``: ``VectorFloat4.get`` + ``add`` + ``dot`` (API today)
     - 1.26
     - 0
     - 8.04
     - 96
   * - ``Float4``: identity record
     - 1.24
     - 0
     - 5.50
     - 48
   * - ``Float4``: value record
     - 1.24
     - 0
     - 3.86
     - 0
   * - half: ``HalfFloatArray.get`` (API today)
     - 0.37
     - 0
     - 2.33
     - 16
   * - half: value record
     - 0.37
     - 0
     - 2.25
     - 0

When C2 inlines everything, its escape analysis removes every object, so value classes add
nothing. When the helpers are compiled out of line, identity objects are allocated, while value
objects are passed and returned as their fields (reference scalarization).

Flattened arrays (1M distinct objects, heap bytes per element). ``bench.sh`` runs with the
diagnostic flag ``-XX:+PrintFlatArrayLayout``, so the JVM itself reports which arrays it stores flat;
no JDK-internal API is used:

- ``HalfFloat[]`` (identity class): 20 B per element, not flat.
- A 16-bit value record array: flat, at 4 B per element. The JVM reports ``NULLABLE_ATOMIC_FLAT``,
  element size 4.
- 64-bit and 128-bit value record arrays: not flat (28 B and 36 B per element). JEP 401 keeps
  flattened references atomic and limits them to 64 bits, null flag included.

A GPU ``float4[]`` is a null-free, non-atomic array of 16 B elements. JDK 28 has no public way to
ask for that layout, or to see an array's layout, and JEP 401 does not aim to guarantee one. Until
null-restricted storage and the array enhancements arrive, a Java array of value objects cannot be
handed to a device without a copy, and TornadoVM keeps its ``MemorySegment``-backed arrays.

Feedback for Project Valhalla
*****************************

What compiling value classes for GPUs showed:

1. **JEP 401 semantics fit kernels exactly.** Without identity, and with final fields set in early
   construction, a value object is its fields: TC scalarizes every reference to one with no analysis
   and no fallback. The rules that needed care were nullability (refused on the host, above) and
   value classes that hold identity objects (``==`` on them is refused).
2. **Null-restricted, non-atomic 128-bit values matter.** ``float4``, ``double2`` and complex
   numbers are the basic data of GPU code. A null-free, non-atomic ``Float4[]`` stored flat in
   16-byte elements would have the layout of a device ``float4[]``, and could go to a device without
   being copied element by element. JDK 28 has no public way to ask for that layout (above).
3. **Layout access for flat arrays.** Even with flat arrays, a GPU runtime needs their layout
   (element size, field offsets, where the null flags are), or a ``MemorySegment`` view of them, to
   move them without copying. Today that is only in JDK internals.
4. **Tools compiled for older releases** detect value classes from raw ``ACC_IDENTITY`` bits, or
   by calling ``Class.isValue()`` reflectively, because ``AccessFlag.IDENTITY`` and
   ``Class.isValue()`` are preview APIs. This works; it is a data point, not a problem.

Limitations and next steps
**************************

- Abstract value superclasses (with the concrete class known at compile time) are not supported
  yet.
- ``static final`` value-object constants are not read into kernels yet.
- TornadoVM binds task arguments once. A value object cannot be changed, so a new value means a new
  task graph. An API to replace a bound argument would fit value objects better.
- TornadoVM's own vector types and ``HalfFloat`` stay identity classes: value-class versions would
  break their setters, in-out parameters and ``getArray()``.
