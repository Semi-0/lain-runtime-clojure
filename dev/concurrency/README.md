# Concurrent publication and isolated DDB workers

**Research result.** Keep the alpha.3 solver. Two pure writers can safely compete to publish an immutable snapshot in the fixture below. Splitting a finite search across two workers changes the visible unsatisfiable trace and adds work. Neither experiment changes the shipped runner.

## Reproduce

On Linux ARM64, set `package` to an unpacked v0.1.0-alpha.3 archive. Use two available CPUs. The commands below use the original affinity. The runner checks the version and runtime commit and uses the installed JRE and classpath, with no sibling checkouts.

```bash
logs=$(mktemp -d)
taskset -c 7,17 dev/concurrency/run "$package" forward > "$logs/forward.edn"
taskset -c 7,17 dev/concurrency/run "$package" reverse > "$logs/reverse.edn"
python3 dev/concurrency/report.py "$logs/forward.edn" "$logs/reverse.edn"
```

## Missed wakeup

One writer delivers x = 41. Another declares y = x + 1. Registration returns an initial activation. A deliberately broken consumer drops this activation after the write. It sees x = 41 and the new neighbor but y remains empty. This is a counterexample to dropping the task in a proposed scheduler, not a bug observed in alpha.3.

Each worker instead applies its ordinary root patch to a private snapshot, drains the returned tasks with the released runner and publishes the entire settled Net by compare-and-set. A lost race retries against the newer Net. Only pure, replayable operations are eligible. No external actions execute. The atom is the physical publication point, and the original network remains immutable.

Across two runs, all 2,000 barrier-forced races retried exactly once. Another 2,000 free races retried 348 and 2 times in the respective runs. Each final snapshot matched the sequential graph, dictionary, relationships, node identities, cells and propagator name. The controls also check reverse adjacency, duplicate declaration and write, and a conflicting output write. This verifies a single dynamic edge with two writers. Retry starvation, concurrent closure construction, effect ordering and concurrent activation within a single propagation queue remain open.

## DDB experiment

A separate test probes whether isolated immutable snapshots are a useful parallel execution boundary. Capture the ordinary evaluator input once, outside measurement. Compare three ways to solve the same closed, all-answer question.

- **Stock** runs the installed Lain search once.
- **Serial** partitions the first choice into two contiguous slices and runs both in order.
- **Parallel** sends those same two slices to a fixed two-thread pool, then concatenates their answers in declaration order.

The partitions keep the full structural relation. Each invokes the unchanged World search. No worker exports its failures or treats a local exhaustion as a global proof. The partitioner is research instrumentation only. These timings do not measure snapshot publication in the preceding race test.

Each fresh JVM uses three warmups and seven timed trials per case and mode. Mode order alternates and the second JVM starts in reverse order. The interval includes extracting the question, partitioning, worker submission and waiting where applicable, native reports and collecting answers. It excludes boot, compilation, pool creation, initial capture and validation. CPU and allocated bytes sum ThreadMXBean deltas on the caller and both workers, excluding JVM background work. MB is decimal cumulative allocation. Wall times show median and interquartile range across 14 observations.

| Question | Execution | MB | CPU ms | Wall ms [Q1, Q3] |
| --- | --- | ---: | ---: | ---: |
| Triples | Stock | 170.86 | 121.55 | 121.98 [118.45, 133.06] |
| Triples | Serial | 224.04 | 160.17 | 169.01 [163.46, 173.69] |
| Triples | Parallel | 320.42 | 249.46 | 209.70 [189.63, 215.80] |
| Unsatisfiable | Stock | 187.65 | 126.26 | 126.76 [126.27, 127.58] |
| Unsatisfiable | Serial | 260.09 | 179.41 | 185.09 [181.11, 192.39] |
| Unsatisfiable | Parallel | 373.86 | 343.15 | 200.81 [193.80, 207.63] |
| Chained hypotheses | Stock | 102.46 | 71.26 | 71.77 [68.93, 77.30] |
| Chained hypotheses | Serial | 150.50 | 103.78 | 104.51 [101.43, 111.77] |
| Chained hypotheses | Parallel | 209.42 | 189.53 | 122.11 [118.17, 127.45] |

All ordered answers matched the expected results. Each stock replay matched the original report. Parallel reports matched their sequential partition controls, and reflected application topology on the shared root remained unchanged. The triples and chained searches preserved the concatenated decision tree. For `(> b (* b c))` on 1 through 3, the split on unrelated a repeats a failure. Stock creates 10 child worlds, prunes 20 and encounters one conflict. Both partitioned versions create 11, prune 19 and encounter two conflicts. This is a visible regression even though the answer set stays empty.

Partitioning already increases cost without threads. Parallel execution then adds further allocation even at equal child counts. The benchmark does not identify the cause of the latter increase. A follow-up should compare a one-thread executor to direct execution, profile worker allocations and check dynamic binding differences before changing the scheduler.
