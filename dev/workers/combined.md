# Combining structural inference, hard exclusion and a learned preference

This experiment extends [cell-local backtracking](hard.md). The question
is whether structural exclusions can prevent expensive World creation
and whether softer preferences help with the choices that survive.

## What runs

All arms use two worker threads and the same prepared immutable root.
A search seeks one valid witness per partition or the appropriate missing
answer status. It never uses the reference answers to choose a candidate.

| Arm | Decision rule |
|---|---|
| relay | Existing concurrent DDB with its original upstream reasoning |
| hard | Previous contextual exclusion and upstream exhaustion |
| structural | Hard plus the existing Lain `ddb:regress` structural exclusions |
| combined | Structural plus local Bayesian ranking |

The [choice cells](hard.clj) retain every option. For structural and combined,
the harness calls the installed upstream regression once per query inside
the timer. The resulting immutable, question-wide structural facts are
delivered to the corresponding cells during initialization through merge.
If the compiler cannot describe a relation, regression contributes nothing.
The relay baseline computes its own regression within each partition. This
difference in reuse is part of the end-to-end comparison.

Merge adds hard exclusions for witnessed failures. In combined, each new
contextual rejection at the receiving choice also charges a fractional
loss of 1/k, where k includes that decision and its supporting choices.
A repeated identical exclusion adds no further loss. Structural impossibility
does not count as a sampled failure. Each successful assignment rewards
its participants. Success terminates the first-answer search, so this run
does not measure reuse of success across questions.

Strongest orders candidates by (1 + wins) / (2 + wins + losses), breaking
ties by declaration order. It skips any candidate with a matching structural
or learned exclusion. Scores generalize across contexts within a cell while
hard exclusions require their actual premises. Each exhausted cell resolves
one witness per alternative and directs the result to the latest contributing
ancestor. Empty support means unsatisfiable for closed families and pending
for open families. No learned table or score is exchanged between partitions.
The runner remains unaware of the ranking rule.

The standalone checks exercise duplicate rejections, context changes,
reward-only selection, structural exclusion, and a high score failing to
override proof. Warmup replays the cell arms serially with the DDB evaluator
disabled and checks the answers, statuses and search counters. Every run
checks the preserved application topology and validates each partition's
witness against the exhaustive reference. These are JVM benchmark handlers
on real cells. Production sources are unchanged.

## Workloads

The fixed batch includes all seven [previous fixtures](hard.md), plus
B = B × C on 1..3 (partial), ordered Pythagorean triples on 1..5, the
arithmetic hypothetical chain with four choices per family, the impossible
B > B × C on 1..3 and a diagnostic called credit. Partial here is the
earlier partial-pruning fixture. Missing information is tested separately
in the staged suite. Fixed questions use four partitions and a cutoff of
512 activations for cell runs, with any pause treated as a failed test.

Credit gives the posterior a reason to reorder choices after B changes.

```lain
(domain a (range 1 2))
(domain b (range 1 4))
(domain c (range 1 3))

(require (> (+ b c) 3))

(define goal
  (= (+ (* 0 a) (* (- c 1) (- c 2)))
     (* 2 (- b 1))))

(ddb:solve-all goal)
(ddb:close goal)
```

With B = 1, the first two C values fail the two-variable requirement.
C = 3 fails the other check, which also involves A. Its smaller loss
makes it the first choice at B = 2. That choice succeeds. This targeted
fixture tests whether scoring affects behavior. It cannot establish how
frequently that pattern occurs.

The [staged driver](stages.clj) also replays the 13 hypothetical-computation
cases. It submits their original Lain expressions in order, inlining the
agent proposal files at their load sites. It checks full reference reports
against cases.edn. Receipt is the documented historical exception. The
older fixture expects three pending projections. The current runtime selects
relay, which takes five minutes and uses three energy units. The harness
accepts only that specific correction or the original expectation.

Of 28 stages, two await initial proposals and have no question to time.
Each timed search starts from the pre-evaluation snapshot for that stage.
It rebuilds its cells, scores and exclusions. These are cold search tests
on evolving inputs, not evidence for incremental reuse. With two splittable
axes, relay runs its usual two waves of four partitions. For small domains
with one splittable axis, each first-axis alternative is a separate task
on the same runner, using ordinary DDB without handoff. Singleton partitions
leave no room for candidate ordering. A pending leaf terminates the local
cell path. Cases with both a pending and later valid alternative in the
same partition would need additional handling. Arbitrary live retractions,
unbounded recursion and asynchronous commits remain untested.

