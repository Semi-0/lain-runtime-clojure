#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
lab=${LAB:-../lain-hypotheses-20270101/research/hypothetical-computation}
exec java -Xmx1400m -XX:ActiveProcessorCount=2 -cp "dev:$(clojure -Spath -A:bench)" \
  clojure.main dev/workers/scale.clj 1 batch wired "${ORDER:-forward}" "$lab"
