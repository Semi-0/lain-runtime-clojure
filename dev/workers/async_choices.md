# Two choices in the same live problem

Research branch based on fdd02b5. This isolated experiment checks whether
two cells can asynchronously agree on one supported pair without a solver
selecting the pair for them. It uses two real threads, one network and no
partitioning. No runtime or compiler files change.

## Test

Run in a dedicated JVM from the repository root. The test temporarily
rebinds the merge and strongest handlers.

```sh
java -Xmx720m -XX:ActiveProcessorCount=2 -cp "dev:$(clojure -Spath -A:bench)" clojure.main -m workers.async-choices
```

For x + y = total each endpoint independently labels its own value with
the complete supporting pair, using the inverse of addition. For total 7,
x=3 carries [3,4] and y=3 carries [4,3]. Each propagator sends its live tags
to its neighbor. Merge intersects evidence by source, strongest intersects
sources and tentatively picks its own coordinate of the least surviving
tag. Agreement depends on a common order and identity for tags. No separate
relation builder, shared winner, nogood store or search coordinator is used.
The exhaustive oracle runs only after propagation.

An executor schedules activation and delivery jobs. Each cell has its own
atomic slot. A failed compare-and-set recomputes both content and strongest
against the latest slot. Strict changes wake neighbors. Activations use
immutable local snapshots. A process-local count includes queued deliveries
and descendants for termination. Test gates force two simultaneous initial
observations and a same-cell write collision. No periodic barrier is used.
The initial network is checked for mutation.

## Evidence

All 16 masks of each domain 1 through 4, nine totals 1 through 9 and two
submission orders with duplicate and weaker messages yielded 4,608 runs.
All final domains and selected witnesses matched exhaustive enumeration.
2,962 runs had empty support. The test checks both interpretations of an
empty domain, pending for an open family and unsatisfiable after closure.
Closure is an explicit test input. One run recorded 8,207 CAS retries,
with at least one forced retry per case. Retry counts vary by schedule.

The control chose the minimum of each final marginal separately. It gave
**358 invalid pairs** despite exact final marginal domains. For total 7
with both domains {3,4} those choices give [3,3]. Shared tag ordering gives
[3,4]. Independent selection can be safe here only with enough correlation
information or an additional agreement mechanism.

## Boundaries

- This is a finite bijective relation. The inverse gives each endpoint a
  full two-choice tag cheaply. Large joins and cyclic networks could make
  such tags expensive, incomplete or unbounded. The experiment does not
  establish completeness for arbitrary constraints.
- Both threads may briefly disagree. Tentative proposals must stay private
  to speculative computation until verified. Conflicting arbitrary local
  priorities remain open.
- Only decreasing finite sets in a fixed revision are exercised. Out-of-order
  weaker messages are safe by intersection. No withdrawal, TTMS epoch
  transition or external effect is part of this test.
- Atomic slots are physical runner state. Their snapshots are not guaranteed
  globally consistent while messages are in flight. The counter proves
  local quiescence after the producer closes, not distributed completion.
- The gates and instrumentation are deliberate stress tests. No throughput
  or allocation advantage is inferred.
