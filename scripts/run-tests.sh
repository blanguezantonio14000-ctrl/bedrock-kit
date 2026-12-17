#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/target/self-test"
mkdir -p "$OUT"

main_sources=()
while IFS= read -r -d '' f; do main_sources+=("$f"); done < <(find "$ROOT/src/main/java" -name '*.java' -print0)

javac -encoding UTF-8 -d "$OUT" "${main_sources[@]}"
javac -encoding UTF-8 -cp "$OUT" -d "$OUT" "$ROOT/src/test/java/dev/bedrockkit/AllTests.java"
java -cp "$OUT" dev.bedrockkit.AllTests
echo "JUnit 测试（含数据库集成）请运行: mvn test"