## Reproduce

Use the [guarded environment](scaling.md), Java 21, the infrastructure
branch at ca49cd1 and the hypothetical-computation checkout of Semi-0/lain-lang
at 9b725285671ef21a1883b6e22e319c8d46e28b5f. Run one job at a time.
Inspect each watchdog summary before the next job.

```bash
export INFRA=/path/to/lain-infrastructure
H=/path/to/lain-lang/research/hypothetical-computation
bash dev/workers/scale.sh 1 batch combined forward > batch-forward.edn
bash dev/workers/scale.sh 1 batch combined reverse > batch-reverse.edn
python3 dev/workers/combine-report.py batch-forward.edn batch-reverse.edn
bash dev/workers/scale.sh 1 suite stages forward "$H" > suite-forward.edn
bash dev/workers/scale.sh 1 suite stages reverse "$H" > suite-reverse.edn
python3 dev/workers/combine-report.py suite-forward.edn suite-reverse.edn
```

Each JVM runs a warmup per arm and interleaves subsequent rounds in
alternating order. The second JVM reverses arm order and the fixed fixture
order. Stages retain source order. Medians use eight samples for fixed cases
and four for stages. Relation indicates availability of upstream inference.
Tells counts committed World updates. Wall includes worker graph setup,
regression, message handling and evaluation. Thread CPU and cumulative
decimal MB include caller and both workers. Source loading, compilation,
relation construction, reference generation and validation are outside
timing. The cell arms use JVM research handlers and a smaller trace than
the Lain DDB continuations. Compare hard with structural to isolate upstream
pruning and structural with combined to isolate the preference rule.

## Findings

All 800 reported timed searches passed, covering 12 fixed problems and 26
searchable stages. Maximum job peak was 675.1 MiB with no host swap-out
during these four final jobs. An earlier exploratory run observed 20.4 MiB
of host swap-out. The JVM was in a swap-disabled 3 GiB cgroup throughout.

The figures below sum per-question medians, weighting each question once.
They are descriptive totals, not the duration of a single run.

| Suite | Arm | Tells | Wall ms | CPU ms | Allocated MB |
|---|---|---:|---:|---:|---:|
| Fixed | Relay | 223 | 1617.75 | 2953.09 | 4458.25 |
| Fixed | Hard | 531 | 436.27 | 626.97 | 508.20 |
| Fixed | Structural | 227 | 239.52 | 301.21 | 300.86 |
| Fixed | Combined | 223 | 246.19 | 305.14 | 300.28 |
| Staged | Relay | 182 | 2485.12 | 4311.22 | 6290.37 |
| Staged | Hard | 201 | 453.55 | 718.20 | 767.40 |
| Staged | Structural | 183 | 432.48 | 672.46 | 763.73 |
| Staged | Combined | 183 | 440.05 | 677.34 | 764.32 |

Structural inference did most of the useful work. On chain it reduced
85 tells to four. On partial it saved none and more than doubled elapsed
time relative to hard. The preference rule changed tells only on the credit
diagnostic, from 36 to 32. Its time range overlaps the control. None of the
other 37 comparisons demonstrates a reduction in search from adding bias.
A single default-on recommendation would be premature. The new cell
architecture differs from relay in continuation, diagnostic and partition
costs, so this is not a measurement of a drop-in production speedup.

## Fixed cases

