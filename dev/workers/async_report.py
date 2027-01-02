"""Recheck both single-graph runs and the indexed partition control."""
import subprocess
import sys
from pathlib import Path

handler = Path(__file__).with_name('within_report.py')
asynchronous, fifo, partition = map(Path, sys.argv[1:])


def report(*dirs):
    return subprocess.check_output([sys.executable, handler, *dirs], text=True)


for mode, directory in [('async', asynchronous), ('fifo', fifo)]:
    print(mode)
    print(report(directory, partition) if mode == 'async' else report(directory), end='')
    print('N case width domain-merge-attempts strongest-attempts threads stale-retries order')
    for stem in sorted(directory.glob('*.txt')):
        traces = [line.split()[1:4] for line in stem.read_text().splitlines()
                  if line.startswith('trace ')]
        counts = [list(map(int, line.split()[1:]))
                  for line in stem.with_suffix('.log').read_text().splitlines()
                  if line.startswith('domain ')]
        assert len(traces) == len(counts) == 12
        for key, row in zip(traces, counts):
            merges, strongest, threads, retries = row
            width = int(key[2])
            assert 0 < merges == strongest and 1 <= threads <= width
            if mode == 'fifo' or width == 1:
                assert threads == 1 and retries == 0
            print(*key, *row, stem.stem.split('-')[1])
