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

# Starts a demo from a clean clone, by JBang and by run.sh, and checks that the GPU answers.
#   check-demo.sh <repository: folder or URL> <jbang alias> <free port>
set -uo pipefail
[ $# -eq 3 ] || { sed -n '/^# Starts a demo/,/^#   check-demo/p' "$0" >&2; exit 2; }
repository=$1 alias=$2 port=$3
[ -d "$repository" ] && repository=$(cd "$repository" && pwd)
unset TORNADOVM_HOME # a demo must not need the SDK
export PORT=$port
if curl -s -o /dev/null "http://127.0.0.1:$port/"; then echo "port $port is in use" >&2; exit 2; fi
work=$(mktemp -d)
pid=
stop() { if [ -n "$pid" ]; then kill -TERM -- "-$pid" 2>/dev/null; wait "$pid" 2>/dev/null; pid=; fi; }
trap 'stop; rm -rf "$work"' EXIT
git clone -q --depth 1 "file://$repository" "$work/demo" 2>/dev/null || git clone -q --depth 1 "$repository" "$work/demo" || exit 1
cd "$work/demo" || exit 1
bad=0
fail() { echo "FAIL $1"; bad=1; }

check() { # name, what the server must say, command
    local name=$1 want=$2 server='' status=''
    shift 2
    set -m # a process group of its own, so that stop reaches the JVM
    "$@" >"$work/$name.log" 2>&1 &
    pid=$!
    set +m
    for _ in $(seq 1 480); do
        server=$(curl -s "http://127.0.0.1:$port/api/server")
        status=$(curl -s "http://127.0.0.1:$port/api/status")
        [[ $status == *'"ready":true'* && $server == *$want* ]] && break
        [[ $status == *'"problem":"'[!\"]* ]] && break
        kill -0 "$pid" 2>/dev/null || break
        sleep 0.5
    done
    if [[ $status == *'"ready":true'* && $server == *$want* ]]; then
        echo "ok   $name: $server $status"
        curl -sf -o /dev/null "http://127.0.0.1:$port/" || fail "$name: no page at /"
        [[ $status == *CPU* ]] && fail "$name: it runs on the CPU"
        grep -m3 -E '\[error\]|Exception' "$work/$name.log" && fail "$name: errors in the log"
    else
        fail "$name: $status"
        tail -20 "$work/$name.log"
    fi
    stop
    for _ in $(seq 1 40); do curl -s -o /dev/null "http://127.0.0.1:$port/" || break; sleep 0.25; done
}

check jbang '"aotCache":false' jbang "$alias"
check run.sh '"aotCache":true' ./run.sh
exit $bad
