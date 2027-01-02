# A generator can keep asking after the network settles

Run `bash dev/workers/generate.sh` from the runtime root with Java 21 and
Clojure CLI. The isolated run uses a 750 MiB heap and two available processors.

## One open family

[propose.lain](propose.lain) declares a query before its implementations.
A Lain TTMS reducer advances a positive integer on each demand pulse.
The [host experiment](generation.clj) reads its current value k and emits a
fresh declaration with body `(* x k)` and label times-k. The generator
cannot read the required output. The driver asks again only while the
report is pending without a witness and the caller still has fuel. The
ordinary solver alone judges compatibility.

This is deterministic generation within one grammar. A host still submits
source at the session boundary. Lain does not synthesize arbitrary programs
or autonomously edit its own source in this test. Fuel bounds the experiment
and never implies a semantic contradiction.

| Step | Observation |
|---|---|
| Require 12 at input 3 | Multipliers 1, 2 and 3 all leave the query pending |
| Resume after fuel runs out | One more request finds times-4 and stops |
| Change target to 9 | times-3 becomes active again |
| Change target to 15 | The current family has no witness and remains pending |
| Explicitly close the family | Unsatisfiable for the four declared implementations |
| Extend the family with times-5 | The expanded family satisfies the same requirement |

Both ordinary DDB and [joint cell inference](domains.md) must agree on every
status, answer and selected premise. Closing a finite family only establishes
exhaustion relative to that family. Even fair enumeration of all positive
integer factors would run forever on input 3 and target 16 without a separate
impossibility proof.

## A finite counterexample to local completeness

Use values 1 and 2. Require a+b, b+c and c+a each to equal 3. Every edge
allows (1,2) and (2,1). The probe installs those three exact relations in
the previous joint domain network. At quiescence all three single domains
and all three pair domains have size two, unchanged. Yet a and c must both
differ from b, forcing a=c and violating the last edge. The equivalent
[closed Lain query](odd_cycle.lain) returns unsatisfiable via ordinary DDB.

For a fixed finite set of domains, strict deletions are bounded by the
initial total number of entries. With fair scheduling, change-only delivery
and no external updates, these projections can settle while retaining
globally impossible combinations. Wider joins or a verified search remain
necessary in general. This example does not test concurrent delivery.
