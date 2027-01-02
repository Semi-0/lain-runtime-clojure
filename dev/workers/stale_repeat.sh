#!/usr/bin/env bash
# Separate crossover check of the largest case, including all worker widths.
set -euo pipefail
out=${1:?Usage: bash dev/workers/stale_repeat.sh NEW_DIRECTORY}
mkdir "$out"
for pair in async-forward stale-forward stale-reverse async-reverse; do
  bash dev/workers/scale.sh 20 batch wired "${pair#*-}" "${pair%-*}" \
    >"$out/$pair.txt" 2>"$out/$pair.log"
done
python3 - "$out" <<'PY'
from collections import defaultdict
from pathlib import Path
from statistics import median
import json, sys

rows = defaultdict(list)
for path in sorted(Path(sys.argv[1]).glob('*.txt')):
    mode, order = path.stem.split('-')
    info = json.loads(path.with_suffix('.log').read_text().splitlines()[-1])
    assert info['exit'] == info['events']['oom_kill'] == 0
    expected = {(kind, w, t) for kind in ('chain','triples','unsat')
                for w in (1,2,4,8) for t in (1,2,3)}
    for line in path.read_text().splitlines():
        arm, n, kind, width, *rest = line.split()
        if arm == 'run':
            trial, wall, cpu, alloc, tells, answers = map(int, rest)
            assert n == '20' and answers == dict(chain=1, triples=12, unsat=0)[kind]
            assert tells == 3 * answers
            expected.remove((kind, int(width), trial))
            rows[kind,int(width),mode].append((wall/1e6,cpu/1e6,alloc/1e6))
    assert not expected
assert len(rows) == 24
print('N case workers mode median-ms CPU-ms allocated-MB')
for key, samples in sorted(rows.items()):
    assert len(samples) == 6
    print(20, *key, *(round(median(c),3) for c in zip(*samples)))
PY
