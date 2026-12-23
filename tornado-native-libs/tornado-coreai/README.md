# TornadoVM Hybrid API — Apple Core AI Library Tasks

This module lets a TornadoVM `TaskGraph` run [Core AI](https://developer.apple.com/documentation/coreai)
models between JIT-compiled tasks on the Metal backend. A Core AI library task is one run of a whole
model, on the GPU, the Neural Engine or the CPU.

```java
CoreAIModel model = CoreAI.load("Decoder.aimodel", CoreAIOptions.prefer(ComputeUnit.GPU));

TaskGraph taskGraph = new TaskGraph("g")
    .transferToDevice(DataTransferMode.FIRST_EXECUTION, cache)
    .transferToDevice(DataTransferMode.EVERY_EXECUTION, token, position)
    .task("mask", MyKernels::mask, context, position, mask)                              // JIT-compiled kernel
    .libraryTask("decode", CoreAI::run, model, token, position, mask, cache, logits)     // Core AI
    .task("sample", MyKernels::sample, context, logits, next)                            // JIT-compiled kernel
    .transferToHost(DataTransferMode.EVERY_EXECUTION, next);

try (TornadoExecutionPlan plan = new TornadoExecutionPlan(taskGraph.snapshot())) {
    plan.withGridScheduler(gridScheduler).execute();
}
model.close();
```

## Core AI or Core ML?

[`tornado-coreml`](../tornado-coreml) runs whole models too. Compared with it, Core AI:

- needs macOS 27, and models in the `.aimodel` format;
- keeps states, such as a KV cache, in TornadoVM arrays, so kernels can read and write them;
- can queue a model on the GPU between the kernels around it, without the host waiting;
- has no asynchronous task and no compute plan: it does not tell where a model runs.

## Requirements

- macOS 27 or newer on Apple silicon.
- To build it, the macOS 27 SDK (Xcode 27 or its command line tools).
- JDK 21

## Build

From the repository root:

```bash
make BACKEND=metal
source setvars.sh
```

Core AI only has a Swift interface, so [`coreai-swift`](../coreai-swift) builds a small library with a C
interface, `libtornado-coreai.dylib`, which ships in the SDK's `lib/` and is bound with
`java.lang.foreign`. Without the macOS 27 SDK the build skips it with a warning, and Core AI tasks are
reported as unsupported. Set `TORNADO_COREAI_REQUIRED=1` to fail the build instead.

## Models

Convert models with Apple's [coreai-torch](https://github.com/apple/coreai-torch)
(`pip install coreai-torch`):

```python
program = torch.export.export(model.eval(), args=example).run_decompositions(coreai_torch.get_decomp_table())
TorchConverter().add_exported_program(program, input_names=["x"], output_names=["y"]) \
    .to_coreai().save_asset(pathlib.Path("Model.aimodel"))
```

Core AI specializes a model for the host the first time it is loaded, which can take from a second to
minutes for a large one, and keeps the result in `~/Library/Caches/coreai-cache`. The cache has a version for
every compute unit and program, which can take several times the size of a large model, and stays after the
model file is deleted. The folder is safe to delete while no program uses Core AI: the next load of each
model is then slower.

Every input, state and output must be an array with a fixed shape:

| Core AI type | TornadoVM array |
|---|---|
| float16 | `HalfFloatArray` |
| float32 | `FloatArray` |
| float64 | `DoubleArray` |
| int8, uint8, bool | `ByteArray` |
| int16 | `ShortArray` |
| int32 | `IntArray` |
| int64 | `LongArray` |

A task passes the inputs, then the states, then the outputs, in the model's own order; list it with
`model.getFeatures()`, or set another with `CoreAIOptions.inputs(...)`, `.states(...)` and
`.outputs(...)`. Each array has exactly as many elements as its shape, in row-major order. A task takes
up to 17 arrays, so stack the KV caches of all layers in one or two states.

## States

A state is an array that every run reads and updates. Copy it to the device with `FIRST_EXECUTION`, and
it keeps its contents between runs. To reset it, clear it with a kernel. One model can serve several
conversations, each with its own state arrays.

**On the Neural Engine, check a model with states against the CPU.** On macOS 27.2, some ways of writing
a state give wrong results there, without an error, while the CPU and the GPU are correct:

| How the model writes the state | On the Neural Engine |
|---|---|
| `state.index_copy_(dim, position, x)`, with the position as an input | correct |
| `state.add_(x)` or `state.copy_(...)`, the whole state | the state is correct, but the outputs may use its old contents |
| `state[:, :, 3:4] = x`, a slice at a fixed position | the state may not be updated |

## How a task runs

Core AI uses TornadoVM's Metal buffers in place; nothing is copied.

- **Queued.** On the GPU, Core AI encodes the model on the execution plan's command queue, behind the
  kernels before the task and ahead of those after it. The host does not wait.
- **Awaited.** On the CPU and the Neural Engine, Core AI ignores that order and reads the inputs at once.
  The host then waits for the kernels before the task, and for the model.

Core AI does not say which of the two a model gets, and a preferred compute unit is only a preference, so
`CoreAI.load` finds out: it runs a model that may use the GPU three times, once behind a closed gate on
the queue. `model.isQueued()` tells the result. With `ComputeUnit.DEFAULT` models are often not queued, so
prefer `GPU` for that. `CoreAIOptions.queued(false)` skips the test and always waits.

A model can be shared by plans on several threads. Core AI gives wrong results when threads encode the same
loaded model at the same time, so this module encodes its runs one at a time. A run on the CPU or the Neural
Engine is over once it is encoded, so runs of one model do not overlap there. Models loaded separately run
independently: load a model once per plan to overlap its runs.

If a queued run fails on the GPU, Core AI does not report it, and the outputs are not valid.

## Performance

Median latency of ResNet-50 (float16) on an M4 Pro with macOS 27.2, from host input to host output:

| | Core AI, GPU | Core ML, GPU | Core AI, Neural Engine | Core ML, Neural Engine |
|---|---:|---:|---:|---:|
| Batch 1 | 3.1 ms | 3.3 ms | 1.2 ms | 1.1 ms |
| Batch 32 | 58.8 ms | 59.2 ms | 26.2 ms | 35.7 ms |

Large models can run on the Neural Engine in one piece. Qwen3-4B (float16, 7.5 GB, with a KV cache of 256
tokens) on the same Mac:

| | Tokens/s | Error of the logits (RMS, against float32) |
|---|---:|---:|
| GPU | 22 | 0.2% |
| Neural Engine | 14 | 2.3% |
| Neural Engine, split into five chained models | 13 | 2.3% |

The top token matched float32 at all 88 positions compared, in every row. Core AI does not report where a
model ran; the Neural Engine rows are inferred from the CPU and the GPU being nearly idle.

## Tests

```bash
tornado-test --coreai
```

`scripts/make_test_models.py` writes the test models.
