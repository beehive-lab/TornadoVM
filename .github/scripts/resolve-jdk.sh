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
# resolve-jdk.sh FEATURE
#
# Print the home of an installed JDK whose feature release is FEATURE (21, 25, ...), for the CI
# workflows. Discovered rather than hardcoded: the job needs a JDK of that release, the patch level
# is irrelevant, so a JDK upgrade (25.0.1 -> 25.0.2) needs no workflow edit. Every candidate is
# verified with `java -version`, so a loose glob cannot select the wrong feature release.
#
# Searched in order: JDK_SEARCH_ROOTS (space separated) if set, else /opt/jenkins/jdks (the
# Jenkins-provisioned runners), the runner user's sdkman, /opt/jdks and /usr/lib/jvm (the
# amd-builder runner, provisioned like the release builders). macOS bundles (Contents/Home) work.
#
# Exits 1, listing what it searched, when no such JDK is installed.

set -uo pipefail

FEATURE="${1:?usage: resolve-jdk.sh FEATURE}"
FEATURE="${FEATURE#jdk}"
ROOTS="${JDK_SEARCH_ROOTS:-/opt/jenkins/jdks $HOME/.sdkman/candidates/java /opt/jdks /usr/lib/jvm}"

searched=""
for root in $ROOTS; do
  [ -d "$root" ] || continue
  # One `ls -d` over all four patterns, as the workflows' inline lookup did: ls sorts the matches
  # of a root together, so the same JDK wins as before when a root holds several of one release
  # (e.g. jdk-21.0.8 next to graal-23.1.0/jdk-21.0.3).
  candidates="$(ls -d $root/*$FEATURE*/Contents/Home $root/*/*$FEATURE*/Contents/Home \
                      $root/*$FEATURE* $root/*/*$FEATURE* 2>/dev/null || true)"
  for c in $candidates; do
    c="${c%/}"
    [ -x "$c/bin/java" ] || continue
    searched="$searched $c"
    V="$("$c/bin/java" -version 2>&1 | head -1 | sed -n 's/.*version "\([0-9][0-9]*\).*/\1/p')"
    if [ "$V" = "$FEATURE" ]; then
      echo "$c"
      exit 0
    fi
  done
done

echo "::error::no JDK $FEATURE found under: $ROOTS" >&2
[ -n "$searched" ] && { echo "candidates seen:" >&2; for s in $searched; do echo "  $s" >&2; done; }
exit 1
