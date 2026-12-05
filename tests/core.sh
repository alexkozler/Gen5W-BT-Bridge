#!/bin/sh
# Tests of the shared core on the PC, and the check that it uses only java.* APIs the head unit has.
#   sh tests/core.sh            run the tests and compare the API surface with core/api-surface.txt
#   sh tests/core.sh --accept   the same, then write the current surface to core/api-surface.txt
#                               (only after checking each new line exists on Android API 19)
# Needs a JDK (javac, javap) 11 or later.
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT

javac --release 8 -encoding UTF-8 -Xlint:-options -d "$OUT/test" \
    $(find "$ROOT/core/src" "$ROOT/core/test" -name '*.java' | sort)
java -cp "$OUT/test" com.gen5w.bridge.core.CoreTest "$ROOT/protocol/fixtures"
# The reconnect policies of both apps in simulated car scenarios, each with 20 random seeds.
java -cp "$OUT/test" com.gen5w.bridge.core.ReconnectSim 20

# The java.* classes, methods and fields the core's compiled code refers to. Android's java.*
# library is not Java SE's: each line must exist on Android 4.4 (API 19), the head unit's.
javac --release 8 -encoding UTF-8 -Xlint:-options -d "$OUT/core" $(find "$ROOT/core/src" -name '*.java' | sort)
javap -c -p $(find "$OUT/core" -name '*.class' | sort) \
    | grep -oE '(Method|InterfaceMethod|Field|class) java/[A-Za-z0-9_/$]+(\.[A-Za-z0-9_<>"$]+)?(:[^ ]+)?' \
    | sed -E 's/^(Method|InterfaceMethod|Field|class) //' | LC_ALL=C sort -u > "$OUT/surface.txt"
if [ "${1:-}" = "--accept" ]; then
    { echo "# java.* APIs the core uses, each checked by hand against Android API 19 (tests/core.sh)."
      cat "$OUT/surface.txt"; } > "$ROOT/core/api-surface.txt"
    echo "core/api-surface.txt updated"
fi
if ! grep -v '^#' "$ROOT/core/api-surface.txt" | diff - "$OUT/surface.txt" > "$OUT/surface.diff"; then
    echo "The core's java.* API surface changed (> new, < gone). Check each new line exists on Android"
    echo "API 19, then run: sh tests/core.sh --accept"
    cat "$OUT/surface.diff"
    exit 1
fi
echo "core API surface: unchanged ($(grep -vc '^#' "$ROOT/core/api-surface.txt") references, all reviewed for API 19)"
