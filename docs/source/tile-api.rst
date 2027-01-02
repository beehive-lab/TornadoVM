.. _tile_api:

CUDA Tile Programming (TileContext)
###################################

TornadoVM can compile a task through **NVIDIA CUDA Tile** instead of the SIMT path. A tile kernel
describes what *one tile block* does over tiles of a tensor, and the tile compiler decides how many
threads back it, which tensor-core instruction to issue, and how tiles move through shared memory.
Nothing in the API names a thread, a warp or a fragment.

This path is CUDA-only and additive: a tile task shares a ``TaskGraph``, a stream and its device
buffers with ordinary JIT tasks and with native library tasks.

Requirements
************

.. list-table::
   :widths: 30 70
   :header-rows: 0

   * - CUDA Toolkit
     - **13.3 or newer** for the CUDA Tile C++ surface. A userspace install is enough:
       ``pip install --user 'cuda-tile[tileiras]'``, then point ``-Dtornado.cuda.nvcc`` at it if the
       system CUDA is older.
   * - Driver
     - **R580 or newer** to load a CUDA 13 cubin.
   * - GPU
     - Compute capability **8.0 or newer**.

Below any of these, a tile task fails with ``TornadoDeviceTileNotSupported`` naming the missing
requirement, and the unit tests report ``[UNSUPPORTED]`` rather than failing.

``TileContext`` in one example
******************************

A task is a tile task when its kernel method takes a ``TileContext`` as its first parameter, in the
same way a leading ``KernelContext`` selects the kernel-parallel API.

.. code-block:: java

    public static void gemm(TileContext tc, HalfFloatArray a, HalfFloatArray b, FloatArray c,
                            int m, int n, int k) {
        PartitionView av = tc.partition(tc.view(a, m, k), 64, 32);
        PartitionView bv = tc.partition(tc.view(b, k, n), 32, 64);
        PartitionView cv = tc.partition(tc.view(c, m, n), 64, 64);

        Tile acc = tc.zeros(DType.F32, 64, 64);
        for (int step = 0; step < k / 32; step++) {
            acc = tc.mma(av.load(tc.bidX(), step), bv.load(step, tc.bidY()), acc);
        }
        cv.store(acc, tc.bidX(), tc.bidY());
    }

    // The worker grid counts TILE BLOCKS, not threads.
    WorkerGrid2D worker = new WorkerGrid2D(M / 64, N / 64);
    GridScheduler grid = new GridScheduler("s0.gemm", worker);

    TaskGraph graph = new TaskGraph("s0")
        .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b)
        .task("gemm", Gemm::gemm, new TileContext(), a, b, c, M, N, K)
        .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

    try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
        plan.withGridScheduler(grid).execute();
    }

Three rules
***********

1. **Tile shapes are compile-time constants and powers of two.** A shape is part of the kernel's
   type, so a differently shaped variant is a differently compiled kernel. Passing a shape as a
   method parameter is rejected at sketch time with a message naming the argument. Write a literal
   or a ``static final int``, and note that a constant passed into a helper does *not* count,
   because inlining happens after parsing.
2. **Extents are not constrained.** Views take runtime extents, so the problem size does not
   specialise the kernel; only the tile shape does.
3. **The worker grid counts tile blocks** and the block is pinned to ``1x1x1`` by
   ``CUDATileScheduler``. Do not set local work yourself.

API reference
*************

Every operation below is a real method on ``TileContext`` or ``PartitionView``, and every one has
a JVM implementation as well as a lowering, so a tile kernel also runs as ordinary Java. The JVM
implementation rounds or wraps each result to the element type, as the device does. With the default
settings, however, the device compiler may fuse a multiplication and an addition, and the last bits of
``F32`` and ``F64`` results can then differ from the JVM. ``-Dtornado.enable.fma=false`` turns this off.

That dual life is worth knowing when a test passes unexpectedly. If a tile kernel fails to
compile and ``tornado.recover.bailout`` is enabled, the task quietly runs the JVM implementation
on the host and produces the right answer, so nothing fails. That option is **off by default**,
and ``tornado-test`` sets ``-Dtornado.recover.bailout=False`` explicitly as well; if you turn it
back on, confirm with ``--printKernel`` that a kernel was generated at all.

Block indices
=============

.. list-table::
   :widths: 34 26 40
   :header-rows: 1

   * - Java
     - CUDA Tile C++
     - Notes
   * - ``bidX() bidY() bidZ()``
     - ``ct::bid().x/.y/.z``
     - index of this tile block
   * - ``numBlocksX() numBlocksY() numBlocksZ()``
     - ``ct::num_blocks().x/.y/.z``
     - grid size; what a persistent kernel strides by

``setBlockIndex`` and ``setBlockCount`` exist for the JVM path only - they let a plain Java caller
place a kernel invocation when running it as ordinary code, and have no device meaning.

Views, partitions and memory
============================

.. list-table::
   :widths: 34 26 40
   :header-rows: 1

   * - Java
     - CUDA Tile C++
     - Notes
   * - ``view(array, extents...)``
     - ``ct::tensor_span``
     - 1, 2 or 3 extents; extents may be runtime values
   * - ``viewStrided(array, elementOffset, rows, columns, rowStride)``
     - ``ct::tensor_span`` with ``ct::layout_strided_mapping``
     - a row pitch and a starting offset instead of a contiguous view; extents and stride stay
       runtime values. See *Interleaved layouts* below
   * - ``viewStrided(byteArray, dtype, offset, rows, columns, stride)``
     - ``ct::tensor_span`` over a ``reinterpret_cast``
     - a raw ``ByteArray`` read at a chosen element type (``S8`` or ``F16``), so one packed
       buffer can be viewed as more than one type. Offsets and strides are in units of that type
   * - ``view(byteArray, extents...)``
     - ``ct::tensor_span``
     - the same buffer as plain signed bytes
   * - ``view(fp8Array, format, extents...)``
     - ``ct::tensor_span``
     - fp8 only: the format (``FP8_E4M3`` or ``FP8_E5M2``) is an argument, because the buffer
       carries both accessors and no record of which it holds. Rank 1 and 2
   * - ``partition(view, tile...)``
     - ``ct::partition_view``
     - 1, 2 or 3 tile extents, each a power-of-two constant
   * - ``load(blocks...)``
     - ``view.load(...)``
     - rank 1, 2 or 3; caller guarantees in bounds
   * - ``loadMasked(blocks...)``
     - ``view.load_masked(...)``
     - zero-pads a partial tile
   * - ``store(tile, blocks...)``
     - ``view.store(...)``
     - rank 1, 2 or 3
   * - ``storeMasked(tile, blocks...)``
     - ``view.store_masked(...)``
     - writes only the in-bounds elements
   * - ``atomicLoad`` / ``atomicStore``
     - ``view.atomic_load`` / ``view.atomic_store``
     - the read and write halves of an atomic protocol, as opposed to a plain load or store
   * - ``atomicAdd`` ``atomicSub`` ``atomicMin`` ``atomicMax`` ``atomicAnd`` ``atomicOr``
       ``atomicXor`` ``atomicExchange``
     - ``ct::atomic_add`` etc. over a pointer tile
     - rank 1 and 2; relaxed order, device scope. Element types are CUDA Tile's rule and are
       checked at compile time: add/sub take F16/F32/F64/S32, exchange excludes fp16, and
       min/max/and/or/xor are integer only. See *Atomic accumulation*

