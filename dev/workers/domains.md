# Can domain cells replace the structural backward pass?

A bounded experiment on 2 January 2027. The public [proposal](https://github.com/Semi-0/lain-lang/blob/fd0185f010a521fba8308b29e3d75a83600237dd/docs/2027-01-02-choice-cells.md#could-the-network-do-the-inference-itself)
asks if the network can discover compatible implementations as observations change.

## What moved into cells

Both arms use the existing compiler, finite transition rows, ordinary Lain
search and speculative World verification. The control runs the installed
Lain ddb:regress. The experiment substitutes a small reflective network
for just that pass. No primitive or example has a custom inverse.

[domains.clj](domains.clj) wires a multidirectional propagator for each
relation table. Each column has a cell shared by all uses of its ID.
An activation filters rows by the current domains and sends each column
its remaining possibilities. Merge intersects updates by source. Strongest
intersects the contributions from all sources. The ordinary serial runner
settles those changes. Candidate exclusions return through DDB's existing
ports. Survivor verification and answer publication stay with DDB.

The unary arm projects individual values. The joint arm also stores the
decision tuple from a row in a cell when the whole table carries multiple
decisions. For a sum of seven over 1 through 4, both domains narrow to
{3,4}. Only the joint column distinguishes (3,4) and (4,3) from the two
invalid pairings. The reuse arm forks a previously wired joint network.
All plans are specific to their tables. A change of alternatives needs a
new plan. Unknown or absent tables supply no pruning.

## Live checks

[revisions.lain](revisions.lain) uses the real TTMS and DDB libraries.
[domain_trial.clj](domain_trial.clj) submits the following changes to a
single running session per strategy, checking the complete ordered answers
and status after every submission.

| Change | Target | Compatible transform at input 3 |
|---|---:|---|
| Initial revision 0 | 4 | increment |
| Revision 1 | 6 | double, also-double |
| Revision 2 | 12 | none in the closed family |
| Add quadrupling implementation | 12 | quad |
| Revision 3 | 4 | increment |
| Delayed revision 1 | 4 | increment |

The live tests rebuild the inference network per evaluation. A separate
test forks the same unconditioned graph for targets 4, 6, 12 and 4 and
checks the four snapshots and the unmodified base. This avoids stale
exclusions. It does not incrementally retract proofs inside a settled graph.
TTMS orders the inputs in the enclosing session. The table cells only
receive the current requirement.

## Measurement

Two fresh JVMs per checkout, reversed order, three warmups and eight timed
trials per JVM per case and strategy. One thread, 1,350 MiB heap cap.
Each measured solve enumerates all answers from one prepared immutable
snapshot without prior answers. Timing includes building the inference
network except for reuse. It excludes compilation, constructing finite
rows, session I/O and publication. A separate invocation times inference
alone. The harness checks the ports agree between those invocations and
the application topology remains unchanged. CPU and cumulative allocated
bytes are measured on the calling thread. Allocation is not retained heap.

The [complete medians](domain-results.txt) include wall time, CPU,
allocation and World tells for all four arms. The shared case asks whether
f(2) + f(3) can equal 8 for one shared choice of increment or doubling.
Mixing implementations would give a false positive. The impossible
inequality is b > b*c with positive b and c. The chain selects one of eight
combinations across three families. Triples use integers 1 through 5.

## Findings on runtime main

All timed solves matched the expected ordered answers and completion status
on both checkouts. Main passed 231 tests with 1,106 assertions. The research
branch passed 238 tests with 1,146 assertions. These suites run separately
from the isolated experimental handlers.

| Prepared solve | DDB → joint wall ms | CPU ms | Allocated MB | World tells |
|---|---:|---:|---:|---:|
| Triples | 102.6 → 92.9 | 99.1 → 89.9 | 168.4 → 152.3 | 6 → 6 |
| Impossible inequality | 111.5 → 56.5 | 108.3 → 56.2 | 185.8 → 95.3 | 10 → 3 |
| Three hypothetical calls | 60.4 → 54.2 | 59.4 → 53.2 | 100.8 → 89.7 | 3 → 3 |
| Sum | 70.2 → 63.9 | 69.5 → 63.3 | 116.8 → 105.3 | 4 → 4 |
| Shared definition | 31.0 → 24.7 | 31.0 → 24.7 | 53.1 → 42.2 | 0 → 0 |
| Five TTMS snapshots, sum of medians | 222.7 → 195.0 | 220.5 → 194.7 | 373.2 → 328.6 | 5 → 5 |

Independent sets alone regressed on triples (123.8 ms, 200.3 MB, 10 tells).
The joint column restored pruning. The impossible inequality benefited from
narrowing an entire domain to empty. On the chain, inference alone dropped
from 6.398 to 0.215 ms. Most remaining cost lies outside structural inference.
Prewiring did little for total solve time on these small tables.

## Reproduce

From the repository root with Java 21 and Clojure CLI, run these commands
in a dedicated process. The harness temporarily rebinds global Clojure vars
and must not run inside a shared editor session.

```sh
bash dev/workers/domains.sh > forward.txt
ORDER=reverse bash dev/workers/domains.sh > reverse.txt
python3 dev/workers/domain_report.py forward.txt reverse.txt
```

The branch starts at adcd9bd with compiler cd55e52. For the main control,
copy trial.clj, domains.clj, domain_trial.clj, revisions.lain, domains.sh and
domain_report.py from dev/workers into the same directory in a clean runtime
checkout of 1fc9abe (compiler 5b79e77). Run the same commands there. Both
pin infrastructure 9d585e9. The DDB sources are identical on both bases.

## Limits

This tests the projection algorithm and its implementation together.
The candidate uses Clojure propagators and the control uses a Lain
continuation. The comparison cannot isolate the cost of language dispatch.
The existing bounded builder, its primitive whitelist and its limits on
joint supports remain. Open families, arbitrary recursion, distributed
delivery and cyclic proof deletion need separate tests. This is a research
harness with no production changes.
