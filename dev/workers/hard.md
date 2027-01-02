# Can the cells themselves backtrack?

This is a closed, finite experiment on the [concurrent runner](README.md).
The [implementation](hard.clj) gives each choice cell a private domain and
exclusion table. Every partition has three choice propagators, one each for
A, B and C. There is no shared solver stack, global conflict table, or exchange
of learned clauses between partitions. A passive trace counts activations and
reports the final result. No propagator reads it.

## Local rule

* A choice cell retains all options. Its merge handler adds an exclusion
  under the option it rules out. Repeated delivery of an identical exclusion
  is idempotent. A separate forward message replaces the active immutable
  situation and assignment prefix. The original options remain available.
* Strongest selects the first option in declaration order with no matching
  exclusion. A reason matches only when every premise in it agrees with
  the active prefix. The experiment isolates hard exclusion by keeping soft
  scores tied. Plausibility alone never eliminates an option.
* Its propagator makes one World tell and inspects the existing Lain
  constraints. A concrete failure sends a directed rejection to the latest
  implicated choice. Unavailable information can lead to another choice or
  a pending result, never an exclusion by itself.
* If every option has a matching exclusion, strongest returns exhaustion.
  It takes one witness per option and unions their supporting assignments.
  All agree with the current prefix. That union rules out every option in
  the closed domain. The local propagator rejects the last implicated
  ancestor's current value under the remaining support. An empty reason
  proves this partition impossible. The external report requires all four
  partitions to reach that conclusion before reporting global impossibility.

A directed rejection contains a value and its supporting premises. This
encodes the logical information of a nogood at the receiving cell. The
experiment removes shared storage and peer distribution. It still transmits
the evidence needed for a sound upstream rejection. No raw list of child
conflicts travels back to the parent.

## Diagnostic

Consider A in 1..4, B in 1..4 and C in 1..2, with A + C > 9. The original
[fixture generator](scale.clj) partitions A and B in halves. Each partition
starts with two options per cell.

```lain
(domain a (range 1 4))
(domain b (range 1 4))
(domain c (range 1 2))

(define goal
  (> (+ a c) 9))
```

With A = 1, each C fails with support from A and C. Resolving both
possibilities for C leaves only A = 1. Its rejection goes directly to A,
skipping B. C becomes available again when A changes. This repeats for all
four partitions. The conservative prefix control includes B in each reason
and therefore has to retry the same C values under the other B.

## Comparison

* Relay uses the previous concurrent DDB solver, structural pruning and
  two-wave scoped nogood sharing.
* Prefix uses the choice network and records the complete failed assignment.
* Hard uses the same network with the existing fact inspector's projected
  support. An opaque failure retains the full assignment.

The [six original workloads](cells.md) use the same domain sizes, four
partitions and first-answer objective per partition. Each has exactly one
answer per partition or none anywhere. Jump is a seventh, unsatisfiable
diagnostic. Cells can start all four partitions immediately. The 96 activation
cutoff fails the benchmark on pause. It never certifies exhaustion.

The harness loads the same captured root from before the reference DDB
evaluation. Reference preparation and independent expected answers are
outside the timer. The two cell arms perform World tells directly from
propagator activations. Neither invokes the DDB evaluator. A serial warmup
replay disables it with a throwing stub and checks identical results,
exhaustions, jumps and tells. Each round checks answer multiplicities,
per-partition terminal status and preserved root application topology.
A synthetic check verifies duplicate delivery, changing contexts and
union of distinct witnesses. There is no claim of general completeness for
arbitrary Lain programs or a formal verification of dependency soundness.

These closed experiments rely on fixed declarations, complete finite domains,
a single forward writer per cell, ordered delivery, sound support projection
and immutable snapshots. No external effects are committed. Adding hypotheses,
withdrawing premises, changing a check or reordering forward messages would
require another validity mechanism. A long-running cell could accumulate
many contextual exclusions.

## Reproduce

Use the [guarded environment](scaling.md), Java 21 and infrastructure
commit `ca49cd1`. Run one pair at a time, checking watchdog output between
jobs. Use same, flip, mixed, functions, opposed, impossible or jump.

