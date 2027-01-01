[Policy and assumptions](NOTES.md) · [Lain workloads and benchmark](probe.clj)

## Comparing against alpha.3

Run this development probe from the repository root with the installed Linux ARM64 alpha.3 package. Use dedicated JVMs because the test temporarily wraps a continuation entry point. The package supplies the runtime, compiler, inference, proof extraction and World solver. The host adapter permutes only the remaining values of a newly opened choice frame. It checks full domain multiplicity at each invocation. No production code changes.

```bash
pkg="$HOME/.local/share/lain/versions/v0.1.0-alpha.3"
dev/bias/run "$pkg" normal > normal.log
dev/bias/run "$pkg" reverse > reverse.log
python3 dev/bias/summarize.py normal.log reverse.log
```

The same prepared graph feeds both arms. One unmodified first-answer solve for x + y = 5, with x and y in 1 through 3, supplies advisory history. We repeat 5, try 6, shift to 2, and ask for the impossible 7. A Boolean data:pick wraps equality so that ordinary World search encounters conflicts. The chained hypothesis case gets its own earlier solve of the same question. It has a winner but no learned failures. No solver proof or winner is injected into the new search.

The interval covers extraction of a fresh question through the first-answer report, including ranking. It excludes preparing the graph, acquiring the historical report and publishing to the live session. The probe switches the extracted query's all-answer flag off for timing. We alternate arms, reverse the fixture and initial arm order in a second JVM, and use three warmups then five pairs per process. Seed indices are 3–7 and 103–107. Values below are pooled medians from stock to ranked. MB is decimal cumulative calling-thread allocation. A fractional world count is the midpoint of two samples. Small CPU differences can reflect host load.

Each first answer must be a valid witness with matching premises. No reported nogood may exclude a known valid tuple. For the impossible case both arms must report unsatisfiable. A separate all-answer comparison checks multiplicity against explicit expected rows and the unchanged reflected root application topology. Different first witnesses and discovery traces remain observable. This is a ranking experiment, with no evidence of simultaneous worker convergence or of general equivalence under reflective writes.

| Case | MB | CPU ms | Elapsed ms | Worlds | Conflicts | Same first answer |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| repeat | 97.12 → 59.90 | 78.73 → 47.81 | 85.30 → 49.27 | 8.00 → 2.00 | 5.00 → 0.00 | 0/10 |
| nearby | 117.92 → 76.59 | 84.47 → 57.26 | 86.57 → 57.61 | 12.00 → 4.00 | 8.00 → 2.00 | 10/10 |
| shift | 59.86 → 112.71 | 44.89 → 82.27 | 45.11 → 82.88 | 2.00 → 11.00 | 0.00 → 7.00 | 10/10 |
| impossible | 115.93 → 115.99 | 85.14 → 85.29 | 85.50 → 86.33 | 12.00 → 12.00 | 9.00 → 9.00 | 10/10 |
| chain | 95.66 → 95.66 | 74.45 → 74.77 | 77.20 → 80.32 | 3.00 → 3.00 | 0.00 → 0.00 | 10/10 |

Full exhaustive report differed in the separate seed-123 check for repeat, nearby, shift, impossible.
