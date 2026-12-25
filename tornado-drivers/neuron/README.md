# TornadoVM backend for AWS Trainium (experimental)

Runs TornadoVM kernels on the NeuronCores of AWS Trainium. A NeuronCore runs tensor programs, not threads, so the
TornadoVM compiler turns a kernel and its launch grid into one HLO module: thread ids become tensor dimensions, and
array accesses become slices, gathers and scatters. The Neuron compiler (`neuronx-cc`) compiles the module, and the
Neuron runtime (`libnrt`) runs it. Each NeuronCore is a TornadoVM device.

The backend has been tested with the simulator below and with the real `neuronx-cc`, but not yet on a Trainium device.

## Use

On a Trainium instance with the Neuron driver, `aws-neuronx-runtime-lib` and `neuronx-cc` installed:

```bash
mvn -Pjdk22plus,neuron-backend -DskipTests package
echo "tornado.backends=neuron-backend" > $TORNADOVM_HOME/etc/tornado.backend
tornado --devices
```

The device takes the NeuronCores the runtime makes visible: limit them with `NEURON_RT_VISIBLE_CORES`. Kernels are
compiled for Trainium2; use `-Dtornado.neuron.target=trn1` for Trainium1. All options are in `docs/source/flags.rst`.

## Kernels

These are supported:

- arrays of `float`, half floats, and 8-, 16-, 32- and 64-bit integers (`long` needs Trainium2), TornadoVM vector types and
  collections, `AtomicInteger`, and objects with such fields;
- `KernelContext` grids of up to three dimensions, with global offsets, local arrays and barriers;
- atomic, warp (32 lanes), 8-bit dot-product and matrix-fragment operations of `KernelContext`;
- `@Reduce` parameters, and batches (`withBatch`).

A kernel is compiled again for each new grid, array length and batch size, and executables are cached on disk. The compiler
refuses, with a message:

- `double`;
- loops with a `break` or a trip count that depends on data, unless they are short enough to unroll, or read an array in every
  iteration so that its length bounds them;
- integer updates at computed indices of large arrays, as Neuron has no exact integer scatter;
- `printf`, kernels that launch kernels, tiles, and the operations of one GPU vendor (`mma*`, `simdgroupMatrix*`).

Prebuilt kernels, library tasks, CUDA graphs and device views are not available. As on other backends, an output of a batched
plan has to be copied with `EVERY_EXECUTION`: the device keeps only the last batch.

Sums of floats may be computed in another order than the loop's; `withStrictFloatingPoint()` keeps the order.

## Test without a device

`src/test/simulator` has a stand-in for `libnrt` that runs the HLO modules with XLA on the CPU. It checks results, not
performance. It needs a C compiler and Python with `jax`:

```bash
cd tornado-drivers/neuron/src/test/simulator
./run.sh
```

`run.sh` uses the SDK in `TORNADOVM_HOME` and the Python in `PYTHON` (default `python3`). With `NRT_SIM_NEURONX_CC` set to a
command that runs `neuronx-cc`, each kernel must also compile with the real compiler. Other options of `run.sh` go to `tornado`:
`./run.sh -cp my-classes MyPlan` runs another program.
