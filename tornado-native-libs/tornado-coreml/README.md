# TornadoVM Hybrid API — Apple Core ML Library Tasks

This module lets a TornadoVM `TaskGraph` run [Core ML](https://developer.apple.com/documentation/coreml)
models between JIT-compiled tasks on the Metal backend. A Core ML library task is one prediction of a
whole model. Core ML schedules the model on the CPU, the GPU and the Neural Engine itself, within the
compute units you allow.

```java
CoreMLModel model = CoreML.load("Classifier.mlpackage", CoreMLOptions.computeUnits(ComputeUnits.ALL));

TaskGraph taskGraph = new TaskGraph("g")
    .transferToDevice(DataTransferMode.EVERY_EXECUTION, image)
    .task("pre", MyKernels::normalise, context, image, pixels)        // JIT-compiled kernel
    .libraryTask("classify", CoreML::predict, model, pixels, logits)  // Core ML prediction
    .task("post", MyKernels::softmax, context, logits, probabilities) // JIT-compiled kernel
    .transferToHost(DataTransferMode.EVERY_EXECUTION, probabilities);

try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
    plan.withGridScheduler(gridScheduler).execute();
}
model.close();
```

## Requirements

- macOS 13 or newer on Apple silicon.
- JDK 21

## Build

From the repository root:

```bash
make BACKEND=metal
source setvars.sh
```

This builds the Metal backend and the `tornado-coreml` Java module. The module talks to Core ML through
the Objective-C runtime with `java.lang.foreign`, so there is no native module to build. It is
registered as a `TornadoLibraryProvider` (`apple/coreml`) and found through `ServiceLoader`.

## Models

`CoreML.load(path, options)` takes an `.mlpackage` or `.mlmodel`, which it compiles first, or a
compiled `.mlmodelc`, which it loads as it is. Models usually come from
[coremltools](https://github.com/apple/coremltools), e.g. `ct.convert(traced_model, ...).save("M.mlpackage")`.
Compiling a large model takes a while, and the compiled copy, in the temporary directory, takes as much
disk space as the model until `model.close()` deletes it. Compile it once with
`xcrun coremlcompiler compile` and load the `.mlmodelc` to avoid both.

macOS also keeps the versions of a model that it prepared for the devices of this Mac, in
`~/Library/Caches/<application>/com.apple.e5rt.e5bundlecache`; for Java programs the application is
usually `net.java.openjdk.java`. They can take several times the size of a large model, and stay after the
model file is deleted. The folder is safe to delete while no program uses Core ML: the next load of each
model is then slower.

Every input and output must be a multi-array:

| Core ML type | TornadoVM array |
|---|---|
| float32 | `FloatArray` |
| float16 | `HalfFloatArray` |
| float64 | `DoubleArray` |
| int32 | `IntArray` |
| int8 (macOS 26 or newer) | `ByteArray` |

Each array holds exactly as many elements as its feature's shape, in row-major order. A task
takes up to 17 arrays.

## Options

| `CoreMLOptions` | Effect |
|---|---|
| `computeUnits(ComputeUnits)` | `CPU_ONLY`, `CPU_AND_GPU`, `CPU_AND_NEURAL_ENGINE` or `ALL` (default) |
| `inputs(String...)`, `outputs(String...)` | The order of the arrays of a task. Default: inputs by name, then outputs by name |
| `shape(String, long...)` | A fixed shape for a feature whose shape is flexible |
| `function(String)` | A function of a multi-function model (macOS 15 or newer) |

`model.getInputs()` and `model.getOutputs()` list the features in task order, with their shapes and
types.

## Stateful models

A model with states, such as the KV cache of a language model, keeps them between predictions (macOS 15
or newer). Create a `CoreMLState` per independent sequence and pass it in place of the model:

```java
try (CoreMLModel model = CoreML.load("Decoder.mlpackage"); CoreMLState state = model.newState()) {
    TaskGraph taskGraph = new TaskGraph("g")
        .transferToDevice(DataTransferMode.EVERY_EXECUTION, token)
        .libraryTask("decode", CoreML::predict, state, token, logits)
        .transferToHost(DataTransferMode.EVERY_EXECUTION, logits);
    // every execution reads and updates the state
}
```

- The state buffers start as zeros; `state.reset()` sets them back. `state.read(name, array)` and
  `state.write(name, array)` copy a buffer to and from a host array. `model.getStates()` lists them.
- Core ML owns the state buffers: kernels cannot use them directly.
- When a prediction with a state fails, the state may have been updated. Reset it before going on.

## Asynchronous predictions

`CoreML::predict` returns when the prediction is done. `CoreML::predictAsync` only starts it (macOS 14 or
newer), so the kernels after it use the GPU while Core ML uses the Neural Engine. A `CoreML::await` task on
one or more of its outputs waits for it, and reports its error if it failed:

```java
taskGraph
    .libraryTask("classify", CoreML::predictAsync, model, pixels, logits) // starts
    .task("other", MyKernels::other, context, a, b)                       // runs meanwhile
    .libraryTask("join", CoreML::await, logits)                           // waits
    .task("softmax", MyKernels::softmax, context, logits, probabilities);
```

Until the `await` task, no other task or transfer may write the inputs of the prediction or use its
outputs. TornadoVM checks this between Core ML tasks, but not for kernels and transfers. Predictions of one
model still run one at a time; use a second model for two at once.

## Where Core ML runs a model

`model.computePlan()` (macOS 14.4 or newer) asks Core ML where it places each operation of the model
under the model's compute units: the preferred device (`CPU`, `GPU` or `NEURAL_ENGINE`), the devices
that could run it, and for ML programs the operation's estimated share of the model's cost.
`CoreML.availableComputeDevices()` lists the devices of the host.

```java
try (CoreMLModel model = CoreML.load("Model.mlpackage", CoreMLOptions.computeUnits(ComputeUnits.CPU_AND_NEURAL_ENGINE))) {
    CoreMLComputePlan plan = model.computePlan();
    System.out.println(plan.countByDevice());           // e.g. {CPU=3, NEURAL_ENGINE=118}
    plan.getOperations().forEach(System.out::println);  // name, type, preferred, supported, cost
}
```

## Running on the Neural Engine

`ComputeUnits.CPU_AND_NEURAL_ENGINE` allows the Neural Engine but does not guarantee it: Core ML moves
operations, or the whole model, to the CPU without a warning. Check `model.computePlan()` after every
change to a model. The advice below comes from Qwen3-4B on an M4 Pro with macOS 27; other chips and macOS
versions may differ.

- **Keep each model below about 2 GB.** Parts of 1.5 to 1.7 GB ran on the Neural Engine; parts of about
  2.4 GB and the whole 7.5 GB model ran on the CPU.
- **Split a larger model into parts** and chain them in one task graph. The output of one part is the input
  of the next, in the same TornadoVM buffer, and each stateful part has its own state:

  ```java
  taskGraph
      .libraryTask("layers0", CoreML::predict, state0, tokens, hidden0)
      .libraryTask("layers1", CoreML::predict, state1, hidden0, hidden1)
      .libraryTask("layers2", CoreML::predict, state2, hidden1, logits);
  ```

- **Use float16 weights.** Weights in int8 with one scale per block of 32 ran on the CPU.
- **Compare the outputs with a float32 reference.** The Neural Engine computes in float16, and its rounding
  error was larger than the GPU's: 2.4% against 0.2% (RMS of the logits), with the same top token at all 88
  positions compared.
- **Measure the GPU too.** The Neural Engine is not always faster: Qwen3-4B generated 15 tokens/s there, in
  five parts, and 40 tokens/s on the GPU with int8 weights. It does leave the GPU free for kernels; see
  [Asynchronous predictions](#asynchronous-predictions).

## How a task runs

- On the Metal backend every TornadoVM buffer is a shared-storage `MTLBuffer`, so the CPU can address
  it. Each input is wrapped in place as an `MLMultiArray`, without copying it.
- Each output is passed to Core ML as an output backing (`MLPredictionOptions.outputBackings`), so
  Core ML writes the result directly into the TornadoVM buffer. When Core ML returns an output
  elsewhere (a different element type, or padded strides), it is copied into the buffer afterwards.
  When Core ML refuses the backings, the task predicts without them, copies every output and logs a
  warning with Core ML's reason.
- A model can be shared by plans on several threads; its predictions run one at a time. Load the model
  once per plan to let Core ML overlap them.
- The Core ML objects for a set of buffers are built on the first execution and reused afterwards.
- Core ML runs on the host. The kernels queued before the task are finished first, also with
  `-Dtornado.mlx.async=true`. The kernels after a `predict` or `await` task see the outputs.

## Tests

```bash
tornado-test --coreml -V
```

The tests load `AddMul.mlpackage` (two float32 inputs of 16 elements, outputs `prod = x * y` and
`sum = x + y`), written by `scripts/make_test_model.py` without any Python package.
`TestCoreMLNeuralEngine` loads `Mlp.mlpackage`, a float16 two-layer perceptron on [64, 256]
`HalfFloatArray`s that Core ML places entirely on the Neural Engine. `scripts/make_ane_model.py`
writes it with coremltools; `--check` prints where Core ML places each operation. The stateful, int8 and
ten-input models are written by `scripts/make_feature_models.py`, also with coremltools.
