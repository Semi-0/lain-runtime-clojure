# Updating Bayesian choice order during propagation

Does sharing one unit of blame across a nogood help, and does it matter when
a worker updates its ranking? This is a research-only extension to the
[two-wave experiment](ranking.md). The executable probe is in [online.clj](online.clj).
The runtime and Lain solver sources are unchanged.

## What changes during a solve

The two threads execute four partitions. Each active worker starts from
an immutable world. In the merge arms the benchmark marks the empty output cell of each fresh
continuation application with its prior state while keeping its strongest
value empty. The solver publishes its usual Lain step result there.
The cell-merge handler combines that incoming state with the prior evidence. An increase in the length
of the nogood vector or the answers vector triggers a local posterior update.
A prune or pending observation contributes nothing. Counters are immutable
fields on the continuation state. A worker binds its initial history and
seed while executing that partition. No shared writable posterior exists.

For each choice and candidate, draw a score from Beta(1 + wins, 1 + losses).
An answer gives each participant one win. A conflict with k decision literals
charges each participant either one loss or 1/k loss. This fractional count
is a heuristic assumption about responsibility. A logical proof still excludes
exactly its original conjunction, irrespective of how we score it.

After each local observation the live arms sample a new order for untried
alternatives on the stack and for future domain entries. They preserve the
assignment, the parent situation and the candidate multiset. The first wave
begins in declaration order. The second wave also samples at handoff using
the first wave's named reports. Both receiving workers consume the original
result cells. Local draws do not travel over these cells. A worker cannot see
its sibling's intermediate learning while that sibling is still executing.

## Where does selection happen?

The experimental merge handler produces a Posterior containing the new state,
the score table and a deterministic seed. The strongest handler projects this
into the ordinary continuation state with ordered choices. The existing Lain
proposal still picks the first available value and performs the proof check.
Reading the same posterior again reuses its seed and revision. It cannot change
the ranking by consuming a global random stream. The probe tests repeated
projection and checks the revision returned from every marked cell.

These handlers intercept the actual infrastructure merge and strongest
functions inside an isolated benchmark JVM. Only marked application outputs
use the special behavior. The driver installs markers on fresh immutable
application plans. This is a one-publication continuation cell experiment.
It does not establish an associative merge of out-of-order messages from
several writers to one shared belief cell. Arbitrary constraint cells and
the meaning of their strongest values are unchanged.

## Controls

The existing relay, random, individual, conditional and repair arms run
alongside eight variants. The new sampler uses independent gamma draws with
shape at least one, allowing noninteger losses. Its seed stream differs from
the integer-only sampler in individual. Compare full with fractional, and
live-full with live-frac, to isolate the penalty change.

| Arm | Handoff | After each local observation |
| --- | --- | --- |
| full | Full penalty | Keep order |
| fractional | Split penalty | Keep order |
| shuffle | Uniform prior | Resample with uniform prior |
| live-full | Full penalty | Update and resample with full penalty |
| live-frac | Split penalty | Update and resample with split penalty |
| merge-shuffle | Uniform prior | Merge evidence, strongest ignores scores |
| merge-full | Full penalty | Merge full losses, strongest selects order |
| merge-frac | Split penalty | Merge split losses, strongest selects order |

The live and shuffle controls update the same scores immediately after the
continuation returns. The report script checks per-seed agreement on child
counts, recoveries, pruning, proof deliveries and second-wave counts with
the corresponding merge arms.

The shuffle control pays for local bookkeeping but ignores the scores when
drawing. In a single list of untried alternatives, a failure penalizes the
candidate just removed. It cannot change the relative scores of unseen
candidates. In that case resampling alone can improve an unfavorable initial
order. A benefit over fixed order alone does not demonstrate useful local
learning. Live versus handoff also changes how much evidence wave one sends.

## Workloads and checks

Use the [previous fixtures](ranking.md) with the same stopping rules. Same
and flip each have 2 × 2 × N options, with one answer per partition. Mixed
uses the following two tests with A and B in 1..2 and C in 1..10.

