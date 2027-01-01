"""Summarize two runs. Accept only the flat scalar EDN maps emitted by this probe."""
import re
import sys
from pathlib import Path
from statistics import median

cases = ("triples", "unsat", "chain")
modes = ("stock", "serial", "parallel")


def row(line):
    tokens = re.findall(r":([a-z-]+) (:?[a-z]+|[0-9]+)", line)
    if "{" + ", ".join(f":{k} {v}" for k, v in tokens) + "}" != line:
        raise ValueError(line)
    return {k: v.removeprefix(":") for k, v in tokens}


def load(path, reverse):
    forced, free, *rows = map(row, Path(path).read_text().splitlines())
    assert forced == dict(forced="true", races="1000", retries="1000")
    assert free["forced"] == "false" and free["races"] == "1000"
    assert 0 <= int(free["retries"]) <= 1000
    print("Unforced retries", free["retries"])
    expected = [(case, str(i), mode) for case in cases for i in range(7)
                for mode in (modes if (i % 2 == 0) == reverse else modes[::-1])]
    assert [(r["case"], r["trial"], r["mode"]) for r in rows] == expected
    return rows


def signature(r):
    return tuple(r[k] for k in ("children", "pruned", "conflicts", "same-tree"))


first, second = sys.argv[1:]
data = load(first, False) + load(second, True)
print("case mode children pruned conflicts same-tree MB CPU_ms wall_ms [wall_Q1 wall_Q3]")
for case in cases:
    for mode in modes:
        rows = [r for r in data if r["case"] == case and r["mode"] == mode]
        assert len(rows) == 14 and len(set(map(signature, rows))) == 1
        if mode == "serial":
            control = signature(rows[0])
        if mode == "parallel":
            assert signature(rows[0]) == control
        metrics = [[int(r[k]) / 1e6 for r in rows] for k in ("bytes", "cpu-ns", "wall-ns")]
        assert all(min(xs) > 0 for xs in metrics)
        wall = sorted(metrics[-1])
        print(case, mode, *signature(rows[0]),
              *(round(median(xs), 2) for xs in metrics), round(wall[3], 2), round(wall[10], 2))
