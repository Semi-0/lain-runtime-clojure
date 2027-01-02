# Publishing cells from the workers

This opt-in experiment extends [one network](within.md) with the
[transactional runner](https://github.com/Semi-0/lain-infrastructure/blob/0a64daec76658e1e445092e36d363cccffd02e0d/src/propagators/infra/experimental/runner/concurrent.clj).
The FIFO runner remains the default. No compiler, language, release pins
or search policy changed.

## What happens to a message

Each worker reads an immutable snapshot of its declared inputs and outputs.
It evaluates the propagator and applies the ordinary cell evaluator to that
snapshot, including generic merge, strongest selection and wakeup detection.
A short Clojure STM transaction validates the identity of every cell read
and publishes all destination cells together. Even a change in evidence
with an unchanged strongest value invalidates that read. A conflict retries
the activation from fresh inputs. This lets a verifier remove a witness and
append its answer atomically. No worker holds a lock while evaluating Lain.

The driver still dispatches work, coalesces wakeups, enforces the activation
budget and detects quiescence. It awaits all outstanding jobs before returning
an immutable network. The live refs are local to this run. There is no FIFO
commit barrier. The budget counts dispatched activations, excluding retries.

Use only on a fixed graph with certified pure, retryable operations whose
meaning tolerates reordering. The runner rejects uncertified jobs, effects
and undeclared message destinations. The caller must certify read sets,
handler locality and absence of scoped routing. Arbitrary host code cannot
be checked automatically. Concurrent external effects, arbitrary TTMS
withdrawals, live topology edits, ordered history hooks and distributed
completion remain outside the experiment.

## Results

Median wall milliseconds for all answers. Each row uses 1, 2, 4 and 8
workers in that order. FIFO and async share the same graph. The partition
control uses eight fixed subproblems and the same indexed feedback, with
its earlier search and verification strategy. Only the single-graph
comparison isolates the change of runner.

| N | Problem | FIFO | Async | Partitioned |
|---|---|---|---|---|
| 10 | triples | 18.6 / 45.1 / 42.2 / 32.7 | 32.8 / 42.2 / 29.2 / 34.0 | 29.0 / 35.6 / 28.2 / 18.8 |
| 10 | chain | 27.6 / 38.3 / 33.6 / 32.7 | 39.7 / 49.4 / 42.3 / 47.0 | 34.9 / 40.2 / 36.7 / 31.5 |
| 10 | unsat | 4.5 / 9.4 / 7.9 / 6.8 | 14.9 / 8.6 / 7.6 / 6.9 | 14.3 / 15.0 / 8.4 / 8.1 |
| 15 | triples | 45.4 / 90.1 / 76.9 / 64.0 | 62.0 / 53.7 / 46.7 / 60.0 | 48.5 / 74.6 / 38.9 / 23.1 |
| 15 | chain | 66.3 / 83.4 / 74.2 / 71.6 | 78.6 / 65.8 / 60.7 / 64.6 | 82.6 / 62.1 / 54.0 / 39.1 |
| 15 | unsat | 5.0 / 10.2 / 10.0 / 7.7 | 14.7 / 10.0 / 9.7 / 10.0 | 13.9 / 17.5 / 9.6 / 6.4 |
| 20 | triples | 80.0 / 140.5 / 123.3 / 120.3 | 102.8 / 110.5 / 128.5 / 113.9 | 93.0 / 65.7 / 64.4 / 35.9 |
| 20 | chain | 134.9 / 158.0 / 145.4 / 144.0 | 147.0 / 105.3 / 90.9 / 83.7 | 144.0 / 82.6 / 68.4 / 59.0 |
| 20 | unsat | 7.2 / 13.9 / 10.7 / 9.9 | 13.4 / 9.3 / 10.8 / 11.4 | 15.7 / 12.3 / 12.9 / 7.3 |

The largest chain improved from 144.0 to 83.7 ms at eight workers,
while CPU rose from 144.0 to 223.4 ms and cumulative allocation from
208.2 to 234.9 MB. Against its own one-worker median async achieved
1.76×. The indexed partition control finished in 59.0 ms.

In two eight-worker audits at N=20 all eight workers handled domain
updates on triples and chain. Triples retried 96 and 86 stale activations
versus 7 and 9 for chain. The triples case enumerates 12 witnesses and
repeatedly revises a common goal. The chain has one witness. This
suggests contention is worth investigating. The counts do not establish
how much time retries alone cost. One-worker FIFO beat one-worker async
in every case. Keep this experimental.

## Evidence and limits

[Full results](async-results.txt) include wall spread, CPU, cumulative
allocation, World tells, cgroup peaks, overlaps and separate audit counts.
The trailing partition columns in each single-graph block are historical
from the original unindexed study. Use the indexed-partitions block for
the fresh control above. The three arms ran sequentially in separate
JVMs, with reversed orders and six timed samples per configuration.
Small differences are inconclusive. The highest async cgroup peak was
586.4 MiB, with no observed swap-out. The [same workload and measurement
limits](within.md) apply, including the 8192 pair budget in one graph.

All 648 timed runs matched independent full answer multisets, including
duplicate counts. Checks also cover exhaustion, original topology and
absence of runner failures. The new infrastructure tests force overlapping
merge and strongest calls, a same-cell conflict, a stale multi-output
activation and 100 snapshot races. They check pause/resume, immutable
inputs and rejection of uncertified or effectful work. Local suites passed
252 infrastructure tests and 238 runtime tests with the experimental
infrastructure first on the classpath. Existing tests alone exercise the
default mode. These results cover the tested schedules and finite models,
not a proof of equivalence for arbitrary networks.

## Reproduce

Use the [previous prerequisites](parallel.md) with infrastructure commit
`0a64daec76658e1e445092e36d363cccffd02e0d` and fresh output directories.

```sh
export INFRA=/path/to/lain-infrastructure
bash dev/workers/within.sh /tmp/async-run async
bash dev/workers/within.sh /tmp/fifo-run network
bash dev/workers/within.sh /tmp/partition-run indexed
python3 dev/workers/async_report.py /tmp/async-run /tmp/fifo-run /tmp/partition-run
(cd "$INFRA" && clojure -M:test)
java -Xmx1400m -cp "$INFRA/src:$(clojure -Spath -A:test)" clojure.main -m run-tests
```