The buffer types a view accepts, and the element type each maps to, are listed under
*Element types* below.

Creating tiles
==============

.. list-table::
   :widths: 34 26 40
   :header-rows: 1

   * - Java
     - CUDA Tile C++
     - Notes
   * - ``zeros(dtype, shape...)``
     - ``ct::zeros``
     - rank 1 or 2
   * - ``ones(dtype, shape...)``
     - ``ct::ones``
     - rank 1 or 2
   * - ``full(dtype, value, shape...)``
     - ``ct::full``
     - the fill value must be a compile-time constant: it is emitted into the source
   * - ``iota(dtype, shape...)``
     - ``ct::iota``
     - 0, 1, 2, ... in row-major order. The rank-2 forms ``(rows, 1)`` and ``(1, cols)`` are the
       index tiles a mask is built from

Elementwise arithmetic
======================

.. list-table::
   :widths: 34 26 40
   :header-rows: 1

   * - Java
     - CUDA Tile C++
     - Notes
   * - ``add sub mul div``
     - ``+ - * /``
     - broadcasting: a dimension of extent 1 stretches
   * - ``maximum(a, b)`` / ``minimum(a, b)``
     - ``ct::max`` / ``ct::min``
     - two operands, elementwise - not reductions
   * - ``scale(tile, s)``
     - ``tile * (E) s``
     - no named function in CUDA Tile. ``s`` may be a runtime value, unlike a ``full`` fill
   * - ``fma(a, b, c)``
     - ``ct::fma``
     - elementwise, unlike ``mma``

Comparisons, masks and select
=============================

.. list-table::
   :widths: 34 26 40
   :header-rows: 1

   * - Java
     - CUDA Tile C++
     - Notes
   * - ``lessThan lessOrEqual greaterThan greaterOrEqual equalTo notEqualTo``
     - ``< <= > >= == !=``
     - each takes ``(Tile, Tile)`` or ``(Tile, double)``. The result is a ``DType.PRED`` tile
   * - ``logicalAnd(m1, m2)`` / ``logicalOr(m1, m2)``
     - ``m1 & m2`` / ``m1 | m2``
     - combines two predicate tiles; non-predicate operands are rejected at compile time
   * - ``logicalNot(mask)``
     - ``!mask``
     - a prefix operator, not a named function
   * - ``isNaN(tile)`` / ``isInfinite(tile)``
     - ``ct::isnan`` / ``ct::isinf``
     - produce predicate tiles, so they feed ``select`` like a comparison
   * - ``allOf(mask, axis)`` / ``anyOf(mask, axis)``
     - ``ct::all_of`` / ``ct::any_of``
     - reduce a predicate tile to a predicate tile
   * - ``select(mask, whenTrue, whenFalse)``
     - ``ct::select``
     - the only consumer of a predicate tile

The scalar form is not a convenience. A mask usually compares against a runtime extent or block
offset, and the tile-to-tile form would need a ``full(...)`` whose fill value has to fold.

Math
====

.. list-table::
   :widths: 34 26 40
   :header-rows: 1

   * - Java
     - CUDA Tile C++
     - Notes
   * - ``exp exp2 log log2``
     - ``ct::exp ct::exp2 ct::log ct::log2``
     - ``exp2``/``log2`` are the cheaper pair, and what NVIDIA's own softmax kernels use
   * - ``sqrt rsqrt tanh sin cos tan sinh cosh abs floor ceil``
     - ``ct::sqrt`` ...
     - elementwise, shape preserved
   * - ``atan2(y, x)`` ``pow`` ``remainder``
     - ``ct::atan2`` ``ct::pow`` ``ct::remainder``
     - two operands, elementwise. ``remainder`` truncates towards zero, like Java's ``%`` and C's
       ``fmod``, not like C's IEEE ``remainder``
   * - ``floorDiv`` ``ceilDiv`` ``mulhi``
     - ``ct::floordiv`` ``ct::ceildiv`` ``ct::mulhi``
     - **integer tiles only** - the builtins take ``integral_tile`` operands, so calling these on
       an F32 tile is a compile-time error. ``mulhi`` returns the *unsigned* high half even on a
       signed ``S32`` tile: for ``-1171259281 * -1170105035`` it gives ``-2022270762``, where the
       signed high half would be ``319093554``. That is CUDA Tile's own behaviour, confirmed
       against a hand-written tile kernel, and the JVM fallback matches it so host and device
       runs agree
   * - ``bitwiseAnd`` ``bitwiseOr`` ``bitwiseXor`` ``bitwiseNot`` ``shiftLeft`` ``shiftRight``
     - ``& | ^ ~ << >>``
     - integer tiles. A shift uses the low five bits of its count, like Java's ``<<`` and ``>>``

Integer ``add``, ``sub``, ``mul``, ``scale``, ``abs``, ``fma``, ``sum``, ``prod`` and the prefix scans wrap on
overflow, as in Java. Signed overflow is undefined in CUDA Tile C++, so the generated code computes them on
unsigned tiles. ``maximum``, ``minimum`` and the ``max`` and ``min`` reductions return NaN when an operand is
NaN, like ``Math.max``.

Reductions
==========

