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

# Creates a demo that runs: water on the GPU, a Quarkus page, JBang, Leyden and a test.
#   new-demo.sh <new folder> <jbang alias> <port> "<Title: what it does>"
#   TORNADO_VERSION=x.y.z-jdk22plus chooses another release from Maven Central
set -euo pipefail
[ $# -eq 4 ] || { sed -n '/^# Creates a demo/,/^set /{/^#/p}' "$0" >&2; exit 2; }
folder=$1 alias=$2 port=$3 title=$4
here=$(cd "$(dirname "$0")/.." && pwd)
root=$(cd "$here/../../.." && pwd)
[ ! -e "$folder" ] || { echo "$folder exists already" >&2; exit 1; }
[[ $alias =~ ^[a-z][a-z0-9-]*$ ]] || { echo "the alias is lower-case letters, digits and dashes: $alias" >&2; exit 2; }
[[ $port =~ ^[0-9]{4,5}$ ]] || { echo "not a port: $port" >&2; exit 2; }
case "$title" in *[\<\>\&\"\\]*) echo "the title goes into XML, JSON and HTML: leave out < > & \" and \\" >&2; exit 2 ;; esac

mkdir -p "$folder"
cp -R "$here/template/." "$folder/"
mv "$folder/gitignore" "$folder/.gitignore"
cp "$root/mvnw" "$root/mvnw.cmd" "$folder/"
cp -R "$root/.mvn" "$folder/"
NAME=$(basename "$folder") ALIAS=$alias PORT=$port TITLE=$title VERSION=${TORNADO_VERSION:-8.3.1-jdk22plus} \
    find "$folder" -type f ! -path '*/.mvn/*' ! -name 'mvnw*' -exec perl -pi -e 's/__(NAME|ALIAS|PORT|TITLE|VERSION)__/$ENV{$1}/g' {} +
git -C "$folder" init -q -b main
echo "Created $folder. Next: cd $folder && ./run.sh, then open http://localhost:$port"
