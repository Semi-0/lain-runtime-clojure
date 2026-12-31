# propagators-runtime

Presentation-independent sessions, commands, program loading, replay,
boundaries, clocks, version history, tracing, and runtime inspection for the
propagator system.

## Public API

```clojure
(require '[propagators.runtime.api :as runtime])

(runtime/create-session options)
(runtime/load-program session source)
(runtime/dispatch-command session command)
(runtime/inspect session request)
```

Semantic graph inspection returns stable data with schema version 1, nodes,
edges, and runtime aliases. Rendering, servers, Charm, web, and XR integration
belong to `propagators-tui`.

## Verify

```bash
clojure -M:test
```

Committed sibling dependencies use pinned Git SHAs. The Repo workspace may
provide local-root overrides without changing this file.

## Research preview

See the [quickstart](doc/quickstart.md) and [tutorial](doc/tutorial.md).
The terminal can export topology as EDN and draw graphs through the optional
[Lain Renderer](https://github.com/Semi-0/lain-renderer) executable.
Load the experimental [World and situation API](doc/world-api.md) with
`(load-lain "lain:world")` at the beginning of a Lain file.
It supports branching, observation, replay, and checked joins over settled snapshots.

Run [a hypothetical network](examples/choose.lain) with
`lain run examples/choose.lain`. Its first expression imports `lain:ddb`,
including World. The [counter](examples/counter.lain) imports `lain:ttms`
to apply a succession of networks to a versioned state cell. These packages
use the terminal compiler and the same session extension API as projects.
See [source imports](doc/quickstart.md#source-imports) for the available names.
