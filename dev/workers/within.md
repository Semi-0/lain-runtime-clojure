# Can one network use eight workers?

The short answer is yes for activations. Cell refinement still runs on one
thread. In all nine cases the lowest median time on a single graph was at
width one. This leaves concurrent cell publication as an open experiment.

## What ran where

The [runner](https://github.com/Semi-0/lain-infrastructure/blob/ca49cd1d81e8999a39ca1c5a61067934460c5369/src/propagators/infra/experimental/runner/concurrent.clj)
submits pure activations against an immutable snapshot. Workers can read
the published strongest values and compute messages concurrently. The
driver drains futures in FIFO order, reevaluates stale reads, applies
patches and queues wakeups. The [cell evaluator](https://github.com/Semi-0/lain-infrastructure/blob/ca49cd1d81e8999a39ca1c5a61067934460c5369/src/propagators/infra/cell_evaluator.clj)
calls merge and strongest, stores both in a new network and determines
whether downstream propagators should wake.

An extra instrumented run at N=20 checked the calling thread of both
Domain handlers at widths 1, 2, 4 and 8. Every call ran on the driver.
Each width made 187 merge/strongest pairs for triples, 27 for the chain
and 15 for the impossible case. These counts exclude other cell types.

In the original 54 multiworker audit runs, distinct threads had overlapping
message-producing activations for choice/choice, choice/constraint and
constraint/constraint in every run. Coordinate selection overlapped in
23 runs. None overlapped in the 18 single-worker controls. Intervals include
waits and discarded speculative work. They measure wall overlap, not CPU
utilization. For N=20 triples, emitting evaluations increased from 248 to
320, CPU from 83.7 to 160.5 ms and allocation from 122.1 to 143.7 MB.
Extra work and serial publication are plausible costs. We did not isolate
their individual contributions.

The [earlier two-cell experiment](https://github.com/Semi-0/lain-runtime-clojure/blob/8494a694842d526561eb9e8412417fa1554ac425/dev/workers/async_choices.md)
used atomic slots and retried merge and strongest together on collision.
Intersection tolerates a late weaker restriction. Here a preference or
coordinate replaces the previous selection. A delayed old coordinate can
overwrite a newer one even if its write is atomic. Before reusing that
executor, validate source revisions, reject stale replacements, and ensure
a witness is consumed exactly once together with recording its answer.
Stress reordered and duplicate deliveries against the same oracle.

## Comparison

Median elapsed milliseconds for exhaustive enumeration. The last two
columns use eight fixed partitions on eight workers. Original comes from
the [previous experiment](parallel.md). Indexed reruns that design with
the same support projection index used in the single graph.

| Options per family | Case | 1 | 2 | 4 | 8 | Original | Indexed |
|---|---|---:|---:|---:|---:|---:|---:|
| 10 | triples | 17.55 | 40.70 | 35.92 | 31.49 | 12.25 | 19.42 |
| 10 | chain | 26.32 | 35.41 | 34.39 | 30.41 | 23.13 | 28.65 |
| 10 | unsat | 4.29 | 9.07 | 7.89 | 6.48 | 4.73 | 6.54 |
| 15 | triples | 44.49 | 92.87 | 85.20 | 69.56 | 15.39 | 22.90 |
| 15 | chain | 63.28 | 82.68 | 71.57 | 68.11 | 46.12 | 40.48 |
| 15 | unsat | 5.45 | 10.67 | 10.11 | 7.89 | 5.61 | 7.09 |
| 20 | triples | 86.94 | 127.50 | 124.60 | 114.30 | 22.51 | 36.42 |
| 20 | chain | 131.13 | 139.12 | 142.72 | 141.00 | 89.50 | 57.33 |
| 20 | unsat | 7.18 | 13.63 | 11.36 | 11.18 | 6.48 | 7.88 |

[Full measurements](within-results.txt) include CPU, cumulative thread
allocation, timing spread, World tells, overlaps and cgroup peaks. Six
timings per case and width come from two JVMs with reversed ordering,
three measured rounds each after audit and warmup. Timing includes planning,
wiring, propagation and verification. It excludes compilation, pool startup
and the oracle. Counters cover the driver and pool, excluding background
JVM threads. The highest single-graph cgroup peak was 588.6 MiB. No host
swap-out was observed. Small timing differences may be noise.

All 216 single-graph and 216 indexed partition runs matched the complete
answer multisets. The harness also checks retained application topology.
This is a comparison of designs. The earlier partitions each use sequential
search inside a worker. In [one graph](within.clj), each choice propagator
applies a compiled Lain declaration-order preference. Each coordinate
selector uses all rankings and a common order on complete support tags.
This keeps correlated choices together. A shared verifier checks agreement,
tells a speculative World the chosen values, checks the requirements and
consumes the witness to continue enumeration. Consumption is distinct from
learning a nogood. There is no independent speculative backtracking here.

The cases are closed, pure and finite with one boolean requirement. Support
tags on a wire must have uniform keys. The index projects surviving tags
onto all subsets of those keys, exponential in key count (at most three
here). The single graph raises the research pair budget from 4096 to 8192
to admit all 8000 combinations. No production limit changes. These results
do not establish generality for opaque functions, live revisions or effects.

## Partition policy in Lain

[adaptive.lain](adaptive.lain) decides whether to split and selects the
largest axis given three choice sizes, a threshold and available slots.
The host halves the selected domain and divides the worker budget between
children. With threshold 2048 and eight workers the chain used 1, 2 and 4
partitions at 10, 15 and 20 options respectively. With two workers at 20
it used two. All four matched the oracle. This is a separate correctness
test of planning before dispatch. Live rebalancing would need observable
remaining choices, available capacity and a way to transfer ownership of
unfinished work without duplicating answers.

## Reproduce

Use the [previous prerequisites](parallel.md) with Java 21, Clojure CLI,
systemd user services and cgroup v2. Each output directory must be new.
The size argument in adaptive mode is a placeholder for its fixed sweep.

```sh
export INFRA=/path/to/lain-infrastructure
bash dev/workers/within.sh /tmp/one-graph
bash dev/workers/within.sh /tmp/indexed indexed
python3 dev/workers/within_report.py /tmp/one-graph /tmp/indexed
bash dev/workers/scale.sh 10 batch wired forward adaptive
```

The untimed audits assert driver-only Domain refinement and print counts
in the network logs. Run each mode in its own JVM because the harness
temporarily rebinds generic handlers.
