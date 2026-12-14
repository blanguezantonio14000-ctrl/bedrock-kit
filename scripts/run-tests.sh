#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/target/self-test"
mkdir -p "$OUT"

main_sources=()
while IFS= read -r -d '' f; do main_sources+=("$f"); done < <(find "$ROOT/src/main/java" -name '*.java' -print0)
test_sources=()
while IFS= read -r -d '' f; do test_sources+=("$f"); done < <(find "$ROOT/src/test/java" -name '*.java' -print0)

javac -encoding UTF-8 -d "$OUT" "${main_sources[@]}"
javac -encoding UTF-8 -cp "$OUT" -d "$OUT" "${test_sources[@]}"
java -cp "$OUT" dev.bedrockkit.AllTests
