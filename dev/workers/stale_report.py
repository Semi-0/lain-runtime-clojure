"""Recheck the four arms and aggregate the separate collision audits."""
from collections import defaultdict
from pathlib import Path
from statistics import median
import json
import subprocess
import sys

stale, strict, fifo, indexed = map(Path, sys.argv[1:])
# Reuse existing completeness, resource, oracle and World tell checks.
for root in (stale, strict, fifo):
    subprocess.run([sys.executable, Path(__file__).with_name('within_report.py'),
                    root, indexed], stdout=subprocess.DEVNULL, check=True)

data = defaultdict(list)
audits = defaultdict(list)
for mode, root in [('reuse', stale), ('strict', strict), ('fifo', fifo), ('indexed', indexed)]:
    for log in sorted(root.glob('*.log')):
        lines = log.read_text().splitlines()
        info = json.loads(lines[-1])
        print(mode, log.stem, 'peak-MiB', round(info['peak_MiB'], 1),
              'swap-out-MiB', info['host_swap_out_MiB'])
        counts = [list(map(int, row.split()[1:])) for row in lines if row.startswith('domain ')]
        reused = [int(row.split()[1]) for row in lines if row.startswith('reused ')]
        assert len(counts) == len(reused) == (0 if mode == 'indexed' else 12)
        i = 0
        for line in log.with_suffix('.txt').read_text().splitlines():
            arm, size, kind, width, *row = line.split()
            key = int(size), kind, int(width), mode
            if arm == 'trace':
                merges, strongest, threads, retries = counts[i]
                hits = reused[i]
                assert merges == strongest > 0 and 1 <= threads <= int(width)
                assert mode == 'reuse' or hits == 0
                if width == '1' or mode == 'fifo':
                    assert retries == hits == 0 and threads == 1
                audits[key].append((merges, threads, retries, hits))
                i += 1
            else:
                trial, ns, cpu, alloc, tells, answers = map(int, row)
                data[key].append((ns / 1e6, cpu / 1e6, alloc / 1e6, tells, answers))
        assert i == len(counts)

assert len(data) == 144 and len(audits) == 108
print('N case workers mode median-ms CPU-ms allocated-MB tells answers Q1-ms Q3-ms')
for key, rows in sorted(data.items()):
    assert len(rows) == 6
    cols = list(zip(*rows))
    wall = sorted(cols[0])
    print(*key, *(round(median(c), 3) for c in cols), round(wall[1], 3), round(wall[4], 3))
print('N case workers mode order domain-merge-attempts threads full-retries message-reuses')
for key, rows in sorted(audits.items()):
    assert len(rows) == 2
    for order, counts in zip(['forward', 'reverse'], rows):
        print(*key, order, *counts)
