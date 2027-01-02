# Does adding two workers pay off as the domains grow?

The baseline runs one complete query through the ordinary DDB evaluator. The
[worker experiment](README.md) runs four partitions on two threads in one JVM.
Wave two accepts valid nogoods from wave one through result cells. Both sides
enumerate all answers. These measurements do not predict first-answer latency.

## Reproduce

Use the runtime research branch with the infrastructure checkout at `ca49cd1`,
Java 21, Clojure CLI, Python 3 and a Linux systemd user manager with cgroup v2.
Start at 10 and inspect the exit status and memory report before increasing N.
Run each command separately from the runtime repository root.

```bash
export INFRA=/path/to/lain-infrastructure
bash dev/workers/scale.sh 10 triples 3 forward
bash dev/workers/scale.sh 10 chain 3 forward
bash dev/workers/scale.sh 10 unsat 3 forward
bash dev/workers/scale.sh 15 triples 3 forward
bash dev/workers/scale.sh 15 chain screen forward
bash dev/workers/scale.sh 15 unsat screen forward
bash dev/workers/scale.sh 20 unsat screen forward
bash dev/workers/scale.sh 20 chain screen forward
bash dev/workers/scale.sh 20 triples screen forward
```

The watchdog checks the actual cgroup limits before launching Java. It requires
20 GiB initially available on the host. It polls every 200 ms and stops below
16 GiB available, at 64 MiB of host swap-out, at 2.5 GiB job usage or after
580 seconds. Systemd imposes a 3 GiB hard limit, zero job swap, three CPUs
of quota and a 600 second timeout. The heap maximum is 1536 MiB.

## Workloads

Each of A, B and C has N alternatives. This gives 1,000, 3,375 and 8,000
possible triples. The fixtures in [scale.clj](scale.clj) generate Lain source
and check the answers independently. Every run also checks terminal status,
proofs against valid assignments and the original application topology.

* **Triples** finds ordered positive solutions of A² + B² = C² through N.
* **Chain** declares N competing `hypo-net` implementations per family.
  A adds i to 5, B multiplies by j and C subtracts k. The goal is the maximum
  possible value (5 + N) × N − 1. Only (N, N, 1) succeeds.
* **Unsat** asks for B > B × C over positive integers. A is deliberately
  irrelevant, so both halves of A can encounter the same conflict.

The [finite relation builder](../../src/propagators/runtime/ddb/relations.clj)
budgets 4,096 intermediate row reservations. Its cost includes intermediate
joins, even pairs that will subsequently be filtered. For the chain at 15,
the first three layers reserve 15 + 225 + 3,375 rows. The last comparison
requests 1,965 more, exceeding the budget. The ordinary World evaluator then
runs without a structural relation. Partitioning happens after this decision.
The experiments leave that production budget unchanged.

## Measurements

Three-round results are medians after a warmup with alternating arm order.
The benchmark refuses a missing structural relation in that mode.
A screen is a single exploratory pair, timing the original evaluator during
submission first and the concurrent run second on its captured root. JVM
warmup can favor the second arm. No proofs carry across runs. Timings exclude
source loading, compilation, query preparation and final publication. They
include the partition network and message delivery. CPU and cumulative
allocations cover the caller and both worker threads, excluding JVM background
threads. Peak memory covers the whole job including preparation and the watchdog.

Each pair lists single then two workers. Wall and CPU are seconds, allocation
is decimal GB and peak is MiB across both arms. Tells count World updates.
Recoveries are the solver's reported conflict recoveries.

| N | Problem | Structural | Runs | Answers | Wall | CPU | Allocated | Peak | Tells | Recoveries | Pruned |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 10 | triples | true | 3 | 4 | 0.254 / 0.289 | 0.250 / 0.448 | 0.436 / 0.705 | 637 | 16 / 20 | 4 / 4 | 74 / 80 |
| 10 | chain | true | 3 | 1 | 0.123 / 0.172 | 0.123 / 0.304 | 0.203 / 0.478 | 670 | 3 / 4 | 0 / 0 | 27 / 36 |
| 10 | unsat | true | 3 | 0 | 3.482 / 1.497 | 3.412 / 2.609 | 7.994 / 4.699 | 664 | 114 / 124 | 14 / 14 | 896 / 896 |
| 15 | triples | true | 3 | 8 | 0.652 / 0.439 | 0.642 / 0.826 | 1.199 / 1.444 | 664 | 47 / 54 | 24 / 24 | 193 / 201 |
| 15 | chain | false | 1 | 1 | 73.343 / 26.457 | 71.576 / 47.011 | 198.974 / 120.822 | 769 | 3615 / 3630 | 3374 / 3374 | 0 / 0 |
| 15 | unsat | true | 1 | 0 | 24.733 / 6.767 | 24.147 / 11.092 | 66.618 / 24.184 | 717 | 252 / 267 | 27 / 27 | 3138 / 3138 |
| 20 | triples | false | 1 | 12 | 337.480 / 102.923 | 327.853 / 196.330 | 1041.610 / 599.327 | 894 | 8420 / 8440 | 7988 / 7988 | 0 / 0 |
| 20 | chain | false | 1 | 1 | 360.563 / 111.169 | 349.864 / 211.453 | 1067.307 / 620.714 | 913 | 8420 / 8440 | 7999 / 7999 | 0 / 0 |
| 20 | unsat | true | 1 | 0 | 121.121 / 22.469 | 118.083 / 40.542 | 359.002 / 105.566 | 753 | 441 / 461 | 41 / 41 | 7579 / 7579 |

## Interpretation

At 10 alternatives, the single solver wins on both satisfiable questions.
At 15, triples gets faster with two workers even though it takes more CPU and
allocation. The unsatisfiable case at 10 isolates part of the effect of sharing.
Ignoring the facts gave 28 recoveries and 1.510 s. Accepting them gave 14
recoveries and 1.497 s. The difference in recoveries is much clearer than
the difference in time.

For the 20-way chain, the workers accepted 8,000 proof deliveries yet both
strategies had 7,999 recoveries and zero prunes. Most of the time difference
cannot be explained by skipping failed hypotheses. Splitting changes the
amount of state each evaluator processes. To separate that effect from parallel
execution, repeat the same four partitions serially and counterbalance the
order for the large cases. These screens cannot establish general speedup.

Peak job memory stayed below 914 MiB. The host retained over 34 GiB available
and recorded zero swap-out during these jobs. The largest single solve allocated
over a terabyte cumulatively, indicating substantial churn. These observations
give no bound on retained memory for long-lived sessions.
