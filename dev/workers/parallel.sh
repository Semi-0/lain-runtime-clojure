#!/usr/bin/env bash
# Each JVM is bounded by the original scaling watchdog. Any failure stops the sweep.
set -euo pipefail
out=${1:?Usage: bash dev/workers/parallel.sh NEW_RESULT_DIR}
mkdir "$out"
for n in 10 15 20; do
  for order in forward reverse; do
    run="$out/$n-$order"
    bash dev/workers/scale.sh "$n" batch wired "$order" sweep >"$run.txt" 2>"$run.log" || {
      cat "$run.log" >&2
      exit 1
    }
    cat "$run.log" >&2
    test "$(wc -l <"$run.txt")" -eq 108
  done
done
