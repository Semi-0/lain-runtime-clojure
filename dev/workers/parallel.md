# Does adding workers help Lain choice networks?

This extends the [programmable ordering experiment](wired.md) with the
[earlier large-domain problems](scaling.md). Each run enumerates **all**
answers. It checks ordered Pythagorean triples, a chain of three families
of hypothetical functions, and an impossible inequality with one irrelevant
choice. Each family has 10, 15 or 20 options. The maximum candidate count
is 20 × 20 × 20 = 8,000.

## Findings

All 648 timed searches matched the independent answers. For a fixed policy,
problem and size, every width performed the same number of World tells.
The following medians use Lain declaration order and hold the eight
partitions fixed. Times are milliseconds. Speedup divides width 1 by
width 8 using unrounded medians.

| N | Problem | 1 | 2 | 4 | 8 | Speedup |
|---|---|---:|---:|---:|---:|---:|
| 10 | Triples | 15.0 | 21.9 | 16.8 | 12.3 | 1.22× |
| 10 | Chain | 25.8 | 24.7 | 26.7 | 23.1 | 1.12× |
| 10 | Impossible | 6.8 | 9.7 | 7.0 | 4.7 | 1.43× |
| 15 | Triples | 27.3 | 47.3 | 28.0 | 15.4 | 1.77× |
| 15 | Chain | 119.6 | 71.2 | 71.1 | 46.1 | 2.59× |
| 15 | Impossible | 9.1 | 8.4 | 8.0 | 5.6 | 1.62× |
| 20 | Triples | 46.7 | 45.9 | 39.4 | 22.5 | 2.07× |
| 20 | Chain | 548.3 | 288.9 | 153.8 | 89.5 | 6.13× |
| 20 | Impossible | 13.2 | 13.5 | 10.0 | 6.5 | 2.04× |

For the 20-way chain, reverse order reached 6.01× and narrow-first
reached 5.99×. Declaration order used 539.1 → 559.4 CPU ms and allocated
1242.6 → 1242.8 MB cumulatively. Parallel execution shortened elapsed
time while spending slightly more CPU. Memory churn remains substantial.
At the same size, triples used 46.7 → 83.4 CPU ms and 81.9 → 82.1 MB,
and the impossible inequality used 13.2 → 19.7 CPU ms and 22.9 → 23.1 MB.

At N=20 the one-worker partitioned chain already reduced 8,420 World
tells to three. Compared to that control, eight workers preserved all
three tells and cut elapsed time by another factor of six. For smaller
cases, some widths cost more than they saved. Width 2 took 47.3 ms
versus 27.3 ms for width 1 on 15-way triples. At N=10 even the fastest
partitioned declared-order inequality was slower than the unsplit screen.
A larger pool is not a universal improvement.

Peak job memory across screens and sweeps was 944 MiB, host availability
stayed above 34 GiB and the watchdog recorded no host swap-out. These
are measurements on one machine, with no claim about long-running sessions.

## What runs concurrently

The [driver](parallel.clj) cuts each of the three domains into two disjoint
halves. It installs eight independent propagators, one per combination of
halves. A propagator handles a whole partition using the ordinary serial
choice network, with its own immutable situations, restrictions and visited
assignments. All use the same prepared query and compiled Lain policy.
The outer concurrent runner evaluates batches of up to 2, 4 or 8 activations
on its executor. It commits results in FIFO order. At width 1 the caller
processes the same eight activations inline.

The search never calls the centralized DDB evaluator. The runner schedules
the partitions. There is no cross-partition sharing of learned exclusions,
live retraction or early cancellation. These results concern parallel
search over one question. They leave open how well independent activations
within a single choice path could scale.

## Separate partitioning from concurrency

Splitting **before** generic inference matters. The direct implementation
defers to ordinary World exploration if any activation would attempt more
than 4,096 pairs. In the full 20-way chain, the final family can combine
20 implementations with 400 incoming supports. Each partition only needs
10 × 100. At 15, unequal halves can also cause workload imbalance.

An initial screen used declared order, including a separate unsplit
control. At 20 the unsplit triples and chain were screened once each.
The other unsplit rows are medians of three trials after a warmup. These
are diagnostic observations and are excluded from worker speedup ratios.

| N | Unsplit case | Wall ms | CPU ms | Allocated MB | World tells |
|---|---|---:|---:|---:|---:|
| 10 | Triples | 14.37 | 14.35 | 17.79 | 12 |
| 10 | Chain | 81.86 | 76.15 | 162.97 | 3 |
| 10 | Impossible | 3.48 | 3.48 | 4.20 | 1 |
| 15 | Triples | 33.62 | 33.61 | 51.09 | 23 |
| 15 | Chain | 715.80 | 700.90 | 1698.97 | 3 |
| 15 | Impossible | 6.38 | 6.37 | 10.51 | 1 |
| 20 | Triples | 8603.85 | 8377.17 | 17827.36 | 8420 |
| 20 | Chain | 19460.07 | 19223.91 | 32839.75 | 8420 |
| 20 | Impossible | 181.53 | 177.90 | 298.99 | 421 |

## Method and reproduction

Java 21, Clojure CLI, Linux cgroup v2 and the concurrent infrastructure
checkout at ca49cd1. The runtime starts from b906e57 with compiler cd55e52.
The earlier watchdog caps each JVM at 1536 MiB heap, the entire job at
3 GiB with swap disabled and an 8-core quota. It stops before the next
run on resource pressure or semantic failure. Runs are sequential.

```sh
export INFRA=/path/to/lain-infrastructure
bash dev/workers/scale.sh 10 batch wired forward declared
bash dev/workers/scale.sh 15 batch wired forward declared
bash dev/workers/scale.sh 20 batch wired forward declared
bash dev/workers/parallel.sh results
python3 dev/workers/parallel_report.py results
```

The main sweep repeats each size in two fresh JVMs, reversing policy,
question and initial width order. There are three warmups and three
measurements per width per process. Each observation includes extracting
the question, preparing policy frames, installing the partition graph,
propagating possibilities, visiting Worlds and collecting results. Pool
startup, source compilation and output validation are outside the timer.
CPU and cumulative allocation include the caller and all threads in the
selected pool. JVM background threads are outside those counters.
Peak cgroup memory includes the whole job. A width is a concurrency
limit. Short jobs may use fewer distinct threads.

Every run compares the full answer multiset to an independent oracle,
checks completion of each partition and verifies the original application
topology after the sweep. The [full results](parallel-results.txt) give
medians, interquartile ranges for wall time, total CPU, decimal allocated
MB, World tells, answer counts and observed thread counts.
