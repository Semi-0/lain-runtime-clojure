#!/usr/bin/env bash
set -euo pipefail
: "${INFRA:?Set INFRA to the runner checkout}"
quota=300%
extra_path=
export WIRED=
if [[ ${3:-} == wired ]]; then
  quota=800%
  extra_path=dev:
  WIRED=parallel
fi
export CP="${POLICY_CP:+$POLICY_CP:}$INFRA/src:${extra_path}$(clojure -Spath -A:bench)" JVM="$(command -v java)"
exec systemd-run --user -q --wait --pipe --working-directory="$PWD" \
  -p MemoryMax=3G -p MemorySwapMax=0 -p CPUQuota="$quota" -p Nice=10 -p RuntimeMaxSec=600s \
  --setenv=WIRED --setenv=CP --setenv=JVM /usr/bin/python3 dev/workers/scale.py "$@"
