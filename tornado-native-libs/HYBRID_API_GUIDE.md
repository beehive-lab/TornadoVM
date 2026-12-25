# TornadoVM Hybrid API — Complete Guide

The **hybrid API** lets a single TornadoVM `TaskGraph` mix JIT-compiled Java
tasks (`@Parallel` / `KernelContext`) with calls into vendor-optimized native
GPU libraries — **cuBLAS, cuBLASLt, cuFFT, cuDNN, cuSPARSE, CUTLASS and cuVS** on
NVIDIA GPUs, and **Apple MLX**, **Core ML** and **Core AI** on Apple silicon.
A native call becomes a **library task**: it shares TornadoVM-managed device
buffers with the surrounding kernels, runs on the same CUDA stream, and is
captured into CUDA Graphs — so data produced by a JIT kernel feeds a library
call (and vice-versa) with **no extra copies and no manual memory management**.

> The NVIDIA providers require the **CUDA backend** (`make BACKEND=cuda`) and an NVIDIA GPU; the
> Apple MLX, Core ML and Core AI providers require the **Metal backend** (`make BACKEND=metal`) on Apple silicon. A library
> task on a backend its provider does not support is reported as `UNSUPPORTED`.
>
> On AMD GPUs, with the **HIP backend** (`make BACKEND=hip`), the same factories run unchanged on the
> ROCm counterparts: hipBLAS/hipBLASLt, hipFFT, hipRAND, hipSPARSE, RCCL, MIOpen (and Composable Kernel
> attention for SDPA), Composable Kernel GEMMs for the CUTLASS functions, hipDF for cuDF and hipVS for
> cuVS. The libraries come with ROCm, except hipDF and hipVS (see the tornado-cudf and tornado-cuvs
> READMEs); the HIP build compiles the Composable Kernel kernels itself. HIP graphs take the place of
> CUDA Graphs.

---

## Table of contents

