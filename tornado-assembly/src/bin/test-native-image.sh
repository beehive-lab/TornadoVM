#!/usr/bin/env bash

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

# Smoke test of GraalVM native images: builds a small application with tornado-native-image, runs it
# on every installed backend and checks its results. Also checks that the drivers' FFM call handles
# were built into the image: without that the image still computes the right results, but every driver
# call takes microseconds instead of nanoseconds.
#
#   GRAALVM_HOME=<GraalVM for JDK 25+> test-native-image.sh
set -euo pipefail
: "${TORNADOVM_HOME:?source setvars.sh first}"
: "${GRAALVM_HOME:?set GRAALVM_HOME to a GraalVM installation with native-image}"

jars=$TORNADOVM_HOME/share/java/tornado
work=$(mktemp -d "${TMPDIR:-/tmp}/tornado-native-image-test.XXXXXX")
trap 'rm -rf "$work"' EXIT
cd "$work"

fail() {
  echo "[test-native-image] FAILED: $*" >&2
  exit 1
}

cat > Smoke.java <<'EOF'
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;

public class Smoke {

    static void saxpy(float a, FloatArray x, FloatArray y) {
        for (@Parallel int i = 0; i < x.getSize(); i++) {
            y.set(i, a * x.get(i) + y.get(i));
        }
    }

    public static void main(String[] args) throws Exception {
        FloatArray x = new FloatArray(4096);
        FloatArray y = new FloatArray(4096);
        for (int i = 0; i < x.getSize(); i++) {
            x.set(i, i);
        }
        y.init(1f);
        TaskGraph graph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, x, y) //
                .task("t0", Smoke::saxpy, 3f, x, y) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, y);
        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            for (int run = 1; run <= 3; run++) {
                plan.execute();
                for (int i = 0; i < y.getSize(); i++) {
                    if (y.get(i) != run * 3f * i + 1f) {
                        throw new IllegalStateException("run " + run + ", element " + i + ": " + y.get(i));
                    }
                }
            }
        }
        System.out.println("PASSED on " + TornadoRuntimeProvider.getTornadoRuntime().getBackendType(0));
    }
}
EOF

"$GRAALVM_HOME/bin/javac" -g -cp "$jars/*" -d classes Smoke.java

echo "[test-native-image] building the image"
NATIVE_IMAGE_OPTIONS="${NATIVE_IMAGE_OPTIONS:-} -H:+UnlockExperimentalVMOptions -H:+PrintClassInitialization" \
  tornado-native-image -cp classes -o smoke Smoke > build.log 2>&1 || { cat build.log >&2; fail "the image did not build"; }

report=$(find . -name 'class_initialization_report*.csv' | head -1)
[ -n "$report" ] || fail "native-image wrote no class initialization report"
# tornado-native-image leaves the handles to run time on GraalVM older than 25.2, and says so.
built_in=1
grep -q 'driver calls are slower' build.log && built_in=0
backends=()
for backend in opencl cuda metal hip webgpu; do
  jar=$(ls "$jars"/tornado-drivers-$backend-*.jar 2>/dev/null | head -1 || true)
  [ -n "$jar" ] || continue
  backends+=("$backend")
  # HIP and WebGPU still make their handles at run time.
  [ "$backend" != hip ] && [ "$backend" != webgpu ] && [ $built_in = 1 ] || continue
  # Every class of call handles in the driver, so that one missing from tornado-native-image is found.
  handles=$(unzip -Z1 "$jar" | grep -E '/ffm/.*(\$Handles|Downcalls)\.class$' | sed -e 's/\.class$//' -e 's#/#.#g' || true)
  [ -n "$handles" ] || fail "$(basename "$jar") has no class of call handles"
  for class in $handles; do
    grep -F "$class," "$report" | grep -q BUILD_TIME || fail "$class was not built into the image"
  done
  echo "[test-native-image] $backend: $(echo "$handles" | wc -l | tr -d ' ') call handle class(es) built into the image"
done
[ $built_in = 1 ] || echo "[test-native-image] GraalVM older than 25.2: the call handles are made at run time, not checked"

[ ${#backends[@]} -gt 0 ] || fail "the SDK has no backend"
for backend in "${backends[@]}"; do
  ./smoke "-Dtornado.enabled.backends=$backend" > run.log 2>&1 || { cat run.log >&2; fail "the image failed on $backend"; }
  grep -qi "^PASSED on $backend" run.log || { cat run.log >&2; fail "the image did not run on $backend"; }
  echo "[test-native-image] $backend: $(grep '^PASSED' run.log)"
done
echo "[test-native-image] all passed"
