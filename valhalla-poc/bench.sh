#!/usr/bin/env bash
# Host-side benchmark (no device): TornadoVM API types vs identity records vs value records.
# Runs twice: helpers inlined, then helpers kept out of line (where only value objects stay unboxed).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
: "${TORNADOVM_HOME:?source setvars.sh first}"
api=$(ls "$TORNADOVM_HOME"/share/java/tornado/tornado-api-*.jar | head -1)
out="$here/out"
mkdir -p "$out"
"$JAVA_HOME/bin/javac" --release 28 --enable-preview -Xlint:-preview -g -cp "$api" -d "$out" "$here"/src/valhalla/poc/*.java
jvm=(--enable-preview --add-modules jdk.incubator.vector --add-exports java.base/jdk.internal.value=ALL-UNNAMED -Xms4g -Xmx4g -XX:+UseParallelGC -cp "$out:$api")
"$JAVA_HOME/bin/java" "${jvm[@]}" -Dpoc.mode=inlined valhalla.poc.HostBench 2>&1 | grep -v '^WARNING'
# The flat-array probe uses JDK internals (needs --add-exports, which --release does not allow).
"$JAVA_HOME/bin/javac" --enable-preview -source 28 -Xlint:-preview -nowarn --add-exports java.base/jdk.internal.vm.annotation=ALL-UNNAMED -d "$out" "$here"/src-internal/valhalla/poc/*.java
"$JAVA_HOME/bin/java" "${jvm[@]}" valhalla.poc.FlatArrayProbe 2>&1 | grep -v '^WARNING'
outofline="-XX:CompileCommand=quiet"
for c in 'valhalla.poc.HostBench$IFloat4::load' 'valhalla.poc.HostBench$IFloat4::add' 'valhalla.poc.HostBench$IFloat4::dot' \
         'valhalla.poc.HostBench$VFloat4::load' 'valhalla.poc.HostBench$VFloat4::add' 'valhalla.poc.HostBench$VFloat4::dot' \
         'valhalla.poc.HostBench$IHalf::load' 'valhalla.poc.HostBench$IHalf::value' 'valhalla.poc.HostBench$VHalf::load' 'valhalla.poc.HostBench$VHalf::value' \
         'uk.ac.manchester.tornado.api.types.vectors.Float4::add' 'uk.ac.manchester.tornado.api.types.vectors.Float4::dot' \
         'uk.ac.manchester.tornado.api.types.collections.VectorFloat4::get' 'uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray::get' \
         'uk.ac.manchester.tornado.api.types.HalfFloat::getFloat32'; do
    # Helpers out of line, constructors still inlined (an out-of-line value constructor must buffer its object).
    outofline="$outofline -XX:CompileCommand=dontinline,$c"
done
echo
"$JAVA_HOME/bin/java" "${jvm[@]}" $outofline -Dpoc.mode=out-of-line valhalla.poc.HostBench 2>&1 | grep -v '^WARNING'
