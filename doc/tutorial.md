# One program through the layers

## Propagators

A cell accumulates information. A propagator relates cells and can contribute new information as its inputs change. The quickstart connects one clock input to a console endpoint. To see the
payload transformation as its own stage, write the same behavior as a pipe:

```clojure
(|> (time:in)
    (event:substitute "let's all love lain")
    console:out)
```

## Compiler

The compiler turns a Lain expression into connected cells and propagators.
The `|>` combinator connects its stages from left to right. Use `struct`
with quoted names for fields, for example `(struct 'temperature -4)`.
Use `list` for a sequence in Lain source.

## Runtime

The clock introduces ticks from outside the network. The console sends results back outside it after propagation. Use `(session:topology)` to inspect the graph, or add `(observe fast)` to the two-clock program to trace the named cell. The terminal prints graph data as EDN and can draw it when the separate `lain-renderer` executable is on `PATH`. Use `(session:export-topology "topology.edn")` to save a graph for the standalone renderer.

## Truth maintenance

In the two-clock example, each clock has a named premise. Withdraw one premise with `(session:retract 'fast-enabled)` and compare the lines that continue. Reassert it with `(session:assert 'fast-enabled)`. Add a shared premise to both clock configurations to see one fact support two independent branches.

## Project sessions

Place `lain.edn` next to the entry file. Use `:sources` for additional Lain files. The `:extensions` vector accepts entries with `:id`, a qualified `:factory` symbol, and optional `:script` and `:jars` paths. The factory returns a runtime session extension bundle. A local Clojure adapter can call classes in the configured JARs. Extensions run as trusted project code.

Use `(session:extend)` after adding entries to the manifest. Use `(session:restart)` after editing an existing file or replacing a library.

For example, add this entry to `lain.edn`:

```edn
{:extensions [{:id :demo/format
               :script "format.clj"
               :factory demo.format/bundle}]}
```

Save the following as `format.clj`. A project factory returns an extension
bundle whose bindings are ordinary compiler operators.

```clojure
(ns demo.format
  (:require [propagators.compiler.model.operator-value :as operator]
            [propagators.infra.message :refer [message]]
            [propagators.runtime.session.extension :as extension]))

(defn bundle []
  (extension/extension-bundle
   {:id :demo/format
    :effects []
    :bindings [['demo:greeting
                (operator/propagator-operator
                 {:name 'demo:greeting
                  :activate (fn [_ _ [out] _]
                              [(message out "hello from the project")])})]]}))
```

Add the manifest entry while Lain is running and type `(session:extend)`. The current
clock session keeps running. After starting a project that uses the new
primitive, `(|> (demo:greeting) console:out)` prints its value.

To control the drawing, connect the tracer to a visualizer stage explicitly:

```lain
(let-cell [graph]
  (trace fast 'both graph)
  (|> graph
      (visualize
        (struct
          'layout 'stress
          'stress-node-spacing 2.2))
      console:out))
```

Use `trace:downstream-retained` for one downstream snapshot or
`trace:downstream-live` to follow distinct snapshots in the running session.
Record the three most recent snapshots in a named history cell.

```clojure
(define frames (|> (trace:downstream-live fast) (history 3)))
```

In the running terminal, enter `(session:replay 'frames 0)` to view the oldest retained
snapshot. The index starts at zero within the current window. Replay shows
the captured graph without resampling the live network.

## Composable tracers

For a source-level diagram, call the preset directly on a cell. Start the
terminal with `lain-renderer` on your search path for a drawing.

```lain
(define pulse (time:forever))

(-> pulse
    (console:echo "let's all love lain"))

(|> (tracer:high-level pulse)
    (visualize)
    console:out)
```

Each greeting is followed by the clock source, its event timestamp, and its
supporting premise.

```text
let's all love lain
 [source: clock-1, timestamp: 1, premises: clock-1-enabled]
```

The timestamp is a logical counter local to the source. When multiple
events support an output, their source timestamps appear under
`dependencies`. Truth-maintained values print each active supporting
premise with its epoch, such as `calibration@3`. Plain values print on
their own.

The two inputs to `console:echo` are the named clock cell and the greeting
literal. The drawing shows `time:forever` feeding `pulse`, with arrows from
both inputs to `console:echo`. The preset captures the connected top-level
dataflow once, joins anonymous results to their definitions, and shows pipe
stages and ordinary output consumers. It omits the tracer and its drawing
pipeline. Two arrows between cells indicate bidirectional wiring.

A `when ready` node marks activation. Its incoming arrow identifies the
availability condition. Its outgoing arrows lead to calls installed by that
top-level `when`. The data consumed by each call has its own arrows.

This view summarizes committed application ports and proper linked lists.
It collapses closure bodies and private intermediate cells. Inactive
branches, nested control flow, and host extension internals are outside
its scope. Use `(tracer:network pulse)` for outer structural connections
or `tracer:children` to investigate a call.

The project session supplies callable tracer constructors. Configure an
observer once, then apply it to a cell. In this example, the high-level
projection connects the two selected cells through the hidden application
and displays their captured values.

```clojure
(define input 2)
(define total (+ input 3))
(define inspect-total
  (tracer:roots modifier:high-level modifier:with-values
                (modifier:select (list "input" "total"))))
(define sample (inspect-total total))
(|> sample (visualize) console:out)
(define snapshots (|> sample (history 3)))
```

Use `(session:replay 'snapshots 0)` to view the same frozen result. The ordinary
directional tracers, such as `(trace:upstream total)`, also feed directly into
`visualize` and `history`. The composable root, semantic, and child tracers
retain their first available observation, while `trace:observe-live` follows
the current semantic graph.

| Constructor | Input and view |
| --- | --- |
| `tracer:roots` | A cell and its connected outer structural relationships |
| `tracer:semantic` | A cell and its connected semantic graph |
| `tracer:children` | A cell with one producing call and the call’s immediate structural children |
| `tracer:dataflow` | A structural graph and the compiler’s application argument and result edges |

The dataflow stage interprets the supplied structural graph using current
application declarations. Apply it to an unfiltered structural snapshot to
preserve the applications, for example `((tracer:dataflow) ((tracer:roots) total))`.

`modifier:caller` cuts inspection nodes out of a rooted graph and keeps the
components connected to its root. `modifier:select` waits for a complete Lain
list, accepts an empty list for an empty view, and unions repeated selections.
Labels must identify exactly one node in the selected graph. The runtime
records a trace error for an absent or ambiguous label or producing call.
Add `modifier:high-level` to connect selected nodes through hidden intermediate
nodes. Without it, the selection retains direct edges between those nodes.

These are retained graph values. The previous research runtime’s
observation-qualified facts, proof and completeness queries, shared acquisition,
and in-place refinement of archived scopes are outside this preview API.
