# Choosing a search order in Lain

Can separate choice cells consult user-defined Lain networks whenever
their alternatives change? This branch tests that question on a single
serial runner. No production code changes.

## Try it

Run from the runtime repository root using Clojure CLI and Java 21.

```sh
WIRED=demo bash dev/workers/wired.sh
```

[The example](wired.lain) uses the existing choose syntax.

```lain
(load-lain "lain:ddb")
(load-lain "orders.lain")

(domain x (range 1 4))
(domain y (range 1 4))

(choose x narrow-first)
(choose y declared)

(<-> (+ x y) 5)
```

[The policy file](orders.lain) defines three ordinary Lain networks.

```lain
(define declared
  (network [candidates]
    candidates))

(define newest
  (network [candidates]
    (data:reverse candidates)))

(define narrow-first
  (network [candidates]
    (data:pick (> (data:count candidates) 2)
               (data:reverse candidates)
               candidates)))
```

The example visits [4 1], [3 2], [1 4], [2 3]. After trying 4 and 3,
x has two live options. Its policy now picks 1. A once-only reversal
would have chosen 2. This makes the repeated invocation observable.
The names describe the declaration order of the candidates. The network
has no clock or access to the expected answers.

To edit the wiring, copy wired.lain to a separate file and pass its path.
Use trusted source and give every choice a policy. The harness resolves
the literal orders.lain import to the included library. The installed CLI
still evaluates a choice ordering once when preparing a question.

```sh
cp dev/workers/wired.lain /tmp/my-choice.lain
WIRED=demo SCRIPT=/tmp/my-choice.lain bash dev/workers/wired.sh
```

## Where search happens

The [harness](wired.clj) disables automatic DDB publication before
submitting the example. It reads compiled application IDs and the policy
attached to each choose call. Every choice owns a propagator and a cell
with its domain, current context and contextual exclusions. The [generic
possibility network](generic.md) supplies initial restrictions when the
expression is supported. Opaque cases still exercise speculative Worlds.

1. Strongest filters the domain and invokes the selected Lain closure on
   the remaining vector. A permutation check prevents a policy from
   deleting, duplicating or inventing candidates. An immutable compiled
   application frame is reused within that search.
2. The [choice propagator](hard.clj) takes the first candidate and extends
   its parent situation with a World tell. Ordinary fact inspection checks
   the observations. A consistent prefix goes to the next choice.
3. A conflict goes to the last contributing choice, carrying the other
   premises as its context. Each cell retains its own exclusions. When
   every option is excluded, the cell resolves the supporting premises
   and sends the result upstream.
4. An answer or pending leaf is recorded as visited for its exact prefix.
   Finishing a prefix that contains such a leaf sends a visited message,
   not a proof of contradiction. First-answer runs stop only at a witness
   or exhaustion. Enumeration continues through pending leaves.

The central evaluator and its upstream backward pass are rebound to throw
during local search. No shared nogood database or search loop selects
the next candidate. There is still a fixed order of cells, one active path,
a passive result collector and a host adapter that installs the network.
Lain chooses candidate order. The Clojure research handlers implement
feedback, exhaustion and routing. This does not demonstrate autonomous
asynchronous decisions, whole search algorithms written in Lain, or
learning across revisions. The harness uses process-wide experimental
hooks and must run in a dedicated JVM.

## Comparison

The control runs the current DDB evaluator with its normal structural
pass. Each arm gets the same compiled snapshot. For the historical cases
the harness supplies the named default Lain ordering to each choice,
without rewriting the problem. The explicit two-policy wiring is exercised
separately. Historical solve declarations supply the question, but cannot
launch DDB in the local arms. Tests compare status, every answer and every
pending complete assignment as multisets. First-answer tests accept any
verified witness and check pending leaves seen along the way. Before and
after each case the original application topology must be identical.

Coverage spans 12 previous fixed benchmarks, four correlation and
multi-constraint cases, six TTMS stages, 26 searchable stages of the 13
historical reasoning examples, eight two-input TTMS stages and eight
generated hypothesis stages. Two additional stages wait for declarations
and are checked without timing. The historical receipt fixture now
resolves to relay. The benchmark checks that explicitly. It does not time
the large-domain scaling or concurrent scheduler stress tests.

