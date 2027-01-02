"""Validate counterbalanced runs and summarize costs per question."""
from collections import defaultdict
from pathlib import Path
import re
from statistics import median
import sys

modes = ['relay', 'hard', 'structural', 'combined']
groups = defaultdict(list)
for j, arg in enumerate(sys.argv[1:]):
    for line in Path(arg).read_text().splitlines():
        pairs = re.findall(r':([a-z-]+) (:[a-z-]+|[0-9]+)', line)
        assert '{' + ', '.join(f':{k} {v}' for k, v in pairs) + '}' == line, line
        row = {k: v[1:] if v.startswith(':') else int(v) for k, v in pairs}
        groups[row['case']].append(row)

assert groups and len(sys.argv) == 3
print('case relation mode tells wall_ms[min,max] cpu_ms MB')
for case, rows in groups.items():
    rounds = len(rows) // (2 * len(modes))
    assert rounds in (2, 4)
    assert [(r['trial'], r['mode']) for r in rows] == [
        (t + 100 * idx, m) for idx in range(2) for t in range(1, rounds + 1)
        for m in (modes if t % 2 == idx else modes[::-1])], case
    for mode in modes:
        runs = [r for r in rows if r['mode'] == mode]
        assert len({(r['relation'], r['tells']) for r in runs}) == 1, (case, mode)
        wall = [r['wall-ns']/1e6 for r in runs]
        print(case, runs[0]['relation'], mode, runs[0]['tells'],
              f'{median(wall):.2f}[{min(wall):.2f},{max(wall):.2f}]',
              *(round(median(r[k] for r in runs)/1e6, 2) for k in ('cpu-ns', 'bytes')))
