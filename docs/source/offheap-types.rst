Use TornadoVM Data Types
==================================
Starting from v1.0, TornadoVM is providing its custom off-heap data types. Below is a list of the new types, with an arrow pointing from the on-heap primitive array types to their off-heap equivalent.

* ``int[]`` -> ``IntArray``
* ``float[]`` -> ``FloatArray``
* ``double[]`` -> ``DoubleArray``
* ``long[]`` -> ``LongArray``
* ``char[]`` -> ``CharArray``
* ``short[]`` -> ``ShortArray``
* ``byte[]`` -> ``ByteArray``

The existing Matrix and Vector collection types that TornadoVM offers (e.g., ``VectorFloat``, ``Matrix2DDouble``, etc.)  have been refactored to use internally these off-heap data types instead of primitive arrays.

1. Off-heap Data Types
-------------------------
The new off-heap types encapsulate a `Memory Segment <https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/foreign/MemorySegment.html>`_, a contiguous region of memory outside the Java heap. To allocate off-heap memory using the TornadoVM API, each type offers a constructor with one argument that indicates the number of elements that the Memory Segment will contain.

E.g.:

.. code:: java

   // allocate an off-heap memory segment that will contain 16 int values
   IntArray intArray = new IntArray(16);

Additionally, developers can create an instance of a TornadoVM native array by invoking factory methods for different data representations. In the following examples we will demonstrate the API functions for the ``FloatArray`` type, but the same methods apply for all support native array types. 

.. code:: java

   // from on-heap array to TornadoVM native array
   public static FloatArray fromArray(float[] values);
   // from individual items to TornadoVM native array
   public static FloatArray fromElements(float... values);
   // from Memory Segment to TornadoVM native array (copies the segment)
   public static FloatArray fromSegment(MemorySegment segment);
   // over a Memory Segment, without copying it (see "Memory layout" below)
   public static FloatArray wrap(MemorySegment segment);

The main methods that the off-heap types expose to manage the Memory Segment of each type are presented in the list below. 

.. code:: java

   public MemorySegment getSegment() // returns the memory segment that holds the elements
   public void set(int index, float value) // sets a value at a specific index
      E.g.:
          FloatArray floatArray = new FloatArray(16);
          floatArray.set(0, 10.0f); // at index 0 the value is 10.0f
   public float get(int index) // returns the value of a specific index
      E.g.:
          FloatArray floatArray = FloatArray.fromArray(new float[] {2.0f, 1.0f, 2.0f, 5.0f});
          float floatValue = floatArray.get(3); // returns 5.0f
   public void clear() // sets the values of the segment to 0
      E.g.:
          FloatArray floatArray = new FloatArray(1024);
          floatArray.clear(); // the floatArray contains 1024 zeros
   public void init(float value) // initializes the segment with a specific value
      E.g.:
   	  FloatArray floatArray = new FloatArray(1024);
          floatArray.init(1.0f); // the floatArray contains 1024 ones
   public int getSize() // returns the number of elements in the segment
      E.g.:
          FloatArray floatArray = new FloatArray(16);
          int size = floatArray.getSize(); // returns 16
   public float[] toHeapArray(); // Converts the data from off-heap to on-heap
   public long getNumBytesOfSegment(); // Returns the number of bytes the underlying Memory Segment occupies: the number of elements times the element size

**NOTE:** The methods ``init()`` and ``clear()`` are essential because, contrary to their counterpart primitive arrays which are initialized by default with 0, the new types contain garbage values when first created.

Memory layout
~~~~~~~~~~~~~

The Memory Segment of a native array holds its elements and nothing else: element 0 is at byte 0, and the segment is ``getSize() * getElementSize()`` bytes long.
The length is not stored in the segment. The same layout is used on the device, so a pointer to a TornadoVM buffer is a pointer to element 0, whether it is handed to a native library or to a prebuilt kernel.
Arrays that TornadoVM allocates are aligned to 16 bytes.

``wrap(segment)`` creates an array over memory that the caller owns, such as a memory-mapped file or a buffer from a native library, without copying it.
Nothing is written to the segment: element 0 is its byte 0, and the array's length is the segment's size in elements.
The segment must be native, its address must be aligned to the element size, and its size must be a whole number of elements; ``wrap`` throws an ``IllegalArgumentException`` otherwise.
The segment may be read-only, e.g., a file mapped with ``FileChannel.MapMode.READ_ONLY``: tasks can read the array, on the device or in place with ``consumeFromUnifiedMemory``.
A copy back from the device writes to the segment, so ``transferToHost`` throws a ``TornadoRuntimeException`` for a read-only array; map the file with ``PRIVATE`` (or ``READ_WRITE``) for that.
The array and the segment share their storage, so the segment must stay alive as long as the array is used.

.. code:: java

   MemorySegment segment = arena.allocate(1024 * Float.BYTES, Float.BYTES);
   FloatArray array = FloatArray.wrap(segment); // 1024 elements, backed by segment

Migrating from the array header
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

Native arrays used to start with a 16-byte header (24 bytes with uncompressed oops) that held the length, on the host and on the device.
That header is gone. Code that knew about it changes as follows:

