#!/bin/sh
# The protocol mock server/client on a PC (needs a JDK). Examples:
#   sh tools/mock-server/run.sh serve                       # 127.0.0.1:47123
#   sh tools/mock-server/run.sh serve --bind 192.168.1.10   # reachable from the phone's TCP test
#   sh tools/mock-server/run.sh serve --bind 192.168.1.10 --close-after 30   # sends bridge.closing 30 s into each session
#   sh tools/mock-server/run.sh serve --close-after 30 --close-reason parked  # the same, with callBack: true
#   sh tools/mock-server/run.sh client 127.0.0.1 47123 50
set -e
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
javac --release 8 -encoding UTF-8 -Xlint:-options -d "$OUT" $(find "$ROOT/core/src" -name '*.java') "$ROOT/tools/mock-server/MockServer.java"
java -cp "$OUT" MockServer "$@"