```lain
(domain a (range 1 2))
(domain b (range 1 2))
(domain c (range 1 10))

(require (> c 2))

(define goal
  (= (* (* (- c 1) (- c 2)) (- c 10))
     (* 0 (+ a b))))

(ddb:solve-all goal)
(ddb:close goal)
```

The reference enumerates all four answers. Timed workers stop at the first
local answer. The separate requirement rules out 1 and 2, yielding unary
proofs. The other failures retain three literals. For the arithmetic triples,
chained hypothetical procedures and impossible question all three domains
have N choices each and workers enumerate every answer.

Each batch checks an exact serial replay in warmup. Every measured run
checks terminal statuses, expected answer multiplicities, that no learned
proof excludes a valid answer, and unchanged original application topology.
The online probe checks candidate multiplicities and a revision counter
against the number of local recoveries plus answers. These checks cover
the fixed closed questions here. They do not establish safety for mutable
requirements or arbitrary effects.

## Reproduce

Use the [same guarded environment](scaling.md), Java 21 and the historical
policy commits in policies.sh. From the runtime repo, run one pair at a time
and inspect the resource logs before increasing the size.

```bash
export INFRA=/path/to/lain-infrastructure
n=10
problem=mixed
bash dev/workers/policies.sh scale "$n" "$problem" online forward > forward.edn &&
bash dev/workers/policies.sh scale "$n" "$problem" online reverse > reverse.edn &&
python3 dev/workers/report.py --online forward.edn reverse.edn
```

Two JVMs each run a warmup then four measured rounds with alternating arm
order. Tables show medians across eight observations. A fractional median
is the mean of the two central counts. Tells count child situations created
by world updates, excluding the root and branches pruned before publication.
Wave2 gives second-wave tells and their range. CPU sums caller and both
worker threads. MB is decimal cumulative allocation on those threads. The
timed interval includes partitioning, messages, ranking and search. It excludes
compilation, reference preparation, serial replay and final answer checks.

## Findings

For the mixed case the relay warmup yielded four singleton conflicts and
28 three-literal conflicts. Median child counts fell from 44 for relay to
30.5 for the previous individual policy, 28 for merge-shuffle, 21.5 for
merge-full and 22.5 for merge-frac. Splitting blame did not beat the matched
full penalty on this fixture. On the repeated winner the two merge policies
were close. Both lost to ordinary relay when the winner flipped.

The first wave of the three local merge variants starts with no history.
After each failure the only changing coordinate is C, and the rejected C is
already removed from the current frame. Resampling the untried values accounts
for the initial search change. The second wave can then exploit first-wave
history. These tests do not isolate a benefit from local Bayesian updates
alone. They also do not test information exchange during concurrent execution
of siblings, or replacing logical pruning with bias.

Keep these as experimental policies. Eight samples are insufficient to
recommend a default based on small timing differences. The architecture
question of a persistent candidate cell choosing a single supported winner
is separate from this continuation-output experiment.

All 624 measurements passed. The paired checks matched for every seed.
Maximum cgroup usage was 749.83 MiB with process swap disabled. Host-wide
swap-out reached 12.09 MiB during the final job. The JVM exited successfully
and the external zero-swap escalation check stopped the batch after that job.
No larger cases were run. Treat small timing differences as inconclusive.

