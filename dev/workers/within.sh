#!/usr/bin/env bash
# Run in a dedicated JVM. The scale wrapper applies the original host guards.
set -euo pipefail
out=${1:?Usage: bash dev/workers/within.sh NEW_RESULT_DIR}
mode=${2:-network}
case "$mode" in
  network|async|stale) expected=48 ;;
  choose|indexed) expected=36 ;;
  *) exit 2 ;;
esac
mkdir "$out"
for n in 10 15 20; do
  for order in forward reverse; do
    run="$out/$n-$order"
    bash dev/workers/scale.sh "$n" batch wired "$order" "$mode" >"$run.txt" 2>"$run.log" || {
      cat "$run.log" >&2
      exit 1
    }
    cat "$run.log" >&2
    test "$(wc -l <"$run.txt")" -eq "$expected"
  done
done
