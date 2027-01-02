"""Check the per-width runs and match by size, problem and declared policy."""
from collections import defaultdict
from pathlib import Path
from statistics import median
import json
import sys

root = Path(sys.argv[1])
previous = {}
for line in Path(__file__).with_name('parallel-results.txt').read_text().splitlines():
    fields = line.split()
    if fields[2] == 'declared':
        n, kind, _, width, wall, cpu, alloc, tells, answers = fields[:9]
        previous[int(n), kind, int(width)] = (wall, cpu, alloc, tells, answers)
assert len(previous) == 36
samples, traces = defaultdict(list), defaultdict(list)
for n in (10, 15, 20):
    for order in ('forward', 'reverse'):
        stem = root / f'{n}-{order}'
        info = json.loads(stem.with_suffix('.log').read_text().splitlines()[-1])
        assert info['exit'] == info['events']['oom_kill'] == 0
        print(stem.name, 'peak-MiB', round(info['peak_MiB'], 1), 'swap-out-MiB', info['host_swap_out_MiB'])
        required = {(key, i) for key in previous if key[0] == n for i in range(4)}
        for line in stem.with_suffix('.txt').read_text().splitlines():
            arm, size, kind, width, *rest = line.split()
            key = int(size), kind, int(width)
            if arm == 'trace':
                required.remove((key, 0))
                traces[key].append(list(map(int, rest)))
            else:
                assert arm == 'run'
                trial, wall, cpu, alloc, tells, answers = map(int, rest)
                required.remove((key, trial))
                assert answers == int(previous[key][-1]) and tells == answers * 3
                samples[key].append((wall/1e6, cpu/1e6, alloc/1e6, tells))
        assert not required

print('N case width wall-ms cpu-ms allocated-MB tells speedup Q1-Q3 partition-ms partition-cpu-ms partition-MB partition-tells answers')
for key, old in previous.items():
    n, kind, width = key
    cols = list(zip(*samples[key]))
    wall = sorted(cols[0])
    base = median(row[0] for row in samples[n,kind,1])
    print(*key, *(round(median(col),3) for col in cols), round(base/median(wall),2),
          f'{wall[1]:.3f}-{wall[4]:.3f}', *old)
print('N case width min-emitting max-emitting choice-choice choice-constraint constraint-constraint decision-decision (out of two traces)')
for key in previous:
    counts, *pairs = zip(*traces[key])
    print(*key, min(counts), max(counts), *map(sum, pairs))

if len(sys.argv) > 2:
    controls = defaultdict(list)
    for n in (10, 15, 20):
        for order in ('forward', 'reverse'):
            stem = Path(sys.argv[2]) / f'{n}-{order}'
            info = json.loads(stem.with_suffix('.log').read_text().splitlines()[-1])
            assert info['exit'] == info['events']['oom_kill'] == 0
            print(stem.name, 'indexed-peak-MiB', round(info['peak_MiB'], 1),
                  'swap-out-MiB', info['host_swap_out_MiB'])
            required = {(key, i) for key in previous if key[0] == n for i in range(1,4)}
            for line in stem.with_suffix('.txt').read_text().splitlines():
                arm, size, kind, width, *rest = line.split()
                trial, wall, cpu, alloc, tells, answers = map(int, rest)
                key = int(size), kind, int(width)
                required.remove((key,trial))
                assert arm == 'run' and (tells, answers) == tuple(map(int, previous[key][-2:]))
                controls[key].append((wall/1e6, cpu/1e6, alloc/1e6, tells))
            assert not required
    print('N case width indexed-partitions-ms cpu-ms allocated-MB tells Q1-Q3')
    for key in previous:
        cols = list(zip(*controls[key]))
        q = sorted(cols[0])
        print(*key, *(round(median(col),3) for col in cols), f'{q[1]:.3f}-{q[4]:.3f}')