1. [Quick start](#1-quick-start)
2. [Core concepts](#2-core-concepts)
3. [Provider catalog](#3-provider-catalog) — cuBLAS · cuBLASLt · cuFFT · cuDNN · CUTLASS · cuSPARSE · cuVS · Apple MLX · NCCL · Apple Core ML · Apple Core AI
4. [Composition patterns](#4-composition-patterns)
5. [CUDA Graphs](#5-cuda-graphs)
6. [Execution-plan controls](#6-execution-plan-controls)
7. [Profiling](#7-profiling)
8. [Build, install & flags](#8-build-install--flags)
9. [Write your own provider](#9-write-your-own-provider)
10. [Reference: layout, data types, alignment](#10-reference-layout-data-types-alignment)
11. [Troubleshooting](#11-troubleshooting)

---

## 1. Quick start

A GEMV where a JIT kernel preprocesses the matrix, cuBLAS does the multiply, and
another JIT kernel postprocesses the result — all on the same device buffers:

```java
import uk.ac.manchester.tornado.api.*;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.cublas.CuBlas;
import uk.ac.manchester.tornado.cublas.enums.CuBlasOperation;

TaskGraph graph = new TaskGraph("hybrid")
    .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrix, vector)
    .task("pre",  MyKernels::preprocess, matrix)                       // JIT
    .libraryTask("sgemv", CuBlas::cublasSgemv,                         // native cuBLAS
            CuBlasOperation.CUBLAS_OP_T.operation(),
            m, n, 1.0f, matrix, lda, vector, 1, 0.0f, output, 1)
    .task("post", MyKernels::postprocess, output)                     // JIT
    .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
    plan.execute();
}
```

Run it:

```bash
make BACKEND=cuda
tornado -m tornado.cublas/uk.ac.manchester.tornado.cublas.tests.TestCuBlasSgemvWithTornadoVMTasksPOST
```

The only new API surface is **`.libraryTask(id, factory, args...)`** — a sibling
of `.task(...)` that takes a provider factory method reference plus its
arguments. There are 20 overloads (`libraryTask` with 1–20 typed arguments).

---

## 2. Core concepts

### 2.1 What a library task is

A library task is a `SchedulableTask` **without a sketch** (like a pre-built
task). It never goes through the JIT compiler. Instead:

- Its per-argument `Access[]` (READ_ONLY / WRITE_ONLY / READ_WRITE) comes from
  the provider factory, so the data-flow graph knows what to transfer and when.
- It flows through the standard `ALLOC` / `TRANSFER` / `LAUNCH` bytecodes.
- At `LAUNCH`, the interpreter resolves each *reference* argument to the **raw
  device pointer** of its element 0 in the TornadoVM buffer and
  dispatches the call through a **library provider** instead of launching a
  kernel. Scalars are passed through as boxed values.

### 2.2 Shared device buffers

Because library tasks use the *same* TornadoVM buffers as JIT tasks, a value
computed on the GPU stays on the GPU across the JIT ↔ native boundary. You only
`transferToDevice` / `transferToHost` at the graph edges.

### 2.3 Same stream, automatic ordering

The provider binds its native handle to the backend's CUDA stream (e.g.
`cublasSetStream`, `cudnnSetStream`, `cusparseSetStream`; CUTLASS takes the
stream per call).
Everything — JIT kernels, transfers, library calls — runs **in order on one
stream**, with no host synchronization.

### 2.4 The `prepare()` hook (capture safety)

Libraries that create per-shape plans or workspaces (cuDNN, CUTLASS, cuFFT,
cuSPARSE, cuBLAS) do that allocation in a `prepare()` hook that the interpreter calls in
the **pre-compilation pass, before CUDA-Graph capture starts** (allocation is
illegal mid-capture). `prepare()` is idempotent (plan-cache lookup), so the
per-`libraryTask` `dispatch()` allocates nothing and is capture-safe.

### 2.5 Provider ids

Each provider registers a unique id, matched by the factory:

| Provider id | Module |
|---|---|
| `nvidia/cublas` | `tornado-cublas` |
| `nvidia/cublaslt` | `tornado-cublas` |
| `nvidia/cufft` | `tornado-cufft` |
| `nvidia/cudnn` | `tornado-cudnn` |
| `nvidia/cusparse` | `tornado-cusparse` |
| `nvidia/cutlass` | `tornado-cutlass` |
| `nvidia/cuvs` | `tornado-cuvs` |
| `apple/mlx` | `tornado-mlx` |
| `apple/coreml` | `tornado-coreml` |
| `apple/coreai` | `tornado-coreai` |
| `nvidia/nccl` | `tornado-nccl` |

---

## 3. Provider catalog

### 3.1 cuBLAS — dense linear algebra (`nvidia/cublas`)

FP32/FP16 matrix-vector and matrix-matrix products. **cuBLAS is column-major**,
so for row-major TornadoVM arrays either pass the transpose op (SGEMV) or swap
operands (SGEMM).

Factories (`uk.ac.manchester.tornado.cublas.CuBlas`):

| Factory | Operation |
|---|---|
| `cublasSgemv(op, m, n, alpha, A, lda, x, incx, beta, y, incy)` | `y = alpha·op(A)·x + beta·y` |
| `cublasSgemm(opA, opB, m, n, k, alpha, A, lda, B, ldb, beta, C, ldc)` | `C = alpha·op(A)·op(B) + beta·C` |
| `cublasSgemmTF32(...)` | SGEMM using TF32 tensor cores |
| `cublasGemmExFP16(...)` | FP16 inputs and output, tensor-core GEMM |
| `cublasGemmExFP16FP32(...)` | FP16 inputs, **FP32 output** — keeps accumulation precision at the boundary |
| `cublasGemmExFP16FP32At(..., offsetC)` | As above, writing `C` from element `offsetC` on, so several GEMMs can fill column blocks of one output |
| `cublasGemmExBF16(...)` | BF16 inputs and output (`BFloat16Array`), tensor-core GEMM |
| `cublasSgemmStridedBatched(...)` | batched SGEMM |

```java
// Row-major C = A·B computed as column-major C_cm = B_cm · A_cm (operands swapped)
taskGraph.libraryTask("sgemm", CuBlas::cublasSgemm,
        CuBlasOperation.CUBLAS_OP_N.operation(), CuBlasOperation.CUBLAS_OP_N.operation(),
        size, size, size, 1.0f, matrixB, size, matrixA, size, 0.0f, output, size);
```

> **`beta != 0`**: the output is also *read* by cuBLAS, so the binding marks it
> `READ_WRITE` automatically — include it in `transferToDevice` if its initial
> values come from the host.

Reference (RTX 4090, FP32, CUDA 12.6): cuBLAS SGEMM 24 / 46 / 51 TFLOP/s at
1024 / 2048 / 4096 — 6–10× the JIT kernel with identical results.

### 3.2 cuBLASLt — fused-epilogue GEMM (`nvidia/cublaslt`)

FP16 GEMM with a **fused bias + activation epilogue** (BIAS, GELU_BIAS) — one
kernel instead of GEMM + separate bias/activation passes. FP32 and FP8 (E4M3 in,
FP16 out) matmuls use the same plan cache and 32 MiB workspace.

| Factory | Epilogue |
|---|---|
| `ltMatmulFP32` / `ltMatmulFP16` | none |
| `ltMatmulFP8` | none (E4M3 operands, FP16 output, TN form, `ld` multiple of 16 B) |
| `ltMatmulBiasFP16` | `BIAS` |
| `ltMatmulGeluBiasFP16` | `GELU_BIAS` (tanh approximation) |

```java
taskGraph.libraryTask("mlp", CuBlasLt::ltMatmulGeluBiasFP16,
        transa, transb, m, n, k, alpha, aFP16, lda, bFP16, ldb, beta, dFP16, ldd, bias);
```

`BenchmarkLtFusedMlp`: fusion is **1.1–1.7×** the unfused path (biggest win in
the launch-bound regime).

### 3.3 cuFFT — fast Fourier transforms (`nvidia/cufft`)

Complex and real transforms with a per-`(n, batch)` cached plan.

| Factory | Transform |
|---|---|
| `cufftForwardC2C` / `cufftInverseC2C(input, output, n, batch)` | 1D complex→complex |
| `cufftForwardR2C` / `cufftInverseC2R(input, output, n, batch)` | real↔complex (Hermitian, `n ↔ n/2+1`) |
| `cufftForwardZ2Z` / `cufftInverseZ2Z(input, output, n, batch)` | FP64 complex→complex, 1D |
| `cufftForward2dC2C` / `cufftInverse2dC2C(input, output, nx, ny)` | 2D complex→complex |

```java
// fft → JIT low-pass filter → ifft → JIT normalize, all on-device
new TaskGraph("filter")
    .transferToDevice(DataTransferMode.EVERY_EXECUTION, signal)
    .libraryTask("fwd",  CuFft::cufftForwardC2C, signal, freq, n, 1)
    .task("lowpass",     Filters::lowPass, freq, cutoff)
    .libraryTask("inv",  CuFft::cufftInverseC2C, freq, out, n, 1)
    .task("normalize",   Filters::scale, out, 1.0f / n)
    .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
```

`BenchmarkFft` (n=65536): cuFFT **793×** the JIT DFT kernel.

### 3.4 cuDNN — deep-learning primitives (`nvidia/cudnn`)

FP32/NCHW ops plus **fused FP16 SDPA / flash attention**.

| Factory | Operation |
|---|---|
| `cudnnSoftmax(input, output, rows, cols)` | per-row numerically-stable softmax |
| `cudnnRelu` / `cudnnSigmoid` / `cudnnTanh(input, output, size)` | activations |
| `cudnnMaxPool2d(input, output, n, c, h, w, window, stride)` | 2D max pooling |
| `cudnnConv2d(input, filter, output, n, c, h, w, k, r, s, pad, stride)` | 2D convolution |
| `sdpaForward(q, k, v, o, b, h, sQ, sKv, d, scale, causal)` | fused scaled-dot-product attention (FP16, BHSD) |

```java
// conv → JIT bias-add → relu → maxpool, one graph
new TaskGraph("cnn")
    .transferToDevice(DataTransferMode.EVERY_EXECUTION, input, filter)
    .libraryTask("conv", CuDnn::cudnnConv2d, input, filter, convOut, n, c, h, w, k, r, s, pad, stride)
    .task("bias",        Layers::addBias, convOut, bias)
    .libraryTask("relu", CuDnn::cudnnRelu, convOut, reluOut, n * k * outH * outW)
    .libraryTask("pool", CuDnn::cudnnMaxPool2d, reluOut, pooled, n, k, outH, outW, 2, 2)
    .transferToHost(DataTransferMode.EVERY_EXECUTION, pooled);
```

`BenchmarkSdpa`: **339× / 499×** the JIT attention kernel (64–84 TFLOP/s).
`BenchmarkConv2d`: 3.1–5.3× the JIT convolution.

### 3.5 CUTLASS — open-template GEMM (`nvidia/cutlass`)

FP32 SIMT, FP16 and BF16 tensor-core GEMM (single and batched) plus **fused
GEMM + bias + activation** epilogues. **Row-major** (`C = alpha·A·B + beta·C`) — no cuBLAS transpose dance.

| Factory | Operation |
|---|---|
| `cutlassSgemm(m, n, k, alpha, A, B, beta, C)` | FP32 SIMT GEMM |
| `cutlassHgemm(m, n, k, alpha, A, B, beta, D)` | FP16 tensor-core GEMM, FP32 accumulate |
| `cutlassHgemmBatched(m, n, k, alpha, A, B, beta, C, batchCount)` | batched FP16 tensor-core GEMM |
| `cutlassBgemm(m, n, k, alpha, A, B, beta, C)` | BF16 tensor-core GEMM (`BFloat16Array`) |
| `cutlassGemmBiasRelu(m, n, k, A, B, bias, D)` | fused `relu(A·B + bias)` |
| `cutlassGemmBiasGelu(m, n, k, A, B, bias, D)` | fused `gelu(A·B + bias)` |
| `cutlassGemmBiasSilu(m, n, k, A, B, bias, D)` | fused `silu(A·B + bias)` |
| `cutlassGemmBiasSigmoid(m, n, k, A, B, bias, D)` | fused `sigmoid(A·B + bias)` |
| `cutlassGemmBiasTanh(m, n, k, A, B, bias, D)` | fused `tanh(A·B + bias)` |
| `cutlassGemmBiasHardSwish(m, n, k, A, B, bias, D)` | fused `hardswish(A·B + bias)` |

```java
// A two-layer FFN block: relu(x·W1+b1) then gelu(h·W2+b2), two fused CUTLASS tasks
new TaskGraph("ffn")
    .transferToDevice(DataTransferMode.EVERY_EXECUTION, x, w1, b1, w2, b2)
    .libraryTask("l1", Cutlass::cutlassGemmBiasRelu, m, n1, k1, x, w1, b1, h)
    .libraryTask("l2", Cutlass::cutlassGemmBiasGelu, m, n2, n1, h, w2, b2, y)
    .transferToHost(DataTransferMode.EVERY_EXECUTION, y);
```

**Constraint:** TornadoVM device pointers are only guaranteed 8-byte alignment (an
argument can start at an offset into its buffer, such as an array field of an
object), so the FP16 kernels use 4-half vector loads and require
**`k` and `n` to be multiples of 4** — the factory rejects other shapes with a
clear message. FP32 SIMT has no constraint.

The fused-epilogue factories take `HalfFloatArray` operands.

`BenchmarkCutlassGemm` (RTX 4090, 1024): FP16 tensor-core **39 TFLOP/s = 7.7×**
the tiled `KernelContext` kernel; fused epilogue **1.28×** the unfused path.

### 3.6 cuSPARSE — sparse linear algebra (`nvidia/cusparse`)

FP32 sparse matrix products over **CSR** (32-bit, zero-based indices), with
`alpha = 1.0` and `beta = 0.0`.

| Factory | Operation |
|---|---|
| `cusparseSpMV(rows, cols, nnz, csrRowOffsets, csrColInd, csrValues, x, y)` | `y = A·x` |
| `cusparseSpMM(rows, k, n, nnz, csrRowOffsets, csrColInd, csrValues, b, c)` | `C = A·B`, dense `B`/`C` row-major |

```java
new TaskGraph("spmv")
    .transferToDevice(DataTransferMode.EVERY_EXECUTION, rowOffsets, colIndices, values, x)
    .libraryTask("spmv", Cusparse::cusparseSpMV, rows, cols, nnz, rowOffsets, colIndices, values, x, y)
    .transferToHost(DataTransferMode.EVERY_EXECUTION, y);
```

The provider pre-allocates an 8 MiB workspace in `prepare()`. A matrix needing
more than that is rejected while capturing a CUDA graph, because the workspace
cannot grow inside a capture region — run the graph once without CUDA graphs
first, or reduce the problem size.

### 3.7 cuVS — vector search (`nvidia/cuvs`)

k-NN and clustering from [cuVS](https://github.com/rapidsai/cuvs), for vector databases and search libraries.
TornadoVM arrays are passed zero-copy as DLPack tensors, and cuVS runs on the plan's stream. cuVS allocates
its own scratch memory, so cuVS tasks cannot be captured in a CUDA graph. All matrices are row-major FP32.

| Factory | Operation |
|---|---|
| `bruteForceKnn(dataset, nRows, dim, queries, nQueries, k, metric, neighbors, distances)` | exact k-NN of each query (`LongArray` ids) |
| `allNeighbors(dataset, nRows, dim, k, algo, metric, neighbors, distances)` | k-NN graph of the whole dataset: `BRUTE_FORCE` (exact) or `NN_DESCENT` |
| `kmeansFit(data, nRows, dim, nClusters, maxIter, centroids)` | k-means++ / Lloyd |
| `kmeansPredict(data, nRows, dim, centroids, nClusters, labels)` | nearest centroid of each row |

`metric` is a `CuVSDistance` value (`L2_EXPANDED`, `COSINE_EXPANDED`, `INNER_PRODUCT`, ...). NN-Descent can be tuned
with an extra `CuVSAllNeighborsOptions` argument (intermediate graph degree, max iterations, termination threshold).
For datasets larger than device memory, `CuVS.allNeighborsOnHost` takes a host `MemorySegment` (e.g. a memory-mapped
file) and builds in batches (`CuVSAllNeighborsOptions.withClusters`). It is a direct call, not a task.

```java
new TaskGraph("knn")
    .transferToDevice(DataTransferMode.FIRST_EXECUTION, vectors)
    .task("normalise", MyKernels::normaliseRows, vectors, n, dim)            // Java kernel
    .libraryTask("graph", CuVS::allNeighbors, vectors, n, dim, k,            // cuVS, same buffer and stream
            CuVSAllNeighborsAlgo.BRUTE_FORCE.value(), CuVSDistance.INNER_PRODUCT.value(), ids, distances)
    .transferToHost(DataTransferMode.EVERY_EXECUTION, ids, distances);
```

### 3.8 Apple MLX — array operations on Metal (`apple/mlx`)

[MLX](https://github.com/ml-explore/mlx)'s operations on Apple silicon, through the Metal backend. Each
task launches MLX's own Metal kernels from `mlx.metallib` on TornadoVM's command queue, bound to
TornadoVM's buffers: no MLX array, no result allocation and no copy. 246 operations in 14 categories
(arithmetic, logic, reductions, scans, sorting, indexing, linear algebra, quantization, `mlx.fast`,
FFT, convolution, creation, shape, random). Arrays are row-major, as in TornadoVM, so no transposes
are needed.

All factories are static methods of `Mlx` (`Mlx::add`, `Mlx::rmsNorm`, ...), grouped by category:

| Category | Operations (examples) |
|---|---|
| Arithmetic, logic | `add`, `multiply`, `exp`, `log`, `tanh`, `sigmoid`, `clip`, `where`, `round`; comparisons, `isnan`, `isclose`, bitwise |
| Reductions, scans | `sum`/`mean`/`max`/`var`/`logsumexp` (whole, axis, axes), `argmax`, `softmax`; `cumsum`, `logcumsumexp` |
| Sorting, indexing | `sort`, `argsort`, `partition`, `topk`; `slice`, `sliceUpdate` |
| Linear algebra | `matmul`, `addmm`, `einsum`, `tensordot`, `kron`, `gatherMm`, `segmentedMm`, norms, cross |
| Quantization | `quantize`, `dequantize`, `quantizedMatmul`, `gatherQmm`, `qqmm` |
| Neural network (`mlx.fast`) | `rmsNorm`, `layerNorm`, `rope`, `scaledDotProductAttention` |
| FFT, convolution | FFTs; 1D/2D and transposed convolutions |
| Creation, shape, random | `arange`, `eye`, `tril`; `reshape`, `transpose`, `concatenate`, `pad`; samplers |

An argument form no kernel reproduces exactly (for example an axis reduction with `inner > 1`) fails
with the operation's name and arguments rather than falling back. Operations without a TornadoVM/MLX
route (linear-algebra decompositions, which MLX runs only on its CPU stream; gather/scatter; fp8) are
not exposed.

```java
new TaskGraph("layer")
    .transferToDevice(DataTransferMode.FIRST_EXECUTION, x, weight, w)
    .task("embed", MyKernels::embed, x)                                   // Java kernel
    .libraryTask("norm", Mlx::rmsNorm, x, weight, xn, rows, dim, 1e-5f)   // MLX kernel, same buffers and queue
    .libraryTask("proj", Mlx::matmul, xn, w, y, rows, dim, hidden)
    .transferToHost(DataTransferMode.EVERY_EXECUTION, y);
```

See [`tornado-native-libs/tornado-mlx/README.md`](tornado-mlx/README.md) for the full operation list and benchmarks.

### 3.9 NCCL — multi-GPU collectives and point-to-point (`nvidia/nccl`)

Collectives and point-to-point transfers across GPUs, in one process or several, with [NCCL](https://github.com/NVIDIA/nccl). An
`NcclCommunicator` has one rank per CUDA device; each rank runs its own execution plan on its own
device, and the collective is a library task in every rank's task graph. NCCL reads and writes the
TornadoVM buffers directly, on the plan's stream, so the data stays on the GPUs between the kernels
around it. The design and the full API are described in
[`tornado-native-libs/tornado-nccl/ARCHITECTURE.md`](tornado-nccl/ARCHITECTURE.md).

| Factory | Operation |
|---|---|
| `allReduce(comm, send, recv, op)` | `recv = op(send of every rank)` on every rank |
| `allReduceInPlace(comm, buffer, op)` | the same, in place |
| `broadcast(comm, buffer, root)` | `buffer` of rank `root` to every rank, in place |
| `reduce(comm, send, recv, op, root)` | `recv = op(send of every rank)` on rank `root` only |
| `allGather(comm, send, recv)` | `send` of every rank, concatenated in rank order (`recv` is `size()` times larger) |
| `reduceScatter(comm, send, recv, op)` | reduce, then rank `r` keeps block `r` (`send` is `size()` times larger) |
| `send(comm, buffer, peer)` | send `buffer` to rank `peer`, which adds a matching `recv` |
| `recv(comm, buffer, peer)` | receive `buffer` from rank `peer`, which adds a matching `send` |
| `sendRecv(comm, send, toPeer, recv, fromPeer)` | send and receive in one step, as one NCCL group |

`op` is an `NcclRedOp` (`SUM`, `PROD`, `MAX`, `MIN`, `AVG`). Element types: `FloatArray`,
`DoubleArray`, `HalfFloatArray`, `BFloat16Array`, `IntArray`, `LongArray`, `Int8Array`, `ByteArray`.

A collective completes only when every rank has enqueued it, so the plans of the ranks must execute
**together**. `NcclPlanGroup` runs each plan on a thread of its own (always the same one) and waits for
all of them:

```java
TornadoDevice[] gpus = { TornadoExecutionPlan.getDevice(0, 0), TornadoExecutionPlan.getDevice(0, 1) };
try (NcclCommunicator comm = NcclCommunicator.create(gpus)) {
    TornadoExecutionPlan[] plans = new TornadoExecutionPlan[gpus.length];
    for (int r = 0; r < gpus.length; r++) {
        TaskGraph graph = new TaskGraph("rank" + r)
            .task("grad", MyKernels::gradient, new KernelContext(), weights[r], grads[r])   // Java kernel
            .libraryTask("sum", Nccl::allReduceInPlace, comm, grads[r], NcclRedOp.AVG)     // NCCL, same buffer and stream
            .task("step", MyKernels::update, new KernelContext(), weights[r], grads[r])     // Java kernel
            .transferToHost(DataTransferMode.UNDER_DEMAND, weights[r]);
        WorkerGrid worker = new WorkerGrid1D(n);
        worker.setLocalWork(256, 1, 1);
        GridScheduler grid = new GridScheduler("rank" + r + ".grad", worker);
        grid.addWorkerGrid("rank" + r + ".step", worker);
        plans[r] = new TornadoExecutionPlan(graph.snapshot());
        plans[r].withDevice(gpus[r]).withGridScheduler(grid);
    }
    try (NcclPlanGroup ranks = new NcclPlanGroup(plans)) {
        for (int step = 0; step < steps; step++) {
            ranks.execute();
        }
    }
}
```

**Groups:** `Nccl.group(NcclGroup)` issues several operations of one communicator together, as one
NCCL group, in a single task: exchanges with several peers (an all-to-all, a halo exchange in more
than one direction, which would deadlock as separate tasks) and several collectives fused into one
launch.

```java
NcclGroup halo = NcclGroup.on(comm)
        .send(toLeft, left).recv(fromLeft, left)
        .send(toRight, right).recv(fromRight, right);
graph.libraryTask("halo", Nccl::group, halo);
```

A group holds any of the operations above; a buffer may appear only once in it. Kernels go before or
after the group task, never inside it, so they stay ordered with the NCCL operations.

`send` and `recv` suit a one-way pipeline (stage `r` sends to stage `r + 1`). When a rank both sends
and receives in the same step (a ring shift, a halo exchange), use `sendRecv`: issued as separate
tasks, two ranks that each send to the other first would both wait in their send forever.

Executing the plans one after the other on one thread hangs at the first collective.

**When a rank fails:** the other ranks would wait for it inside NCCL forever. `NcclPlanGroup` aborts
the communicators its ranks have used (`NcclCommunicator.abort()`), which makes the waiting ranks
return, and `execute()` throws the failure of the rank that failed first. An aborted communicator
cannot be used again: create a new communicator and new plans; NCCL keeps working in the process.
A step can also hang with no rank failing (a `send` that no rank receives, collectives posted in a
different order on each rank). `ranks.withStepTimeout(Duration.ofSeconds(30))` bounds every step:
when it runs out, the group aborts the communicators in the same way and `execute()` throws, naming
the ranks that were still running. `ranks.execute((rank, plan) -> ...)` runs a step in which each rank
runs part of its plan, such as one of several programs that share the device's buffers.

**Several processes:** a communicator can span processes (and machines). One process creates an
`NcclUniqueId` and the application hands it to the others (socket, MPI, shared file, environment
variable; `toBase64()`/`fromBase64()` help). Each process then creates its own ranks with
`NcclCommunicator.create(id, worldSize, firstRank, localGpus...)`, which blocks until all ranks have
joined, and runs an `NcclPlanGroup` over the plans of its local ranks. `size()` is the world size, so
peers and shapes are checked against the whole job. The process that created the id must keep
running until every rank has joined: NCCL's bootstrap listener lives in it.

```java
// rank 0
NcclUniqueId id = NcclUniqueId.create(gpu);
publish(id.toBase64());                                         // however the job reaches its processes
NcclCommunicator comm = NcclCommunicator.create(id, worldSize, 0, gpu);
// every other process
NcclCommunicator comm = NcclCommunicator.create(NcclUniqueId.fromBase64(received), worldSize, myRank, gpu);
```

**CUDA graphs:** NCCL tasks are captured like any other library task. Call `withCUDAGraph()` on every
rank's plan: the first `NcclPlanGroup.execute()` captures each rank's graph (kernels, transfers and
NCCL calls) and runs it, and later steps replay it. NCCL sets up its connections inside the capture
on its own, so no warm-up is needed. Close the plans before the communicator: a captured graph
refers to it.

`BenchmarkNcclAllReduce` and `BenchmarkNcclSendRecv` compare a step with an NCCL all-reduce or ring
exchange against handing the buffers on through the host (`--cuda-graph` runs every plan as a CUDA
graph).

### 3.10 Apple Core ML — whole-model inference on CPU, GPU and Neural Engine (`apple/coreml`)

[Core ML](https://developer.apple.com/documentation/coreml) predictions as library tasks, through the
Metal backend. Unlike the other providers, one task is a whole model: an `.mlpackage`, `.mlmodel` or
compiled `.mlmodelc`, typically converted from PyTorch with
[coremltools](https://github.com/apple/coremltools). Core ML decides which parts of the model run on
the CPU, the GPU or the Neural Engine, within the compute units you allow.

A model is loaded once; each `CoreML::predict` task runs one prediction, with the model's inputs and
then its outputs as TornadoVM arrays:

```java
CoreMLModel model = CoreML.load("Classifier.mlpackage", CoreMLOptions.computeUnits(ComputeUnits.ALL));

TaskGraph graph = new TaskGraph("g")
    .transferToDevice(DataTransferMode.EVERY_EXECUTION, image)
    .task("pre", MyKernels::normalise, context, image, pixels)        // KernelContext kernel
    .libraryTask("classify", CoreML::predict, model, pixels, logits)  // Core ML, in place
    .task("post", MyKernels::softmax, context, logits, probabilities) // KernelContext kernel
    .transferToHost(DataTransferMode.EVERY_EXECUTION, probabilities);
```

- **Feature order.** Inputs are passed in the order of their names, then outputs, also by name. Set
  another order with `CoreMLOptions.inputs(...)` / `.outputs(...)`; `model.getInputs()` and
  `model.getOutputs()` list it.
- **Types.** Every input and output is a multi-array: `FloatArray` (float32), `HalfFloatArray`
  (float16), `DoubleArray` (float64), `IntArray` (int32) or `ByteArray` (int8, macOS 26+). Each array
  has exactly as many elements as its feature's shape, and a task takes up to 17 arrays. A feature with a flexible shape needs `CoreMLOptions.shape(name, dims...)`.
- **Compute units.** `CPU_ONLY`, `CPU_AND_GPU`, `CPU_AND_NEURAL_ENGINE` or `ALL` (default).
  `CoreMLOptions.function(name)` picks a function of a multi-function model (macOS 15+).
- **No copies where Core ML allows it.** TornadoVM's Metal buffers are shared with the CPU, so each
  input is wrapped in place as an `MLMultiArray`, and each output is handed to Core ML as an output
  backing that it writes directly. An output Core ML returns elsewhere (for example with padded
  strides from the Neural Engine) is copied into the TornadoVM buffer after the prediction.
- **Synchronisation.** Core ML runs on the host and returns when the prediction is done. The kernels
  queued before the task are finished first, and the kernels after it see its outputs.
- **Asynchronous predictions.** `CoreML::predictAsync` starts a prediction and lets the kernels after it
  run meanwhile (macOS 14+); a `CoreML::await` task on its outputs waits for it.
- **States.** `model.newState()` creates the state buffers of a stateful model, such as a KV cache
  (macOS 15+). Pass the `CoreMLState` to `CoreML::predict` in place of the model.
- **Placement.** `model.computePlan()` (macOS 14.4+) reports the device Core ML prefers for each
  operation (`CPU`, `GPU`, `NEURAL_ENGINE`) and, for ML programs, its estimated cost; use it to check
  that a model actually reaches the Neural Engine.
- Close the model (`CoreMLModel` is `AutoCloseable`) after the last execution plan that uses it.

See [`tornado-coreml/README.md`](tornado-coreml/README.md).

### 3.11 Apple Core AI — whole models queued with your kernels (`apple/coreai`)

[Core AI](https://developer.apple.com/documentation/coreai) models (`.aimodel`, macOS 27+) as library
tasks, through the Metal backend. Each `CoreAI::run` task runs a model once, with its inputs, then its
states, then its outputs as TornadoVM arrays, all used in place:

```java
CoreAIModel model = CoreAI.load("Decoder.aimodel", CoreAIOptions.prefer(ComputeUnit.GPU));

TaskGraph graph = new TaskGraph("g")
    .transferToDevice(DataTransferMode.FIRST_EXECUTION, cache)
    .transferToDevice(DataTransferMode.EVERY_EXECUTION, token, position)
    .task("mask", MyKernels::mask, context, position, mask)                           // KernelContext kernel
    .libraryTask("decode", CoreAI::run, model, token, position, mask, cache, logits)  // Core AI, in place
    .task("sample", MyKernels::sample, context, logits, next)                         // KernelContext kernel
    .transferToHost(DataTransferMode.EVERY_EXECUTION, next);
```

- **States** such as a KV cache are ordinary TornadoVM arrays: kernels can read, write and clear them.
- **Synchronisation.** On the GPU, a model is queued between the kernels around it and the host does not
  wait (`model.isQueued()`). On the CPU and the Neural Engine, the host waits for the kernels before the
  task and for the model.
- **Neural Engine and states.** Check such a model against the CPU: some ways of writing a state give
  wrong results on the Neural Engine. The README lists them.
- Close the model (`CoreAIModel` is `AutoCloseable`) after the last execution plan that uses it.

See [`tornado-coreai/README.md`](tornado-coreai/README.md).

> **cuTENSOR** (`nvidia/cutensor`, tensor contractions / einsum) is implemented
> on branch `hybrid-cutensor` but is **not part of this build**.

---

## 4. Composition patterns

### 4.1 JIT → library → JIT (single graph)

The canonical pattern from §1: a native call sandwiched between JIT tasks,
sharing buffers. Loop the plan for repeated execution — buffers are reused.

### 4.2 Library → library chains

Two native calls in one graph, the intermediate staying on-device:

```java
new TaskGraph("chain")
    .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b, c)
    .libraryTask("gemm1", Cutlass::cutlassSgemm, m, n, k, 1.0f, a, b, 0.0f, ab)  // ab = a·b
    .libraryTask("gemm2", Cutlass::cutlassSgemm, m, n, n, 1.0f, ab, c, 0.0f, e)  // e  = ab·c
    .transferToHost(DataTransferMode.EVERY_EXECUTION, e);
```

### 4.3 Shared buffers across task graphs

Persist a native result on the device and consume it in a second graph — no host
round trip:

```java
TaskGraph producer = new TaskGraph("producer")
    .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b)
    .libraryTask("gemm1", Cutlass::cutlassSgemm, m, n, k, 1.0f, a, b, 0.0f, ab)
    .persistOnDevice(ab);

TaskGraph consumer = new TaskGraph("consumer")
    .consumeFromDevice(producer.getTaskGraphName(), ab)
    .transferToDevice(DataTransferMode.FIRST_EXECUTION, c)
    .libraryTask("gemm2", Cutlass::cutlassSgemm, m, n, n, 1.0f, ab, c, 0.0f, e)
    .transferToHost(DataTransferMode.EVERY_EXECUTION, e);

try (TornadoExecutionPlan plan = new TornadoExecutionPlan(producer.snapshot(), consumer.snapshot())) {
    plan.withGraph(0).execute();
    plan.withGraph(1).execute();
}
```

### 4.4 Mixed precision in one graph

FP32 and FP16 library tasks can coexist:

```java
.libraryTask("sgemm", Cutlass::cutlassSgemm, m, n, k, 1.0f, aF, bF, 0.0f, cF)   // FloatArray
.libraryTask("hgemm", Cutlass::cutlassHgemm, m, n, k, 1.0f, aH, bH, 0.0f, dH)   // HalfFloatArray
```

---

## 5. CUDA Graphs

Because library calls ride the backend stream, they are recorded into a captured
CUDA Graph together with the surrounding kernels and transfers, then replayed
with a single `cuGraphLaunch`:

```java
try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
    plan.withCUDAGraph();          // iteration 0 captures; the rest replay
    for (int i = 0; i < iterations; i++) {
        plan.execute();
    }
}
```

Native contexts, plans, and workspaces are created in the pre-compile pass
(`prepare()`), before capture begins, so capture sees no illegal allocation.
Per-call profiler timing is disabled while capturing.

---

## 6. Execution-plan controls

Beyond `withCUDAGraph()`, a few `TornadoExecutionPlan` options matter
specifically when native library calls and JIT kernels share a plan.

| Option | What it does | Backends |
|---|---|---|
| `withPreCompilation()` | JIT every task graph up front. For hybrid plans this also runs each provider's `prepare()`, so native contexts, plans and workspaces exist before the first execution — the same reason it is a prerequisite for graph capture | all |
| `withIntraPlanConcurrency()` | Routes DAG-independent work (H2D, kernels, D2H) to separate role streams so it can overlap, with ordering preserved through device events derived from the bytecode dependency DAG. Off by default | CUDA; no-op on OpenCL/Metal |
| `withStagedTransfers()` | Stages non-batched read-only transfers through pinned host memory instead of the direct path | CUDA; no-op on OpenCL/Metal |
| `withMemoryLimit("8GB")` | Caps device memory for the plan. Worth setting explicitly when library workspaces sit alongside large operands | all |
| `withWarmUpIterations(n)` | Runs the whole plan `n` times first — transfers, compilation and execution — before the measured run | all |
| `withProfiler(ProfilerMode.CONSOLE)` | Same data as `--enableProfiler`, switched on programmatically | all |

### 6.1 Placing large, stable inputs once

`TornadoExecutionPlan.transferToDevice(Object...)` uploads the current host
contents of specific objects **without running the plan**. It is aimed at inputs
that are large and do not change — model weights, a lookup table, a mesh —
where the alternative is to let the first execution pay the whole upload, or to
run the plan once on dummy data purely to make the transfer happen:

```java
try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
    plan.withPreCompilation()
        .transferToDevice(weights);   // on the device when the call returns

    for (int i = 0; i < iterations; i++) {
        plan.execute();               // only the per-iteration inputs move
    }
}
```

Each object is uploaded by the task graphs of this plan that take it as a
parameter; graphs that do not know it ignore it. An object with no device buffer
yet gets one, so this works before the plan has ever run. Objects declared
`FIRST_EXECUTION` are not uploaded again by the first real execution.

---

## 7. Profiling

```bash
tornado --enableProfiler console -m <module>/<MainClass>
```

Library tasks report `TASK_KERNEL_TIME` (host-timed, bounded by stream markers)
alongside `BACKEND`, `DEVICE`, and `METHOD`, together with regular tasks.

To confirm native and JIT kernels share one stream, profile with **nsys**:

```bash
nsys profile --trace=cuda -o run tornado -m <module>/<MainClass>
nsys stats --report cuda_gpu_trace run.nsys-rep   # library kernels + JIT kernels, same Strm
```

---

## 8. Build, install & flags

### 8.1 Build

```bash
make BACKEND=cuda        # activates the cuda-backend Maven profile
```

The Java modules (`tornado-cublas`, `tornado-cufft`, `tornado-cudnn`,
`tornado-cusparse`, `tornado-cutlass`, `tornado-cuvs`) always compile. `cublas`, `cufft` and
`cusparse` bind straight to the toolkit through `java.lang.foreign` — no
native module at all. `cudnn` and `cutlass` still carry a native module
(`cudnn-jni` for the cudnn-frontend SDPA shim, `cutlass-jni` for `nvcc`-compiled
device code) that builds only under the `cuda-backend` profile. Either way it is
**self-guarding**: if a library/toolkit is missing, the `SymbolLookup` (or the
native `.so`) comes back empty and that provider reports `UNSUPPORTED` at
runtime rather than failing the build.

The launcher adds the provider modules to `--add-modules` automatically when the
CUDA backend is present:
`tornado.cublas, tornado.cufft, tornado.cudnn, tornado.cusparse, tornado.cutlass, tornado.cuvs`.

The Apple MLX provider (`tornado-mlx`) builds with the Metal backend and has no native module:

```bash
make BACKEND=metal       # activates the metal-backend Maven profile
```

The Apple Core ML provider (`tornado-coreml`) builds the same way, also with no native module. Core AI
(`tornado-coreai`) needs a small Swift library, which is skipped without the macOS 27 SDK.

### 8.2 Per-library install requirements

| Provider | Extra dependency | How to get it |
|---|---|---|
| cuBLAS, cuFFT | in the CUDA toolkit | nothing |
| cuBLASLt | in the CUDA toolkit | nothing |
| cuDNN | libcudnn 9 | `apt install libcudnn9-cuda-12 libcudnn9-dev-cuda-12` |
| CUTLASS | header-only, **CUDA 12+** | fetched by CMake `FetchContent` (v3.5.1); no install |
| cuSPARSE | in the CUDA toolkit | nothing |
| Apple MLX | `mlx.metallib` (MLX) | `brew install mlx`; or `-Dtornado.mlx.metallib=<path>` |
| Apple Core ML | `CoreML.framework`, macOS 13+ | part of macOS; models come from coremltools or Xcode |
| Apple Core AI | `CoreAI.framework`, macOS 27+ | part of macOS; models come from coreai-torch; building needs the macOS 27 SDK |
| cuVS | `libcuvs_c` (cuVS 26.08) | `pip install libcuvs-cu12` (or conda `libcuvs`), then add its `lib64` to `LD_LIBRARY_PATH` |
| NCCL | `libnccl.so.2` (NCCL 2.x) | `apt install libnccl2` or `pip install nvidia-nccl-cu13` (then add its `nvidia/nccl/lib` to `LD_LIBRARY_PATH`) |

The CUTLASS kernel arch defaults to
`sm_80` SASS + `compute_80` PTX (runs on all Ampere/Ada, JITs for Hopper);
override with `CUDA_ARCH=<cc>` (e.g. `CUDA_ARCH=89`).

### 8.3 Useful CLI flags

| Flag | Effect |
|---|---|
| `-m <module>/<Main>` | run a class from a named module |
| `--params "a b c"` | pass program arguments |
| `--jvm="-Xmx8g ..."` | pass JVM flags |
| `--enableProfiler console` | print per-task timings (incl. library tasks) |
| `--printKernel` | dump generated kernels for JIT tasks |
| `--threadInfo` | print the launch grid per task |
| `--debug` | verbose runtime logging |
| `--devices` | list available devices |

Run a single unit-test suite:

```bash
tornado-test -V uk.ac.manchester.tornado.unittests.cutlass.TestCutlass
```

---

## 9. Write your own provider

Adding a library needs **no core-runtime changes** — it is a module pair
discovered via `java.util.ServiceLoader`. Four steps (mirror
`tornado-native-libs/tornado-cudnn`; the module goes next to it under `tornado-native-libs/`,
see the checklist in [`tornado-native-libs/README.md`](README.md)):

**1. Factory** — build a `LibraryTaskDescriptor`:

```java
public final class MyLib {
    public static final String LIBRARY_NAME = "vendor/mylib";

    public static LibraryTaskDescriptor myOp(int n, FloatArray in, FloatArray out) {
        Access[] access = { Access.READ_ONLY, Access.READ_ONLY, Access.WRITE_ONLY };
        return new LibraryTaskDescriptor()
            .withLibrary(LIBRARY_NAME)
            .withFunction("myOp")
            .withParameters(new Object[] { n, in, out })
            .withAccess(access);
    }
}
```

**2. Provider** — implement `TornadoLibraryProvider`:

```java
public final class MyProvider implements TornadoLibraryProvider {
    public String libraryName() { return MyLib.LIBRARY_NAME; }

    public boolean canHandle(TornadoXPUDevice device) {
        return device instanceof TornadoNativeStreamSupport;   // CUDA and Metal
    }

    public LibraryContext createContext(TornadoXPUDevice device, long planId) {
        long stream = ((TornadoNativeStreamSupport) device).getNativeStream(planId);
        return new MyContext(MyNativeLib.createHandle(), stream);  // bind stream here
    }

    public void prepare(LibraryTaskDescriptor d, LibraryContext ctx) {
        // idempotent: create/cache per-shape plans + workspace BEFORE capture
    }

    public void dispatch(String fn, LibraryInvocation call) {
        long dIn  = call.getDevicePointer(1);      // reference args → device pointers
        long dOut = call.getDevicePointer(2);
        int  n    = (int) call.getArg(0);          // scalars → boxed values
        MyNativeLib.myOp(((MyContext) call.getContext()).handle, n, dIn, dOut, stream);
    }

    public void destroyContext(LibraryContext ctx) { /* free plans, workspace, handle */ }
}
```

**3. Register** in `module-info.java`:

```java
open module tornado.mylib {
    requires transitive tornado.api;
    requires tornado.runtime;
    exports vendor.mylib;
    provides uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider
        with vendor.mylib.provider.MyProvider;
}
```
…and add the same class name to
`src/main/resources/META-INF/services/uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider`.

**4. Native binding** — bind the library's calls with `java.lang.foreign`
directly in `MyNativeLib.java` (see `CuBlasNativeLib`): a `SymbolLookup`
resolved at class-init time and one downcall handle per entry point, no
separate module or build step. Only add a `tornado-native-libs/mylib-jni` CMake
module (see `cudnn-jni` for a host library, `cutlass-jni` for one that
compiles device code) under the `cuda-backend` profile — plus wiring in
`tornado-native-libs/pom.xml`'s `cuda-backend` profile, `tornado-assembly`
(`assembly.xml` + `pom.xml`), and `tornado.py` (`--add-modules`) — when the
library needs actual compiled C/C++, not just a symbol table.

Key SPI types (in `tornado-runtime/.../runtime/library/spi/`):

- **`TornadoLibraryProvider`** — the interface above.
- **`LibraryContext`** — marker; your per-`(device, plan)` state (handle, stream,
  plan cache, workspace).
- **`LibraryInvocation`** — per-call payload: `getArg(i)`, `getDevicePointer(i)`,
  `isReference(i)`, `getContext()`, `getTuning()`.
- **`TornadoNativeStreamSupport`** — `getNativeStream(planId)` / `getNativeContext(planId)`,
  implemented by the CUDA and Metal backend devices. On CUDA they return the plan's
  `CUstream` and `CUcontext`; on Metal the plan's `MTLCommandQueue` and the `MTLDevice`
  that owns it. On Metal, `getNativeStream` first commits and waits for the kernels
  batched on that queue, so library work encoded on it runs after earlier TornadoVM work.

---

## 10. Reference: layout, data types, alignment

- **Layout.** CUTLASS and cuSPARSE are **row-major** (match TornadoVM arrays
  directly). **cuBLAS is column-major** — pass the transpose op or swap operands.
- **Data types.** `FloatArray` (FP32), `HalfFloatArray` (FP16, via
  `new HalfFloat(float)` / `.get(i).getFloat32()`), `DoubleArray` (FP64, cuFFT
  Z2Z). Device pointer = the array's element 0.
- **Alignment.** Guaranteed 8-byte. The FP16 CUTLASS kernels therefore need
  `k, n` multiples of 4.
- **`beta != 0`.** The output operand becomes `READ_WRITE`; transfer its initial
  values to device if they matter.
- **Batching.** `withBatch(...)` is not supported for library tasks; use a
  library's own batched entry point (e.g. `cublasSgemmStridedBatched`).

---

## 11. Troubleshooting

| Symptom | Cause & fix |
|---|---|
| Test reports `UNSUPPORTED` | Default device is not CUDA, or the native `.so` / vendor library is missing. Build `make BACKEND=cuda`; install the library (§8.2). |
| `UnsatisfiedLinkError: libtornado-<x>` | Native module was skipped at build time (library not found). Set the corresponding `*_ROOT` and rebuild. |
| CUTLASS FP16 rejects a shape | `k` or `n` not a multiple of 4 (8-byte alignment). Pad, or use `cutlassSgemm` (FP32, unconstrained). |
| Wrong result from cuBLAS | Column-major mismatch — transpose (SGEMV) or swap operands (SGEMM). |
| MLX task fails with ``Library `apple/mlx` is not supported`` | Default device is not Metal, or `mlx.metallib` is missing. Build `make BACKEND=metal`; `brew install mlx`. |
| Core AI task fails with ``Library `apple/coreai` is not supported`` | Default device is not Metal, macOS is older than 27, or TornadoVM was built without the macOS 27 SDK. |
| Core ML task fails with ``Library `apple/coreml` is not supported`` | Default device is not Metal, or macOS is older than 13. Build `make BACKEND=metal`. |
| `Core ML model ... takes N inputs ... and M outputs ..., not K arrays` | Pass every input, then every output, in `model.getInputs()` / `getOutputs()` order. |
| `... started with CoreML::predictAsync and not awaited` | Add a `CoreML::await` task on an output of that prediction, before anything uses its arrays again. |
| `MLX <op>: no TornadoVM/MLX kernel takes these arguments` | The arguments are outside what the TornadoVM/MLX kernels reproduce (dtype or shape). Change the shape (e.g. reduce trailing axes) or the dtype. |
| `CUDA_ERROR_LAUNCH_FAILED` after a tensor-core call | The kernel was built for the wrong SM. Rebuild with `CUDA_ARCH=<your cc>`. |

---

## See also

- `docs/source/hybrid-api.rst` — architecture reference (SPI internals).
- Per-provider READMEs (index: [`tornado-native-libs/README.md`](README.md)), under
  `tornado-native-libs/`: `tornado-cublas/`, `tornado-cufft/`, `tornado-cudnn/`,
  `tornado-cutlass/`, `tornado-cusparse/`, `tornado-cuvs/`, `tornado-mlx/`,
  `tornado-coreml/`, `tornado-coreai/`.
- Unit tests double as worked examples:
  `tornado-unittests/.../unittests/{cublas,cufft,cudnn,cusparse,cutlass,cuvs,mlx,coreml,coreai}/`.
