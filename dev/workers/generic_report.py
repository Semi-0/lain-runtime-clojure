"""Summarize two fresh JVMs, checking every trial is present."""
from collections import defaultdict
from statistics import median
import sys

modes = ['ddb', 'table', 'direct']
cases = 'triples unsat chain sum shared initial two missing added restored ordered odd-cycle'.split()
samples = defaultdict(list)
assert len(sys.argv) == 3
for filename in sys.argv[1:]:
    required = {(case, phase, mode, str(trial)) for case in cases
                for phase in ('solve', 'infer') for mode in modes for trial in range(1, 9)}
    with open(filename) as data:
        for line in data:
            case, phase, mode, trial, wall, cpu, size, tells = line.split()
            required.remove((case, phase, mode, trial))
            samples[case, phase, mode].append(
                (int(wall)/1e6, int(cpu)/1e6, int(size)/1e6, int(tells)))
    assert not required

for phase in ('solve', 'infer'):
    print(phase, 'wall-ms cpu-ms allocated-MB tells wall-ms-Q1-Q3')
    for case in cases:
        for mode in modes:
            rows = samples[case, phase, mode]
            assert len({r[-1] for r in rows}) == 1
            wall = sorted(r[0] for r in rows)
            print(case, mode, *(round(median(col), 3) for col in zip(*rows)),
                  f'{median(wall[:8]):.3f}-{median(wall[8:]):.3f}')
