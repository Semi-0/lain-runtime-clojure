"""Combine independent forward and reverse runs. All cases get equal repetitions."""
from collections import defaultdict
from statistics import median
import sys

modes = ['ddb', 'declared', 'newest', 'narrow-first']
samples = defaultdict(list)
assert len(sys.argv) == 3
for path in sys.argv[1:]:
    seen = set()
    with open(path) as data:
        for line in data:
            goal, case, mode, trial, wall, cpu, size, tells, answers, pending = line.split()
            key = goal, case, mode, int(trial)
            assert key not in seen and 1 <= int(trial) <= 3
            seen.add(key)
            samples[goal, case, mode].append(
                (int(wall)/1e6, int(cpu)/1e6, int(size)/1e6, int(tells)))
    assert len(seen) == 64 * 2 * len(modes) * 3

cases = list(dict.fromkeys(k[1] for k in samples))
assert len(cases) == 64
for goal in ('first', 'all'):
    print(goal, 'wall-ms cpu-ms allocated-MB tells wall-ms-Q1-Q3')
    sums = defaultdict(list)
    for case in cases:
        for mode in modes:
            rows = samples[goal, case, mode]
            assert len(rows) == 6 and len({r[-1] for r in rows}) == 1, (goal, case, mode, rows)
            wall = sorted(r[0] for r in rows)
            medians = tuple(map(median, zip(*rows)))
            sums[mode].append(medians)
            print(case, mode, *(round(x, 3) for x in medians), f'{wall[1]:.3f}-{wall[4]:.3f}')
    for mode in modes:
        print('total', mode, *(round(sum(col), 3) for col in zip(*sums[mode])))