* ``fromSegmentShallow(segment)`` is replaced by ``wrap(segment)``. The segment holds the elements only, with no header in front of them, and ``wrap`` writes nothing to it (``fromSegmentShallow`` wrote the length into its first bytes).
* ``getSegmentWithHeader()`` and ``getNumBytesOfSegmentWithHeader()`` are removed: use ``getSegment()`` and ``getNumBytesOfSegment()``. The collection, matrix, image and volume types lose ``getSegmentWithHeader()`` and ``getNumBytesWithHeader()``: use ``getSegment()`` and ``getNumBytes()``.
* ``TornadoNativeArray.ARRAY_HEADER`` is removed. An offset computed with it is now 0.
* ``TornadoMemorySegment(long segmentByteSize, long numElements)`` becomes ``TornadoMemorySegment(long segmentByteSize)``, and its ``get*AtIndex`` and ``setAtIndex`` methods lose their ``baseIndex`` argument: indices count from the start of the segment.
* ``-Dtornado.panama.objectHeader`` is ignored, with a warning. ``-Dtornado.cuda.payloadAlignment`` and ``-Dtornado.hip.payloadAlignment`` are removed: device buffers start at the allocation, which CUDA and HIP align to 256 bytes.
* Prebuilt kernels receive a pointer to element 0 of each array: remove the ``+ 16`` (or ``+ 24``) from their address arithmetic, and keep a single kernel file for compressed and uncompressed oops. The length is not in device memory any more; pass it as a scalar argument if the kernel needs it.
* A kernel from ``tc emit`` whose array lengths do not fold declares them as trailing ``long`` parameters named ``<array>_len``, and ``tc emit`` prints a note when it does. Pass them after the kernel's own arguments when you run it as a prebuilt task, or give the lengths with ``--arg name=length`` so that they fold.
* Native libraries called through library tasks receive a pointer to element 0, as before.

Kernels compiled by TornadoVM need no change: ``getSize()`` and ``.length`` keep working on the device.

Arrays with more than ``Integer.MAX_VALUE`` elements
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

Every native array type can hold more than ``Integer.MAX_VALUE`` (2^31 - 1) elements, e.g., a ``HalfFloatArray`` of 10 billion elements (20 GB).
Such arrays are created with the ``long`` constructor and accessed with the ``long`` overloads, on the host and inside kernels:

.. code:: java

   public FloatArray(long numberOfElements) // allocates an array that can exceed Integer.MAX_VALUE elements
   public void set(long index, float value)
   public float get(long index)
   public long getSizeLong() // returns the number of elements as a long
   public FloatArray slice(long offset, long length)

``getSize()`` keeps returning an ``int``. On the host it throws an ``IllegalStateException`` for arrays whose size does not fit in an ``int``; use ``getSizeLong()`` for those.
``toHeapArray()`` also requires the size to fit in a Java array.

Thread indices (e.g., ``KernelContext.globalIdx``) are ``int``, so a kernel that reaches elements beyond ``Integer.MAX_VALUE`` builds a ``long`` index from them:

.. code:: java

   public static void scaleRows(KernelContext context, HalfFloatArray data, int rowLength) {
       int row = context.globalIdx;
       long start = (long) row * rowLength;
       if (start < data.getSizeLong()) {
           for (int j = 0; j < rowLength; j++) {
               data.set(start + j, HalfFloat.mult(data.get(start + j), new HalfFloat(0.5f)));
           }
       }
   }

The device must allow an allocation of the array's size (e.g., ``CL_DEVICE_MAX_MEM_ALLOC_SIZE`` on OpenCL), and the TornadoVM device heap must be large enough, which can be set with ``-Dtornado.device.memory=<size>``.

2. Example: Migrating from On-heap to Off-heap Data Types
-------------------------------------------------------------------

Below is an example of a TornadoVM program that uses primitive arrays:

.. code:: java

    public static void main(String[] args) {
        int[] input = new int[numElements];

        Arrays.fill(input, 10);

        TaskGraph taskGraph = new TaskGraph("s0")
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, input)
                .task("t", Example::add, input, 1)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, input);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        TornadoExecutionPlan executor = new TornadoExecutor(immutableTaskGraph);
        executor.execute();
    }

    public static void add(int[] input, int value) {
        for (@Parallel int i = 0; i < input.length; i++) {
            input[i] = input[i] + value;
        }
    }

Here is how the code above would need to be transformed to use the new data types (the changes are highlighted):

.. code-block:: java
   :emphasize-lines: 2,4,16,18

    public static void main(String[] args) {
        IntArray input = new IntArray(numElements); // create a new off heap segment of int values

        input.init(10); // initialize all the values of the input to be 10

        TaskGraph taskGraph = new TaskGraph("s0")
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, input)
                .task("t", Example::add, input, 1)
                .transferToHost(DataTransferMode.EVERY_EXECUTION, input);

        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        TornadoExecutionPlan executor = new TornadoExecutor(immutableTaskGraph);
        executor.execute();
    }

    public static void acc(IntArray input, int value) { // Pass the IntArray as a parameter
        for (@Parallel int i = 0; i < input.getSize(); i++) {
            input.set(i, input.get(i) + value);  // Use the set and get functions access data
        }
    }
