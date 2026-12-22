# Working on TornadoVM

TornadoVM compiles Java bytecode to GPU code (OpenCL C, CUDA C, HIP, Metal) at run time. Notes for coding agents, and
a short reference for people. The skills in `.claude/skills` go into more depth; start with
`.claude/skills/tornadovm/SKILL.md`.

## Hard rule: kernels use `KernelContext`, never `@Parallel`

Never write a kernel with the `@Parallel` loop API (nor `@Reduce`, which depends on it). This covers new kernels, tests,
examples, benchmarks and documentation. Write it with `KernelContext`, and give its size with a `WorkerGrid`:

```java
static void scale(KernelContext context, FloatArray in, FloatArray out) {
    int i = context.globalIdx;
    out.set(i, in.get(i) * 2);
}

KernelContext context = new KernelContext();
GridScheduler grid = new GridScheduler("s0.t0", new WorkerGrid1D(size));
TaskGraph graph = new TaskGraph("s0") //
        .transferToDevice(DataTransferMode.FIRST_EXECUTION, in) //
        .task("t0", Example::scale, context, in, out) //
        .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
    plan.withGridScheduler(grid).execute();
}
```

## Modules

| Module | Content |
|---|---|
| `tornado-api` | What applications use: `TaskGraph`, `TornadoExecutionPlan`, array types, exceptions, options |
| `tornado-runtime` | Task graphs, their bytecode and its interpreter, profiler |
| `tornado-compiler` | TC, the compiler from Java bytecode to kernel source (`tc-*`) |
| `tornado-drivers` | One module per backend, and `drivers-common` |
| `tornado-native-libs` | Library tasks: cuBLAS, cuDNN, MLX, ... |
| `tornado-unittests` | The tests that need a device. They are in `src/main/java` |

`cuda` and `hip`, and `opencl` and `metal`, are near copies of each other: a fix in one usually belongs in all four.

## Build and check

```bash
export JAVA_HOME=<a JDK 21 or newer>
make BACKEND=opencl,cuda          # any of opencl, cuda, hip, metal
source setvars.sh
make checkstyle                   # CI requires it
make test-nogpu                   # compiler, API and runtime tests; no device needed
tornado --devices                 # the <backend>:<device> ids
tornado-test --device 1:0 --json result.json uk.ac.manchester.tornado.unittests.arrays.TestArrays
tornado-test --quickPass --json result.json
```

Read `result.json`, not the console output. It has the status of every test, the exception, error code and message of
every failure, and the JVMs that crashed. `whitelisted` marks known failures. `UNSUPPORTED` means that a test did not run:
it says nothing about a change.

A new device test needs a `TestEntry` in `tornado-assembly/src/bin/tornado-test` to be part of the full run.

## Errors

`docs/source/error-codes.rst` has the codes and the rules. In short:

- Throw a TornadoVM exception with the original one as its cause. Checkstyle rejects `printStackTrace()`,
  `System.exit` and `new RuntimeException` in the API, runtime, drivers and native libraries.
- The message says what failed, with which values, and what to change.
- Log and continue only if the program is still correct without the operation.
- Never make a test pass by catching or whitelisting its failure.

## Changes

- Branch from `develop` and open the pull request against `develop`.
- Commit messages are one line, without trailers.
- Say in the pull request which backends you ran, and which you only compiled.
