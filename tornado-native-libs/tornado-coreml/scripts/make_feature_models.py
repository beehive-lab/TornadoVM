#!/usr/bin/env python3
#
# Copyright (c) 2026, APT Group, Department of Computer Science,
# The University of Manchester.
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
"""
Writes three Core ML models the tornado-coreml unit tests load:

    Accumulator.mlpackage  float16 x[16] and a float16 state "total"[16]: total += x, y = total (macOS 15)
    Int8.mlpackage         int8 x[64]: y = clip(-x, -128, 127) as int8 (macOS 26)
    TenInputs.mlpackage    float32 a..j[16]: first = a + 2b + ... + 10j, second = a - j (macOS 13)

Needs coremltools 9 or newer (pip install coremltools numpy).

Usage: make_feature_models.py <output directory>
"""

import json
import os
import shutil
import sys

import numpy as np
import coremltools as ct
from coremltools.converters.mil import Builder as mb
from coremltools.converters.mil.mil import types

N = 16
INT8_N = 64
INPUTS = "abcdefghij"


def accumulator():
    @mb.program(input_specs=[mb.TensorSpec(shape=(N,), dtype=types.fp16), mb.StateTensorSpec((N,), dtype=types.fp16)], opset_version=ct.target.macOS15)
    def program(x, total):
        updated = mb.add(x=mb.read_state(input=total), y=x)
        updated = mb.coreml_update_state(state=total, value=updated)
        return mb.identity(x=updated, name="y")

    return ct.convert(program, convert_to="mlprogram", minimum_deployment_target=ct.target.macOS15, skip_model_load=True)


def int8():
    @mb.program(input_specs=[mb.TensorSpec(shape=(INT8_N,), dtype=types.int8)], opset_version=ct.target.macOS26)
    def program(x):
        negated = mb.mul(x=mb.cast(x=x, dtype="fp16"), y=np.float16(-1))
        clipped = mb.clip(x=negated, alpha=np.float16(-128), beta=np.float16(127))
        return mb.cast(x=clipped, dtype="int8", name="y")

    return ct.convert(program, convert_to="mlprogram", minimum_deployment_target=ct.target.macOS26, skip_model_load=True)


def ten_inputs():
    @mb.program(input_specs=[mb.TensorSpec(shape=(N,), dtype=types.fp32) for _ in INPUTS], opset_version=ct.target.macOS13)
    def program(a, b, c, d, e, f, g, h, i, j):
        total = a
        for k, x in enumerate((b, c, d, e, f, g, h, i, j)):
            total = mb.add(x=total, y=mb.mul(x=x, y=np.float32(k + 2)), **({"name": "first"} if k == 8 else {}))
        return total, mb.sub(x=a, y=j, name="second")

    return ct.convert(program, convert_to="mlprogram", minimum_deployment_target=ct.target.macOS13, compute_precision=ct.precision.FLOAT32, skip_model_load=True)


def drop_empty_weights(path):
    """The models have no weights: removes the empty folder, which a jar would not keep, and its manifest entry."""
    os.rmdir(os.path.join(path, "Data", "com.apple.CoreML", "weights"))
    manifest = os.path.join(path, "Manifest.json")
    with open(manifest) as f:
        content = json.load(f)
    content["itemInfoEntries"] = {k: v for k, v in content["itemInfoEntries"].items() if not v["path"].endswith("weights")}
    with open(manifest, "w") as f:
        json.dump(content, f, indent=4)
        f.write("\n")


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    for name, build in (("Accumulator", accumulator), ("Int8", int8), ("TenInputs", ten_inputs)):
        path = os.path.join(sys.argv[1], name + ".mlpackage")
        if os.path.exists(path):
            shutil.rmtree(path)
        build().save(path)
        drop_empty_weights(path)
        print(path)


if __name__ == "__main__":
    main()
