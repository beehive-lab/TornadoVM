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
"""Writes the test models of the Core AI library tasks (tornado-unittests, package coreai).

Needs coreai-torch: pip install coreai-torch

    python make_test_models.py <output directory>
"""
import pathlib
import shutil
import sys

import coreai_torch
import torch
from coreai_torch import TorchConverter

HALF = torch.float16


class Linear(torch.nn.Module):
    """sum = 2x + y, diff = x - y"""

    def forward(self, x, y):
        return x * 2.0 + y, x - y


class Mlp(torch.nn.Module):
    """y = relu(x @ W1^T) @ W2^T, large enough for the Neural Engine."""

    def __init__(self, dim=256):
        super().__init__()
        o, i = torch.arange(dim).unsqueeze(1), torch.arange(dim).unsqueeze(0)
        self.w1 = torch.nn.Parameter((0.0625 * torch.sin(0.37 * o + 0.11 * i)).to(HALF))
        self.w2 = torch.nn.Parameter((0.0625 * torch.cos(0.23 * o - 0.17 * i)).to(HALF))

    def forward(self, x):
        return torch.relu(x @ self.w1.T) @ self.w2.T


class Cache(torch.nn.Module):
    """Writes x into the row `position` of the cache; y is the sum of its rows."""

    def __init__(self, rows=8, dim=16):
        super().__init__()
        self.register_buffer("cache", torch.zeros(1, 1, rows, dim, dtype=HALF))

    def forward(self, x, position):
        # Not a slice at a fixed position: on the Neural Engine that one does not reach the state
        self.cache.index_copy_(2, position, x)
        return self.cache.sum(dim=2)


class Integers(torch.nn.Module):
    """sum = a + b (int32), negated = -c (int8)"""

    def forward(self, a, b, c):
        return a + b, -c


def write(directory, name, module, arguments, **names):
    program = torch.export.export(module.eval(), args=arguments).run_decompositions(coreai_torch.get_decomp_table())
    path = pathlib.Path(directory) / f"{name}.aimodel"
    shutil.rmtree(path, ignore_errors=True)
    TorchConverter().add_exported_program(program, **names).to_coreai().save_asset(path)


if __name__ == "__main__":
    out = sys.argv[1]
    write(out, "Linear", Linear(), (torch.zeros(16), torch.zeros(16)), input_names=["x", "y"], output_names=["sum", "diff"])
    write(out, "Mlp", Mlp(), (torch.zeros(64, 256, dtype=HALF),), input_names=["x"], output_names=["y"])
    write(out, "Cache", Cache(), (torch.zeros(1, 1, 1, 16, dtype=HALF), torch.zeros(1, dtype=torch.int32)), input_names=["x", "position"], state_names=["cache"], output_names=["y"])
    write(out, "Integers", Integers(), (torch.zeros(16, dtype=torch.int32), torch.zeros(16, dtype=torch.int32), torch.zeros(16, dtype=torch.int8)),
          input_names=["a", "b", "c"], output_names=["sum", "negated"])
