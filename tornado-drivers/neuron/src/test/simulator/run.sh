#!/usr/bin/env bash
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

# Runs a program on the simulated Neuron device: NeuronPlans, or the one in the arguments (as for tornado).
set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)
python=${PYTHON:-python3}
build=$(cd "$(mktemp -d)" && pwd -P)
trap 'rm -rf "$build"' EXIT

cc -O1 -shared -fPIC -o "$build/libnrt.so.1" "$here/nrt_sim.c"
printf '#!/bin/sh\nexec "%s" "%s" "$@"\n' "$python" "$here/neuronx_cc_sim.py" > "$build/neuronx-cc"
chmod +x "$build/neuronx-cc"
export NRT_SIM_SERVER="'$python' '$here/hlo_server.py'"

if [ $# -eq 0 ]; then
    "$JAVA_HOME/bin/javac" -cp "$TORNADOVM_HOME/share/java/tornado/*" -d "$build" "$here/NeuronPlans.java"
    set -- -cp "$build" NeuronPlans
fi
tornado --jvm="-Dtornado.neuron.runtime.library=$build/libnrt.so.1 -Dtornado.neuron.compiler=$build/neuronx-cc -Dtornado.neuron.priority=100 -Dtornado.neuron.codecache.enable=false -Djava.io.tmpdir=$build" "$@"
