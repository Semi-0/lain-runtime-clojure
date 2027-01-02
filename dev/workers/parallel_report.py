"""Validate counterbalanced runs. Summarize fixed-work comparisons, not unsplit screens."""
from collections import defaultdict
from pathlib import Path
from statistics import median
import json
import sys

root = Path(sys.argv[1])
samples = defaultdict(list)
sizes = (10, 15, 20)
kinds = ('triples', 'chain', 'unsat')
policies = ('declared', 'newest', 'narrow-first')
widths = (1, 2, 4, 8)
for size in sizes:
    for order in ('forward', 'reverse'):
        stem = root / f'{size}-{order}'
        info = json.loads(stem.with_suffix('.log').read_text())
        assert info['exit'] == info['events']['oom_kill'] == 0
        print(stem.name, 'peak-MiB', round(info['peak_MiB'], 1),
              'min-available-MiB', int(info['host_min_available_MiB']),
              'swap-out-MiB', info['host_swap_out_MiB'])
        missing = {(k, p, w, i) for k in kinds for p in policies for w in widths for i in (1, 2, 3)}
        for line in stem.with_suffix('.txt').read_text().splitlines():
            n, kind, policy, *fields = line.split()
            trial, width, used, wall, cpu, alloc, tells, count = map(int, fields)
            missing.remove((kind, policy, width, trial))
            assert int(n) == size and 1 <= used <= width
            samples[size, kind, policy, width].append((wall/1e6, cpu/1e6, alloc/1e6, tells, count, used))
        assert not missing

print('N case strategy workers wall-ms cpu-ms allocated-MB tells answers min-threads max-threads speedup wall-ms-Q1-Q3')
for size in sizes:
    for kind in kinds:
        for policy in policies:
            group = [samples[size, kind, policy, w] for w in widths]
            assert len({r[3:5] for rows in group for r in rows}) == 1
            base = median(r[0] for r in group[0])
            for width, rows in zip(widths, group):
                assert len(rows) == 6
                wall, cpu, alloc, tells, count, used = zip(*rows)
                q = sorted(wall)
                print(size, kind, policy, width, *(round(median(v), 3) for v in (wall, cpu, alloc)),
                      tells[0], count[0], min(used), max(used), round(base/median(wall), 2),
                      f'{q[1]:.3f}-{q[4]:.3f}')
