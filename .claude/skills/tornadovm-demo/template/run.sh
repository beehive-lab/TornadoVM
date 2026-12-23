#!/usr/bin/env bash
# Builds the demo, records a Leyden AOT cache once, and starts the demo with it.
#   ./run.sh            start with the cache
#   ./run.sh --plain    start without it, to compare
#   ./run.sh --rebuild  build and record again
set -euo pipefail
cd "$(dirname "$0")"
unset TORNADOVM_HOME # TornadoVM comes from Maven Central

export PORT="${PORT:-__PORT__}"
app=target/quarkus-app
java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
# GraalVM turns JVMCI on, and then uses only a part of the cache
options=(--enable-native-access=ALL-UNNAMED -XX:+UnlockExperimentalVMOptions -XX:+IgnoreUnrecognizedVMOptions -XX:-EnableJVMCI ${JAVA_OPTS:-})

feature=$("$java" -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java.specification.version = //p')
if [ "${feature%%.*}" -lt 25 ]; then
    echo "This needs JDK 25 or newer; $java is $feature. Set JAVA_HOME." >&2
    exit 1
fi
if (exec 3<>"/dev/tcp/127.0.0.1/$PORT") 2>/dev/null; then
    echo "Port $PORT is in use. Choose another: PORT=9000 ./run.sh" >&2
    exit 1
fi

if [ "${1:-}" = --rebuild ] || [ ! -f $app/quarkus-run.jar ] || [ -n "$(find src pom.xml -newer $app/quarkus-run.jar)" ]; then
    echo "Building"
    mkdir -p target
    ./mvnw -q -B package -DskipTests >target/build.log 2>&1 || { cat target/build.log >&2; exit 1; }
    rm -f $app/app.aot $app/app.aot.jdk
fi
cd $app
if [ "${1:-}" = --plain ]; then
    exec "$java" "${options[@]}" -jar quarkus-run.jar
fi

# a cache works only with the JDK and the jars that made it
jdk=$("$java" -XshowSettings:properties -version 2>&1 | grep -E '^ *java\.(home|vm\.version) = ')
if [ ! -f app.aot ] || [ quarkus-run.jar -nt app.aot ] || [ "$(cat app.aot.jdk 2>/dev/null)" != "$jdk" ]; then
    echo "Recording the AOT cache, once: start, run on the GPU, stop"
    rm -f app.aot app.aot.jdk
    "$java" "${options[@]}" -XX:AOTCacheOutput=app.aot -jar quarkus-run.jar >recording.log 2>&1 &
    pid=$!
    trap 'kill $pid 2>/dev/null || true' EXIT
    status=
    for _ in $(seq 1 600); do
        status=$(curl -s "http://127.0.0.1:$PORT/api/status" || true)
        case "$status" in *'"ready":true'*) break ;; esac
        case "$status" in *'"problem":""'* | '') ;; *) break ;; esac
        kill -0 $pid 2>/dev/null || break
        sleep 0.2
    done
    case "$status" in
        *'"ready":true'*) ;;
        *) echo "The demo did not start. $status See $app/recording.log" >&2; exit 1 ;;
    esac
    curl -s -o /dev/null "http://127.0.0.1:$PORT/"
    kill -TERM $pid
    wait $pid || true
    trap - EXIT
    [ -f app.aot ] || { echo "No cache was written. See $app/recording.log" >&2; exit 1; }
    echo "$jdk" >app.aot.jdk
fi
exec "$java" "${options[@]}" -XX:AOTCache=app.aot -jar quarkus-run.jar
