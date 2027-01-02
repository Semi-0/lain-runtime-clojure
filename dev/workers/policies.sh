#!/usr/bin/env bash
set -euo pipefail
: "${INFRA:?Set INFRA to the infrastructure checkout}"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir "$tmp/workers"
policy() {
  git show "$2:dev/bias/policy.clj" | sed "1s/bias.policy/workers.$1/" > "$tmp/workers/$1.clj"
}
policy individual 0257006b3c8022725742874b01f4b06522adfea3
policy conditional e2d9a852146177d8f7fbf09192d2d46ca158c7cb
policy repair 20c07f7765ac1c7dca287095bae93c17f38eba67
if [[ ${1:-} == scale ]]; then
  shift
  POLICY_CP="$tmp" bash dev/workers/scale.sh "$@"
  exit
fi
java -Xms512m -Xmx4g -XX:ActiveProcessorCount=4 -cp "$tmp:$INFRA/src:$(clojure -Spath -A:bench)" \
  clojure.main dev/workers/policies.clj policies "${1:-forward}"