.. list-table::
   :widths: 34 26 40
   :header-rows: 1

   * - Java
     - CUDA Tile C++
     - Notes
   * - ``sum(tile, axis)``
     - ``ct::sum``
     - rank-2 tiles, axis 0 or 1
   * - ``max(tile, axis)`` / ``min(tile, axis)``
     - ``ct::reduce_max`` / ``ct::reduce_min``
     - note the spelling: ``ct::max`` is the elementwise form
   * - ``prod(tile, axis)``
     - ``ct::prod``
     - a product leaves the range of a narrow element type quickly; ``TestTileMasking`` keeps its
       inputs near one for that reason
   * - ``reduceBitAnd`` ``reduceBitOr`` ``reduceBitXor``
     - ``ct::reduce_bitand`` ``ct::reduce_bitor`` ``ct::reduce_bitxor``
     - integer tiles only. Useful for collapsing a packed mask or a set of flags along an axis
       without unpacking it first

A reduction keeps the reduced dimension, so the result broadcasts back against the tile it came
from. It cannot be stored into the view it came from, though: a ``32x1`` tile against a
``32x32`` partition view is refused by CUDA Tile's ``same_shape`` constraint. Reduce, use the
result, and store a tile of the view's own shape.

Scans
=====

.. list-table::
   :widths: 34 26 40
   :header-rows: 1

   * - Java
     - CUDA Tile C++
     - Notes
   * - ``prefixSum(tile, axis)``
     - ``ct::partial_sum``
     - inclusive prefix sum along the axis; the result has the tile's own shape, unlike a
       reduction
   * - ``prefixProduct(tile, axis)``
     - ``ct::partial_prod``
     - inclusive prefix product; the same range caveat as ``prod`` applies, sooner

A scan is shape preserving, so unlike a reduction its result *can* be stored straight back into
the partition view it was loaded from. That is what makes running offsets - a segment layout, a
ragged row start, a cumulative distribution to sample from - expressible without a second pass.

Matrix multiply
===============

.. list-table::
   :widths: 34 26 40
   :header-rows: 1

   * - Java
     - CUDA Tile C++
     - Notes
   * - ``mma(a, b, acc)``
     - ``ct::mma``
     - ``a * b + acc``. Tensor cores; the instruction is the tile compiler's choice. Operand and
       accumulator types are validated against the ``mmaf``/``mmai`` tables
   * - ``matmul(a, b)``
     - ``ct::matmul``
     - ``a * b`` with no accumulator. A distinct builtin, not ``mma`` against a zero tile: the
       result's element type is inferred from the operands rather than taken from an accumulator,
       so fp16 operands give an fp16 result where ``mma`` into an fp32 accumulator gives fp32.
       The mapping is CUDA Tile's own - 8-bit integers widen to ``S32``, fp8 and fp16 give
       ``F16``, tf32/bf16/fp32 give ``F32``, fp64 gives ``F64``. Use ``mma`` whenever you want to
       choose the accumulator width, which a multi-step K loop always does

Shape and type
==============

.. list-table::
   :widths: 34 26 40
   :header-rows: 1

   * - Java
     - CUDA Tile C++
     - Notes
   * - ``broadcast(tile, shape...)``
     - ``ct::broadcast``
     - stretches dimensions of extent 1; rank 1 or 2
   * - ``reshape(tile, shape...)``
     - ``ct::reshape``
     - same element count, row-major; rank 1, 2 or 3, and the only way to change rank
   * - ``extract(tile, shape..., blocks...)``
     - ``ct::extract``
     - a sub-tile, indexed in **sub-tile units** like a view addresses blocks; rank 1 or 2
   * - ``transpose(tile)``
     - ``ct::transpose``
     - rank 2
   * - ``concat(a, b, axis)``
     - ``ct::cat``
     - joins two tiles along one axis; the other dimension must match
   * - ``bitcast(tile, dtype)``
     - ``ct::element_bitcast``
     - reinterprets the bits without converting; same width only
   * - ``cast(tile, dtype)``
     - ``ct::element_cast<E>``
     - any scalar pair, narrowing included. There is no ``ct::cast``. Float to integer truncates
       towards zero, like a C cast, rather than rounding to nearest

Control flow
============

.. list-table::
   :widths: 34 26 40
   :header-rows: 1

   * - Java
     - CUDA Tile C++
     - Notes
   * - a counted ``for`` loop
     - ``ct::irange``
     - write an ordinary loop; no iterator API, which would allocate
   * - ``if`` on a scalar
     - ``if``
     - per-element conditions are ``select``, not control flow

Query methods
=============

``Tile`` exposes ``getDType``, ``getRank``, ``getDimension`` and ``getElement`` (JVM path only, for
tests and host debugging); ``TensorView`` exposes ``getDType``, ``getRank``, ``getExtent``,
and ``getElementOffset``/``getRowStride`` for a strided view;
``PartitionView`` adds ``getTileDimension`` and ``getBlockCount``.

Rank support at a glance
========================

Rank coverage is deliberately uneven: ranks 3 and 4 exist for *addressing* (a batch or head dimension, or a
3-D complex volume ``(d0, d1, d2, 2)`` for the MathDx FFTs), and arithmetic stays rank 2.

.. list-table::
   :widths: 50 50
   :header-rows: 1

   * - Ranks
     - Operations
   * - 1, 2, 3, 4
     - ``view`` (except fp8 and ``ByteArray``), ``partition``, ``load``, ``loadMasked``, ``store``,
       ``storeMasked``, ``reshape``, ``extract``, ``concat``
   * - 1, 2
     - ``zeros``, ``full``, ``iota``, ``atomicAdd``, ``broadcast``, fp8 ``view``
   * - 2 only
     - ``mma``, ``sum``, ``max``, ``min``, ``prod``, ``transpose``
   * - any
     - the elementwise operations, the comparisons, ``select``, ``scale``, ``cast``, the math
       functions

Launch hints
************

A kernel asks for hints with ``tc.hintWorkerWarps(n)`` (``num_worker_warps_per_cta``) and
``tc.hintOccupancy(n)`` (``occupancy``), with constant arguments, anywhere in the kernel. In addition,
``-Dtornado.cuda.tile.hints=occupancy=2,num_cta_in_cga=1`` applies hints to every generated tile kernel, for keys
the kernel does not set itself. Both become one ``[[using cutile : hint(0, ...)]]`` attribute on the
kernel (``extern "C" [[using cutile : hint(0, num_worker_warps_per_cta = 8)]] __tile_global__ ...``).
The keys are CUDA Tile's own; ``hint(0, ...)`` applies to all architectures.

The hint reaches the tile compiler and changes its resource decisions. Measured on sm_89 for the
FP16 GEMM of ``demos/22`` at ``n = 1024``:

