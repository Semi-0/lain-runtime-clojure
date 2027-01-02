"""Combine matched choose sweeps with the earlier single-network controls."""
from collections import defaultdict
import json
from pathlib import Path
from statistics import median
import sys

adaptive, fixed, profile = map(Path, sys.argv[1:])
samples = defaultdict(list)
previous = {}
for line in Path(__file__).with_name('stale-results.txt').read_text().splitlines():
    fields = line.split()
    if len(fields) == 11 and fields[0].isdigit():
        n, kind, width, mode, *values = fields
        previous[int(n), kind, int(width), mode] = list(map(float, values))
assert len(previous) == 144
for mode, root in [('adaptive', adaptive), ('fixed', fixed)]:
    for size in (10, 15, 20):
        for order in ('forward', 'reverse'):
            stem = root / f'{size}-{order}'
            guard = json.loads(stem.with_suffix('.log').read_text().splitlines()[-1])
            assert guard['exit'] == guard['events']['oom_kill'] == 0
            print(mode, stem.name, 'peak-MiB', round(guard['peak_MiB'], 1))
            required = {(k, w, t) for k in ('chain','triples','unsat')
                        for w in (1,2,4,8) for t in (1,2,3)}
            for line in stem.with_suffix('.txt').read_text().splitlines():
                arm, n, k, w, *row = line.split()
                w = int(w)
                t, wall, cpu, alloc, tells, answers, *detail = map(int, row)
                required.remove((k, w, t))
                assert arm == 'run' and int(n) == size
                old = previous[size,k,w,'indexed']
                assert answers == old[4]
                if mode == 'adaptive':
                    leaves, threads = detail
                    assert 1 <= threads <= leaves == min(w, {10:1,15:4,20:8}[size])
                else:
                    leaves = 8
                    assert tells == old[3]
                samples[size,k,w,mode].append((wall/1e6,cpu/1e6,alloc/1e6,tells,answers,leaves))
            assert not required

print('N case workers mode wall-ms CPU-ms allocated-MB tells answers Q1-ms Q3-ms partitions')
for key, rows in sorted(samples.items()):
    assert len(rows) == 6
    cols = list(zip(*rows))
    wall = sorted(cols[0])
    print(*key, *(round(median(c),3) for c in cols[:-1]),
          round(wall[1],3),round(wall[4],3),cols[-1][0])
    if key[-1] == 'fixed':
        for mode in ('fifo','strict','reuse'):
            print(*key[:3], mode, *previous[(*key[:3],mode)], 1)

print('N case workers preparation-ms execution-ms')
phases = defaultdict(list)
required = {(k,w,t) for k in ('chain','triples','unsat') for w in (1,2,4,8) for t in (1,2,3)}
for line in profile.read_text().splitlines():
    if line.startswith('prepared '):
        _, n, k, w, trial, start, end = line.split()
        required.remove((k,int(w),int(trial)))
        assert n == '20' and 0 < int(start) <= int(end)
        phases[k,int(w)].append((int(start)/1e6,(int(end)-int(start))/1e6))
assert not required
for key, rows in sorted(phases.items()):
    print(20,*key,*(round(median(c),3) for c in zip(*rows)))
