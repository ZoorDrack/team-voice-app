#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
cargo build --locked
out="${CARGO_TARGET_DIR:-target}"
javac -encoding UTF-8 -d "$out/smoke" ../app/src/main/java/dev/teamvoice/Bridge.java tests/BridgeSmoke.java
java -Djava.library.path="$out/debug" -cp "$out/smoke" dev.teamvoice.BridgeSmoke
