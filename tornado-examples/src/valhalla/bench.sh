#!/usr/bin/env bash
# Host-side benchmark (no device): TornadoVM API types vs identity records vs value records.
# Runs twice: helpers inlined, then helpers kept out of line (where only value objects stay unboxed).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
: "${TORNADOVM_HOME:?source setvars.sh first}"
api=$(ls "$TORNADOVM_HOME"/share/java/tornado/tornado-api-*.jar | head -1)
out="$here/target"
mkdir -p "$out"
"$JAVA_HOME/bin/javac" --release "$("$JAVA_HOME/bin/java" -XshowSettings:properties -version 2>&1 | sed -n 's/.*java.specification.version = //p')" \
    --enable-preview -Xlint:-preview -g -cp "$api" -d "$out" $(find "$here/java" -name '*.java')
jvm=(--enable-preview --add-modules jdk.incubator.vector -Xms4g -Xmx4g -XX:+UseParallelGC -cp "$out:$api")
# -XX:+PrintFlatArrayLayout (diagnostic) makes the JVM report each array class it lays out flat, with
# its element size: the flat-array evidence comes from the JVM, not from JDK-internal APIs.
"$JAVA_HOME/bin/java" "${jvm[@]}" -XX:+UnlockDiagnosticVMOptions -XX:+PrintFlatArrayLayout -Dvalhalla.mode=inlined \
    uk.ac.manchester.tornado.examples.valhalla.HostBench 2>&1 | grep -v '^WARNING'
outofline="-XX:CompileCommand=quiet"
for c in 'uk.ac.manchester.tornado.examples.valhalla.HostBench$IFloat4::load' 'uk.ac.manchester.tornado.examples.valhalla.HostBench$IFloat4::add' 'uk.ac.manchester.tornado.examples.valhalla.HostBench$IFloat4::dot' \
         'uk.ac.manchester.tornado.examples.valhalla.HostBench$VFloat4::load' 'uk.ac.manchester.tornado.examples.valhalla.HostBench$VFloat4::add' 'uk.ac.manchester.tornado.examples.valhalla.HostBench$VFloat4::dot' \
         'uk.ac.manchester.tornado.examples.valhalla.HostBench$IHalf::load' 'uk.ac.manchester.tornado.examples.valhalla.HostBench$IHalf::value' 'uk.ac.manchester.tornado.examples.valhalla.HostBench$VHalf::load' 'uk.ac.manchester.tornado.examples.valhalla.HostBench$VHalf::value' \
         'uk.ac.manchester.tornado.api.types.vectors.Float4::add' 'uk.ac.manchester.tornado.api.types.vectors.Float4::dot' \
         'uk.ac.manchester.tornado.api.types.collections.VectorFloat4::get' 'uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray::get' \
         'uk.ac.manchester.tornado.api.types.HalfFloat::getFloat32'; do
    # Helpers out of line, constructors still inlined (an out-of-line value constructor must buffer its object).
    outofline="$outofline -XX:CompileCommand=dontinline,$c"
done
echo
"$JAVA_HOME/bin/java" "${jvm[@]}" $outofline -Dvalhalla.mode=out-of-line uk.ac.manchester.tornado.examples.valhalla.HostBench 2>&1 | grep -v '^WARNING'
