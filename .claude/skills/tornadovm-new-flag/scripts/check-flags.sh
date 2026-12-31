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

# Checks that the flags a branch adds, renames or removes follow the TornadoVM options API.
# Usage, from the repository root: check-flags.sh [BASE]   (default BASE: origin/develop)
# A raw read that must stay (options plumbing outside the options packages) is accepted with a trailing
# comment on the same line:  // check-flags: allow <reason>
# Compares the merge base of BASE and HEAD with the working tree, so uncommitted changes count.
set -euo pipefail

BASE="${1:-origin/develop}"
ROOT="$(git rev-parse --show-toplevel)"
cd "$ROOT"

OPTIONS_DIR="tornado-api/src/main/java/uk/ac/manchester/tornado/api/options"
INTERNAL_DIR="tornado-api/src/main/java/uk/ac/manchester/tornado/api/internal/options"
DEFAULTS_TEST="tornado-api/src/test/java/uk/ac/manchester/tornado/api/options/OptionDefaultsTest.java"
REMOVED="$INTERNAL_DIR/RemovedFlags.java"
DOC="docs/source/flags.rst"

MERGE_BASE="$(git merge-base "$BASE" HEAD)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

errors=0
warnings=0
error() { echo "ERROR   $*"; errors=$((errors + 1)); }
warn() { echo "WARNING $*"; warnings=$((warnings + 1)); }

# Added and removed lines as "file<TAB>line". Untracked files count as wholly added.
git diff -U0 --no-color "$MERGE_BASE" -- '*.java' '*.rst' '*.md' '*.py' > "$TMP/diff"
awk -v out_add="$TMP/added" -v out_del="$TMP/removed" '
    /^\+\+\+ b\// { file = substr($0, 7); next }
    /^\+\+\+ /    { file = ""; next }
    /^--- /       { next }
    /^\+/ && file != "" { print file "\t" substr($0, 2) >> out_add; next }
    /^-/  && file != "" { print file "\t" substr($0, 2) >> out_del; next }
' "$TMP/diff"
touch "$TMP/added" "$TMP/removed"
git ls-files --others --exclude-standard -- '*.java' '*.rst' '*.md' '*.py' | while read -r f; do
    awk -v f="$f" '{ print f "\t" $0 }' "$f" >> "$TMP/added"
done

in_options_pkg() { [[ "$1" == "$OPTIONS_DIR/"* || "$1" == "$INTERNAL_DIR/"* ]]; }

