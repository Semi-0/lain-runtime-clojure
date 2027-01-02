#!/usr/bin/env bash
set -euo pipefail
: "${INFRA:?Set INFRA to the runner checkout}"
export CP="${POLICY_CP:+$POLICY_CP:}$INFRA/src:$(clojure -Spath -A:bench)" JVM="$(command -v java)"
exec systemd-run --user -q --wait --pipe --working-directory="$PWD" \
  -p MemoryMax=3G -p MemorySwapMax=0 -p CPUQuota=300% -p Nice=10 -p RuntimeMaxSec=600s \
  --setenv=CP --setenv=JVM /usr/bin/python3 dev/workers/scale.py "$@"
