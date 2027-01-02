# Which learned exclusions survive a new TTMS reading?

An independent experiment based on fdd02b5. [learning.lain](learning.lain)
wires two independent hypothetical calls to two TTMS inputs. Each call
can return 4 or 6. With two simultaneous requirements the current finite
relation builder declines the question. This exercises the ordinary DDB
World search and its actual learned nogoods.

The [driver](learning.clj) submits changes in one live session. It then
replays each immutable snapshot through the installed evaluator, once
without prior knowledge and once carrying only eligible proofs from the
prior replay. Neither arm carries answers. Eligibility requires the same
question shape, bindings and context prefix, a single appended TTMS send,
and nonempty evidence whose input ID, source and timestamp all remain
active. This is a conservative test on a fixed pure fixture. It assumes
the two right-hand inputs cover every external dependency.

## Counterexample

Initially x = 4 and y = 6. Calling f by doubling 3 violates x. When x
changes to 6, that old proof excludes the only possible f. The harness
verifies that unconditionally passing the two prior nogoods returns a
false unsatisfiable result. Checking the evidence removes the invalid
proof and retains the unrelated exclusion for g. The answer becomes
[double twice].

## Evidence

| Stage | x | y | Answer | Reused proofs | Selective World tells |
|---|---:|---:|---|---:|---:|
| Initial | 4 | 6 | increment twice | 0 | 4 |
| Change x | 6 | 6 | double twice | 1 | 3 |
| Change y | 6 | 4 | double plus | 1 | 3 |
| Restore x | 4 | 4 | increment plus | 1 | 3 |
| Delayed x revision 1 | 4 | 4 | increment plus | 2 | 2 |
| Same x, newer revision | 4 | 4 | increment plus | 1 | 3 |
| Impossible y | 4 | 12 | none | 1 | 3 |
| Restore y | 4 | 6 | increment twice | 1 | 3 |

The live session and all 128 timed replays agreed with the expected
answers. Both replay arms checked answer order, status and active proof
support. Each arm ran two warmups and four timed passes in each of two
fresh JVMs, reversing order. Values below sum per-stage medians. Wall
and thread CPU include eligibility and solve, excluding compilation,
submission, query capture, publication and assertion checks. MB counts
cumulative thread allocation. Other research jobs shared the machine.

| Replay | World tells | Wall ms | CPU ms | Allocated MB |
|---|---:|---:|---:|---:|
| Cold | 32 | 479.48 | 454.95 | 700.52 |
| Selective | 24 | 477.90 | 448.15 | 702.45 |

One quarter fewer World tells did not yield a clear speed or allocation
win. Replay deliberately solves even after a stale input. An interactive
runner could skip an identical query. The harness leaves production
unchanged and does not establish safety for arbitrary extensions,
recompilation, hidden dependencies, cyclic derivations or distributed
evidence. It does not update a settled domain graph in place.

## Reproduce

Run from the runtime repository root on Java 21.

```sh
for i in forward reverse; do
  java -Xmx730m -XX:ActiveProcessorCount=2 -cp "dev:$(clojure -Spath -A:bench)" \
    clojure.main -m workers.learning "$i" > "$i.txt"
done
python3 dev/workers/learning_report.py forward.txt reverse.txt
```