# 1. Raw configuration reads in production code, literal key or not.
RAW='System\.getProperty[[:space:]]*\(|System\.getProperties[[:space:]]*\(|Boolean\.getBoolean[[:space:]]*\(|Integer\.getInteger[[:space:]]*\(|Long\.getLong[[:space:]]*\(|Tornado\.getProperty[[:space:]]*\('
while IFS=$'\t' read -r file line; do
    [[ "$file" == *.java && "$file" == */src/main/java/* && "$file" != tornado-unittests/* ]] || continue
    in_options_pkg "$file" && continue
    [[ "$line" == *"check-flags: allow"* ]] && continue
    if [[ "$line" =~ $RAW ]]; then
        error "$file: raw property read; declare an Option in $OPTIONS_DIR and call .get(): ${line#"${line%%[![:space:]]*}"}"
    elif [[ "$line" =~ System\.setProperty[[:space:]]*\([[:space:]]*\"tornado\. ]]; then
        error "$file: System.setProperty on a tornado.* key; use TornadoRuntimeProvider.setProperty(Option, value)"
    elif [[ "$line" =~ System\.getenv[[:space:]]*\( ]]; then
        warn "$file: System.getenv is not a TornadoVM option; if it configures TornadoVM, make it a flag"
    fi
done < "$TMP/added"

# 2. Option and TaskOption declarations added or removed in the catalog.
OPT_RE='(^|[^A-Za-z])Option\.(bool|integer|longValue|size|string|enumOf|choice|choiceList|nameList)\("([^"]+)"'
TASK_RE='(^|[^A-Za-z])TaskOption\.(integer|string|of)\("([^"]+)"'
keys_in() { # $1 = added|removed, $2 = regex -> keys
    while IFS=$'\t' read -r file line; do
        in_options_pkg "$file" || continue
        if [[ "$line" =~ $2 ]]; then echo "${BASH_REMATCH[3]}"; fi
    done < "$TMP/$1" | sort -u
}
keys_in added "$OPT_RE" > "$TMP/opt_added"
keys_in removed "$OPT_RE" > "$TMP/opt_removed"
keys_in added "$TASK_RE" > "$TMP/task_added"
keys_in removed "$TASK_RE" > "$TMP/task_removed"
comm -23 "$TMP/opt_added" "$TMP/opt_removed" > "$TMP/opt_new"
comm -13 "$TMP/opt_added" "$TMP/opt_removed" > "$TMP/opt_gone"
comm -23 "$TMP/task_added" "$TMP/task_removed" > "$TMP/task_new"
comm -13 "$TMP/task_added" "$TMP/task_removed" > "$TMP/task_gone"

while read -r key; do
    [[ -n "$key" ]] || continue
    [[ "$key" =~ ^tornado(\.[a-z0-9]+)+$ ]] || error "$key: key must be tornado.<lower.case.dotted.words>"
    decl="$(grep -rh -A8 -F "(\"$key\"" "$OPTIONS_DIR" || true)"
    decl="${decl%%build()*}"
    listed=0
    for k in "$key" $(grep -oE 'deprecatedKey\("[^"]+"' <<< "$decl" | cut -d'"' -f2); do
        grep -qF "\"$k\"" "$DEFAULTS_TEST" && listed=1
    done
    [[ $listed -eq 1 ]] || error "$key: add DEFAULTS.put(\"$key\", ...) to OptionDefaultsTest"
    if [[ "$decl" != *".internal()"* ]] && ! grep -qF "$key" "$DOC"; then
        error "$key: not in $DOC; run make flags-doc"
    fi
    [[ "$decl" == *".description("* ]] || error "$key: no .description(...)"
    [[ "$decl" == *".category("* ]] || error "$key: no .category(...)"
    if [[ "$decl" == *"Option.string("* ]] && grep -qiE '(`[^`]+`, )*`[^`]+` or `[^`]+`|one of' <<< "$decl"; then
        error "$key: Option.string whose description lists its values; use Option.choice/choiceList so a typo fails"
    fi
done < "$TMP/opt_new"

while read -r suffix; do
    [[ -n "$suffix" ]] || continue
    [[ "$suffix" =~ ^[a-z0-9]+(\.[a-z0-9]+)*$ ]] || error "per-task suffix $suffix: must be lower.case.dotted.words"
    grep -qF "\"$suffix\"" "$DEFAULTS_TEST" || error "per-task suffix $suffix: add TASK_DEFAULTS.put(\"$suffix\", ...) to OptionDefaultsTest"
done < "$TMP/task_new"

# 3. A key that disappears must stay known: deprecatedKey on its new name, or a RemovedOption.
while read -r key; do
    [[ -n "$key" ]] || continue
    if ! grep -rqF "deprecatedKey(\"$key\"" "$OPTIONS_DIR" && ! grep -qF "\"$key\"" "$REMOVED"; then
        error "$key: removed or renamed without .deprecatedKey(\"$key\", NEXT_RELEASE) or a RemovedOption in RemovedFlags"
    fi
done < "$TMP/opt_gone"
while read -r suffix; do
    [[ -n "$suffix" ]] || continue
    grep -rqF "deprecatedSuffix(\"$suffix\"" "$OPTIONS_DIR" || grep -qF "\"tornado.$suffix\"" "$REMOVED" \
        || error "per-task suffix $suffix: removed or renamed without .deprecatedSuffix(...) or a RemovedOption"
done < "$TMP/task_gone"

# 4. Patterns that compile but break the approach.
while IFS=$'\t' read -r file line; do
    in_options_pkg "$file" || continue
    [[ "$line" =~ deprecated(Key|Suffix)\(\"[^\"]+\",[[:space:]]*\" ]] \
        && error "$file: deprecation deadline is a literal; use NEXT_RELEASE from Deadlines"
    [[ "$line" == *".dynamic()"* ]] \
        && warn "$file: .dynamic() added; it re-reads the flag on every get(): say why in the PR description"
done < "$TMP/added"

# 5. Default changes need OptionDefaultsTest to change too.
if grep -q "^$OPTIONS_DIR/.*Flags\.java"$'\t'".*defaultValue(" "$TMP/removed" && ! grep -q "^$DEFAULTS_TEST"$'\t' "$TMP/added" "$TMP/removed"; then
    error "a catalog defaultValue changed but OptionDefaultsTest did not"
fi

# 6. Hand edits to the generated tables.
if grep -q "^$DOC"$'\t' "$TMP/added" && [[ ! -s "$TMP/opt_new" && ! -s "$TMP/opt_gone" ]] \
        && ! grep -q "^$OPTIONS_DIR/" "$TMP/added"; then
    warn "$DOC changed without a catalog change; the flag tables are generated by make flags-doc"
fi

echo "check-flags: $errors error(s), $warnings warning(s) against $BASE ($(git rev-parse --short "$MERGE_BASE"))"
[[ $errors -eq 0 ]]
