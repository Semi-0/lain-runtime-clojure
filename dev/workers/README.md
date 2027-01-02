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

## Does a different partition actually benefit?

We repeated the two-wave experiment with seven concurrent policies. Each
used the same complete-answer objective and the same two-worker pool.
The 168 measured solves passed answer multiplicity, proof and unchanged
root topology checks. The first warmup also compared each policy to its
serial counterpart with the same seed. Worlds count child situations
created by `ddb:publish` and conflicts count `ddb:learn` events.

* Relay admits both first-wave packets, as above.
* Local admits the packet covering the same B range. Peer admits only the
  opposite B range. These are logical partitions. Thread identities can
  change between waves. Both packets still traverse the graph, so this
  control isolates information use and does not measure transport savings.
* Random permutes the second-wave domains. Individual uses the original
  Bayesian per-premise policy, conditional uses its prefix-aware counterpart
  and repair ranks one-coordinate changes against observed conflicts.
  All four receive the same proven exclusions as relay. Advisory ranking
  uses only first-wave reports from the same execution. Every reorder must
  preserve all domain values and multiplicities. Only the leading forced
  choices are known at handoff. No policy changes order again inside a
  shard. This random ordering is a control for ranking, not AMB retraction.

Use a full Git checkout with the three research commits listed in
`policies.sh`. The launcher extracts their policy functions into separate
temporary namespaces. From the runtime root with INFRA as above, run

```bash
git fetch origin experiment/ddb-cold-probability experiment/ddb-cold-priority experiment/ddb-cold-repair
for order in forward reverse; do
  taskset -c 15-18 bash dev/workers/policies.sh "$order" > "policy-$order.edn"
done
python3 dev/workers/report.py --policies policy-forward.edn policy-reverse.edn
```

As above, six observations per row, seeds 3–5 and 103–105. The counts
and costs below are medians, with min and max for child situations.

```text
case mode worlds[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
triples relay 8.0[8,8] 0.0 22.0 0.0 129.29 219.57 359.98
triples local 8.0[8,8] 0.0 22.0 0.0 129.36 218.56 360.06
triples peer 8.0[8,8] 0.0 22.0 0.0 130.46 220.16 359.99
triples random 8.0[8,8] 0.0 22.0 0.0 130.45 218.82 360.19
triples individual 8.0[8,8] 0.0 22.0 0.0 128.03 218.3 360.07
triples conditional 8.0[8,8] 0.0 22.0 0.0 128.02 218.7 360.03
triples repair 8.0[8,8] 0.0 22.0 0.0 129.0 217.85 360.09
unsat relay 13.0[13,13] 1.0 20.0 2.0 148.12 237.64 391.89
unsat local 13.0[13,13] 1.0 20.0 1.0 146.65 238.29 391.93
unsat peer 14.0[14,14] 2.0 19.0 1.0 154.69 243.12 400.37
unsat random 13.0[13,13] 1.0 20.0 2.0 153.01 241.91 391.99
unsat individual 13.0[13,13] 1.0 20.0 2.0 150.33 240.4 391.95
unsat conditional 13.0[13,13] 1.0 20.0 2.0 148.54 237.81 391.96
unsat repair 13.0[13,13] 1.0 20.0 2.0 151.42 241.58 391.96
chain relay 4.0[4,4] 0.0 4.0 0.0 91.12 161.77 268.41
chain local 4.0[4,4] 0.0 4.0 0.0 90.07 161.67 268.41
chain peer 4.0[4,4] 0.0 4.0 0.0 91.43 162.07 268.38
chain random 4.0[4,4] 0.0 4.0 0.0 90.41 162.28 268.44
chain individual 4.0[4,4] 0.0 4.0 0.0 91.08 163.17 268.45
chain conditional 4.0[4,4] 0.0 4.0 0.0 90.92 162.82 268.45
chain repair 4.0[4,4] 0.0 4.0 0.0 90.22 161.97 268.38
partial relay 26.0[26,26] 2.0 16.0 4.0 163.5 288.82 474.81
partial local 26.0[26,26] 2.0 16.0 2.0 159.57 287.48 474.67
partial peer 28.0[28,28] 4.0 14.0 2.0 163.12 296.22 485.4
partial random 26.0[26,26] 2.0 16.0 4.0 162.36 289.26 474.66
partial individual 26.0[26,26] 2.0 16.0 4.0 159.59 287.9 474.75
partial conditional 26.0[26,26] 2.0 16.0 4.0 161.67 288.13 474.73
partial repair 26.0[26,26] 2.0 16.0 4.0 162.19 287.4 474.82
```