### 10 mixed

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
mixed relay 44.0 20.0[20,20] 32.0 4.0 32.0 167.11 315.34 486.83
mixed random 38.0 14.0[11,19] 26.0 2.5 32.0 154.95 287.79 445.33
mixed individual 30.5 6.5[6,12] 18.5 0.0 32.0 131.09 243.08 377.27
mixed conditional 39.0 15.0[8,20] 27.0 2.0 32.0 156.95 290.11 445.24
mixed repair 44.0 20.0[20,20] 32.0 0.0 32.0 162.19 300.83 464.26
mixed full 31.0 7.0[6,8] 19.0 0.0 32.0 135.29 249.29 384.33
mixed fractional 32.0 8.0[6,12] 20.0 0.0 32.0 142.69 255.35 393.47
mixed shuffle 28.0 12.0[9,20] 16.0 1.0 15.0 145.64 249.43 384.85
mixed live-full 21.5 7.5[6,9] 9.5 0.0 15.0 123.87 210.66 328.42
mixed live-frac 22.5 8.0[6,10] 10.5 0.0 15.0 124.5 217.44 337.26
mixed merge-shuffle 28.0 12.0[9,20] 16.0 1.0 15.0 143.85 246.34 384.06
mixed merge-full 21.5 7.5[6,9] 9.5 0.0 15.0 120.8 210.97 327.85
mixed merge-frac 22.5 8.0[6,10] 10.5 0.0 15.0 122.24 211.5 336.63
```

### 10 same

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
same relay 48.0 24.0[24,24] 36.0 0.0 36.0 164.25 312.56 473.14
same random 40.5 16.5[12,23] 28.5 0.0 36.0 152.92 287.03 432.72
same individual 30.5 6.5[6,14] 18.5 0.0 36.0 132.54 245.54 370.69
same conditional 39.5 15.5[6,21] 27.5 0.0 36.0 153.41 273.17 425.28
same repair 48.0 24.0[24,24] 36.0 0.0 36.0 164.19 309.6 473.62
same full 31.0 7.0[6,9] 19.0 0.0 36.0 132.66 245.93 375.13
same fractional 34.0 10.0[6,13] 22.0 0.0 36.0 142.6 257.53 392.29
same shuffle 28.5 14.0[13,21] 16.5 0.0 17.0 144.44 247.63 372.83
same live-full 21.5 7.5[6,9] 9.5 0.0 17.0 123.28 219.2 326.05
same live-frac 22.0 7.0[6,10] 10.0 0.0 17.0 127.51 219.71 328.39
same merge-shuffle 28.5 14.0[13,21] 16.5 0.0 17.0 147.94 252.95 372.07
same merge-full 21.5 7.5[6,9] 9.5 0.0 17.0 128.84 224.38 325.4
same merge-frac 22.0 7.0[6,10] 10.0 0.0 17.0 125.72 220.59 327.87
```

### 10 flip

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
flip relay 30.0 6.0[6,6] 18.0 0.0 36.0 121.25 232.36 366.49
flip random 43.0 19.0[13,21] 31.0 0.0 36.0 147.32 276.39 448.67
flip individual 38.0 14.0[10,23] 26.0 0.0 36.0 145.39 265.55 422.38
flip conditional 37.5 13.5[11,22] 25.5 0.0 36.0 145.17 260.24 417.07
flip repair 32.0 8.0[8,8] 20.0 0.0 36.0 128.76 244.67 390.55
flip full 44.0 20.0[14,22] 32.0 0.0 36.0 154.09 282.7 455.82
flip fractional 44.5 20.5[17,22] 32.5 0.0 36.0 151.87 284.95 458.03
flip shuffle 31.5 18.0[12,23] 19.5 0.0 17.0 138.8 240.55 391.82
flip live-full 32.0 18.5[16,24] 20.0 0.0 17.0 140.41 248.8 394.33
flip live-frac 32.0 19.0[13,23] 20.0 0.0 17.0 142.76 246.28 394.71
flip merge-shuffle 31.5 18.0[12,23] 19.5 0.0 17.0 143.0 240.86 390.92
flip merge-full 32.0 18.5[16,24] 20.0 0.0 17.0 141.28 247.11 393.59
flip merge-frac 32.0 19.0[13,23] 20.0 0.0 17.0 144.3 245.15 393.84
```

### 10 chain

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
chain relay 4.0 4.0[4,4] 0.0 36.0 0.0 158.67 271.71 482.05
chain random 4.0 4.0[4,4] 0.0 36.0 0.0 157.51 271.46 482.22
chain individual 4.0 4.0[4,4] 0.0 36.0 0.0 158.19 272.2 482.44
chain conditional 4.0 4.0[4,4] 0.0 36.0 0.0 158.25 271.27 482.47
chain repair 4.0 4.0[4,4] 0.0 36.0 0.0 156.21 270.52 481.92
chain full 4.0 4.0[4,4] 0.0 36.0 0.0 157.55 272.71 482.49
chain fractional 4.0 4.0[4,4] 0.0 36.0 0.0 156.65 271.77 482.53
chain shuffle 4.0 4.0[4,4] 0.0 36.0 0.0 158.82 273.11 483.58
chain live-full 4.0 4.0[4,4] 0.0 36.0 0.0 156.0 271.4 483.56
chain live-frac 4.0 4.0[4,4] 0.0 36.0 0.0 157.95 271.61 483.7
chain merge-shuffle 4.0 4.0[4,4] 0.0 36.0 0.0 156.32 271.46 483.03
chain merge-full 4.0 4.0[4,4] 0.0 36.0 0.0 158.23 270.78 482.96
chain merge-frac 4.0 4.0[4,4] 0.0 36.0 0.0 156.06 269.79 483.03
```

