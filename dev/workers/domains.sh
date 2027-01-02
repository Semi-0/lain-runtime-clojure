#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
exec java -Xmx1350m -XX:ActiveProcessorCount=2 -cp "dev:$(clojure -Spath -A:bench)" \
  clojure.main -e "(binding [*command-line-args* [\"policies\"]]
    (require 'workers.domain-trial)
    ((resolve 'workers.domain-trial/run) (= \"reverse\" (System/getenv \"ORDER\"))))"