```bash
export INFRA=/path/to/lain-infrastructure
problem=jump
bash dev/workers/scale.sh 10 "$problem" hard forward > forward.edn &&
bash dev/workers/scale.sh 10 "$problem" hard reverse > reverse.edn &&
python3 dev/workers/report.py --hard forward.edn reverse.edn
```

Results are medians over eight runs per arm, one warmup and four timed
rounds per JVM with alternating order. Wall ranges include the first measured
round. CPU and cumulative decimal MB cover caller and two workers. Tells count
committed child situations. Exhaustions count choice cells resolving all
options under a context. Jumps skip at least one choice. The timed interval
includes network construction, dispatch, selection, observation and feedback.
DDB also constructs a richer trace and runs Lain search continuations.
The cell experiment uses JVM research handlers on the actual merge and
strongest paths. The absolute timing difference cannot be attributed to
dependency-directed jumps alone. Compare prefix with hard to isolate projection.

## Findings

All 168 measured searches matched the expected outcomes. The maximum job
peak was 652 MiB, with no host swap-out. The six previous fixtures showed
no reduction in World tells from projection compared with the whole-prefix
control. On impossible the projected version resolved C alone in each
partition and avoided eight additional parent exhaustion events. On opposed
both cell variants settled by exhausting downstream alternatives.

Jump exposed the difference. Eight direct C-to-A rejections reduced tells
from 56 to 32. Median elapsed time fell from 50.45 to 24.96 ms, CPU from
66.47 to 35.11 ms and allocation from 23.83 to 12.55 MB. Structural DDB
excluded the same problem with zero tells. It remains attractive for pruning
even though its fixed execution costs dominated these small benchmarks.

### same

```text
case mode status tells exhaustions jumps wall_ms[min,max] cpu_ms MB
same relay satisfied 48 - - 229.60[201.97,301.43] 409.22 473.69
same prefix satisfied 48 0 0 37.49[28.26,53.49] 52.1 27.16
same hard satisfied 48 0 0 33.10[27.71,55.32] 50.03 27.15
```

### flip

```text
case mode status tells exhaustions jumps wall_ms[min,max] cpu_ms MB
flip relay satisfied 30 - - 185.29[177.41,201.54] 335.92 365.7
flip prefix satisfied 30 0 0 24.59[17.19,31.30] 35.58 16.54
flip hard satisfied 30 0 0 23.19[21.72,24.62] 33.97 16.54
```

### mixed

```text
case mode status tells exhaustions jumps wall_ms[min,max] cpu_ms MB
mixed relay satisfied 44 - - 243.20[209.17,332.37] 427.45 489.08
mixed prefix satisfied 48 0 0 42.53[36.13,53.60] 62.56 41.6
mixed hard satisfied 48 0 0 40.77[35.93,61.82] 60.35 41.56
```

### functions

```text
case mode status tells exhaustions jumps wall_ms[min,max] cpu_ms MB
functions relay satisfied 14 - - 207.39[181.20,265.81] 362.95 453.0
functions prefix satisfied 40 0 0 87.88[72.61,96.81] 135.49 86.68
functions hard satisfied 40 0 0 79.51[67.44,118.11] 132.02 86.7
```

### opposed

```text
case mode status tells exhaustions jumps wall_ms[min,max] cpu_ms MB
opposed relay satisfied 12 - - 225.11[187.96,327.63] 387.13 459.37
opposed prefix satisfied 40 12 0 35.17[26.92,65.77] 52.16 28.87
opposed hard satisfied 40 12 0 37.35[30.12,63.27] 52.83 28.87
```

### impossible

```text
case mode status tells exhaustions jumps wall_ms[min,max] cpu_ms MB
impossible relay unsatisfiable 8 - - 175.60[158.37,270.78] 313.68 315.03
impossible prefix unsatisfiable 16 12 0 13.26[9.34,21.88] 15.72 5.95
impossible hard unsatisfiable 16 4 0 10.44[8.38,12.71] 13.86 4.99
```

### jump

```text
case mode status tells exhaustions jumps wall_ms[min,max] cpu_ms MB
jump relay unsatisfiable 0 - - 175.92[121.75,210.77] 314.1 214.08
jump prefix unsatisfiable 56 28 0 50.45[40.77,55.69] 66.47 23.83
jump hard unsatisfiable 32 12 8 24.96[20.89,34.32] 35.11 12.55
```
