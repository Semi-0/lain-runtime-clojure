# Lain quickstart

Lain is an experimental coordination language built on propagators, and a slightly excessive love letter. Its intellectual lineage includes Alexey Radul and Gerald Jay Sussman's [The Art of the Propagator](https://dspace.mit.edu/entities/publication/295b4ade-7ab5-4787-b5d1-417905fe7ab0).

## Install

On Linux x86_64 or ARM64, use Bash, curl, tar, coreutils, and flock. The distribution includes Java, the compiler, and the runtime dependencies.

```bash
curl -fLO https://github.com/Semi-0/lain-lang/releases/download/v0.1.0-alpha.2/install.sh
echo 'ce0e280e372ebffb737d270e97a442f2e288286c969b8650e69946342a7b2a8b  install.sh' | sha256sum -c - &&
  bash install.sh v0.1.0-alpha.2
export PATH="$HOME/.local/bin:$PATH"
lain --version
lain help
```

## Run

Save this as `hello.lain` and run `lain run hello.lain`.

```clojure
(-> (time:forever)
    (console:echo "let's all love lain"))
```

`time:forever` is another name for `time:in` and produces one tick per second
by default. The arrow connects that
input to the console endpoint. Each tick triggers one emission of the greeting.

Use `(session:pause)`, `(session:resume)`, and `(session:quit)` in the same terminal.
Open the two-clock example to try `(session:retract 'fast-enabled)` and
`(session:assert 'fast-enabled)`. Each message is followed by its indented
dependency line. An unnamed clock gets its own active premise. Run
`(session:retract 'clock-1-enabled)` to stop that clock independently.

Use `lain version` or `lain --version` to print the version.
Use `lain help`, `lain -h` or `lain --help` to see the commands and options.
Enter `(session:help)` at the live prompt to list session controls.

Continue with the [layered tutorial](tutorial.md). To install another preview version, run `lain update VERSION`.

## Interactive REPL

Run `lain` from your project directory to enter Lain forms in a live session.
It loads the directory's `lain.edn` when present. To load a program before
opening the prompt, use `lain repl FILE`.

```text
$ lain
lain> (define room 18)
lain> (+ room 2)
20
lain> (session:quit)
```

You can split a form across lines. An expression displays its current value,
or `<pending>` when its cell is waiting for information. `(session:help)` lists session
controls. `(session:restart)` starts a fresh session using the same project setup.
These are Lain effect operators. In `lain run FILE`, the runtime accepts the same
forms and prints console effects and control replies.

## Maintainer verification

Build an archive with `release/build.sh VERSION /absolute/path/to/jre`, using
the same pinned Temurin archive as the Preview archives workflow. Arrange the
previous and candidate archives and checksums under separate version
directories, then run `release/install-test.nix` with a pinned Nixpkgs package
set and the release asset directory. Run the VM on each supported architecture
before publishing the tested assets.

## Source imports

Use the same file with `lain run FILE` for explicit output or
`lain repl FILE` to continue with interactive results. To load a package
in an empty REPL, enter the same expression as in a file.

| Expression | Adds to this session |
| --- | --- |
| `(load-lain "math.lain")` | Lain definitions from a file relative to the entry directory |
| `(load-lain "lain:world")` | Immutable snapshots, actions, observations and situations |
| `(load-lain "lain:ddb")` | World and dependency-directed search over candidate networks or finite values |
| `(load-lain "lain:ttms")` | Versioned inputs, triggered state transitions and network messages |
| `(load-lain "lain:reflection")` | `network:once`, `neighbors` and `node-info` |

The terminal already provides the console, clocks, combinators and tracer.
In a bare REPL the entry directory is the current directory. Each bundled
package installs once per session. A new process starts with a new session.
Local projects can still add trusted Clojure extensions and JARs in
`lain.edn`. Read the manifest and any imported code before running a project.
