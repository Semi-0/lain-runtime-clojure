# Two waves of upstream DDB workers

This research probe measures four actual solver activations in one JVM. It runs the
existing `lain:ddb` solver on immutable worlds with no changes to production code.
The concurrency boundary is an outer propagator for each shard. Each shard still
runs the ordinary sequential World continuations internally.

## Experiment

Take a closed, pure, static all-answer question. Keep the original graph and full
structural relation. Bisect each of the first two ordered choice domains. The first
wave searches the low half of A with the two different halves of B. The second wave
searches the high half of A with the same two B partitions. Both first-wave result
cells feed both second-wave propagators. A worker waits for both inputs before
reading proofs. A first-wave result can contain zero proofs. There are no shared
mutable solver variables.

- Single evaluates the complete question once.
- Silent evaluates four shards, ignoring learned facts in the two result messages.
- Relay uses the same DAG and admits distinct learned facts into the second wave.
  Each result carries a capability scoped to one immutable query execution. A
  stale token, empty witness, unknown choice, out-of-domain value or temporal
  evidence disqualifies a proof. This closed experiment trusts the existing
  solver's failure explanations. It never uses local exhaustion as a proof.

No facts are learned in warmups for later trials. The unchanged solver recomputes
upstream structural exclusions in each shard. The only exchange is the actual
`:nogoods` vector learned in wave one. Each sibling can receive an irrelevant
fact. Deliveries count the accepted entries across both receivers. The probe
checks complete answers as multisets, no proof excluding a valid answer, exact
per-shard reports against serial execution of the same arm, and unchanged
application topology on the root. Stock must match the captured report. Global
search order and the concatenated decision tree can change under partitioning.

This models isolated local workers sharing a graph through ordinary cell
messages. It tests neither cross-machine transport nor asynchronous streaming.
A process-local scope token cannot be sent over a wire. The probe has no policy
for live changes to observations, changing alternatives, or effectful tasks.
Workers exchange knowledge only at the wave boundary.

## Reproduce

Use the runtime at `5b0b868` plus this probe and the infrastructure research
checkout at `a9671df` containing the experimental concurrent runner.
The pinned compiler is `cd55e52`. The measured concurrent namespace had
SHA-256 `ee9f75e013a754852d6679fac261bb12bee44cd5dee2bae2c5ee5bea08b2606c`.
Run from the runtime repository root on JDK 21 with the Clojure CLI and Python 3.

```bash
export INFRA=/path/to/lain-infrastructure
cp_lain="$INFRA/src:$(clojure -Spath -A:bench)"
for order in forward reverse; do
  java -Xms512m -Xmx4g -XX:ActiveProcessorCount=4 -cp "$cp_lain" \
    clojure.main dev/workers/trial.clj parallel "$order" > "$order.edn"
done
python3 dev/workers/report.py forward.edn reverse.edn
```

The test checks duplicate, stale and invalid proof messages at launch. Each JVM
interleaves the five modes and reverses the order each round. The second process
starts in the opposite order. The first three rounds per question warm up and
the next three are recorded. The interval includes partitioning, constructing the
outer graph, scheduling, solving, delivering and reading results. It excludes
JVM startup, pool creation, initial source compilation and question discovery,
semantic checks and output formatting. CPU time and cumulative allocation sum
ThreadMXBean deltas on the caller and both fixed pool threads, excluding JVM
background work. All questions exclude external effects. Parallel workers can
increase total CPU even when latency falls.

## Measurements

Each row summarizes six timed observations across two fresh Temurin 21.0.12.1
JVMs pinned to logical CPUs 15–18. Times are milliseconds. Memory is decimal
MB of cumulative allocation, excluding JVM background and retained-heap costs.
The wall interval is the minimum and maximum. Central values are medians.
There were 120 timed runs in total. The four questions have the
following independently known solutions.

- Triples, A/B/C in 1 through 5, `a²+b²=c²` gives (3,4,5) and (4,3,5).
- Unsat, A/B/C in 1 through 3, `b>b*c` gives no answers.
- Partial, same range, `b=b*c` gives all nine assignments with C=1.
- Chain, three binary hypothetical networks, gives one answer
  `[ten triple minus-four]` through 5 → 15 → 45 → 41.

The unsatisfiable and partial questions intentionally leave A independent
of the constraint. They provide a favorable test of reuse across A.
Two deliveries per fact count the two recipients even when one recipient
has a disjoint B domain.

```text
case runner mode | worlds conflicts prunes deliveries | wall_ms [min,max] cpu_ms alloc_MB
triples serial single 6 0 19 0 100.75 [98.97,106.58] 100.51 167.96
triples serial silent 8 0 22 0 216.88 [213.26,233.04] 215.03 360.88
triples serial relay 8 0 22 0 221.37 [212.28,228.58] 217.92 360.83
triples concurrent silent 8 0 22 0 133.10 [128.93,142.36] 223.30 361.05
triples concurrent relay 8 0 22 0 132.17 [128.53,139.44] 225.45 361.14
unsat serial single 10 1 20 0 109.37 [107.29,116.78] 109.32 185.26
unsat serial silent 14 2 19 0 241.89 [236.52,247.28] 238.70 401.33
unsat serial relay 13 1 20 2 234.51 [230.76,245.59] 232.00 392.85
unsat concurrent silent 14 2 19 0 151.78 [149.41,156.22] 244.02 401.55
unsat concurrent relay 13 1 20 2 149.76 [147.18,151.59] 240.54 393.11
chain serial single 3 0 3 0 60.35 [58.64,64.27] 60.30 100.56
chain serial silent 4 0 4 0 156.88 [154.51,158.76] 156.63 268.71
chain serial relay 4 0 4 0 159.22 [153.68,160.74] 156.26 268.66
chain concurrent silent 4 0 4 0 89.71 [87.83,92.56] 162.26 268.85
chain concurrent relay 4 0 4 0 90.73 [88.33,96.53] 163.23 268.78
partial serial single 23 2 16 0 148.86 [145.15,150.73] 147.18 253.77
partial serial silent 28 4 14 0 288.32 [284.16,300.70] 284.97 486.49
partial serial relay 26 2 16 4 281.54 [275.99,293.89] 279.05 476.12
partial concurrent silent 28 4 14 0 161.60 [160.67,164.34] 293.22 486.72
partial concurrent relay 26 2 16 4 161.60 [156.69,162.69] 287.06 476.25
```

## Interpretation

Concurrent relay finished the same four-shard workload about 1.57× to 1.75×
as fast as serial relay, while using more total CPU. Every unpartitioned solve
was faster and allocated less. Directly comparing concurrency to a single
solver includes extra solver instances, repeated upstream inference and
duplicate prefixes.

- Unsat learned B=2, C=1 from actual failure. Relay avoided one repeated
  conflict, saving one child world and 8.44 MB in the concurrent comparison.
- Partial learned B=1, C=2 and B=1, C=3. Relay avoided two repeated conflicts
  and two child worlds, saving 10.47 MB. All nine valid tuples survived.
- Triples and Chain needed no learned proofs. Their upstream exclusions came
  from the complete relation in each shard. Their minor timing differences
  provide no evidence for a learning benefit.

For each question the relay and silent wall-time ranges overlap. The data
support pruning and modest allocation savings on two workloads. They do
not establish a reliable wall-time gain from exchanging learned facts.
A next test could construct the invariant upstream relation once and share
its immutable projection across shards, charging that construction once
in both the single and partitioned comparisons. A separate control should
measure retaining the same worker's B slice across waves with local reuse
only. A broadcast to both recipients may provide no advantage over such
a work assignment in these questions.
