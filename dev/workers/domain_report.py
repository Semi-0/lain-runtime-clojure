"""Summarize two fresh JVMs. All values are medians, in ms or decimal MB."""
from collections import defaultdict
from statistics import median
import sys

samples = defaultdict(list)
for filename in sys.argv[1:]:
    seen = set()
    with open(filename) as data:
        for line in data:
            case, phase, mode, trial, wall, cpu, size, tells = line.split()
            key = case, phase, mode, trial
            assert key not in seen
            seen.add(key)
            samples[case, phase, mode].append(
                (int(wall)/1e6, int(cpu)/1e6, int(size)/1e6, int(tells)))
    assert len(seen) == 640

assert len(sys.argv) == 3
for phase in ('solve', 'infer'):
    print(phase, 'wall-ms cpu-ms allocated-MB tells')
    for case in dict.fromkeys(k[0] for k in samples):
        for mode in ('ddb', 'unary', 'joint', 'reuse'):
            rows = samples[case, phase, mode]
            assert len(rows) == 16 and len({r[-1] for r in rows}) == 1
            print(case, mode, *(round(median(col), 3) for col in zip(*rows)))
