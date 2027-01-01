# Remembering a temporal exclusion in alpha.3

This is a fixed, pure, one-input experiment. Two Lain hypotheses return the flag or its inverse. Each eight-step replay starts with an empty local history. Only `ttms:send` to that flag is allowed after the declarations. The experiment calls the released solver for every evaluation and supplies only previously established failures. It never caches a winner.

The experiment coalesces consecutive observed integer revisions of equivalent exclusions into inclusive ranges. Revisions 1–2 and 5–6 held true, while 3–4 held false. At revision 5, the old exclusion for the inverse was applicable again. The solver pruned it before constructing the child world. The proof in the live report had revision 5. The old observation at revision 1 was unchanged. Each update records signed differences of the active set using source identity, reading and decision literals. This is a local differential view. No TTMS history is deleted, and the interval count alone says nothing about total retained heap.

The comparison checks the ordered answers, status, winner, premises, full public conflicts and evidence, decision paths, and reflected identities, status and neighbor counts of flag, ready and report. It also checks stale duplicate delivery and a conflicting value at the same revision. The latter discards the reuse state. On a hit, one conflict becomes a prune and one child world is avoided. This intentionally changes the visible tree labels and work counters.

## Replay

From the repository root, point P at an unpacked Linux alpha.3 installation.

```bash
export P="$HOME/.local/share/lain/versions/v0.1.0-alpha.3"
bash dev/temporal/run.sh forward
bash dev/temporal/run.sh reverse
```

Each JVM runs three warmup pairs and five measured pairs. The first line contains answers, child count, prune count, current time, proof hits and run count for each observation. Costs cover all eight live submissions and reflective samples from a fresh copy of the preloaded session, excluding startup and validation. Units are calling-thread decimal MB allocated, thread CPU ms and elapsed ms.

## Limits

The fixed fixture supplies the purity and dependency guarantee. In particular, dropping the source transcript from the scope key is sound only under this controlled input protocol. Other captured inputs, changed source, effects and time-aware implementations require separate validation. For simultaneous writers a stable progress frontier and a policy for historical reads would be needed before discarding old evidence. The test hook temporarily rebinds the evaluator process-wide, so run this only in a dedicated JVM. The experiment is restricted to this fixture.

## Observations

Linux ARM64 with the packaged Java 17 runtime on CPU pair 5,15. The medians below use the same eight-step workload.

| Order | Allocated MB, stock → reuse | CPU ms, stock → reuse | Elapsed ms, stock → reuse |
|---|---:|---:|---:|
| Stock first | 652.49 → 629.72 | 482.48 → 459.30 | 490.67 → 470.44 |
| Reuse first | 652.83 → 630.13 | 475.90 → 435.36 | 488.11 → 451.40 |
| Pooled | 652.64 → 629.94 | 479.59 → 452.53 | 490.56 → 468.53 |

All ten measured pairs passed the assertions. Allocation fell 3.5%. CPU fell 5.6% by pooled medians, but individual timings overlapped. These results concern this particular workload and include the cost of recording the intervals and deltas.
