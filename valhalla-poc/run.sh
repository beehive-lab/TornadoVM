#!/usr/bin/env bash
# Builds and runs the Valhalla (JEP 401) demos against the TornadoVM SDK in this checkout.
# Needs a JDK 28 build with value classes (preview) as JAVA_HOME, and `source setvars.sh` done.
#   ./run.sh                      all demos on device 0:0 (OpenCL on macOS)
#   ./run.sh ValhallaNBody 1:0    one demo on another device (1:0 is Metal on macOS)
#   PRINT_KERNEL=1 ./run.sh ValhallaMandelbrot   also print the generated kernel
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
: "${TORNADOVM_HOME:?source setvars.sh first}"
api=$(ls "$TORNADOVM_HOME"/share/java/tornado/tornado-api-*.jar | head -1)
out="$here/out"
rm -rf "$out" && mkdir -p "$out"
"$JAVA_HOME/bin/javac" --release 28 --enable-preview -Xlint:-preview -g -cp "$api" -d "$out" "$here"/src/valhalla/poc/*.java

demos=("${1:-ValhallaMandelbrot ValhallaNBody ValhallaParams}")
device="${2:-0:0}"
flags="--enable-preview -Dpoc.device=$device"
extra=()
if [[ -n "${PRINT_KERNEL:-}" ]]; then
    extra+=(--printKernel)
fi
for demo in ${demos[@]}; do
    tornado --jvm="$flags" ${extra[@]+"${extra[@]}"} -cp "$out" "valhalla.poc.$demo"
done
