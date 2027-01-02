"""Summarize paired JVM trial logs and reject missing or divergent measurements."""
from collections import defaultdict
from pathlib import Path
import re
from statistics import median
import sys

arms = [('serial', 'single'), ('serial', 'silent'), ('serial', 'relay'),
        ('concurrent', 'silent'), ('concurrent', 'relay')]
cases = ['triples', 'unsat', 'chain', 'partial']
counts = ('tells', 'recoveries', 'pruned', 'delivered')
measures = ('wall-ns', 'cpu-ns', 'bytes')
records = defaultdict(list)

def parse(row):
    fields = re.findall(r':([a-z-]+) (:?[a-z-]+|[0-9]+)', row)
    assert '{' + ', '.join(f':{k} {v}' for k, v in fields) + '}' == row, row
    return {k: v[1:] if v.startswith(':') else int(v) for k, v in fields}

def policies(paths):
    modes = ['relay', 'local', 'peer', 'random', 'individual', 'conditional', 'repair']
    for idx, path in enumerate(paths):
        rows = [parse(row) for row in Path(path).read_text().splitlines()]
        assert [(r['case'], r['trial'], r['mode']) for r in rows] == [
            (case, t + 100 * idx, mode) for case in cases for t in range(3, 6)
            for mode in (modes if t % 2 == idx else modes[::-1])]
        for row in rows:
            records[row['case'], row['mode']].append(row)
    print("case mode worlds[min,max] conflicts prunes deliveries wall_ms cpu_ms MB")
    for case in cases:
        for mode in modes:
            runs = records[case, mode]
            worlds = [r['tells'] for r in runs]
            print(case, mode, f'{median(worlds)}[{min(worlds)},{max(worlds)}]',
                  *(median(r[k] for r in runs) for k in counts[1:]),
                  *(round(median(r[k] for r in runs)/1e6, 2) for k in measures))


if len(sys.argv) == 4 and sys.argv[1] in ('--cells', '--hard'):
    hard = sys.argv[1] == '--hard'
    modes = ['relay', 'prefix', 'hard'] if hard else ['relay', 'local', 'peer', 'ties']
    for idx, path in enumerate(sys.argv[2:]):
        rows = [parse(row) for row in Path(path).read_text().splitlines()]
        if idx == 0:
            case = rows[0]['case']
        assert [(r['case'], r['trial'], r['mode']) for r in rows] == [
            (case, t + 100 * idx, mode) for t in range(1, 5)
            for mode in (modes if t % 2 == idx else modes[::-1])]
        for row in rows:
            records[row['mode']].append(row)
    if hard:
        print("case mode status tells exhaustions jumps wall_ms[min,max] cpu_ms MB")
        for mode in modes:
            runs = records[mode]
            signature = {(r['status'], r['tells'], r.get('exhausted', '-'), r.get('jumps', '-'))
                         for r in runs}
            assert len(signature) == 1
            status, tells, exhausted, jumps = signature.pop()
            assert status == records['relay'][0]['status']
            wall = [r['wall-ns']/1e6 for r in runs]
            print(case, mode, status, tells, exhausted, jumps,
                  f'{median(wall):.2f}[{min(wall):.2f},{max(wall):.2f}]',
                  *(round(median(r[k] for r in runs)/1e6, 2) for k in measures[1:]))
        sys.exit(0)
    print("case mode statuses verified_partitions/32 tells[min,max] wall_ms cpu_ms MB")
    for mode in modes:
        runs = records[mode]
        statuses = [r['status'] for r in runs]
        tells = [r['tells'] for r in runs]
        print(case, mode, ','.join(f'{x}={statuses.count(x)}' for x in sorted(set(statuses))),
              sum(r['solved'] for r in runs), f'{median(tells)}[{min(tells)},{max(tells)}]',
              *(round(median(r[k] for r in runs)/1e6, 2) for k in measures))
    sys.exit(0)


if len(sys.argv) == 4 and sys.argv[1] in ('--rank', '--online'):
    modes = ['silent', 'relay', 'random', 'individual', 'conditional', 'repair']
    if sys.argv[1] == '--online':
        modes = modes[1:] + ['full', 'fractional', 'shuffle', 'live-full', 'live-frac',
                             'merge-shuffle', 'merge-full', 'merge-frac']
    for idx, path in enumerate(sys.argv[2:]):
        rows = [parse(row) for row in Path(path).read_text().splitlines()]
        if idx == 0:
            case = rows[0]['case']
        assert [(r['case'], r['trial'], r['mode']) for r in rows] == [
            (case, t + 100 * idx, mode) for t in range(1, 5)
            for mode in (modes if t % 2 == idx else modes[::-1])]
        for row in rows:
            records[row['mode']].append(row)
    if sys.argv[1] == '--online':
        for ref, test in [('live-full', 'merge-full'), ('live-frac', 'merge-frac'),
                          ('shuffle', 'merge-shuffle')]:
            for a, b in zip(records[ref], records[test]):
                assert all(a[k] == b[k] for k in (*counts, 'second', 'trial')), (a, b)
    print("case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB")
    for mode in modes:
        runs = records[mode]
        second = [r['second'] for r in runs]
        print(case, mode, median(r['tells'] for r in runs),
              f'{median(second)}[{min(second)},{max(second)}]',
              *(median(r[k] for r in runs) for k in counts[1:]),
              *(round(median(r[k] for r in runs)/1e6, 2) for k in measures))
    sys.exit(0)


if len(sys.argv) == 4 and sys.argv[1] == '--policies':
    policies(sys.argv[2:])
    sys.exit(0)

assert len(sys.argv) == 3, 'pass forward and reverse logs'
for idx, path in enumerate(sys.argv[1:]):
    rows = [parse(row) for row in Path(path).read_text().splitlines()]
    assert [(r['case'], r['trial'], r['runner'], r['mode']) for r in rows] == [
        (case, t, runner, mode) for case in cases for t in range(3)
        for runner, mode in (arms if t % 2 != idx else arms[::-1])]
    for row in rows:
        records[(row['case'], row['runner'], row['mode'])].append(row)

print('case runner mode | worlds conflicts prunes deliveries | wall_ms [min,max] cpu_ms alloc_MB')
for case in cases:
    for runner, mode in arms:
        runs = records[case, runner, mode]
        signatures = {tuple(r[k] for k in counts) for r in runs}
        assert len(signatures) == 1
        assert list(signatures)[0] == tuple(records[case, 'serial', mode][0][k] for k in counts)
        values = [[r[k] / 1e6 for r in runs] for k in measures]
        assert all(min(xs) > 0 for xs in values)
        wall, cpu, alloc = map(median, values)
        print(f'{case} {runner} {mode}', *next(iter(signatures)),
              f'{wall:.2f} [{min(values[0]):.2f},{max(values[0]):.2f}] {cpu:.2f} {alloc:.2f}')
