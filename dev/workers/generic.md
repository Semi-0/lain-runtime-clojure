# Can ordinary propagators carry correlated possibilities?

A January 2027 research experiment against runtime main. The question is
whether a compiled application can operate on supported alternatives
without first constructing a separate table of input and output rows.

## What runs

The [direct arm](generic.clj) bypasses the finite relation builder. It reads
the existing compiler application IDs and definitions supplied at the
describe hook, then wires an auxiliary immutable network. The original
compiled network still verifies answers in speculative Worlds. This is
a prototype of generic operations, not a change to the installed scalar
operators or the source-level constraint library.

Each binary call uses ordinary concrete primitive propagators. The forward
direction calls a multimethod. On scalars it calls the basis procedure.
On possibilities it combines only compatible supports and applies the same
procedure to their values. A hypothetical function is itself an input
whose alternatives carry the identity of the selected implementation.
Repeated calls must agree on that identity. Two different choices that
produce the same result remain distinct.

The output feeds a restriction back to each operand. Cell merge keeps
only candidates compatible with a surviving output support and records
which supports were removed. Strongest exposes the surviving map.
Filtering can wake another application. Once the network settles, removed
supports go to the last contributing DDB choice. This adapter lets all
three arms use the same search and answer validation.

A full support map can grow as the product of the domains. This moves
the join into the activation. It does not eliminate combinatorial cost.
Feedback narrows individual operands and can lose correlations **between**
different constraints. An operand shared by multiple calls cannot acquire
new values during a fixed solve. A new TTMS input starts a fresh graph.

## Semantic checks

- The [runner](generic_trial.clj) checks ordered answers and completion
  against fixed witnesses. It reads the direct graph before DDB verification
  and checks the surviving assignments at each single goal.
- With a + b = 7 and both domains 1 through 4, both inputs narrow to
  {3,4}. The goal retains exactly (3,4) and (4,3).
- For f(2) + f(3) = 8, one shared f may increment or double. Using different
  choices per call could invent 4 + 4. That requires both implementations.
- The [live program](revisions.lain) changes 4 to 6, then 12, adds a
  quadrupling implementation, returns to 4 and submits a stale revision.
  At 6, both double and also-double remain visible.
- Adding a < b to the sum leaves only (3,4). The odd cycle a+b = b+c =
  c+a = 3 over {1,2} retains two supports per edge despite having no
  global solution. DDB must finish the proof. Both earlier approaches
  fall back to ordinary World search on these multiple checks.

## Results on main

The research checkout also passed one complete benchmark run and the
runtime suite (238 tests, 1,146 assertions) in a separate process with
ordinary handlers. No production files were modified.

All 576 timed solves passed the answer and status checks. Each entry
below gives DDB / joint table / direct. The five TTMS entries are summed
per-stage medians. See the [complete results](generic-results.txt) for
CPU, interquartile ranges and isolated inference.

| Question | Wall ms | Allocation MB | World tells |
|---|---|---|---|
| Triples | 111.7 / 97.0 / 96.6 | 169.2 / 153.1 / 152.8 | 6 / 6 / 6 |
| Impossible inequality | 113.8 / 58.9 / 58.4 | 185.7 / 95.7 / 95.4 | 10 / 3 / 3 |
| Three hypothetical calls | 63.0 / 55.6 / 55.7 | 101.3 / 90.2 / 90.3 | 3 / 3 / 3 |
| Sum | 70.6 / 63.7 / 64.1 | 117.1 / 105.7 / 105.6 | 4 / 4 / 4 |
| Shared definition | 31.2 / 25.1 / 25.1 | 53.6 / 42.7 / 42.9 | 0 / 0 / 0 |
| Five TTMS stages | 224.5 / 197.7 / 197.5 | 375.1 / 330.6 / 330.9 | 5 / 5 / 5 |
| Ordered sum | 101.6 / 102.1 / 53.9 | 167.0 / 167.0 / 89.3 | 20 / 20 / 2 |
| Odd cycle | 62.5 / 64.1 / 55.1 | 106.3 / 106.3 / 92.8 | 10 / 10 / 4 |

For single checks the direct and table arms have overlapping timing
ranges. Removing the builder alone produced no consistent speedup.
The advantage appeared when the network could propagate multiple
requirements. On the ordered sum it spent 0.84 ms in inference versus
0.50 ms for the table fallback, then saved 18 World updates. The odd
cycle still required four updates to rule out all global solutions.
This experiment does not isolate JVM dispatch from network design.

## Scope

The wiring adapter covers a closed, strict, finite fragment with pure
arithmetic and comparison roots, integer and Boolean constants, and unary
hypothetical closures applying a supported operator to a parameter and
integer literal. It walks at most 32 levels and attempts at most 4,096
candidate pairs per activation. Guarded unsupported cases defer to World
search. The checks are scoped to these fixtures. This is not a general
extension loader, inference for recursive programs, or a proof of safety
under arbitrary effects. The closed questions use fresh evaluations.
Global handler overrides require a dedicated serial process.

## Reproduction

Run from the runtime root with Java 21 and Clojure CLI. The main measurement
uses runtime 1fc9abe, compiler 5b79e77 and infrastructure 9d585e9. Copy the
dev/workers directory from this branch into that clean runtime checkout.
The research branch itself pins compiler cd55e52. No production code changes.

```sh
bash dev/workers/generic.sh > forward.txt
ORDER=reverse bash dev/workers/generic.sh > reverse.txt
python3 dev/workers/generic_report.py forward.txt reverse.txt
```

DDB is the installed regression pass. Table is the [previous joint
cell experiment](domains.md). Direct uses generic procedures. Each solve
re-extracts the question from the same immutable snapshot, including
relation building where applicable. It then finds **all** answers with
no reused proofs. The inference measurement independently repeats
extraction and pruning without World search. Do not add these times.
Source compilation, CLI startup, TTMS submission and answer publication
are outside both timers. The earlier benchmarks excluded relation building.

Two fresh JVMs, reversed order, three warmups and eight timed repetitions
per arm per process. Reported figures are medians, single-thread CPU,
wall time and cumulative thread allocation in decimal MB. World tells
count committed speculative updates. These are bounded research cases.

## Related independent experiments

These are separate branches. Their results do not describe a single
integrated system.

- [Asynchronous merges and independent choices](https://github.com/Semi-0/lain-runtime-clojure/blob/8494a694842d526561eb9e8412417fa1554ac425/dev/workers/async_choices.md).
  Two real workers agreed on the least shared support tag in all 4,608
  bounded addition cases. Selecting each marginal minimum independently
  yielded 358 invalid pairs. Closure was supplied externally.
- [Learning and TTMS invalidation](https://github.com/Semi-0/lain-runtime-clojure/blob/5ce3595e4f8f32c1e26a34a968f7944cfea17837/dev/workers/learning.md).
  Rechecking active evidence on two independent requirements cut tells
  from 32 to 24 without a clear speed gain. Unconditional reuse discarded
  a valid answer.
- [Generation and completeness](https://github.com/Semi-0/lain-runtime-clojure/blob/f7c4f733396b312be74cca5d655ca24769bde95f/dev/workers/generation.md).
  A Lain TTMS step proposed successive multipliers through a fixed host
  template. Running out of proposals was distinct from closing the domain.
  The odd cycle motivates testing wider joins and verified search.