```text
case relation mode tells wall_ms[min,max] cpu_ms MB
opposed 1 relay 12 175.12[148.13,249.80] 315.16 454.54
opposed 1 hard 40 30.33[23.95,53.40] 42.14 28.77
opposed 1 structural 12 32.96[28.69,58.07] 38.05 48.8
opposed 1 combined 12 34.88[29.41,46.05] 38.04 48.92
functions 1 relay 14 162.72[154.16,179.60] 304.72 451.26
functions 1 hard 40 61.79[57.42,73.17] 99.32 86.41
functions 1 structural 14 27.70[25.18,37.67] 41.57 40.81
functions 1 combined 14 29.45[26.26,40.96] 43.51 40.94
impossible 1 relay 8 106.75[103.49,110.24] 202.0 311.12
impossible 1 hard 16 8.33[5.95,9.68] 8.95 4.96
impossible 1 structural 8 10.46[9.28,10.92] 10.15 11.64
impossible 1 combined 8 10.70[10.07,12.09] 10.47 11.64
same 0 relay 48 164.33[160.29,170.89] 306.9 473.58
same 0 hard 48 26.49[25.02,31.28] 38.0 27.06
same 0 structural 48 28.15[23.74,33.42] 38.27 27.06
same 0 combined 48 30.46[26.68,33.41] 40.79 28.16
flip 0 relay 30 125.41[123.50,130.14] 236.82 364.05
flip 0 hard 30 17.56[16.80,20.02] 23.93 16.46
flip 0 structural 30 15.54[8.36,19.36] 22.33 16.46
flip 0 combined 30 18.58[16.27,21.83] 23.73 17.02
mixed 0 relay 44 167.26[162.21,171.69] 312.55 486.87
mixed 0 hard 48 32.97[27.03,36.65] 47.14 41.42
mixed 0 structural 48 29.66[24.61,35.41] 44.78 41.42
mixed 0 combined 48 31.46[29.62,34.28] 46.22 42.56
jump 1 relay 0 73.38[68.23,77.94] 136.33 212.7
jump 1 hard 32 17.04[10.40,20.76] 20.43 12.49
jump 1 structural 0 8.07[7.18,8.33] 7.92 11.77
jump 1 combined 0 7.94[7.13,9.05] 7.7 11.77
partial 1 relay 12 103.05[97.84,104.83] 195.95 304.85
partial 1 hard 12 5.64[3.72,6.15] 6.58 3.84
partial 1 structural 12 13.34[12.68,15.87] 14.08 16.22
partial 1 combined 12 13.58[12.35,17.91] 14.61 16.29
triples 1 relay 5 106.66[103.90,126.72] 200.32 312.19
triples 1 hard 116 69.84[68.80,71.69] 87.31 60.99
triples 1 structural 5 13.99[13.30,16.81] 14.35 19.13
triples 1 combined 5 13.94[13.51,14.21] 14.31 19.15
chain 1 relay 4 103.99[93.70,107.53] 185.76 283.77
chain 1 hard 85 125.32[113.79,132.86] 198.23 182.97
chain 1 structural 4 16.46[15.44,25.25] 17.57 21.35
chain 1 combined 4 15.90[15.37,24.43] 17.35 21.37
unsat 1 relay 13 161.81[153.13,182.89] 256.98 391.33
unsat 1 hard 28 15.37[9.93,20.47] 18.95 12.76
unsat 1 structural 10 16.06[13.35,20.27] 15.33 16.13
unsat 1 combined 10 14.82[13.07,17.33] 15.35 16.16
credit 0 relay 33 167.27[135.62,312.00] 299.6 411.99
credit 0 hard 36 25.59[20.50,37.47] 35.99 30.07
credit 0 structural 36 27.13[21.75,37.09] 36.81 30.07
credit 0 combined 32 24.48[20.89,35.47] 33.06 26.3
```

## Staged cases

