<img src="etc/tornadovm-logo.png#gh-light-mode-only" alt="TornadoVM logo" width="260"><img src="etc/tornadovm-logo-dark.png#gh-dark-mode-only" alt="TornadoVM logo" width="260">

# Run Java on GPUs

**TornadoVM compiles Java bytecode into GPU kernels at run time.** Start with a Java loop, mark independent iterations with `@Parallel`, and run the same method on a CPU and GPU. Keep the rest of your application on the JVM.

[![GPU CI](https://github.com/beehive-lab/TornadoVM/actions/workflows/gpu-ci.yml/badge.svg)](https://github.com/beehive-lab/TornadoVM/actions/workflows/gpu-ci.yml)
[![Tornado API](https://img.shields.io/maven-central/v/io.github.beehive-lab/tornado-api?logo=apache-maven&color=blue&label=Tornado%20API)](https://central.sonatype.com/artifact/io.github.beehive-lab/tornado-api)
[![Install with SDKMAN!](https://img.shields.io/badge/Install%20with-SDKMAN!-2c7a7b?logo=sdkman&logoColor=white)](https://sdkman.io/sdks/tornadovm/)
[![Docs](https://img.shields.io/badge/docs-readthedocs-blue)](https://tornadovm.readthedocs.io/en/latest/)
[![Slack](https://img.shields.io/badge/chat-Slack-4A154B?logo=slack)](https://join.slack.com/t/tornadovmcommunity/shared_invite/zt-3ai2wyqva-bKz~cQRFlaJ~ZnPrbkwIEw)

## Try a GPU in one command

With [JBang](https://www.jbang.dev/download/) and a GPU driver, run a 7 × 7 image blur and check all **786,432 pixels** against single-thread Java.

```bash
jbang demo@beehive-lab/jbang-catalog/f0cecca32098b257448870510f16ae3728b2c4b5
```

JBang fetches JDK 25 if needed and the TornadoVM 8.3.1 jars from Maven Central. Review the [pinned Java source](https://github.com/beehive-lab/jbang-catalog/tree/f0cecca32098b257448870510f16ae3728b2c4b5/gpu) before accepting its trust prompt. CUDA needs NVRTC from the toolkit. Other options include vendor OpenCL, Metal on Apple silicon and experimental HIP on Linux.

**[Run the notebook in Colab](https://colab.research.google.com/github/beehive-lab/TornadoVM/blob/b78c00bfc4d90a6e7672781b98a52c25fdb000a9/docs/TornadoVM-GPU.ipynb)** · [Watch the 9-second demo](docs/source/_static/gpu/demo.mp4) · [Check supported devices](https://tornadovm.readthedocs.io/en/latest/installation.html)

| I want to… | Start here |
|---|---|
| **Try a GPU** | [Compare four workloads and see the raw results](https://github.com/beehive-lab/TornadoVM/discussions/1478). Replace `demo@` above with `doctor@` to list visible GPUs. |
| **Build an application** | [Run a single Java file](https://github.com/beehive-lab/jbang-catalog/blob/f0cecca32098b257448870510f16ae3728b2c4b5/gpu/starter/src/main/java/FirstGpu.java), [start a Maven project](https://github.com/beehive-lab/jbang-catalog/tree/f0cecca32098b257448870510f16ae3728b2c4b5/gpu/starter), or [install the SDK](#install-via-sdkman). |
| **Use a Java framework** | [Try a local LLM with Spring AI, Quarkus or LangChain4j](https://github.com/beehive-lab/jitllm/tree/0241977be99efd3ec355749cdd377c9943402104/examples/local-ai), or [trace a Spark UDF through a RAPIDS fork](https://github.com/NVIDIA/cudf-spark/discussions/17632). |

<img src="docs/source/_static/gpu/mandelbrot.png" width="290" align="right" alt="A Mandelbrot image produced by the same Java method on NVIDIA and Intel GPUs">

### What changes after the first call?

The blur took **206.887 ms on its first GPU call** on an RTX 4090 with CUDA. After warm-up, the median was **0.413 ms including transfers**, compared with **8.079 ms for a single Java thread**. These timings cover one loop on one machine and exclude JVM startup. [See all samples and the measurement method](https://github.com/beehive-lab/jbang-catalog/tree/f0cecca32098b257448870510f16ae3728b2c4b5/challenge).

Try `mandelbrot@` in place of `demo@` to draw this image. The GPU produced identical pixels on NVIDIA CUDA, NVIDIA OpenCL and Intel OpenCL.

[Explore first and warm runs locally](docs/source/_static/gpu) by opening `index.html` in a checkout. [Notebook source](docs/TornadoVM-GPU.ipynb) · [Coding agent guide](.agents/skills/tornadovm-kernels/SKILL.md) · [llms.txt](llms.txt)

<br clear="all">

**TornadoVM 8.3.1** supports JDK 21–27. On NVIDIA hardware, combine Java kernels with cuBLAS, cuFFT, cuDNN or cuDF tasks and use Tensor Core intrinsics. [Compare Java MathDx Tile with cuTile Python](https://github.com/NVIDIA/nvmath-python/discussions/78) · [Changelog](https://tornadovm.readthedocs.io/en/latest/CHANGELOG.html) · [Website](https://www.tornadovm.org) · [Documentation](https://tornadovm.readthedocs.io/en/latest/)

---

## Choose a programming model

TornadoVM gives you three Java APIs for writing GPU kernels, from the least to the most explicit about how work maps onto the hardware. All three build the same `TaskGraph`, run through the same `TornadoExecutionPlan`, and can be mixed in a single graph. Here's one computation, dense matrix multiplication, `C = A × B`  written all three ways:

<table>
<tr>
<th width="50%">Loop Parallel API (<code>@Parallel</code>)</th>
<th width="50%">KernelContext API</th>
</tr>
<tr>
<td valign="top">

```java
void matmul(Matrix2DFloat A,
     Matrix2DFloat B,
     Matrix2DFloat C, int size) {
  for (@Parallel int i=0; i<size; i++) {
    for (@Parallel int j=0; j<size; j++) {
      float sum = 0f;
      for (int k=0; k<size; k++)
        sum += A.get(i,k)*B.get(k,j);
      C.set(i, j, sum);
    }
  }
}

// TornadoVM infers the thread
// mapping from the @Parallel loops.
```

</td>
<td valign="top">

```java
void matmul(KernelContext ctx,
     FloatArray A, FloatArray B,
     FloatArray C, int size) {
  int row = ctx.globalIdx;
  int col = ctx.globalIdy;
  float sum = 0f;
  for (int k=0; k<size; k++)
    sum += A.get(k*size+row)
         * B.get(col*size+k);
  C.set(col*size+row, sum);
}

// You name the thread; TornadoVM
// still owns memory + dispatch.
```

</td>
</tr>
<tr>
<th colspan="2">TileContext API (CuTile) 🆕 — CUDA backend only</th>
</tr>
<tr>
<td colspan="2">

```java
void matmul(TileContext tc, HalfFloatArray A, HalfFloatArray B, FloatArray C,
            int m, int n, int k) {
  PartitionView aView = tc.partition(tc.view(A, m, k), TILE, TILE);
  PartitionView bView = tc.partition(tc.view(B, k, n), TILE, TILE);
  PartitionView cView = tc.partition(tc.view(C, m, n), TILE, TILE);

  Tile acc = tc.zeros(DType.F32, TILE, TILE);
  for (int step = 0; step < k / TILE; step++) {
    acc = tc.mma(aView.load(tc.bidX(), step), bView.load(step, tc.bidY()), acc);
  }
  cView.store(acc, tc.bidX(), tc.bidY());
}

// No thread index, no shared memory, no barrier, no instruction shape —
// the tile compiler picks them.
```

</td>
</tr>
</table>

Pick the one that matches how much control you need: `@Parallel` when TornadoVM should infer the thread mapping for you, `KernelContext` when you want CUDA/OpenCL/SYCL-style explicit thread indexing, and `TileContext` when you'd rather program in **tiles** than threads and let the tile compiler pick the tensor-core instructions. Each is covered in depth below. [Programming guide →](https://tornadovm.readthedocs.io/en/latest/programming.html)

---

## Loop Parallel API (`@Parallel`)

The simplest of the three models. You just annotate the parallel loops with `@Parallel` and TornadoVM infers the whole launch configuration (global bounds, local work size) for you. Because the annotation is the only GPU-specific part, the same method also runs unmodified on the plain sequential JVM path, which makes it the easiest style to write and debug first.

Full runnable example: [MatrixMultiplication2D.java](tornado-examples/src/main/java/uk/ac/manchester/tornado/examples/compute/MatrixMultiplication2D.java). [Programming guide →](https://tornadovm.readthedocs.io/en/latest/programming.html#loop-parallel-api)

---

## KernelContext API

Write the kernel in Java with the same thread-indexing model you'd use in CUDA: global/local thread IDs, local memory, and barriers, with identical semantics across CUDA, OpenCL, and SYCL. TornadoVM still JIT-compiles the bytecode to a GPU kernel at runtime and manages all host↔device data transfers for you; on NVIDIA GPUs that kernel is emitted as **CUDA PTX** and compiled through NVRTC to a native cubin.

`KernelContext` gives you the full GPU programming model while TornadoVM handles memory management and runs the *identical* code across all four backends. Don't need that control? Drop `KernelContext` and use the Loop Parallel API above instead — both styles can be combined in the same `TaskGraph`. Full runnable example: [MatrixMultiplication2DV1.java](tornado-examples/src/main/java/uk/ac/manchester/tornado/examples/kernelcontext/compute/MatrixMultiplication2DV1.java). [Programming guide →](https://tornadovm.readthedocs.io/en/latest/programming.html#kernel-context-api)

---

<a id="tilecontext-api-cutile"></a>
## TileContext API (CuTile) 🆕

A task whose kernel takes a **`TileContext`** is compiled through **NVIDIA CUDA Tile** (`nvcc -tilecubin --tile-only`) instead of the SIMT path. You write what **one tile block** does; the tile compiler decides how many threads back it, which tensor-core instruction to issue, and how tiles move through shared memory. **Nothing in the API names a thread, a warp or a fragment.**

```java
WorkerGrid2D worker = new WorkerGrid2D(n / TILE, n / TILE);   // TILE BLOCKS, not threads
```

- **It composes with everything else.** A `@Parallel` kernel, a `KernelContext` kernel, a `TileContext` kernel and a native cuBLAS call sit in one `TaskGraph`, share device buffers on one stream, and are captured into **a single CUDA Graph** replayed with one launch — see [`TestTileChaining`](tornado-unittests/src/main/java/uk/ac/manchester/tornado/unittests/tile/TestTileChaining.java).
- **It is still ordinary Java.** Every `TileContext` operation has a JVM implementation, so the same method runs and debugs on the CPU.
- **Tile shapes are compile-time constants; extents are not.** The shape specialises the kernel, the problem size does not.

[Tile API guide →](docs/source/tile-api.rst) · [runnable examples](tornado-examples/src/main/java/uk/ac/manchester/tornado/examples/tile) (matmul three ways, softmax, attention, quantized projection)

---

## 🟩 The NVIDIA ecosystem, native to Java

On NVIDIA hardware, TornadoVM is an open-source on-ramp to the whole CUDA software stack, callable from the same `TaskGraph` you already use. Generated kernels and native library calls **share TornadoVM-managed device buffers on one CUDA stream**, so a JIT-compiled kernel can feed a cuBLAS call and consume its output with no extra copies and no host synchronization.

| Capability | What it gives Java developers |
|---|---|
| **CUDA backend** | Java bytecode → TC → **CUDA C++ → NVRTC → cubin**, JIT-compiled and specialized to your data sizes and GPU at runtime. |
| **cuBLAS / cuBLASLt** library tasks | SGEMV, SGEMM, strided-batched, TF32 and FP16 GemmEx on Tensor Cores, and cuBLASLt with plan caching and fused `BIAS` / `GELU_BIAS` epilogues — one library task replaces a GEMM plus a separate activation kernel. |
| **cuFFT** library tasks | C2C, R2C / C2R, and Z2Z transforms (1D and 2D) with capture-safe plan caching; FFT-filter pipelines mix with JIT kernels in one graph. |
| **cuDNN** library tasks | Deep-learning primitives through the cuDNN graph API, including fused scaled-dot-product (flash) attention via cudnn-frontend. |
| **cuDF** library tasks | RAPIDS relational primitives — multi-key ordering, grouped `SUM`/`MIN`/`MAX`/`MEAN`/`COUNT` over several columns, whole-column reductions, inclusive scan, inner join and stream compaction — the cross-row operations no `@Parallel` loop expresses. A generated projection can feed a cuDF group-by in one graph, with the intermediate never leaving the device. |
| **Tensor Core MMA intrinsics** | `mma.sync` exposed through `KernelContext` (`mmaLoadA/B`, `mma`, `mmaStore`) — FP16 (`m16n8k16` → FP32) and INT8 (`m16n8k32` → INT32), with swizzled shared-memory staging. Not a binding: real CUDA generated from Java. |
| **CUDA Graphs** | `executionPlan.withCUDAGraph()` records kernels, library calls, and transfers into a captured graph and replays them with a single `cuGraphLaunch`. |
| **CUDA Tile** (`TileContext`) 🆕 | A second compilation path: kernels written over *tiles* go through `nvcc -tilecubin`, and the tile compiler picks the threads, the tensor-core instruction, and the shared-memory staging. [Details](#tilecontext-api-cutile). |

Mixing your own kernels with NVIDIA's tuned libraries looks like this:

```java
TaskGraph tg = new TaskGraph("hybrid")
    .transferToDevice(DataTransferMode.EVERY_EXECUTION, matrix, vector)
    .task("preprocess", MyKernels::preprocess, matrix)              // JIT-compiled Java kernel
    .libraryTask("gemv", CuBlas::cublasSgemv,                       // native cuBLAS call
            CUBLAS_OP_T, m, n, alpha, matrix, lda, vector, incx, beta, output, incy)
    .task("postprocess", MyKernels::activate, output)              // JIT-compiled Java kernel
    .transferToHost(DataTransferMode.EVERY_EXECUTION, output);

try (TornadoExecutionPlan plan = new TornadoExecutionPlan(tg.snapshot())) {
    plan.withCUDAGraph().execute();   // captured once, replayed each iteration
}
```

Library bindings are discovered via Java `ServiceLoader`, bind the calls through `java.lang.foreign` (a JNI module only if the library genuinely needs compiled C/C++), and any native library joins the graph with no core runtime changes. All library modules (cuBLAS, cuFFT, cuDNN, cuSPARSE, cuRAND, cuDF, CUTLASS, cuVS, NCCL, CLBlast, Apple MLX) live in [`tornado-native-libs/`](tornado-native-libs/README.md), with the [hybrid API guide](tornado-native-libs/HYBRID_API_GUIDE.md). TornadoVM is a member of the **NVIDIA Inception Program** and has presented this work at **NVIDIA GTC**. [Hybrid API guide →](https://tornadovm.readthedocs.io/en/latest/)


---

## Fast start-up: Project Leyden and GraalVM native image

TornadoVM's compiler, TC is writen in modern Java, so
applications can use a **Project Leyden AOT cache** (JDK 25+), **AppCDS**, or be built into a
**GraalVM native image** (GraalVM for JDK 25+). Saxpy on an RTX 4090 starts in about 0.3 s from
an AOT cache or as a native image with only the CUDA backend loaded, instead of 0.6 s.

```bash
tornado --aotCache app.aot --classpath app.jar com.example.Main   # Leyden: the first run writes the cache
tornado-native-image -cp app.jar -o app com.example.Main          # GraalVM native image: ./app
```

Commands, JDK requirements and measurements: [LEYDEN_GRAALVM_NATIVE_IMAGE.md](LEYDEN_GRAALVM_NATIVE_IMAGE.md).

---

## What people build with it

| Project | What it shows |
|---|---|
| 🦙 [**jitllm**](https://github.com/beehive-lab/jitllm) | LLM inference (Llama 3, Qwen 3, Mistral, Phi-3, Granite, DeepSeek distills) in pure Java — **117 tok/s on an RTX 5090**, official GPU engine for [LangChain4j](https://docs.langchain4j.dev/integrations/language-models/jitllm/) and [Quarkus](https://docs.quarkiverse.io/quarkus-langchain4j/dev/jitllm-chat-model.html) |
| [**MathDx Tile**](https://github.com/mikepapadim/tornadovm-mathdx-tile-demo/blob/72d7a2af1907233421415d1e6c51925f6a1eb257/PARITY.md) | Java and NVIDIA cuTile Python solve the same 10,000 systems and check against FP64. |
| [**Beestream**](https://github.com/beestream-ai/beestream/tree/1c9c761c62b65db02a9b48c8a2ab6287ad09f9b2/use/first-run) | JVM UDFs through a RAPIDS fork and GPU maintenance of Iceberg tables with CPU reference checks. |
| 🔆 [**TornadoVM-Ray-Tracer**](https://github.com/Vinhixus/TornadoVM-Ray-Tracer) | Real-time ray tracing in Java, interactive frame rates on consumer GPUs |
| 📷 [**kfusion-tornadovm**](https://github.com/beehive-lab/kfusion-tornadovm) | KinectFusion 3D reconstruction — a full computer-vision pipeline on integrated and discrete GPUs |
| 📷 Gaia Mission (ESA) | High-performance algorithms for space exploration at the European Space Agency use TornadoVM |


TornadoVM is used to accelerate machine learning and deep learning, computer vision, physics simulations, financial applications, computational photography, and signal processing. Building something with TornadoVM? [Tell us](https://github.com/beehive-lab/TornadoVM/discussions) — we feature community projects.

<!-- TODO: add a "Used in production by" line once 2–3 adopters agree to be named -->

---

## ⚡ Quick start

### SDK prerequisites

- min **JDK 21** — `JAVA_HOME` must point to it
- GCC/G++ ≥ 13, plus the driver for your target (OpenCL runtime, CUDA Toolkit, ROCm for HIP, or macOS for Metal)
- For the NVIDIA library tasks (cuBLAS / cuFFT / cuDNN): the **CUDA Toolkit** with the corresponding libraries; for cuDF, RAPIDS libcudf (see `tornado-native-libs/tornado-cudf/README.md`); on systems with multiple toolkits, `/usr/local/cuda` (or `$CUDA_PATH`) is preferred

### Install via SDKMAN!

```bash
sdk install tornadovm
```

Pick a backend-specific build if you prefer a smaller install. Candidate versions are per-JDK (swap `jdk21` below for `jdk22plus` to install a build for that JDK line):

| Backend | SDKMAN! version | Targets |
|---|---|---|
| OpenCL *(default)* | `8.3.1-opencl` | NVIDIA / AMD / Intel GPUs, multi-core CPUs, FPGAs |
| CUDA | `8.3.1-cuda` | **NVIDIA GPUs (CUDA) — codegen, Tensor Cores, cuBLAS/cuFFT/cuDNN/cuDF library tasks** |
| Metal 🆕 | `8.3.1-metal` | Apple Silicon GPUs (M1–M4), natively via MSL |
| HIP | `8.3.1-hip` | AMD GPUs on Linux x64 (ROCm 7) |

Binaries are also on the [official website](https://www.tornadovm.org/downloads). For [Docker](https://github.com/beehive-lab/docker-tornado#docker-for-tornadovm) and [AWS (CPUs/GPUs)](https://tornadovm.readthedocs.io/en/latest/cloud.html) see the linked guides.

### Verify your devices

```bash
tornado --devices
```

### Run your first program

```bash
# Unix (Linux/macOS)
java @$TORNADOVM_HOME/tornado-argfile \
  -cp $TORNADOVM_HOME/share/java/tornado-misc/tornado-examples-8.3.1.jar \
  uk.ac.manchester.tornado.examples.compute.MatrixVectorRowMajor

# Windows 10+
java @%TORNADOVM_HOME%\tornado-argfile ^
  -cp %TORNADOVM_HOME%\share\java\tornado-misc\tornado-examples-8.3.1.jar ^
  uk.ac.manchester.tornado.examples.compute.MatrixVectorRowMajor
```

More examples — NBody, DFT, KMeans, matrix kernels, reductions: [tornado-examples](tornado-examples/src/main/java/uk/ac/manchester/tornado/examples)

---

## 📦 Use TornadoVM in your project

Maven Central coordinates are per-JDK — pin the `-jdk21` / `-jdk22plus` version matching the JDK you build with:

```xml
<dependencies>
  <dependency>
    <groupId>io.github.beehive-lab</groupId>
    <artifactId>tornado-api</artifactId>
    <version>8.3.1-jdk21</version>
  </dependency>
  <dependency>
    <groupId>io.github.beehive-lab</groupId>
    <artifactId>tornado-runtime</artifactId>
    <version>8.3.1-jdk21</version>
  </dependency>
  <!-- One or more backends: tornado-drivers-opencl, tornado-drivers-metal, tornado-drivers-cuda, tornado-drivers-hip -->
  <dependency>
    <groupId>io.github.beehive-lab</groupId>
    <artifactId>tornado-drivers-opencl</artifactId>
    <version>8.3.1-jdk21</version>
  </dependency>
</dependencies>
```

**No SDK needed.** Every backend binds its native library (OpenCL, Metal, CUDA driver, ROCm HIP runtime) through `java.lang.foreign`, so these jars are a complete runtime on the plain classpath. `tornado-drivers-opencl` and `tornado-drivers-metal` are on Maven Central from the release after 8.0.0; `tornado-drivers-hip` from the release after 8.2.0 (it needs ROCm installed, but not the TornadoVM SDK). The JVM flags:

- `--enable-native-access=ALL-UNNAMED`: silences the restricted-method warning.
- `--enable-preview`: `-jdk21` artifacts only.
- `-Dtornado.enabled.backends=opencl|metal|cuda|hip`: picks a backend when several are on the classpath.

Settings and code-cache dumps go to `$TORNADOVM_HOME` if set, otherwise `~/.tornadovm` (override with `-Dtornado.home=...`).

The same with [JBang](https://www.jbang.dev):

```java
//JAVA 25
//DEPS io.github.beehive-lab:tornado-runtime:8.3.1-jdk22plus
//DEPS io.github.beehive-lab:tornado-drivers-opencl:8.3.1-jdk22plus
//JAVA_OPTIONS --enable-native-access=ALL-UNNAMED
```

For `-jdk21` artifacts use `//JAVA 21` and add `//PREVIEW`.

---

## ❓ FAQ


<details>
<summary><b>What can TornadoVM do on NVIDIA GPUs specifically?</b></summary>

On NVIDIA hardware TornadoVM JIT-compiles your Java kernels to **CUDA PTX** and compiles them through NVRTC to native cubins. On top of that, it integrates the NVIDIA software ecosystem directly into the `TaskGraph`: **cuBLAS / cuBLASLt** (including TF32 and FP16 GemmEx on Tensor Cores and fused epilogues), **cuFFT**, **cuDNN** (including fused flash attention) and **cuDF** (RAPIDS relational primitives) are available as *library tasks* that share device buffers and a CUDA stream with your generated kernels. You can also target **Tensor Cores** directly from Java via `mma.sync` intrinsics (FP16 and INT8), and capture the whole pipeline into a **CUDA Graph** for single-launch replay. On `develop` there is a second compilation path as well: a kernel taking a **`TileContext`** is compiled through **NVIDIA CUDA Tile**, where a tile rather than a thread is the unit of work. See [The NVIDIA ecosystem, native to Java](#-the-nvidia-ecosystem-native-to-java).
</details>

<details>
<summary><b>What's the licensing situation for commercial use?</b></summary>

All of TornadoVM — the API, runtime, compiler and drivers — is licensed under **Apache 2.0**, so it can be used freely in commercial and open-source applications. See [License](#license).
</details>

<details>
<summary><b>Does it replace my JVM?</b></summary>

No. TornadoVM is a plug-in to your existing OpenJDK or GraalVM installation. It complements the JVM with the ability to offload selected tasks to accelerators, handling device memory management and kernel orchestration. Everything else in your application runs on the JVM as normal.
</details>

<details>
<summary><b>Which hardware is supported?</b></summary>

Multi-core CPUs; dedicated GPUs from NVIDIA, AMD, and Intel; and integrated GPUs (Apple Silicon M1–M4, Intel HD Graphics, ARM Mali). Backends can be installed individually or together, and tasks can migrate between devices at runtime. NVIDIA GPUs can be driven either through the **CUDA** backend (with the library and Tensor Core features above) or through the OpenCL backend. AMD GPUs can be driven through the **HIP** backend (HIP C++ compiled by hipRTC; build from source with `make BACKEND=hip`) or through the OpenCL backend.
</details>

<details>
<summary><b>How fast is it?</b></summary>

It depends on the workload — data-parallel kernels with enough arithmetic intensity see order-of-magnitude speedups over sequential Java; see the [benchmarking guide](https://tornadovm.readthedocs.io/en/latest/benchmarking.html) and the [jitllm project](https://github.com/beehive-lab/jitllm) for end-to-end numbers on real applications (e.g. **117 tok/s for Llama-3 inference on an RTX 5090**). For compute-bound linear algebra, the cuBLAS library tasks reach the tuned vendor throughput — including full FP16 Tensor Core rates — from Java.
</details>

---

## 🤝 Contributing & community

- 💬 Questions and ideas: [GitHub Discussions](https://github.com/beehive-lab/TornadoVM/discussions) or the [TornadoVM Slack](https://join.slack.com/t/tornadovmcommunity/shared_invite/zt-3ai2wyqva-bKz~cQRFlaJ~ZnPrbkwIEw)
- 🛠️ Building from source: [INSTALL_FROM_SOURCE.md](INSTALL_FROM_SOURCE.md)
- 📋 How to contribute: [CONTRIBUTING.md](CONTRIBUTING.md) · [`good first issue`](https://github.com/beehive-lab/TornadoVM/issues?q=is%3Aissue+is%3Aopen+label%3A%22good+first+issue%22)
- 🤖 Working with an AI coding agent? The repo ships a [TornadoVM developer skill](tornadovm-skill.skill) (build, test, debug workflows) for Claude.
- 🏛️ Academic & industrial collaborations: [contact us](https://www.tornadovm.org/contact-us)

---

## 📚 Resources & publications

Videos, presentations, and articles: [resources](https://tornadovm.readthedocs.io/en/latest/resources.html). Selected academic publications: [publications](https://tornadovm.readthedocs.io/en/latest/publications.html).

If you use **TornadoVM ≥ 0.2** in research, please cite:

```bibtex
@inproceedings{Fumero:DARHH:VEE:2019,
 author    = {Fumero, Juan and Papadimitriou, Michail and Zakkak, Foivos S. and
              Xekalaki, Maria and Clarkson, James and Kotselidis, Christos},
 title     = {{Dynamic Application Reconfiguration on Heterogeneous Hardware}},
 booktitle = {Proceedings of the 15th ACM SIGPLAN/SIGOPS International
              Conference on Virtual Execution Environments},
 series    = {VEE '19},
 year      = {2019},
 doi       = {10.1145/3313808.3313819},
 publisher = {Association for Computing Machinery}
}
```

For **Tornado 0.1** (initial release), cite [Clarkson et al., ManLang '18](https://doi.org/10.1145/3237009.3237016).

## License

TornadoVM is licensed under the [Apache License, Version 2.0](LICENSE). Third-party components and their licences, including code compiled into the native libraries, are listed at the end of [LICENSE](LICENSE).

## Acknowledgments

Partially funded by [Intel Corporation](https://www.intel.com/) and by EU & UKRI grants (most recent first): [AERO](https://aero-project.eu/) (101092850), [P2CODE](https://p2code-project.eu/) (101093069), [ENCRYPT](https://encrypt-project.eu) (101070670), [TANGO](https://tango-project.eu) (101070052), [ELEGANT](https://www.elegant-h2020.eu/) (957286), [E2Data](https://e2data.eu) (780245), [ACTiCLOUD](https://acticloud.eu) (732366); and EPSRC grants [PAMELA](http://apt.cs.manchester.ac.uk/projects/PAMELA/) (EP/K008730/1) and [AnyScale Apps](https://gow.epsrc.ukri.org/NGBOViewGrant.aspx?GrantRef=EP/L000725/1) (EP/L000725/1).

Meet the [team](https://www.tornadovm.org/about-us).
