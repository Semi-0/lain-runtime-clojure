# Lain quickstart

Lain is an experimental coordination language built on propagators, and a slightly excessive love letter. Its intellectual lineage includes Alexey Radul and Gerald Jay Sussman's [The Art of the Propagator](https://dspace.mit.edu/entities/publication/295b4ade-7ab5-4787-b5d1-417905fe7ab0).

## Install

On Linux x86_64 or ARM64, use Bash, curl, tar, coreutils, and flock. The distribution includes Java, the compiler, and the runtime dependencies.

```bash
curl -fLO https://github.com/Semi-0/lain-runtime-clojure/releases/download/v0.1.0-alpha.1/install.sh
bash install.sh v0.1.0-alpha.1
export PATH="$HOME/.local/bin:$PATH"
lain --version
```

## Run

Save this as `hello.lain` and run `lain run hello.lain`.

```clojure
(|> (clock:make 1000)
    (event:substitute "let's all love lain")
    console:out)
```

Use `:pause`, `:resume`, and `:quit` in the same terminal. Open the two-clock example to try `:retract fast-enabled` and `:assert fast-enabled`. Each message is followed by its indented dependency line.

Continue with the [layered tutorial](tutorial.md). To install another preview version, run `lain update VERSION`.
