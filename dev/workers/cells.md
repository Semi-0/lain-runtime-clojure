# Can choice cells search without a solver?

This branch tests a network of persistent choice cells. The [experiment](cells.clj)
uses the concurrent infrastructure runner and the original compiled Lain
constraints. No application, compiler or runtime production sources changed.

## What runs

Each of four partitions owns three choice cells. A cell retains its entire
domain, an event ID set and exact win and loss counts per candidate. The
experimental merge and strongest handlers intercept only the test records
inside an isolated JVM. They are installed for the duration of the benchmark.

1. Strongest projects one candidate and its premise. It maximizes the Beta
   posterior mean (1 + wins) / (2 + wins + losses). Declaration order breaks
   ties except in the seeded tie-order control. Repeated reads are stable.
2. A propagator per partition reads the three winners. It applies their
   ordinary World tells to a fresh speculative situation and checks the
   compiled relationships using the existing fact inspector. No previous
   candidate is left asserted in the next situation.
3. On failure each supporting choice receives an individual loss of 1/k
   for k implicated choices. A success rewards each participant by one.
   Pending observations emit no votes. A vote carries an event ID, a
   candidate, a sign and a weight. Duplicate delivery of the same event
   has no effect. A fresh activation can vote again for the same value.
4. Only a change of strongest wakes the observer. Meters record the latest
   result and count committed activations without feeding the search. A
   solution must match the final selected values. An exhausted activation
   budget, a pending check and a quiet conflict cannot certify impossibility.

No controller chooses a branch, maintains a search stack, stores conflicts
or coordinates backtracking in the cell variants. A transient explanation
determines which candidates get feedback. It is never transmitted. No full
assignment is sent between partitions. The observer still checks all the
relationships of its own partition together. This does not yet test independent
constraint activations inside a partition. The two-thread infrastructure
runner commits activations in FIFO order in one JVM.

## Comparison

* Relay uses the previous concurrent DDB solver. It searches four partitions
  in two waves and passes scoped nogoods to wave two.
* Local uses only feedback from the partition's own observer.
* Peer also forwards individual votes to the other A partition with the
  same B range. A recipient ignores a candidate outside its own domain.
* Ties uses local feedback with one seeded permutation of each domain as
  its tie breaker. It does not randomly resample on reads.

All arms share the same root from [the original benchmark](README.md).
Preparation uses DDB to cross-check the fixture against independent expected
answers. The captured snapshot precedes the reference solve. The cell runs
use only the root, checks and partitioned domains. Each cell warmup is
replayed with the DDB evaluator replaced by a throwing function. Tests
also check original application topology, preserved domains, duplicate votes,
strongest projection and every returned assignment.

Each satisfiable fixture has exactly one solution per partition. The goal
is to finish all four. DDB stops at its first answer per partition or
exhaustion. All cell observers are eligible immediately. The experiment
caps the entire cell network at 96 committed observer activations, enough
for 288 World tells. This is a measurement cutoff. DDB runs to its normal
termination and uses fewer tells on these fixtures. A budget exit is a
failure to settle, even if some individual winners are correct.

Same, flip and mixed use the [previous 2 × 2 × 10 questions](online.md).
Functions uses three chained hypothetical procedures, adding A and B to 5
and subtracting C to obtain zero. A and B each have two alternatives and C
has ten. Opposed uses 4 × 4 × 2 alternatives, requiring an even A, odd B
and C = 1 via one equation. Each partition starts with the wrong A and
correct B and C. Impossible asks C > 3 with all three domains limited to
1 and 2. See [the generated programs](scale.clj).

## Reproduce

Use the [guarded environment](scaling.md) with infrastructure commit
`ca49cd1`, Java 21 and these runtime sources. Inspect each watchdog summary
before starting another process. Use same, flip, mixed, functions, opposed
or impossible as the case name. Functions requires N of at least nine.

```bash
export INFRA=/path/to/lain-infrastructure
problem=functions
bash dev/workers/scale.sh 10 "$problem" cells forward > forward.edn &&
bash dev/workers/scale.sh 10 "$problem" cells reverse > reverse.edn &&
python3 dev/workers/report.py --cells forward.edn reverse.edn
```

