#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C.UTF-8
: "${P:?set P to the unpacked alpha.3 package}"
test "$(cat "$P/VERSION")" = v0.1.0-alpha.3
printf -v jars '%s:' "$P"/lib/*
exec "$P/jre/bin/java" -Xms512m -Xmx3g -XX:ActiveProcessorCount=2 "-Dlain.version=$(cat "$P/VERSION")" -cp "${jars}dev" clojure.main dev/temporal/experiment.clj "$@"
