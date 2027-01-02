# Can a cell safely reuse a stale message?

Yes for the tested closed, shrinking domains. Fewer activations did not
produce a reliable speedup. Keep strict validation as the default.

## Protocol

The [runner](https://github.com/Semi-0/lain-infrastructure/blob/6213d41c4d58a69a6801166d4b66ba0b192f92fd/src/propagators/infra/experimental/runner/concurrent.clj)
still validates all reads and destinations at commit. After a conflict,
the optional reuse predicate can certify a single message for redelivery.
The worker keeps the activation result, rereads the neighborhood, and
recomputes merge, strongest, and wakeups on the latest cell. A second
collision has to pass validation too. Stale computed cells never overwrite
a newer cell. Ordinary wakeups still run when inputs change.

The [experiment](within.clj) certifies only constraint messages targeting
initialized Domain cells in a fixed, closed question. Each support tag names
a complete justification for that wire. Forward images of a shrinking
domain can only lose tags, as can their reverse projections. Thus the
earlier bound can be weaker than the current one and remain sound.
Intersection cannot resurrect a removed tag. The original cell handlers
keep the current values for surviving tags.

This argument requires stable meanings for tags, pure deterministic
operations, and contraction throughout the run. Associativity of merge
alone cannot justify a stale source. A removed hypothesis might become
valid again after a revision. The experiment excludes reopening, changed
TTMS revisions, replacements, initial domain installation and multi-output
updates. Choices and answer consumption use strict retries. Certification
is a caller obligation. The runner does not infer these laws for user code.

## Evidence

In forced concurrent writes, two restrictions on {1,2,3,4,5} produced
{3} from {1,2,3} and {3,4,5}. Both propagators ran once. Strict mode
ran three activations in total. Disjoint and duplicate restrictions also
matched. A scalar replacement with a stale input still had to recompute.
The [support test](stale_test.clj) exercised 1,024 combinations of forward
sets and inverse restrictions in both orders, with duplicate delivery and
two distinct supports for the same scalar. Surviving and rejected supports
agreed exactly.

For 20 options per family and eight workers the two triples audits recorded
108 and 74 full reactivations in strict mode. Reuse recorded 43 and 39
full reactivations plus 54 and 36 message redeliveries. That is 55% fewer
full retries in these traces. Schedules differ. Each redelivery still
performs cell work. Domain merge calls totaled 517 in strict mode and
500 with reuse. These audit counts include unsuccessful attempts and are
separate from timed trials.

## Timings

Median elapsed milliseconds for exhaustive enumeration. Each column gives
1 / 2 / 4 / 8 workers. Strict and reuse differ only in permission to
redeliver certified messages. FIFO applies messages on a single driver.
Indexed runs eight explicit partitions with the previous search policy.
[Full results](stale-results.txt) include CPU, allocation, timing spread,
answer counts, World tells, cgroup peaks and separate retry audits.

| N | Problem | FIFO | Strict async | Reuse | Indexed partitions |
|---|---|---|---|---|---|
| 10 | triples | 19.1 / 37.9 / 39.0 / 31.1 | 61.4 / 43.8 / 26.4 / 28.6 | 48.2 / 34.2 / 32.2 / 32.4 | 24.9 / 37.7 / 16.2 / 16.0 |
| 10 | chain | 28.0 / 36.4 / 33.7 / 32.3 | 39.0 / 46.1 / 36.1 / 44.4 | 41.6 / 62.7 / 56.5 / 33.2 | 34.7 / 32.2 / 35.0 / 32.8 |
| 10 | unsat | 4.3 / 9.5 / 8.3 / 6.4 | 11.6 / 7.4 / 6.5 / 7.4 | 13.5 / 8.4 / 9.1 / 7.0 | 9.7 / 14.1 / 10.1 / 6.0 |
| 15 | triples | 43.1 / 85.9 / 73.3 / 70.8 | 74.3 / 55.7 / 58.5 / 55.5 | 65.4 / 67.0 / 59.1 / 59.2 | 48.8 / 36.3 / 39.9 / 23.6 |
| 15 | chain | 64.2 / 83.8 / 72.2 / 67.9 | 79.6 / 69.7 / 57.3 / 69.2 | 75.5 / 59.0 / 48.8 / 55.3 | 70.7 / 62.8 / 46.5 / 38.7 |
| 15 | unsat | 5.7 / 9.3 / 9.1 / 7.9 | 13.3 / 9.2 / 8.1 / 9.3 | 17.0 / 9.7 / 8.9 / 9.1 | 12.0 / 17.2 / 10.5 / 7.9 |
| 20 | triples | 77.9 / 131.6 / 135.2 / 113.6 | 112.3 / 92.7 / 103.2 / 107.0 | 105.7 / 93.0 / 115.2 / 120.8 | 93.4 / 63.5 / 62.5 / 35.0 |
| 20 | chain | 127.7 / 114.7 / 137.6 / 135.4 | 145.5 / 106.3 / 98.0 / 93.6 | 150.6 / 103.8 / 102.9 / 97.3 | 148.3 / 83.3 / 72.5 / 56.5 |
| 20 | unsat | 6.8 / 12.2 / 11.3 / 10.3 | 14.8 / 10.7 / 10.3 / 9.4 | 13.9 / 9.5 / 12.0 / 10.9 | 25.2 / 16.4 / 13.7 / 7.5 |

Each entry is the median of six trials across two JVMs. The 864 timed
runs matched the independent answer oracles. On eight-worker triples at
N=20, median cumulative allocation went from 157.9 to 150.9 MB and CPU
from 194.5 to 184.7 ms. Median elapsed time increased from 107.0 to
120.8 ms with wide timing spread. Even one-worker medians vary despite
zero reuse, so small changes cannot be attributed to the protocol.
The first sweep ran each mode separately. Some trials overlapped local
test work. The highest cgroup peak across modes was 695.7 MiB.

A [separate repeat](stale-repeat.txt) at N=20 ran strict, reuse, reuse,
strict in four fresh JVMs with no simultaneous local suite. All 144
additional searches passed. Eight-worker triples reversed direction
(114.1 to 109.5 ms) and four-worker triples remained slower (85.8 to
118.1 ms). The cost of merging again and revisiting downstream work
deserves measurement before adopting this policy more widely.

## Reproduction and scope

Start with the [async setup](async.md), using infrastructure commit
`6213d41c4d58a69a6801166d4b66ba0b192f92fd` and fresh result directories.
The workload is unchanged from the [single-network study](within.md).
The JVM heap is capped at 1536 MiB and the job cgroup at 3 GiB with
swap disabled. CPU and allocated bytes count driver and worker threads.
Allocation is cumulative. Peak memory covers a whole JVM job.

```sh
export INFRA=/path/to/lain-infrastructure
for mode in stale async network indexed; do
  bash dev/workers/within.sh "/tmp/stale-$mode" "$mode" || exit 1
done
python3 dev/workers/stale_report.py /tmp/stale-{stale,async,network,indexed}
bash dev/workers/stale_repeat.sh /tmp/stale-cross
(cd "$INFRA" && clojure -M:test)
java -Xmx1400m -cp "$INFRA/src:$(clojure -Spath -A:test)" clojure.main -m run-tests
java -Xmx960m -cp "$INFRA/src:dev:$(clojure -Spath -A:bench)" clojure.main \
  -e "(require 'workers.stale-test) (clojure.test/run-tests 'workers.stale-test)"
```

The infrastructure suite passed 254 tests and the local runtime suite
passed 238 with this infrastructure first on the classpath. Those suites
also cover the default path. The opt-in mode was tested by the targeted
collision tests and benchmark harness. The experiments check full answer
multisets, exhaustion and retained application topology. They do not prove
equivalence for every schedule, exact intermediate trace order, arbitrary
networks or changing premises.
