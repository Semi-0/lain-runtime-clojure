"""Summarize complete forward/reverse learning trials."""
from collections import defaultdict
from statistics import median
import sys

assert len(sys.argv) == 3
samples = defaultdict(list)
for path in sys.argv[1:]:
    seen = set()
    for line in open(path):
        stage, mode, trial, proofs, tells, wall, cpu, allocated = line.split()
        assert (stage, mode, trial) not in seen
        seen.add((stage, mode, trial))
        samples[stage, mode].append(
            (int(proofs), int(tells), int(wall)/1e6, int(cpu)/1e6, int(allocated)/1e6))
    assert len(seen) == 64
print("stage mode retained tells wall-ms CPU-ms MB")
totals = defaultdict(list)
for (stage, mode), obs in samples.items():
    assert len(obs) == 8
    medians = [median(col) for col in zip(*obs)]
    print(stage, mode, *(round(x, 2) for x in medians))
    totals[mode].append(medians)
for mode, obs in totals.items():
    print("sum", mode, *(round(sum(col), 2) for col in zip(*obs)))
