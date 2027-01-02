# Let a choice propose a split

The [small example](choose-partition.lain) runs in this research harness.
It uses ordinary Lain syntax. The installed CLI expects a one-argument
ordering policy and does not implement this three-argument protocol.

```lain
(load-lain "lain:ddb")
(load-lain "partition.lain")

(domain x (range 1 4))
(domain y (range 1 4))

(choose x (adaptive-partition 8))
(choose y (adaptive-partition 8))

(<-> (+ x y) 5)
```

With four workers the two choices start with 16 possible pairs. Both
offer to split. The first wins the tie. Each child has eight pairs, so
both decline further splitting. The answers are `[[1 4] [2 3] [3 2] [4 1]]`.
Changing the budget to 16 produces one partition and the same answers.
Using the earlier unary newest order for x and adaptive partitioning for
y also preserves all pairs, in a different order.

## Which decisions belong to Lain?

[adaptive-partition](partition.lain) captures a budget and returns a
network over a candidate vector, the product of current domain sizes
and the worker slots allocated to this subtree. It returns an order and
a nonnegative priority. The policy declines when the subtree fits the
budget, has one slot, or the choice has one candidate. Otherwise it
proposes the size of its domain as its priority.

The [host](partition.clj) invokes the compiled networks attached to
`choose` at each node, verifies that each order preserves all candidates,
takes the largest positive priority and breaks ties by choice order.
It halves the selected vector and divides the slots, then asks each
child again. Each leaf uses the existing World search and indexed
structural inference. The runner schedules independent leaf networks.
A unary ordering policy continues to order live candidates inside a leaf.

This adapts to domain sizes and capacity **before dispatch**. There is no
work stealing, feedback from running workers or cross-partition learning.
Planning is serial. No new solver, compiler or production runner is installed.

## Measurements

All-answer enumeration with 10, 15 and 20 candidates per family. Each
benchmark attaches `(adaptive-partition 1024)` to a, b and c. The budget
counts candidate combinations, not milliseconds. With eight workers the
plan created 1, 4 and 8 leaves respectively. With fewer workers the number
of leaves was capped at the worker count. This is a fixed experimental
threshold, not an empirically optimal one.

Each entry gives median elapsed milliseconds at **1 / 2 / 4 / 8** workers.
Adaptive and fixed eight-partition runs were measured here. FIFO, strict
async and stale-message reuse are matched historical single-graph results
from [the previous study](stale.md). They use different search machinery.
See [full results](partition-results.txt) for CPU, cumulative allocated
MB, World tells, answer counts, timing spread and the separate profile.

