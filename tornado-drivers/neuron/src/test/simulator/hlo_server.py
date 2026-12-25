# Copyright (c) 2026, APT Group, Department of Computer Science,
# The University of Manchester. All rights reserved.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
# http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#
"""Runs HLO modules on the CPU with XLA for nrt_sim.c, over stdin and stdout. Needs jax."""
import struct
import sys
import traceback

import jax
import numpy as np
from jaxlib import xla_client

jax.config.update("jax_enable_x64", True)
device = jax.devices("cpu")[0]
source, sink = sys.stdin.buffer, sys.stdout.buffer
sys.stdout = sys.stderr
models = []


def read(size):
    data = source.read(size)
    if len(data) != size:
        sys.exit(0)
    return data


def put(*values):
    sink.write(struct.pack(f"<{len(values)}q", *values))


def load(proto):
    computation = xla_client.XlaComputation(proto)
    shape = computation.program_shape()
    inputs = [(np.dtype(s.numpy_dtype()), s.dimensions()) for s in shape.parameter_shapes()]
    outputs = [(np.dtype(s.numpy_dtype()), s.dimensions()) for s in shape.result_shape().tuple_shapes()]
    module = xla_client._xla.mlir.xla_computation_to_mlir_module(computation)
    executable = device.client.compile_and_load(module, xla_client.DeviceList((device,)), xla_client.CompileOptions())
    return executable, inputs, outputs


def size(tensor):
    return tensor[0].itemsize * int(np.prod(tensor[1], dtype=np.int64))


while True:
    command = read(1)
    if command == b"L":
        proto = read(struct.unpack("<q", read(8))[0])
        try:
            model = load(proto)
            models.append(model)
            put(len(models) - 1, len(model[1]), len(model[2]), *[size(t) for t in model[1] + model[2]])
        except Exception:
            traceback.print_exc()
            put(-1)
    else:
        executable, inputs, outputs = models[struct.unpack("<q", read(8))[0]]
        arrays = [np.frombuffer(read(size(t)), t[0]).reshape(t[1]) for t in inputs]
        try:
            results = executable.execute_sharded([jax.device_put(a, device) for a in arrays]).disassemble_into_single_device_arrays()
            data = [np.asarray(r[0]).tobytes() for r in results]
            put(0)
            for d in data:
                sink.write(d)
        except Exception:
            traceback.print_exc()
            put(1)
    sink.flush()