### 10 triples

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
triples relay 20.0 10.0[10,10] 4.0 80.0 4.0 276.62 417.85 701.64
triples random 20.0 10.0[10,10] 4.0 80.0 4.0 273.15 417.91 701.51
triples individual 20.0 10.0[10,10] 4.0 80.0 4.0 275.18 417.91 701.57
triples conditional 20.0 10.0[10,10] 4.0 80.0 4.0 274.45 416.89 701.7
triples repair 20.0 10.0[10,10] 4.0 80.0 4.0 273.34 418.02 701.61
triples full 20.0 10.0[10,10] 4.0 80.0 4.0 275.27 416.9 701.32
triples fractional 20.0 10.0[10,10] 4.0 80.0 4.0 271.78 421.68 701.58
triples shuffle 20.0 10.0[10,10] 4.0 80.0 4.0 277.44 419.3 708.65
triples live-full 20.0 10.0[10,10] 4.0 80.0 4.0 275.29 419.68 708.34
triples live-frac 20.0 10.0[10,10] 4.0 80.0 4.0 275.52 414.88 708.5
triples merge-shuffle 20.0 10.0[10,10] 4.0 80.0 4.0 273.86 411.57 706.93
triples merge-full 20.0 10.0[10,10] 4.0 80.0 4.0 274.7 413.34 706.67
triples merge-frac 20.0 10.0[10,10] 4.0 80.0 4.0 276.74 414.13 707.0
```

### 10 unsat

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
unsat relay 124.0 55.0[55,55] 14.0 896.0 28.0 1381.4 2419.12 4658.89
unsat random 124.0 55.0[55,55] 14.0 896.0 28.0 1382.55 2415.81 4659.9
unsat individual 124.0 55.0[55,55] 14.0 896.0 28.0 1383.55 2421.05 4659.84
unsat conditional 124.0 55.0[55,55] 14.0 896.0 28.0 1379.52 2411.0 4657.7
unsat repair 124.0 55.0[55,55] 14.0 896.0 28.0 1379.02 2412.87 4658.64
unsat full 124.0 55.0[55,55] 14.0 896.0 28.0 1380.09 2415.99 4657.97
unsat fractional 124.0 55.0[55,55] 14.0 896.0 28.0 1384.96 2420.23 4658.58
unsat shuffle 124.0 55.0[55,55] 14.0 896.0 28.0 1398.0 2450.03 4723.53
unsat live-full 124.0 55.0[55,55] 14.0 896.0 28.0 1405.42 2451.09 4722.84
unsat live-frac 124.0 55.0[55,55] 14.0 896.0 28.0 1399.67 2448.96 4723.75
unsat merge-shuffle 124.0 55.0[55,55] 14.0 896.0 28.0 1389.45 2433.05 4708.7
unsat merge-full 124.0 55.0[55,55] 14.0 896.0 28.0 1392.12 2433.6 4708.13
unsat merge-frac 124.0 55.0[55,55] 14.0 896.0 28.0 1393.38 2437.65 4708.74
```
