# World snapshots and situations

The experimental World API explores settled programs in independent branches.
It uses the split runtime and its native distributed truth maintenance. The
Lain library follows the World and situation-calculus entry points from
Heuristic's World Search experiment.

## Use the Lain library

Put `{:world true}` in `lain.edn` next to the entry file. Run the examples
from the runtime repository or the installed preview's version directory:

```bash
lain run examples/worlds/branch.lain
lain run examples/worlds/rewrite.lain
```

The first example prints `[11 8 11 :pending 2]`. Two candidate deltas produce
11 and 8 in separate children of an accepted situation. Its replay reproduces
11, the original delta stays pending, and the first history has two actions.
The second prints `[11 8 10]` for an initial definition, a rewritten candidate,
and the unchanged root baseline.

The host installs the library before compiling the entry file and publishes a
single snapshot after the declarations settle. Until then `world:current` is
pending. Later REPL forms can use that snapshot. Restart the session to sample
the program again. The opt-in library gives `observe` its situation-calculus
meaning. Use `:topology` for terminal network inspection in such a project.

| Lain API | Meaning |
| --- | --- |
| `(world:current)`, `(world:spawn w)` | Get the sampled root or spawn a child with the same network. |
| `(tell x value)`, `(cell:reference x)` | Refer to a connected cell, even when its value is pending. |
| `(world:tell ref value)`, `(world:extend w action)` | Make an action from a reference and settle it in a child. |
| `(world:observe w target)`, `(world:inspect w target)` | Read an observation and optionally the neighboring propagator IDs. |
| `(world:once w action target)`, `(world:alternatives w actions)` | Project a supported scalar from a disposable tell or make independent children. |
| `(world:define w name expr)`, `(world:rewrite w name expr)`, `(world:forget w name)` | Add, replace, or shadow a name in a new lexical frame. |
| `(world:load w source)`, `(world:evaluate w source)` | Settle an isolated source unit or project a settled scalar. Source actions use host-provided libraries and reject imports. |
| `(world:source w)`, `(world:bindings w)`, `(world:diff ancestor w)` | Read the local source and action history. |
| `(world:join base left right)` | Join independent histories or return `:incompatible`. |
| `(initial-situation w)`, `(extend s a)`, `(observe s target)` | Start, advance, or observe a situation. |
| `(world-of s)`, `(parent s)`, `(action s)`, `(actions s)` | Read a situation's world, parent, and history. |
| `(possible? s a)`, `(replay s path)`, `(situation:join base left right)` | Check action preconditions, replay a history, or join two branches. |

The Lain library uses `:initial` and `:none` for a root action and absent
parent. A world or situation handle contains an immutable runtime snapshot.
Use the accessors and lineage functions to examine it.

The migrated library covers the world and situation operations used to model
candidate revisions. Heuristic's search, failure explanation, background
scheduling, and tool integrations remain in its own repository. The
old research module linker and its proof vocabulary are outside this port.

## Capture, branch, and observe from Clojure

```clojure
(require '[propagators.runtime :as runtime]
         '[propagators.runtime.api :as lain])

(def session (lain/create-session {}))
(runtime/extend-source!
 session {:source "(define a (let-cell [port] port)) (define b (let-cell [port] port)) (define sum (+ a b))"})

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

Source actions can join when their written names are disjoint. Replay uses
the new lexical scopes in order and rechecks every supplied observation.
Forgetting a name creates a blank shadow and is supported in replay. Joins
reject forget actions, following the original research behavior.