For unsat and partial, the same B partition obtained every pruning benefit
of relay while accepting half the facts. The opposite partition repeated
all the conflicts seen without sharing. The reason is visible in the proof
literals. Each includes a particular B, independent of A. None can match
the opposite B range. This is evidence for routing by overlapping domains
on these questions. It leaves open whether broadcasting helps when a
conflict depends only on C.

No ranking policy reduced child counts below relay. The ranking opportunity
is small in these domains, especially where upstream exclusion already
fixes the choices. Complete enumeration also removes much of the incentive
to find a particular witness early. A first-answer race, unbounded live
updates and concurrent repair remain separate research questions.

### Repeat with the extended harness

We repeated the original five arms after adding the optional handoff
policies. All 120 additional runs passed. The same two numerical fixtures
saved one and two child situations respectively. The unsatisfiable case
had disjoint wall ranges in this repeat and overlapping ranges in the
original run. The single solver remained fastest on every fixture.

```text
case runner mode | worlds conflicts prunes deliveries | wall_ms [min,max] cpu_ms alloc_MB
triples serial single 6 0 19 0 102.45 [99.01,104.18] 101.39 168.04
triples serial silent 8 0 22 0 223.61 [215.46,225.54] 218.52 360.76
triples serial relay 8 0 22 0 222.60 [212.60,227.30] 217.84 360.76
triples concurrent silent 8 0 22 0 132.82 [128.88,142.60] 225.08 360.90
triples concurrent relay 8 0 22 0 136.95 [130.57,142.72] 227.76 360.88
unsat serial single 10 1 20 0 109.35 [107.71,115.16] 109.21 185.34
unsat serial silent 14 2 19 0 239.55 [235.67,246.69] 236.92 401.18
unsat serial relay 13 1 20 2 235.39 [231.54,241.54] 232.42 392.68
unsat concurrent silent 14 2 19 0 153.58 [151.03,159.01] 245.90 401.30
unsat concurrent relay 13 1 20 2 149.22 [146.07,150.45] 240.54 392.83
chain serial single 3 0 3 0 60.27 [59.48,66.43] 60.26 100.50
chain serial silent 4 0 4 0 160.42 [156.64,163.48] 158.10 268.45
chain serial relay 4 0 4 0 159.93 [156.98,163.29] 158.81 268.42
chain concurrent silent 4 0 4 0 93.72 [91.26,95.63] 165.55 268.59
chain concurrent relay 4 0 4 0 92.59 [89.90,108.23] 165.18 268.63
partial serial single 23 2 16 0 151.06 [147.53,153.79] 148.25 254.04
partial serial silent 28 4 14 0 291.71 [289.27,295.03] 287.35 486.40
partial serial relay 26 2 16 4 283.88 [280.78,289.05] 281.03 475.93
partial concurrent silent 28 4 14 0 163.84 [157.43,167.38] 298.12 486.75
partial concurrent relay 26 2 16 4 162.83 [160.05,163.54] 292.32 476.11
```

See [scaling to 10, 15 and 20 alternatives](scaling.md) for guarded runs and the structural fallback.

See [concurrent candidate ranking](ranking.md) for first-answer and exhaustive comparisons.

See [Bayesian scoring at cell merge](online.md) for split penalties, strongest selection and matched controls.

See [autonomous choice cells](cells.md) for a separate experiment without shared nogoods or a central search procedure.

See [cell-local exclusion and upstream exhaustion](hard.md) for proof-based feedback without inter-worker sharing.

See [combined choice cells](combined.md) for structural regression, contextual exclusion and Bayesian ranking on fixed and staged questions.
