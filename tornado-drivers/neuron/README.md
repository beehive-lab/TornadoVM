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

Arrays of `float`, half floats, and 8-, 16-, 32- and 64-bit integers (`long` needs Trainium2), `KernelContext`
grids of up to three dimensions, local arrays, barriers and `atomicAdd` are supported.

A kernel is compiled again for each new grid, and executables are cached on disk. The compiler refuses, with a message:

- `double`, vector and matrix types, objects, and `@Reduce` parameters;
- loops whose trip count depends on data, unless they are short enough to unroll;
- warp, tile and MMA operations, and atomics other than `atomicAdd` without a result;
- integer updates at computed indices of large arrays, as Neuron has no exact integer scatter;
- a written array passed to a kernel twice, batches, and global offsets.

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
