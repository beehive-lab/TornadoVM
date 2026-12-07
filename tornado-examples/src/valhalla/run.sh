#!/usr/bin/env bash
# Builds and runs the value-class (JEP 401) examples against the TornadoVM SDK in this checkout.
# Needs a JDK 28 or later build as JAVA_HOME (value classes are a preview feature there), and
# `source setvars.sh` done. ValhallaExamplesTest (tc-runtime) compiles the same sources in CI.
#   ./run.sh                      all examples on device 0:0
#   ./run.sh ValhallaNBody 1:0    one example on another device (`tornado --devices` lists them)
#   PRINT_KERNEL=1 ./run.sh ValhallaMandelbrot   also print the generated kernel
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
: "${TORNADOVM_HOME:?source setvars.sh first}"
api=$(ls "$TORNADOVM_HOME"/share/java/tornado/tornado-api-*.jar | head -1)
out="$here/target"
rm -rf "$out" && mkdir -p "$out"
"$JAVA_HOME/bin/javac" --release "$("$JAVA_HOME/bin/java" -XshowSettings:properties -version 2>&1 | sed -n 's/.*java.specification.version = //p')" \
    --enable-preview -Xlint:-preview -g -cp "$api" -d "$out" $(find "$here/java" -name '*.java')

demos=("${1:-ValhallaMandelbrot ValhallaNBody ValhallaParams ValhallaConformance}")
device="${2:-0:0}"
flags="--enable-preview -Dvalhalla.device=$device"
extra=()
if [[ -n "${PRINT_KERNEL:-}" ]]; then
    extra+=(--printKernel)
fi
for demo in ${demos[@]}; do
    tornado --jvm="$flags" ${extra[@]+"${extra[@]}"} -cp "$out" "uk.ac.manchester.tornado.examples.valhalla.$demo"
done