Each fresh JVM warms each case once then alternates arm order for three
timed rounds. A second JVM reverses the order. The timer includes question
extraction, inference, policy frame preparation, choice network construction,
search and result collection. Source compilation, submission, host hook
installation for the outer cell handlers and the semantic assertions
are outside. Both arms start with no learned facts. Measurements use a
single thread and cumulative decimal MB. World tells count speculative
updates. This is a comparison of complete research paths. It cannot
attribute any end-to-end difference to the order alone. In particular
the local arms use smaller traces, different inference and JVM control
handlers where production uses Lain continuations.

## Findings

The research checkout separately passed the runtime suite (238 tests,
1,146 assertions), the earlier 12-case combined worker benchmark and
the mixed-policy demo. Changing x to newest in the demo yielded
[4 1], [3 2], [2 3], [1 4] as expected.

All 3,072 timed runs matched the semantic checks. The [case-by-case
report](wired-results.txt) includes interquartile ranges. The following
totals sum medians across the 64 searchable snapshots. A tell is an
update to a speculative World, not a count of complete solutions.

| Objective | Order | Wall ms | CPU ms | Allocated MB | Tells |
|---|---|---:|---:|---:|---:|
| First | Current DDB | 3371.3 | 3318.0 | 5285.1 | 201 |
| First | declared | 439.8 | 439.0 | 600.8 | 144 |
| First | newest | 469.9 | 469.2 | 656.3 | 161 |
| First | narrow-first | 480.6 | 478.7 | 679.8 | 133 |
| All | Current DDB | 4969.9 | 4853.1 | 7788.3 | 462 |
| All | declared | 710.5 | 709.7 | 1009.1 | 341 |
| All | newest | 730.3 | 722.6 | 1035.9 | 341 |
| All | narrow-first | 787.3 | 785.5 | 1129.5 | 341 |

Declaration order was fastest overall. The domain-size policy saved 11
tells in aggregate on first answers but took about 41 ms more. On flip,
both fixed orders needed 12 tells while narrow-first needed three. On
recursive-short-trip, declaration order needed one and narrow-first needed
three. For enumeration, each local policy made the same number of tells
on every problem. Trying all answers leaves less room for ordering to help.

The common local machinery matters. On nested-start all four paths took
three tells to reach a witness. Current DDB took 43.4 ms and declared
took 4.3 ms. Differences in execution per tell and setup are substantial.
These numbers do not establish that decentralized execution inherently
runs faster, or that published DDB could be removed without losing report
fields, conflict trees or other public behavior.

## Reproduce the comparison

Use the [historical reasoning lab](https://github.com/Semi-0/lain-lang/tree/9b725285671ef21a1883b6e22e319c8d46e28b5f/research/hypothetical-computation)
at that commit. Point LAB at its hypothetical-computation directory.
The extra stages reuse two .lain inputs from the published research
commits. A full Git clone with those branches fetched is sufficient.

The reported control is runtime main at 1fc9abed89a67d89de7d3a0088e9fe316b52b853
with compiler 5b79e77 and infrastructure 9d585e9. All four arms ran there.
The research branch has the same DDB source with a different compiler pin.
To use the measured versions, start in this research checkout and run
the following in a fresh temporary worktree.

```sh
export LAB=/absolute/path/to/research/hypothetical-computation
git fetch origin research/ttms-learning research/autonomous-hypotheses
control=$(mktemp -d)
git worktree add --detach "$control" 1fc9abed89a67d89de7d3a0088e9fe316b52b853
mkdir -p "$control/dev"
cp -R dev/workers "$control/dev/"
cd "$control"
set -e
for order in forward reverse; do
  ORDER=$order bash dev/workers/wired.sh > "$order.txt"
  ORDER=$order WIRED=extra bash dev/workers/wired.sh >> "$order.txt"
done
python3 dev/workers/wired_report.py forward.txt reverse.txt
```

The report checks sample completeness and repeatable tell counts. Each
line gives median wall ms, CPU ms, allocated MB, tells and the wall-time
interquartile range. The summary adds per-case medians. A change to the
fixture count should be accompanied by a change to the report check.