.. list-table::
   :header-rows: 1

   * - Hint
     - Registers / shared
     - Kernel time
   * - none (compiler's choice)
     - 110 / 36 KB
     - 65.3 us
   * - ``occupancy=2``
     - 110 / 36 KB
     - 63.2 us (-2.9%, reproducible over three runs)
   * - ``occupancy=4``
     - 125 / 20 KB
     - 132.5 us (2.0x slower)
   * - ``occupancy=8``
     - 64 / 8 KB
     - 459.5 us (7.0x slower)

**Nothing derives hints automatically, and this is why.** The compiler's default is already
close to the best of these, and forcing occupancy up costs 2x to 7x: a heuristic that maximised
occupancy would be actively harmful at this shape. Deriving hints from the shapes a JIT knows is
still the most promising thing this integration could do that a hand-written kernel cannot, but
it needs a model of the tradeoff rather than a rule of thumb.

One caveat, verified against 13.3.73: **hint keys are not validated**. An invented key and an
absurd value both compile silently and do nothing, so a hint that appears to have no effect may
simply not exist.

The ``occupancy`` hint only acts on a straight-line k-loop; on a rolled loop the hinted and plain
kernels compile identically (see the next section).

K-loop unrolling
****************

Tile kernels compiled by TornadoVM's TC compiler keep every loop that loads or
multiplies tiles rolled by default, on every architecture and for every tile shape: not only
GEMM k-loops, but any loop whose body contains a ``load`` or an ``mma``. Element loops (scalar
``get``/``set`` over a constant count) still unroll. A rolled 64-step k-loop of a 1024 GEMM with
64x64x16 tiles ran in 191 µs where the unrolled one took 386 µs (RTX 4090), and the unrolled form
took nvcc about 7 s to compile. ``-Dtornado.cuda.tile.unroll.k.loop=true`` unrolls these loops
again; straight-line k-loops can be faster for 128x128x64 tiles on compute capability 8.x. The
flag is read at each compilation.

Rank
****

``view`` and ``partition`` take one, two or three extents. Rank 3 is for *addressing*: a batch or
head dimension becomes a block index instead of arithmetic folded into the row index.

Arithmetic stays rank 2 - ``mma``, the reductions and ``transpose`` are rank-2 operations - so a
rank-3 load is reshaped before it is used:

.. code-block:: java

    PartitionView aView = tc.partition(tc.view(a, batch, m, k), 1, TILE, TILE);
    Tile left = tc.reshape(aView.load(batchIndex, rowBlock, step), TILE, TILE);
    acc = tc.mma(left, right, acc);

That is the same shape as NVIDIA's own kernels, which load a rank-4 tile from a ``[B, H, S, D]``
view and reshape it before the first multiply.

View extents may be runtime values; tile extents may not, because a tile shape is part of the
kernel's type. So ``tc.view(in, batch, rows, WIDTH)`` is fine with ``batch`` and ``rows`` as
parameters, while the ``WIDTH`` passed to ``partition`` has to be a literal or a
``static final int``.

Interleaved layouts
*******************

``viewStrided`` gives a view a row pitch and a starting offset, so an interleaved format can be
read in place rather than being split into separate arrays first.

The case this exists for is a GGUF Q4_0 block: ``[fp16 scale][16 nibble bytes]``, 18 bytes,
repeated. That is a record with fields of two different widths, so reading it means viewing the
same allocation twice, once per field type. A ``ByteArray`` is an untyped buffer, so the view
takes the element type as an argument:

.. code-block:: java

    // scales: one fp16 per 18 bytes, i.e. every ninth half. Offsets and strides are in units
    // of the element type, so this pitch is 9 halves and the nibble pitch below is 18 bytes.
    PartitionView scaleView = tc.partition(
            tc.viewStrided(raw, DType.F16, 0, blocks, 1, 9), BLOCKS, 1);
    // nibbles: 16 usable bytes of every 18, starting at byte 2, out of the same buffer
    PartitionView nibbleView = tc.partition(
            tc.viewStrided(raw, DType.S8, 2, blocks, 16, 18), BLOCKS, 16);

Both lower to a ``ct::tensor_span`` carrying a ``ct::layout_strided_mapping`` whose extents and
strides are dynamic, which is the form a JIT emits, over a ``reinterpret_cast`` of the one
pointer — exactly what a hand-written CUDA Tile kernel does for the same record:

.. code-block:: cpp

    auto tview_2 = ct::partition_view{ct::tensor_span{(reinterpret_cast<__half *>(ul_0 + 16) + 0), ...
    auto tview_3 = ct::partition_view{ct::tensor_span{(reinterpret_cast<signed char *>(ul_0 + 16) + 2), ...

Nothing in the API knows what the record means: the unpacking is ordinary tile arithmetic over
the two views — mask to the byte's width (an ``S8`` read sign-extends), shift out the high field,
``concat`` the two halves, then centre and scale. ``TestTileRawBuffers`` does exactly that and
checks every decoded value; ``TestTileStridedViews`` covers the same layout split across two
typed arrays, which also still works.

Note that a strided view is **not** marked ``assume_aligned``: its rows are not 16-byte aligned
in general, and telling the tile compiler otherwise would be a lie it would act on. A contiguous
view still carries the hint.

Atomic accumulation
*******************

``view.atomicAdd(tile, blockIndices...)`` accumulates a tile into the view so that every
concurrent tile block's contribution survives. It is what lets a split-K matmul finish in one
kernel instead of writing per-split partials and reducing them in a second pass.

CUDA Tile has no atomic read-modify-write on a ``partition_view``: the view offers only
``atomic_load`` and ``atomic_store``, while ``ct::atomic_add`` takes a **tile of pointers**. The
code generator therefore computes that pointer tile from the view's base pointer and extents.
Rank 2 needs the row and column index within the tile separately, and neither ``/`` nor ``%`` is
defined on a tile, so the indices come from two ``iota`` tiles broadcast to the tile shape.

The order is ``memory_order_relaxed`` and the scope is ``thread_scope_device``: an accumulator
in device memory needs each element's update to be atomic, not ordered against the others.
Observed lowering on sm_89: ``ATOMG.E.ADD.F32.FTZ.RN.STRONG.GPU`` - device scope matters, since
the default system scope emits the more expensive ``.SYS`` form.

Element types
*************

``DType`` names ``F16``, ``BF16``, ``F32``, ``F64``, ``TF32``, ``FP8_E4M3``, ``FP8_E5M2``,
``S8``, ``S32`` and the comparison-only ``PRED``. Buffers that can be viewed:
``FloatArray``, ``HalfFloatArray``, ``BFloat16Array``, ``IntArray``, ``Int8Array``,
``DoubleArray`` and ``FP8Array`` (whose view takes the format as an argument).

FP8 elementwise arithmetic, math functions, reductions and scans compute in ``F32``:
CUDA Tile C++ provides no direct arithmetic overloads for FP8 tiles. Each operation converts
its result back to the original FP8 format, preserving the API's tile type and rounding at
each operation boundary, not only when stored. Reductions and scans use FP32 intermediates
and convert their final outputs to FP8. To retain FP32 results across several operations,
explicitly cast the input tile to ``F32`` first. ``scale`` still converts its scalar to the
tile's element type before multiplication. Loads, stores, casts and shape operations keep
their existing types; ``mma`` and ``matmul`` retain their existing accumulation rules.

An ``mma`` validates its operand and accumulator pair against the CUDA Tile ``mmaf``/``mmai``
tables, where the accumulator type must equal the result type. Observed lowerings on Ada
(sm_89): fp16 operands with an fp32 accumulator give ``HMMA.16816.F32``, int8 operands with an
int32 accumulator give ``IMMA.16832.S8.S8.SAT``, and fp64 gives scalar ``DADD``/``DMUL``
because Ada has no fp64 tensor core.

Mixing tile tasks with everything else
**************************************

A tile kernel is an ordinary module launch on the execution plan's stream, so it composes without
any extra synchronisation:

.. code-block:: java

    TaskGraph graph = new TaskGraph("chain")
        .transferToDevice(DataTransferMode.EVERY_EXECUTION, input, matrix)
        .task("scale", Chain::scale, input, scaled, 3.0f)                       // JIT SIMT
        .task("tile",  Chain::tileDouble, new TileContext(), scaled, doubled, N) // CUDA Tile
        .libraryTask("gemv", CuBlas::cublasSgemv, /* ... */)                     // native cuBLAS
        .task("bias",  Chain::bias, projected, result, 0.25f)                    // JIT SIMT
        .transferToHost(DataTransferMode.EVERY_EXECUTION, result);

The intermediates never leave the device. ``withCUDAGraph()`` captures the whole pipeline into one
CUDA graph, tile task included, and ``withIntraPlanConcurrency()`` works as usual.

Gather, scatter and scalar operands
***********************************

A partition load reads whole tiles at block coordinates. ``gather`` and ``scatter`` instead
address single elements: each takes one ``S32`` index tile per view axis, and the index tiles
(and a mask) broadcast against each other. They lower to CUDA Tile's pointer-tile
``ct::load``/``ct::load_masked``/``ct::store``/``ct::store_masked`` over
``base + rows * pitch + columns``, for plain and strided views. The element offset
``rows * pitch + columns`` is computed in 32-bit ``int``, so a gather or scatter can address at
most 2^31 - 1 elements past the view's start; a larger array (a big embedding table, say) needs
several views, each starting at an offset within that range.

.. code-block:: java

   // out[i] = in[n - 1 - i]
   TensorView iv = tc.view(in, n);
   TensorView ov = tc.view(out, n);
   Tile i = tc.add(tc.iota(DType.S32, 64), tc.bidX() * 64);      // tile + scalar
   tc.scatter(ov, i, tc.gather(iv, tc.add(tc.mul(i, -1.0), n - 1)));

   // A rank-2 block transposed through indices: (m, 1) rows and (1, n) columns broadcast to m x n,
   // and swapping them in the scatter writes the transpose.
   Tile rows = tc.reshape(tc.add(tc.iota(DType.S32, 32), tc.bidX() * 32), 32, 1);
   Tile cols = tc.reshape(tc.add(tc.iota(DType.S32, 32), tc.bidY() * 32), 1, 32);
   tc.scatter(outView, cols, rows, tc.gather(inView, rows, cols));

   // Ragged tail: masked lanes read the padding and are not written.
   Tile inside = tc.lessThan(i, n);
   tc.scatterMasked(ov, i, tc.mul(tc.gatherMasked(iv, i, inside, -1.0), 2.0), inside);

* Nothing is bounds-checked on the device for the unmasked forms; the JVM fallback throws.
* A scatter writes only the elements its indices name, so the array is copied to the device as
  well as back.
* ``add``, ``sub``, ``mul``, ``div``, ``maximum`` and ``minimum`` take a scalar second operand,
  converted to the tile's element type (``tc.maximum(x, 0.0)`` is ReLU on any float tile).
* ``full`` accepts a run-time fill value (a kernel argument or a value derived from the block
  index), not only a constant.
* ``permute(tile, axes...)`` reorders the axes of a rank-2 or rank-3 tile (``ct::permute``).

``TestTileGatherScatter`` covers each form against a host reference.

Known limitations
*****************

Measured against the ``__tile_builtin__`` set of CUDA 13.3 (84 operations, excluding the
``assume_*`` hints and the tag-enumerator helpers), this API covers **72 of them**. The
remaining 12 are: the ten ``_masked`` atomic variants whose unmasked forms exist; and
``atomic_compare_exchange`` in both forms. ``permute`` and the pointer-tile ``load``/``store``
(gather and scatter, see *Gather, scatter and scalar operands*) are covered. Note that CUDA Tile's Python DSL is a
larger surface again - it adds autotuning, device-side printing, static metaprogramming
and block-scaled matmul, none of which appear among the C++ builtins - so
coverage against C++ is the narrower claim of the two.

The table above is the covered surface. What CUDA Tile has and this API does not, in rough
order of how much it costs:

.. list-table::
   :header-rows: 1
   :widths: 30 70

   * - Missing
     - Consequence
   * - ``layout_right_padded`` and rank-3 strides
     - ``viewStrided`` covers a rank-2 row pitch with a unit column stride, which is what an
       interleaved block format needs, and a raw ``ByteArray`` can be viewed at a chosen element
       type so a record with mixed field widths needs only one allocation. A padded layout, a
       non-unit column stride and a strided rank-3 view are not exposed.
   * - fp8 tiles below compute capability 9.0
     - ``FP8Array`` can be viewed (the format is an argument, since the buffer carries both an
       e4m3 and an e5m2 accessor), but ``tileiras`` rejects an fp8 tile for sm_89 with
       "unsupported type 'f8E4M3FN'". The compiler gate refuses it first with a message naming
       the requirement. Hopper and newer compile it.
   * - fp64 tensor cores
     - an fp64 ``mma`` is correct but lowers to scalar ``DADD``/``DMUL`` rather than ``DMMA`` on
       Ada, so doubles work without being accelerated.
   * - ``TF32`` views
     - ``DType.TF32`` is accepted by ``mma`` and has no buffer type of its own; a tf32 operand
       has to come from a cast, which is how CUDA Tile treats it too.
   * - rank 4 and above, and rank 3 for some operations
     - ``view``, ``partition``, the loads and stores and ``reshape`` go up to rank 3, which covers
       a batch or head dimension; tile creation, the atomics, ``broadcast`` and ``extract`` stop
       at rank 2. So do ``mma``, the reductions and ``transpose`` - and for ``mma`` that is this
       API's limit, not CUDA Tile's: the builtin accepts rank-3 operands with a leading batch
       extent that broadcasts (either side may be 1, or match the accumulator), which is a
       batched GEMM this API cannot currently express. *Rank support at a glance* above lists
       which is which. CUDA Tile also goes beyond rank 3: an attention kernel folding two
       leading dimensions into one index would need rank 4 to stop doing so.
   * - masked atomics and ``atomic_compare_exchange``
     - the eight unmasked read-modify-write atomics exist, as do the view's ``atomic_load`` and
       ``atomic_store``; the ``_masked`` forms and the compare-and-exchange do not, nor does a
       choice of memory order and scope (relaxed and device are hardcoded).
   * - ``view_padding`` modes other than zero on partition loads
     - ``loadMasked`` zero-pads (``gatherMasked`` takes an explicit padding value). A softmax over a ragged tail therefore needs a comparison and
       a ``select`` to keep the padding out of the denominator, as
       ``TestTileMasking#raggedKeyTail`` shows.
   * - rounding modes
     - CUDA Tile takes per-operation rounding tags; the generated code uses the defaults.

Beyond the operation set:

* Batch processing (``withBatch``) is rejected for tile tasks.
* Tile intrinsics are not yet handled in ``TornadoCUDAIntrinsicsReplacements``, so a
  reflectively resolved tile kernel fails with an explanation instead of miscompiling.
* TMA does not appear in the generated SASS on Ada (sm_89) because TMA is a Hopper unit; the
  alignment hint only pays off on sm_90 and newer.

Examples
********

``tornado-examples`` carries seven runnable tile examples. Each rewrites a known algorithm with
``TileContext`` beside thread-level versions of the same thing, checks every result against a
sequential Java reference, and prints a table of times:

.. code-block:: bash

    # smallest useful tile kernel
    tornado -m tornado.examples/uk.ac.manchester.tornado.examples.tile.TileVectorAdd

    # matrix multiply: @Parallel, KernelContext shared-memory tiles, TileContext
    tornado -m tornado.examples/uk.ac.manchester.tornado.examples.tile.TileMatrixMultiply 512 20

    # row softmax: the reductions and the broadcast back across the row
    tornado -m tornado.examples/uk.ac.manchester.tornado.examples.tile.TileSoftmax 4096 50

    # attention: thread-per-query against fused flash attention
    tornado -m tornado.examples/uk.ac.manchester.tornado.examples.tile.TileAttention 1024 1024 20

    # a transformer block built twice: all JIT, then JIT + CUDA Tile + cuBLAS
    tornado -m tornado.examples/uk.ac.manchester.tornado.examples.tile.TileTransformerBlock

    # a Q4_0 quantised projection, dequantised inside the tile kernel
    tornado -m tornado.examples/uk.ac.manchester.tornado.examples.tile.TileQuantizedProjection 1024 1024 2048 20

    # three Qwen3 kernels from jitllm#150, thread-level against tiles
    tornado -m tornado.examples/uk.ac.manchester.tornado.examples.tile.TileQwenNormKernels 4096 50

The times are wall clock and include JVM-side dispatch, which dominates at small sizes; the
examples say so, and ``TileExamples`` carries the nsys recipe for kernel time alone.

Three kernels carry their own ``--printKernel`` output in a javadoc comment, next to the Java
they came from, so the lowering can be read without running anything:
``TestTileRowKernels#softmaxRow`` (reductions, and how a reduced dimension broadcasts back inside
an operator), ``TestTileOpLevel#opMatmulHalf`` (``matmul`` beside ``mma``, and where the result
type comes from in each), and ``TestTileRecurrence#gatedDeltaRule`` (a loop-carried tile, which
is the case that becomes a named ``ct::tile`` variable at function scope instead of an ``auto``).

Verifying and profiling
***********************

.. code-block:: bash

    # the generated CUDA Tile C++ (expect ct:: calls and no inline PTX)
    tornado --printKernel -m tornado.examples/...TileVectorAdd
    tornado-test --printKernel -V uk.ac.manchester.tornado.unittests.tile.TestTileRowKernels

    # tensor cores in the cached cubin
    cuobjdump -sass $TORNADOVM_HOME/var/cuda-codecache/device-0-0/<kernel>-*.cubin | grep HMMA

    # the unit tests, by area:
    #   Elementwise Matmul Chaining          the core API and mixing with other task kinds
    #   RowKernels LlmKernels                softmax, norms, activations, RoPE, dropout
    #   Attention AttentionVariants          flash attention, GQA, split-KV decode, sinks, soft-cap
    #   GemmVariants Masking                 persistent and transposed GEMM; causal and ragged masks
    #   DTypes Atomics Shapes Rank3          int8/fp64/fp8, the atomic family, broadcast/reshape/extract
    #   MathOps StridedViews                 the math and bitwise surface; interleaved layouts
    #   RawBuffers                           one ByteArray viewed at two element types
    #   MixedPipelines Recurrence            tile + KernelContext + cuBLAS in one graph; a
    #                                        loop-carried state tile (TileGym's gated delta rule)
    #   OpLevel                              one case per operator in isolation, plus the
    #                                        type-generic operators at F16, BF16 and FP8_E4M3
    #
    # OpLevel is the one to run first after a toolkit or driver change: every other suite tests a
    # kernel, so a single operator's regression surfaces as a wrong number somewhere downstream,
    # whereas here a failure names the operator and nothing else.
    tornado-test -V uk.ac.manchester.tornado.unittests.tile.TestTileMatmul
    tornado-test -V uk.ac.manchester.tornado.unittests.tile.TestTileAttention
    tornado-test -V uk.ac.manchester.tornado.unittests.tile.TestTileMasking

MathDx Tile: library routines inside a tile kernel
==================================================

CUDA 13.5 lets a tile kernel call SIMT code from a library: ``tileiras`` selects a cuSolverDx,
cuBLASDx or cuFFTDx implementation for the tile's shape, precision and CTA size and inlines it into the kernel,
so a factorization can follow a tile ``matmul`` with no kernel boundary and no round trip through
global memory. NVIDIA exposes this as **MathDx Tile** (``cusolverdx::tiles``, ``cublasdx::tiles``
and ``cufftdx::tiles`` in C++, ``nvmath.tile`` in Python). ``TileContext.solver()``,
``TileContext.blas()`` and ``TileContext.fft()`` are the Java surface over the same routines:

.. code-block:: java

    // The fused half of NVIDIA's reg_least_squares sample: (A^T A + lambda I) x = A^T b, one block per problem.
    static void rls(TileContext tc, FloatArray a, FloatArray b, FloatArray x) {
        int p = tc.bidX();
        Tile at = tc.transpose(tc.reshape(tc.partition(tc.view(a, BATCH, 16, 8), 1, 16, 8).load(p, 0, 0), 16, 8));
        Tile rhs = tc.reshape(tc.partition(tc.view(b, BATCH, 16, 1), 1, 16, 1).load(p, 0, 0), 16, 1);
        Tile normal = tc.add(tc.matmul(at, tc.transpose(at)), lambdaIdentity(tc));
        TileResults solved = tc.solver().choleskySolve(normal, tc.matmul(at, rhs), FillMode.LOWER);
        tc.partition(tc.view(x, BATCH, 8, 1), 1, 8, 1).store(tc.reshape(solved.get(0), 1, 8, 1), p, 0, 0);
    }

``choleskySolve`` compiles to ``cusolverdx::tiles::cholesky_solve(normal, ..., cusolverdx::tiles::lower)``
in the generated kernel (``--printKernel`` shows it).

.. list-table::
   :widths: 35 65
   :header-rows: 1

   * - Java
     - Results
   * - ``solver().choleskyFactor(a, fill)``
     - ``(factor, info)``
   * - ``solver().choleskySolve(a, b, fill)``
     - ``(x, info)``
   * - ``solver().choleskySolveUsingFactor(l, b, fill)``
     - ``x``
   * - ``solver().luFactor(a, pivot)``
     - ``(lu, pivots, info)`` with ``PivotMode.PARTIAL`` (1-based pivots, as LAPACK); ``(lu, info)`` with ``NONE``
   * - ``solver().luSolve(a, b, pivot)``
     - ``(x, info)``
   * - ``solver().luSolveUsingFactor(lu, [pivots,] b)``
     - ``x``
   * - ``solver().qrFactor(a)``, ``qrGenerateQ(qr, tau)``, ``qrMultiplyByQ(qr, tau, c, side, trans)``
     - ``(qr, tau)``, thin ``q``, the product
   * - ``solver().leastSquaresSolve(a, b, trans)``
     - ``(factors, tau, x)``
   * - ``solver().eigHermitian(a, fill, vectors)``
     - ``(w, info)`` or ``(w, v, info)``; ``w`` ascending
   * - ``solver().lqFactor(a)``, ``lqGenerateQ(lq, tau)``, ``lqMultiplyByQ(lq, tau, c, side, trans)``
     - ``(lq, tau)``, ``q`` with orthonormal rows, the product
   * - ``solver().modifiedLuFactor(a)``
     - ``(lu, s)`` with ``A - diag(S) = L U`` (Householder reconstruction)
   * - ``solver().tridiagonalSolve(dl, d, du, b)``
     - ``(x, info)``; ``dl[i] = A[i+1][i]`` and ``du[i] = A[i][i+1]``, padded to ``N`` as in LAPACK
   * - ``solver().eigHermitianTridiagonal(d, e, vectors)``
     - ``(w, info)`` or ``(w, v, info)``
   * - ``solver().generalizedEigHermitian(a, b, type, fill, vectors)``, ``generalizedToStandardEigHermitian(a, factor, type, fill)``
     - ``(w, [v,] info)`` for ``A x = w B x`` (type 1), ``A B x = w x`` (2), ``B A x = w x`` (3); the reduced matrix
   * - ``solver().svd(a, u, vt)``, ``solver().svdBidiagonal(d, e, u, vt)``
     - ``(s, info)`` or ``(u, s, vt, info)``; ``SvdVectors.NONE``, ``THIN`` or ``ALL``
   * - ``blas().triangularSolve(a, b, fill, diag, side, trans)``
     - ``x``
   * - ``blas().tril(a)``, ``blas().triu(a)``
     - the triangle
   * - ``fft().fft(x, axis)``, ``fft().ifft(x, axis)``
     - complex ``(..., 2)`` in, same shape out
   * - ``fft().rfft(x, axis, FftLayout.FULL)``
     - real ``(d0, ...)`` in, full complex spectrum ``(d0, ..., 2)`` out
   * - ``fft().irfft(x, axis, FftLayout.FULL)``
     - complex spectrum in, real out (reads bins ``0 .. N/2``, as cuFFT)
   * - ``fft().complexMul(a, b)``
     - elementwise complex product of two complex tiles

**FFTs.** There is no complex element type: a complex tile has a trailing axis of extent 2 holding
(real, imaginary), and ``tc.extract(t, d0, d1, 1, 0, 0, 0)`` / ``(..., 0, 0, 1)`` take its real and
imaginary planes. A transform runs along one of one to three complex axes and over every line along
the others, so ``fft(x, 1)`` on ``(B, N, 2)`` is ``B`` length-``N`` FFTs. Transforms are unnormalised.
The axis (like every mode argument) must be a compile-time constant: a loop over the axes is rejected
with ``TC-E3401``, so write the calls out, as ``fft(fft(fft(x, 0), 1), 2)`` for a 3-D transform of a
rank-4 ``(d0, d1, d2, 2)`` tile. A volume too large for one tile is transformed in stages, as
``fft_convolution_3d_split`` does (``TestTileMathDxFft#testConvolution3DSplit``): plane ``k`` of a
``(N, N, N, 2)`` volume is block ``(0, 0, k, 0)`` of a rank-4 partition with ``(N, N, 1, 2)`` tiles, so the
partition provides the strided access, and the stages pass the volume through device buffers.
The CTA size matters: tileiras picks an implementation for the worker-warp count, and large transforms
need more warps. On sm_89 a 16384-point ``rfft`` fails to compile ("failed to compile Tile IR
program") with the default or 4 warps and compiles with ``tc.hintWorkerWarps(8)``. For small batched
transforms, NVIDIA's ``cufftdx::tiles::suggested_tile_config`` gives the rows per block and warps
(``TileFftConvolution1D`` uses its sm_89 choice: 16 rows, one warp).

A routine with several results returns ``TileResults``; ``get(i)`` (constant ``i``) reads one, and the
routine runs once however many are read. ``info`` is an S32 tile, scalar or one value per problem (0
on success). Rules shared by every routine: F32 or F64 operands, **power-of-two tile extents** (the
tensor a tile is loaded from may have any size), and an optional leading batch extent
``(Batch, M, N)`` that solves ``Batch`` problems in one call. Shapes are checked when the kernel is
compiled (``TC-E3402``). On the JVM the routines run plain-Java reference implementations.

**Chains.** A MathDx tile task is an ordinary task: it shares the stream and device buffers with
KernelContext kernels and native library tasks, so a whole pipeline is one ``TaskGraph`` with no host
round trip. ``TestTileMathDxChains`` has three:

* Gaussian-process regression: KernelContext builds batched RBF kernel matrices, a tile kernel
  ``choleskySolve`` s each system, cuBLAS ``SgemmStridedBatched`` forms the predictive means, and a
  KernelContext kernel de-standardises them.
* Levenberg-Marquardt fitting of 256 nonlinear models, iterated: KernelContext computes residuals and
  Jacobians, cuBLAS forms ``J^T J`` and ``J^T r`` for every problem, a tile kernel solves the damped
  normal equations, and KernelContext updates the parameters, which stay on the device between
  ``execute()`` calls.
* Spectral features: cuFFT transforms the filters, KernelContext windows the signals, a tile kernel
  convolves them with cuFFTDx (``rfft``, ``complexMul`` with the cuFFT spectra, ``irfft``), cuBLAS
  projects onto a feature basis, and KernelContext applies a ReLU.

**Examples** (ports of NVIDIA's MathDx Tile samples, RTX 4090, kernel time with nsys):

.. list-table::
   :widths: 40 20 20 20
   :header-rows: 1

   * - Example
     - NVIDIA C++ sample
     - TornadoVM
     - Notes
   * - ``TileRegLeastSquares`` (normal equations)
     - 97.2 us
     - 92.9 us
     - 10000 x (100 x 8)
   * - ``TileRegLeastSquares`` (Householder)
     - 89.0 us
     - 80.6 us
     - ``leastSquaresSolve``
   * - ``TileBlockedPotrf``
     - 27.25 ms
     - 26.40 ms
     - 400 x (512 x 512) F64, 32 x 32 tiles
   * - ``TileFftConvolution1D``
     - 0.218 ms
     - 0.218 ms
     - 1M rows of N = 16

The TornadoVM kernels are faster where the views are aligned: TornadoVM emits
``ct::assume_aligned(..., 16)`` on tensor views, and the sample kernels without it run at the same speed.

**Requirements.** MathDx Tile 0.5.0 needs **CUDA 13.5 exactly** (the ``nvcc``, ``tileiras`` and
NVRTC wheels: ``pip install --user "cuda-toolkit[nvcc,nvrtc]==13.5.*" nvidia-cuda-tileiras==13.5.*``)
and the MathDx Tile package from https://developer.nvidia.com/mathdx-tile-downloads, unpacked and
named with ``-Dtornado.cuda.mathdx.home=<dir>``. The runtime reads which
libraries a kernel calls from its source and adds ``--enable-tile --tile-preview=simt``, the header
directory and ``-Xtileiras=-l=<lib>.tilelib`` for each. Without them a MathDx kernel fails with
``TornadoDeviceTileNotSupported`` saying what is missing; other tile kernels are unaffected.

.. code-block:: bash

    tornado-test -V --jvm="-Dtornado.cuda.mathdx.home=$HOME/tools/mathdx-tile-0.5.0" \
        uk.ac.manchester.tornado.unittests.tile.TestTileMathDxSolver
    tornado-test -V --jvm="-Dtornado.cuda.mathdx.home=$HOME/tools/mathdx-tile-0.5.0" \
        uk.ac.manchester.tornado.unittests.tile.TestTileMathDxSolverMore
    tornado-test -V --jvm="-Dtornado.cuda.mathdx.home=$HOME/tools/mathdx-tile-0.5.0" \
        uk.ac.manchester.tornado.unittests.tile.TestTileMathDxBlas
    tornado-test -V --jvm="-Dtornado.cuda.mathdx.home=$HOME/tools/mathdx-tile-0.5.0" \
        uk.ac.manchester.tornado.unittests.tile.TestTileMathDxFft
    tornado-test -V --jvm="-Dtornado.cuda.mathdx.home=$HOME/tools/mathdx-tile-0.5.0" \
        uk.ac.manchester.tornado.unittests.tile.TestTileMathDxChains

Profiling
=========

Profile the JVM directly rather than the launcher. ``nsys profile $(which tornado) ...`` produces a
report with **no GPU rows**, because the launcher execs a child JVM that the injection does not
follow. Build a Java ``@argfile`` from ``tornado --printJavaFlags`` and profile that instead. Two
details are required, or ``java @argfile`` fails immediately:

* drop the leading ``java`` binary, or it is taken as the main class;
* inline the nested ``@.../exportLists/...`` files, because Java does not expand an ``@argfile``
  recursively and passes the reference through as a literal argument.

.. code-block:: bash

    tornado --printJavaFlags > flags.raw
    python3 - flags.raw > tornadovm.args <<'EOF'
    import sys
    out = []
    for token in open(sys.argv[1]).read().split():
        if token.endswith("/bin/java"):
            continue
        if token.startswith("@"):                  # Java will not expand this itself
            out.extend(open(token[1:]).read().split())
            continue
        out.append(token)
    if "-m" in out:                                # drop a trailing -m <module/Main>
        out = out[:out.index("-m")]
    print("\n".join(out))
    EOF

    nsys profile --trace=cuda,nvtx --cuda-graph-trace=node -o tilechain \
        java @tornadovm.args \
        -m tornado.unittests/uk.ac.manchester.tornado.unittests.tile.TileChainBenchmark 2000

    nsys stats --report cuda_gpu_kern_sum --report cuda_gpu_mem_time_sum tilechain.nsys-rep

``TileChainBenchmark`` also reports CUDA Graph capture against plain execution for the mixed
pipeline, and verifies the result against a CPU reference afterwards, so a timing run doubles as a
correctness check. Application arguments go after the main class, not in the argfile.
