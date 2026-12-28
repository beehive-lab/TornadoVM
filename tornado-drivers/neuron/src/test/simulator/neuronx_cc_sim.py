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
"""Stands in for neuronx-cc when nrt_sim.c stands in for the runtime: the "executable" is the HLO module.

With NRT_SIM_NEURONX_CC set to a command that runs the real compiler, the module must also compile with it.
"""
import os
import shutil
import subprocess
import sys

arguments = sys.argv[1:]
if arguments == ["--version"]:
    print("nrt_sim")
    sys.exit(0)
real = os.environ.get("NRT_SIM_NEURONX_CC")
output = arguments[arguments.index("--output") + 1]
if real:
    status = subprocess.run(real.split() + arguments).returncode
    if status != 0 or not os.path.isfile(output):
        sys.exit(status or 1)
    keep = os.environ.get("NRT_SIM_KEEP")
    if keep:
        shutil.copy(output, os.path.join(keep, f"{len(os.listdir(keep))}.neff"))
shutil.copy(arguments[1], output)