Two JVMs each run a warmup and four timed trials in alternating order.
Reported medians cover setup of the worker graph, execution and feedback.
Root construction, reference solve and serial oracle checks are excluded.
CPU and cumulative MB cover the driver and both worker threads. Tells count
committed child situations, excluding discarded speculative retries. Cells
rebuild all three tells per activation. DDB can reuse prefixes, prune early
and retain a richer decision trace. Absolute times compare these prototypes,
including their different execution and reporting costs. A fast budget exit
is never a speedup.

## Results and limitations

Across 192 measured runs the maximum job peak was 643.75 MiB. No host
swap-out occurred. The budget was never interpreted as an answer. Local
solved four of five satisfiable workloads on all seeds. Peer solved three.
On opposed, local votes penalize all three selected coordinates equally.
The cells alternate in lockstep. With peer votes A ranges are disjoint while
B and C overlap, so the latter receive different feedback. This breaks the
symmetry under the tested schedule. With flip and functions the preferred
C depends on the partition. Peer feedback can keep overturning a valid local
choice. Only DDB proved impossibility.

The measurements support autonomous search for some satisfiable networks.
They do not justify substituting this mechanism for complete DDB. A useful
next control would vary delivery order and scope peer votes to dependency
contexts, while retaining the prohibition on exchanging clauses. This probe
keeps one event ID per received vote, so a long-lived version would also
need a bounded duplicate-delivery protocol.

### same

```text
case mode statuses verified_partitions/32 tells[min,max] wall_ms cpu_ms MB
same relay satisfied=8 32 48.0[48,48] 235.95 426.6 478.02
same local satisfied=8 32 120.0[120,120] 41.9 66.52 47.28
same peer satisfied=8 32 66.0[66,66] 24.92 37.43 26.97
same ties satisfied=8 32 60.0[21,108] 21.67 32.09 23.46
```

### flip

```text
case mode statuses verified_partitions/32 tells[min,max] wall_ms cpu_ms MB
flip relay satisfied=8 32 30.0[30,30] 175.64 320.56 365.26
flip local satisfied=8 32 66.0[66,66] 20.79 33.3 25.88
flip peer budget=8 0 288.0[288,288] 94.97 147.34 116.98
flip ties satisfied=8 32 78.0[54,111] 28.46 40.62 30.55
```

### mixed

```text
case mode statuses verified_partitions/32 tells[min,max] wall_ms cpu_ms MB
mixed relay satisfied=8 32 44.0[44,44] 245.11 441.01 488.17
mixed local satisfied=8 32 120.0[120,120] 46.0 68.3 52.48
mixed peer satisfied=8 32 66.0[66,66] 22.85 36.67 29.67
mixed ties satisfied=8 32 60.0[21,108] 22.22 35.48 26.13
```

### functions

```text
case mode statuses verified_partitions/32 tells[min,max] wall_ms cpu_ms MB
functions relay satisfied=8 32 14.0[14,14] 165.89 305.87 453.89
functions local satisfied=8 32 96.0[96,96] 105.83 175.75 183.19
functions peer budget=8 8 288.0[288,288] 582.75 804.11 778.66
functions ties satisfied=8 32 46.5[36,84] 51.31 83.16 88.68
```

### opposed

```text
case mode statuses verified_partitions/32 tells[min,max] wall_ms cpu_ms MB
opposed relay satisfied=8 32 12.0[12,12] 200.28 361.17 456.16
opposed local budget=8 0 288.0[288,288] 110.09 171.41 185.08
opposed peer satisfied=8 32 24.0[24,24] 9.94 15.31 15.71
opposed ties budget=8 7 288.0[288,288] 108.74 170.48 185.1
```

### impossible

```text
case mode statuses verified_partitions/32 tells[min,max] wall_ms cpu_ms MB
impossible relay unsatisfiable=8 0 8.0[8,8] 166.43 291.41 313.75
impossible local budget=8 0 288.0[288,288] 56.67 77.07 42.09
impossible peer budget=8 0 288.0[288,288] 57.8 78.38 42.68
impossible ties budget=8 0 288.0[288,288] 54.57 74.09 42.1
```
