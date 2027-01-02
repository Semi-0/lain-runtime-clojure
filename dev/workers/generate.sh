#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
exec java -Xmx750m -XX:ActiveProcessorCount=2 -cp "dev:$(clojure -Spath -A:bench)" clojure.main -m workers.generation
