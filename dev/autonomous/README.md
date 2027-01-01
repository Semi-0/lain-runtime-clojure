# Can each DDB choice schedule its own alternatives?

[choice.lain](choice.lain) sends one job per value from the immutable parent
situation. A job checks structural exclusions and learned proofs before
creating its child. It emits a proof on failure, spawns work on partial
success and reports a leaf otherwise. Siblings never overwrite each other's
assignments. For x + y = 3 with both domains [1, 2], simultaneous flipping
could alternate between (1, 1) and (2, 2). The probe instead finds both
(1, 2) and (2, 1), including with reversed delivery.

## A learned fact during one solve

```lain
(load-lain "lain:ddb")

(domain spare (list 1 2))
(domain x (list 1 2))

(define goal
  (data:pick (= x 2) true false))

(define report
  (ddb:solve-all goal))

(ddb:close goal)

(|> report (slot 'answers) console:out)
```

With spare = 1, the first failure depends only on x = 1. The next sibling
with spare = 2 receives that proof and prunes x = 1 immediately. Delivery
reduces six child worlds and two conflicts to five worlds and one conflict.
Both runs return `[[1 2] [2 2]]`. No restart occurs. The stock solver already
finds this prune. The experiment reproduces it without the solver's frame stack.

[probe.clj](probe.clj) simulates transport in one thread. A central job queue,
a per-run immutable knowledge vector passed to the next job, and an ordered
reduction remain. This is neither a live cell subscription nor a distributed
termination algorithm. A separate frontier test checks that an in-flight job
prevents completion even when both queues are empty. At quiescence, excluding
1 and 2 for x = 3 leaves an open domain pending and a closed one unsatisfiable.
A separate domain containing 3 succeeds. Missing evidence remains pending
even after closure. The probe does not infer general resolution proofs.

## Reproduce

Use the extracted Linux alpha.3 archive and the
[frontier source](https://github.com/Semi-0/datalog-research/blob/77cf28d4210ddd09956b40ab54dd7b917c2e92f0/differential_dataflow/frontier.clj).
From the checkout root, set `PACKAGE` and `FRONTIER` to absolute paths.

```bash
dev/autonomous/run "$PACKAGE" "$FRONTIER" normal > normal.edn
dev/autonomous/run "$PACKAGE" "$FRONTIER" reverse > reverse.edn
```

The test adapter intercepts the continuation entry in an isolated JVM.
It uses alpha.3's compiled applications, situation machinery, fact inspection,
upstream inference and report generation. Only fresh, unbounded, nonempty
all-answer questions are tested. Both arms share the same prepared graph.
The harness checks the entire forward result including trace and proofs,
and checks answers, status and selected premises on the reverse schedule.
It verifies the choice callable and unchanged root application topology.
This does not establish equivalence for all reflective edits or intermediate
observations. The probe never patches production source.

Each sample covers question extraction through report construction, excluding
loading, compilation and live publication. The two processes reverse the case
and initial arm orders. Each case alternates arms for three warmups and five
measured pairs. Sample vectors contain cumulative calling-thread allocation
in bytes, CPU nanoseconds and elapsed nanoseconds. The comparison includes
both control-flow changes and reduced continuation invocations.

## Linux ARM64 observations

Pooled medians of ten measured pairs per question. Times are thread CPU ms
and MB are decimal cumulative allocations.

| Question | Stock MB | Jobs MB | Stock ms | Jobs ms |
| --- | ---: | ---: | ---: | ---: |
| sum | 99.38 | 68.83 | 73.05 | 52.74 |
| transfer | 96.06 | 58.57 | 73.92 | 44.18 |
| closed | 52.71 | 41.60 | 36.16 | 28.89 |
| open | 52.69 | 41.56 | 35.20 | 28.14 |
| extended | 77.06 | 56.83 | 51.88 | 37.89 |
| missing | 53.86 | 44.24 | 38.07 | 31.32 |
| chain | 101.66 | 71.97 | 78.24 | 54.14 |
| Sum of medians | 533.43 | 383.60 | 386.52 | 277.30 |

## Counterexample under reversed delivery

A separate full comparison found one visible difference. Reversing the
transfer fixture changes which sibling discovers the conflict and which
one prunes it. Sorting the reported paths into declaration order cannot
restore the original labels without misrepresenting the work. The probe
checks that the tree differs there and that the rest of the result matches.
The other six reversed results match in full. Keep this policy experimental
until the public trace contract and replay semantics are settled.