| N | Problem | Adaptive | Fixed eight | FIFO | Strict async | Stale reuse |
|---|---|---|---|---|---|---|
| 10 | triples | 29.5 / 29.4 / 30.5 / 31.5 | 22.4 / 36.8 / 15.3 / 17.3 | 19.1 / 37.9 / 39.0 / 31.1 | 61.4 / 43.8 / 26.4 / 28.6 | 48.2 / 34.2 / 32.2 / 32.4 |
| 10 | chain | 38.1 / 39.1 / 39.9 / 37.3 | 32.4 / 45.8 / 39.0 / 27.4 | 28.0 / 36.4 / 33.7 / 32.3 | 39.0 / 46.1 / 36.1 / 44.4 | 41.6 / 62.7 / 56.5 / 33.2 |
| 10 | unsat | 19.5 / 15.8 / 17.1 / 16.2 | 12.5 / 14.5 / 8.7 / 6.0 | 4.3 / 9.5 / 8.3 / 6.4 | 11.6 / 7.4 / 6.5 / 7.4 | 13.5 / 8.4 / 9.1 / 7.0 |
| 15 | triples | 54.1 / 60.2 / 46.2 / 43.3 | 47.3 / 71.7 / 40.6 / 23.7 | 43.1 / 85.9 / 73.3 / 70.8 | 74.3 / 55.7 / 58.5 / 55.5 | 65.4 / 67.0 / 59.1 / 59.2 |
| 15 | chain | 75.8 / 68.9 / 67.1 / 64.3 | 75.8 / 60.7 / 52.4 / 42.4 | 64.2 / 83.8 / 72.2 / 67.9 | 79.6 / 69.7 / 57.3 / 69.2 | 75.5 / 59.0 / 48.8 / 55.3 |
| 15 | unsat | 18.7 / 20.2 / 24.3 / 24.6 | 14.6 / 16.8 / 9.8 / 7.5 | 5.7 / 9.3 / 9.1 / 7.9 | 13.3 / 9.2 / 8.1 / 9.3 | 17.0 / 9.7 / 8.9 / 9.1 |
| 20 | triples | 100.7 / 61.4 / 54.4 / 55.7 | 115.0 / 102.5 / 70.1 / 39.7 | 77.9 / 131.6 / 135.2 / 113.6 | 112.3 / 92.7 / 103.2 / 107.0 | 105.7 / 93.0 / 115.2 / 120.8 |
| 20 | chain | 151.8 / 88.7 / 80.3 / 79.2 | 149.9 / 85.9 / 78.8 / 57.8 | 127.7 / 114.7 / 137.6 / 135.4 | 145.5 / 106.3 / 98.0 / 93.6 | 150.6 / 103.8 / 102.9 / 97.3 |
| 20 | unsat | 17.9 / 23.9 / 25.0 / 32.2 | 19.3 / 19.3 / 13.1 / 7.6 | 6.8 / 12.2 / 11.3 / 10.3 | 14.8 / 10.7 / 10.3 / 9.4 | 13.9 / 9.5 / 12.0 / 10.9 |

For N=20 the adaptive chain improved 1.92× from one to eight workers.
Fixed partitions still won all nine eight-worker comparisons. Adaptive
triples at N=20 were faster than fixed at two and four workers in this
sweep. Runs used separate JVMs, so small differences are inconclusive.

A separate N=20 profile at width eight measured median preparation times
of 24.9 ms for triples, 24.5 ms for chain and 21.9 ms for unsatisfiable.
Execution after planning took 35.1, 52.0 and 4.4 ms respectively. Preparation
includes question extraction, continuation preparation, invoking the Lain
policies and constructing partitions. It cannot attribute the entire cost
to Lain invocation. With three policies and eight leaves, the current tree
visits 15 nodes and calls 45 policies, including leaves. The impossible
case shows why volume alone is a poor estimate of work after inference.

## Checks and reproduction

The measured arms ran six timed trials per case and width, across two
fresh JVMs in opposite orders after warmups. Source compilation, pool
startup and independent answer assertions are outside the timer. CPU
and allocation cover driver and selected pool threads. Peak adaptive
cgroup memory was 662.5 MiB. Resources use the [same limits](within.md)
including an explicit 8192 pair budget for unsplit cases.

Every timed run checks the full answer multiset including hypothesis
labels, partition completion and unchanged original application topology.
The demo checks threshold sensitivity, mixed unary and partition choices,
rejection of a dropped candidate and exact coverage of a 5 × 5 domain
at 1, 2, 3, 4 and 8 slots. This covers closed finite enumeration.
It does not establish equivalence of first-answer ordering, proof history,
open revisions, side effects or concurrent edits.

Use Java 21, Clojure CLI, systemd user services and cgroup v2 with
infrastructure at `6213d41c4d58a69a6801166d4b66ba0b192f92fd`.
The harness resolves the example's local library from this directory.
Run from the runtime repository root using new result directories.

```sh
export INFRA=/path/to/lain-infrastructure
bash dev/workers/scale.sh 10 batch wired demo choose
bash dev/workers/within.sh /tmp/choose-final choose
bash dev/workers/within.sh /tmp/choose-fixed indexed
bash dev/workers/scale.sh 20 batch wired profile choose 2>/tmp/choose-profile.log
python3 dev/workers/partition_report.py /tmp/choose-final /tmp/choose-fixed /tmp/choose-profile.log
java -Xmx1400m -cp "$INFRA/src:$(clojure -Spath -A:test)" clojure.main -m run-tests
```