```text
case relation mode tells wall_ms[min,max] cpu_ms MB
arithmetic-start 1 relay 4 206.59[175.04,232.30] 349.3 263.57
arithmetic-start 1 hard 16 40.83[33.03,48.92] 65.03 33.71
arithmetic-start 1 structural 4 23.82[20.65,35.44] 27.93 19.69
arithmetic-start 1 combined 4 24.67[20.07,32.91] 28.18 19.72
partial-proposals 0 relay 3 98.16[87.23,102.65] 131.4 158.77
partial-proposals 0 hard 3 6.31[5.49,6.71] 8.67 5.93
partial-proposals 0 structural 3 6.09[5.54,6.53] 8.33 5.93
partial-proposals 0 combined 3 6.38[6.04,6.91] 8.49 5.93
partial-reading 0 relay 3 87.97[78.82,95.10] 118.13 156.22
partial-reading 0 hard 3 5.79[5.36,6.62] 8.26 6.16
partial-reading 0 structural 3 5.86[5.45,6.02] 8.15 6.16
partial-reading 0 combined 3 5.63[5.43,6.07] 7.95 6.17
clearance-start 0 relay 2 42.65[40.49,50.42] 81.05 107.85
clearance-start 0 hard 2 3.74[3.27,3.99] 6.36 4.09
clearance-start 0 structural 2 3.44[3.35,4.18] 5.95 4.09
clearance-start 0 combined 2 3.65[3.37,4.12] 6.12 4.09
clearance-cleared 0 relay 2 42.30[39.43,56.91] 76.86 105.39
clearance-cleared 0 hard 2 3.51[3.00,4.17] 5.62 4.13
clearance-cleared 0 structural 2 3.42[2.94,4.37] 5.93 4.13
clearance-cleared 0 combined 2 3.64[2.85,4.40] 6.21 4.13
clearance-conflict 0 relay 2 42.57[41.98,46.97] 82.11 110.2
clearance-conflict 0 hard 2 3.97[3.28,4.21] 6.12 4.31
clearance-conflict 0 structural 2 3.50[3.12,4.06] 5.52 4.32
clearance-conflict 0 combined 2 3.38[2.76,3.71] 5.74 4.31
repeated-start 1 relay 7 117.84[115.22,121.48] 219.42 314.44
repeated-start 1 hard 8 15.51[14.51,18.97] 26.08 23.06
repeated-start 1 structural 7 23.97[23.67,24.81] 31.97 33.85
repeated-start 1 combined 7 23.58[22.75,25.64] 31.76 33.87
repeated-append 1 relay 7 117.83[112.72,124.23] 211.88 326.42
repeated-append 1 hard 12 21.53[21.04,22.35] 35.35 34.52
repeated-append 1 structural 7 23.16[21.83,24.87] 30.42 34.08
repeated-append 1 combined 7 22.26[21.41,23.62] 29.88 34.1
recursive-start 0 relay 4 85.63[79.89,86.24] 145.23 224.71
recursive-start 0 hard 4 18.86[18.27,19.18] 22.37 26.77
recursive-start 0 structural 4 18.60[18.34,21.43] 21.79 26.77
recursive-start 0 combined 4 18.62[18.42,19.02] 21.84 26.79
recursive-short-trip 0 relay 4 95.70[89.61,98.55] 161.11 243.19
recursive-short-trip 0 hard 4 27.20[26.28,31.96] 33.12 40.74
recursive-short-trip 0 structural 4 26.94[26.19,28.65] 32.6 40.74
recursive-short-trip 0 combined 4 27.79[25.58,30.56] 33.19 40.76
delivery-start 0 relay 15 116.87[115.93,118.65] 211.05 312.66
delivery-start 0 hard 15 20.97[20.13,26.37] 33.99 30.19
delivery-start 0 structural 15 20.15[19.92,20.37] 32.23 30.19
delivery-start 0 combined 15 20.56[19.84,21.47] 32.95 30.25
delivery-telemetry 0 relay 16 115.77[113.54,116.77] 215.89 327.84
delivery-telemetry 0 hard 16 21.60[20.85,23.84] 36.81 34.86
delivery-telemetry 0 structural 16 20.58[16.78,21.26] 35.3 34.85
delivery-telemetry 0 combined 16 20.82[18.21,26.81] 36.2 34.93
delivery-payload 0 relay 11 112.17[109.99,115.95] 187.57 291.69
delivery-payload 0 hard 12 18.05[15.21,19.14] 27.08 26.14
delivery-payload 0 structural 12 19.20[18.82,20.10] 27.99 26.13
delivery-payload 0 combined 12 18.18[17.57,18.80] 26.93 26.16
dispatch-start 0 relay 8 92.04[89.53,93.53] 166.2 260.27
dispatch-start 0 hard 8 12.96[12.41,13.50] 19.3 20.4
dispatch-start 0 structural 8 12.81[12.48,13.71] 19.27 20.39
dispatch-start 0 combined 8 12.86[12.64,13.37] 19.23 20.42
dispatch-second-reading 0 relay 8 97.94[96.65,101.30] 180.69 284.0
dispatch-second-reading 0 hard 8 21.37[20.29,23.05] 32.0 39.42
dispatch-second-reading 0 structural 8 20.72[19.69,21.42] 31.91 39.42
dispatch-second-reading 0 combined 8 23.19[19.62,26.58] 32.92 39.44
nested-start 0 relay 14 101.75[98.26,105.20] 188.92 298.38
nested-start 0 hard 14 16.03[15.23,16.16] 26.89 27.17
nested-start 0 structural 14 15.47[14.70,19.28] 26.24 27.17
nested-start 0 combined 14 15.49[14.36,15.58] 25.68 27.24
nested-retry 0 relay 15 107.04[106.77,109.56] 195.14 308.72
nested-retry 0 hard 15 20.80[18.73,23.45] 30.36 32.9
nested-retry 0 structural 15 19.84[18.63,28.17] 30.41 32.9
nested-retry 0 combined 15 20.28[19.13,22.59] 30.56 32.99
shared-start 0 relay 2 38.96[34.60,41.26] 70.77 114.07
shared-start 0 hard 2 4.49[3.84,4.61] 7.39 8.46
shared-start 0 structural 2 4.71[4.31,5.04] 7.42 8.45
shared-start 0 combined 2 4.63[4.25,4.85] 7.73 8.46
independent-start 0 relay 8 88.11[81.39,90.18] 163.18 262.41
independent-start 0 hard 8 12.36[11.49,16.03] 18.55 17.6
independent-start 0 structural 8 11.21[10.53,12.63] 17.54 17.6
independent-start 0 combined 8 10.59[9.62,12.10] 17.21 17.62
collaboration-proposals 0 relay 8 104.35[96.46,108.02] 193.48 303.41
collaboration-proposals 0 hard 8 26.06[23.98,29.36] 44.64 57.96
collaboration-proposals 0 structural 8 22.89[21.79,24.24] 43.27 57.96
collaboration-proposals 0 combined 8 24.64[23.01,28.93] 44.93 57.96
collaboration-delay 0 relay 8 106.76[104.88,108.05] 195.01 304.4
collaboration-delay 0 hard 8 26.02[25.40,26.38] 45.34 59.57
collaboration-delay 0 structural 8 25.46[24.92,25.74] 45.29 59.57
collaboration-delay 0 combined 8 27.87[24.50,30.51] 45.31 59.59
collaboration-new-agent 0 relay 12 116.06[113.86,119.38] 220.04 342.97
collaboration-new-agent 0 hard 12 35.63[32.91,37.59] 59.78 77.41
collaboration-new-agent 0 structural 12 33.63[32.94,37.32] 59.68 77.41
collaboration-new-agent 0 combined 12 33.36[31.13,33.91] 59.86 77.45
collaboration-travel-budget 0 relay 10 120.51[116.61,122.36] 220.9 346.1
collaboration-travel-budget 0 hard 10 38.65[36.43,38.98] 70.58 92.26
collaboration-travel-budget 0 structural 10 37.96[37.50,38.86] 69.86 92.27
collaboration-travel-budget 0 combined 10 38.72[38.10,44.39] 70.53 92.28
manifest-start 0 relay 3 76.62[69.10,78.36] 111.04 179.27
manifest-start 0 hard 3 10.52[10.50,11.25] 18.23 24.72
manifest-start 0 structural 3 10.56[10.05,10.96] 18.36 24.73
manifest-start 0 combined 3 10.55[10.13,10.92] 18.37 24.73
manifest-tail 0 relay 3 78.05[72.31,79.92] 111.89 179.96
manifest-tail 0 hard 3 12.06[11.92,22.09] 20.36 25.97
manifest-tail 0 structural 3 12.05[11.65,22.20] 20.18 25.97
manifest-tail 0 combined 3 12.21[12.11,21.78] 20.63 25.97
receipt-start 0 relay 3 74.88[68.51,88.74] 102.96 163.46
receipt-start 0 hard 3 8.73[6.63,19.82] 9.92 8.95
receipt-start 0 structural 3 6.44[6.15,7.26] 8.92 8.96
receipt-start 0 combined 3 6.50[6.44,7.71] 8.94 8.96
```
