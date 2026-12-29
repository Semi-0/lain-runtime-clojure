# World snapshots and situations

The experimental Clojure API in `propagators.runtime.api` can explore settled
programs in independent branches. It runs on the split compiler and runtime
and uses their native distributed truth maintenance. This first port exposes
Clojure functions. Lain source still uses the existing language forms.

## Capture, branch, and observe

```clojure
(require '[propagators.runtime :as runtime]
         '[propagators.runtime.api :as lain])

(def session (lain/create-session {}))
(runtime/extend-source!
 session {:source "(define a) (define b) (define sum (+ a b))"})

(def origin (lain/capture-world session))
(def left (lain/extend-world origin (lain/world-tell 'a 2)))
(def right (lain/extend-world origin (lain/world-tell "a" 8)))
(def both (lain/extend-world left (lain/world-tell 'b 3)))

(:value (lain/observe-world both 'sum))    ;; => 5
(:status (lain/observe-world origin 'a))  ;; => :pending
(:value (lain/observe-world right 'a))    ;; => 8
```

`capture-world` samples a loaded session's current program network and lexical
environment. Live edits remain in the session. A branch settles its own
network, so a change in one branch leaves its parent and siblings intact.
`spawn-world` creates a child with the same network and a new lineage entry.
`world-lineage` returns compact IDs and canonical actions. It contains no
captured networks.

Tell accepts an open cell and a concrete number, string, Boolean, or keyword.
Use a symbol, a string binding name, or the native node ID returned by
`observe-world`. The observation gives the node ID, value, status, active
support in `:evidence`, and current premise versions in `:versions`. A cell
with no result has status `:pending`. A result with inactive claims can be
`:stale`. `:open?` means the cell has no stored content and can accept a tell.
`inspect-world` also gives incoming and outgoing propagator IDs.

The branch runs ordinary propagation to settle a tell. It rejects changes to
the native runtime boundary outbox, including terminal and environment
requests. It does not deliver effects or publish changes back to the session.
Trusted host extensions can still execute host code during propagation. A
world is a speculative network snapshot, not a sandbox for extension code.

## Situations

A situation holds a world, its parent situation, and the action that produced
it. An initial situation has a `nil` parent and action `{:op :initial}`.

```clojure
(def start (lain/initial-situation origin))
(def a (lain/extend-situation start (lain/world-tell 'a 2)))
(def b (lain/extend-situation start (lain/world-tell 'b 3)))
(def joined (lain/join-situations start a b))

(:value (lain/observe-situation joined 'sum)) ;; => 5
(def replayed (lain/replay-situation start (lain/situation-actions joined)))
(lain/current-situation-observation?
 replayed (lain/observe-situation joined 'sum)) ;; => true
```

`situation-possible?` checks whether an action's input preconditions hold.
Propagation can still reject the action. Replay applies an ordered sequence
of primitive actions. Recorded tells use node IDs, so replay needs a situation
with those cells. Replaying a history creates fresh lineage IDs while keeping
the deterministic input support on the same cells.

Join takes a shared ancestor and two descendants, then replays their suffixes
from left to right. Equal repeated tells coalesce. A different tell to an
occupied cell, a new contradiction in a shared output, or a changed checked
observation yields `:incompatible`. Pass observations as the optional fourth
argument to `join-situations`. A check compares the value and native evidence.

The port covers tell, spawn, introspection, action history, replay, and checked
joins of tell/spawn histories. Source loading and evaluation inside a world,
lexical shadowing, and the original Lain `world:*` primitives remain separate
work. The core stays independent of Heuristic's search and scheduling layers.
