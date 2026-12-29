# One program through the layers

## Propagators

A cell accumulates information. A propagator relates cells and can contribute new information as its inputs change. The quickstart's pipe connects a clock to a stage that changes the event payload, then to the console.

## Compiler

The compiler turns a Lain expression into connected cells and propagators. The `|>` combinator connects its stages from left to right. Use `struct` for named slots and `list` for a sequence in Lain source.

## Runtime

The clock introduces ticks from outside the network. The console sends results back outside it after propagation. Use `:topology` for a drawing, or add `(observe fast)` to the two-clock program to trace the named cell. Compose the trace, visualization, and console separately to select a different view.

## Truth maintenance

In the two-clock example, each clock has a named premise. Withdraw one premise with `:retract fast-enabled` and compare the lines that continue. Reassert it with `:assert fast-enabled`. Add a shared premise to both clock configurations to see one fact support two independent branches.

## Project sessions

Place `lain.edn` next to the entry file. Use `:sources` for additional Lain files. The `:extensions` vector accepts entries with `:id`, a qualified `:factory` symbol, and optional `:script` and `:jars` paths. The factory returns a runtime session extension bundle. A local Clojure adapter can call classes in the configured JARs. Extensions run as trusted project code.

Use `:extend` after adding entries to the manifest. Use `:restart` after editing an existing file or replacing a library.
