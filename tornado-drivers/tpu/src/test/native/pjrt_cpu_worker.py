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
"""Compiles and runs modules with XLA for the CPU, for the PJRT plugin in pjrt_cpu.c. Needs jax.

Requests come on standard input, answers go to standard output. Integers have eight bytes; an answer
starts with 0, or with a PJRT error code and a message.
"""
import os
import struct
import sys

requests = sys.stdin.buffer
answers = os.fdopen(os.dup(1), "wb")
os.dup2(2, 1)  # what libraries print must not get into the answers
count = int(sys.argv[1])
os.environ["XLA_FLAGS"] = os.environ.get("XLA_FLAGS", "") + f" --xla_force_host_platform_device_count={count}"
os.environ["JAX_PLATFORMS"] = "cpu"

import jax
import numpy as np

jax.config.update("jax_enable_x64", True)
from jax._src.lib import xla_client
from jaxlib import _hlo
from jaxlib.mlir import ir
from jaxlib.mlir.dialects import stablehlo

INTERNAL = 13
INVALID_ARGUMENT = 3
devices = jax.devices("cpu")
client = devices[0].client
bfloat16 = jax.numpy.bfloat16.dtype
# By PJRT_Buffer_Type.
TYPES = dict(enumerate([np.dtype(t) for t in ("bool", "i1", "i2", "i4", "i8", "u1", "u2", "u4", "u8", "f2", "f4", "f8")] + [bfloat16], 1))
NUMBERS = {dtype: number for number, dtype in TYPES.items()}


def take(size):
    data = requests.read(size)
    if len(data) != size:
        sys.exit(0)
    return data


def take_long():
    return struct.unpack("<q", take(8))[0]


def take_bytes():
    return take(take_long())


def give_long(*values):
    answers.write(struct.pack(f"<{len(values)}q", *values))


def give_bytes(data):
    give_long(len(data))
    answers.write(data)


def fail(code, e):
    give_long(code)
    give_bytes(str(e).encode()[:4000])


def device_of(options):
    assignment = options.device_assignment
    if assignment is None or assignment.replica_count() != 1 or assignment.computation_count() != 1:
        raise ValueError(f"the options do not assign one device: {assignment}")
    return assignment.serialize()[-1]  # the message ends with the only device id


def compile_module(program_format, code, options):
    if program_format == "hlo":
        computation = _hlo.XlaComputation(code)
        module, name = xla_client._xla.mlir.xla_computation_to_mlir_module(computation), computation.name()
    elif program_format == "mlir":
        with ir.Context() as context:
            stablehlo.register_dialect(context)
            module, name = str(stablehlo.deserialize_portable_artifact(context, code)), "mlir"
    else:
        raise ValueError(f"unknown program format {program_format}")
    options = xla_client.CompileOptions.ParseFromString(options)
    device = devices[device_of(options)]
    return client.compile_and_load(module, xla_client.DeviceList((device,)), options), device, name


def run(executable, device, arguments):
    return [np.asarray(r) for r in executable.execute([jax.device_put(a, device) for a in arguments])]


executables = {}
give_long(0)
answers.flush()
while True:
    request = take(1)
    if request == b"C":
        program = take_bytes().decode(), take_bytes(), take_bytes()
        try:
            executable, device, name = compile_module(*program)
            identifier = len(executables)
            executables[identifier] = executable, device
            give_long(0, identifier, device.id, len(executable.get_output_memory_kinds()[0]))
            give_bytes(name.encode())
        except Exception as e:
            fail(INVALID_ARGUMENT, e)
    elif request == b"D":
        executables[take_long()] = None
        continue
    elif request == b"X":
        executable, device = executables[take_long()]
        arguments = []
        for _ in range(take_long()):
            dtype, rank = TYPES[take_long()], take_long()
            shape = [take_long() for _ in range(rank)]
            arguments.append(np.frombuffer(take_bytes(), dtype).reshape(shape))
        try:
            results = run(executable, device, arguments)
            give_long(0)
            for r in results:
                give_long(NUMBERS[r.dtype], r.ndim, *r.shape)
                answers.write(r.tobytes())
        except Exception as e:
            fail(INTERNAL, e)
    answers.flush()
