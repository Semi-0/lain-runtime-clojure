# Does one worker's conflict history help another choose?

The [concurrent runner](README.md) runs two waves of two workers. Each worker
uses the existing World solver. At handoff, the second wave can inspect both
first-wave reports. No worker revises the other worker's live search. There is
no cross-machine transport, global cancellation or asynchronous delivery here.

The first two controls separate proof sharing from ordering. Silent ignores
the proofs. Relay accepts valid nogoods and keeps declaration order. All other
arms use relay's proof admission rules and reorder candidates once per receiving
partition. Ranking never removes an option. The worker's solver checks each
proposed solution.

- Random shuffles with a fixed seed.
- Individual samples each candidate's Bayesian success probability using
  observed answers and failure literals across contexts.
- Conditional uses only successes compatible with the fixed prefix and
  failures whose other literals the prefix already supports.
- Repair scores a one-coordinate change from a recent failed assignment
  against relevant conflicts, using the receiving partition's fixed prefix.

## Can useful experience transfer?

Use a 2 × 2 × N domain with a single correct C for each (A, B). Waves fix A
and workers within each wave fix B. The following is the generated body for
the flip case at N = 10. The opaque network deliberately exercises World
search. The benchmark asserts that no finite structural relation was built.

```lain
(domain a (range 1 2))
(domain b (range 1 2))
(domain c (range 1 10))

(define test-value
  (network [x y z]
    (= z (+ (* 0 y) (- 10 (* (- x 1) 9)))))

(define goal (test-value a b c))
```

With multiplier 9, C must be 10 in wave one and 1 in wave two. With
multiplier 0, C must always be 10. Both A and B occur in the computation.
The accepted facts from a different A cannot by themselves exclude a C in
wave two. The individual policy can still prefer a previously successful C.
The conditional policy has no matching prior A and samples from its prior.
The first and last positions intentionally stress order sensitivity.

The harness first verifies all four answers through ordinary exhaustive DDB.
During measurement it sets the existing evaluator's all-answer flag to false
per partition. Each worker must return satisfied and the four answers together
must match the oracle. This measures time to finish all four local searches.
For comparison we also run unchanged [all-answer problems](scaling.md) with
three N-way domains where the upstream relation is available.

## Reproduce

Use the [guarded environment](scaling.md) with a full Git checkout containing
the three policy commits pinned in policies.sh. Choose N and case from the
results below. Run one job at a time and inspect the watchdog summary before
increasing N.

```bash
export INFRA=/path/to/lain-infrastructure
n=10
case_name=same
bash dev/workers/policies.sh scale "$n" "$case_name" rank forward > forward.edn &&
bash dev/workers/policies.sh scale "$n" "$case_name" rank reverse > reverse.edn &&
python3 dev/workers/report.py --rank forward.edn reverse.edn
```

Two JVMs each run a warmup with exact serial replay and four measured rounds
per arm. The order alternates and reverses between processes. Each run checks
the answer multiset, terminal statuses, proof compatibility with valid answers
and unchanged root application topology. Compilation and reference preparation
are excluded. Execution includes both waves, partition setup, delivery and
ranking. CPU and allocated bytes count the caller and two workers.

## Results

Medians over eight runs. Tells count World updates. Wave2 includes the range
of updates in the second wave. Deliveries count proof admissions, which can
include valid but irrelevant facts. MB measures cumulative allocation.

### 10-same

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
same silent 48.0 24.0[24,24] 36.0 0.0 0.0 160.37 304.41 471.18
same relay 48.0 24.0[24,24] 36.0 0.0 36.0 163.67 307.26 476.24
same random 40.5 16.5[12,23] 28.5 0.0 36.0 150.36 280.35 435.32
same individual 30.5 6.5[6,14] 18.5 0.0 36.0 129.61 245.23 371.97
same conditional 39.5 15.5[6,21] 27.5 0.0 36.0 155.32 280.62 426.76
same repair 48.0 24.0[24,24] 36.0 0.0 36.0 163.16 309.18 476.65
```

### 10-flip

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
flip silent 30.0 6.0[6,6] 18.0 0.0 0.0 128.34 243.11 364.43
flip relay 30.0 6.0[6,6] 18.0 0.0 36.0 130.76 246.16 365.04
flip random 43.0 19.0[13,21] 31.0 0.0 36.0 155.65 295.72 446.03
flip individual 38.0 14.0[10,23] 26.0 0.0 36.0 155.69 285.5 420.83
flip conditional 37.5 13.5[11,22] 25.5 0.0 36.0 158.34 279.88 415.42
flip repair 32.0 8.0[8,8] 20.0 0.0 36.0 137.04 256.87 389.1
```

### 15-same

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
same silent 68.0 34.0[34,34] 56.0 0.0 0.0 202.68 379.61 580.54
same relay 68.0 34.0[34,34] 56.0 0.0 56.0 205.69 384.54 592.58
same random 50.5 16.5[15,27] 38.5 0.0 56.0 185.48 317.25 490.24
same individual 40.5 6.5[6,15] 28.5 0.0 56.0 152.27 281.42 427.78
same conditional 51.0 17.0[7,25] 39.0 0.0 56.0 175.93 322.53 492.53
same repair 68.0 34.0[34,34] 56.0 0.0 56.0 204.55 382.02 593.43
```

### 15-flip

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
flip silent 40.0 6.0[6,6] 28.0 0.0 0.0 140.04 264.09 418.62
flip relay 40.0 6.0[6,6] 28.0 0.0 56.0 138.76 264.52 419.83
flip random 59.0 25.0[19,27] 47.0 0.0 56.0 179.51 335.55 539.09
flip individual 50.5 16.5[12,28] 38.5 0.0 56.0 174.47 320.99 491.54
flip conditional 51.5 17.5[15,30] 39.5 0.0 56.0 181.13 316.66 496.9
flip repair 42.0 8.0[8,8] 30.0 0.0 56.0 150.23 276.71 444.73
```

### 20-same

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
same silent 88.0 44.0[44,44] 76.0 0.0 0.0 231.73 438.45 683.98
same relay 88.0 44.0[44,44] 76.0 0.0 76.0 234.92 442.67 705.39
same random 76.5 32.5[11,37] 64.5 0.0 76.0 222.99 401.53 641.3
same individual 51.0 7.0[6,15] 39.0 0.0 76.0 168.67 309.48 484.28
same conditional 62.5 18.5[12,37] 50.5 0.0 76.0 209.33 355.5 554.17
same repair 88.0 44.0[44,44] 76.0 0.0 76.0 238.27 449.08 707.16
```

### 20-flip

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
flip silent 50.0 6.0[6,6] 38.0 0.0 0.0 156.78 296.75 472.77
flip relay 50.0 6.0[6,6] 38.0 0.0 76.0 159.2 297.26 474.52
flip random 77.5 33.5[26,35] 65.5 0.0 76.0 211.84 401.81 646.12
flip individual 64.0 20.0[14,33] 52.0 0.0 76.0 200.6 359.55 570.7
flip conditional 65.0 21.0[18,39] 53.0 0.0 76.0 201.29 359.05 570.73
flip repair 52.0 8.0[8,8] 40.0 0.0 76.0 168.56 314.71 500.4
```

### 10-triples

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
triples silent 20.0 10.0[10,10] 4.0 80.0 0.0 271.02 412.1 699.6
triples relay 20.0 10.0[10,10] 4.0 80.0 4.0 272.18 411.61 699.81
triples random 20.0 10.0[10,10] 4.0 80.0 4.0 272.41 412.54 699.87
triples individual 20.0 10.0[10,10] 4.0 80.0 4.0 270.42 412.0 699.9
triples conditional 20.0 10.0[10,10] 4.0 80.0 4.0 269.96 412.4 699.98
triples repair 20.0 10.0[10,10] 4.0 80.0 4.0 269.8 414.5 699.99
```

### 15-triples

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
triples silent 54.0 26.0[26,26] 24.0 201.0 0.0 434.23 809.79 1421.62
triples relay 54.0 26.0[26,26] 24.0 201.0 24.0 438.02 817.33 1430.86
triples random 54.0 26.0[26,26] 24.0 201.0 24.0 436.45 817.27 1432.39
triples individual 54.0 26.0[26,26] 24.0 201.0 24.0 436.96 819.17 1431.28
triples conditional 54.0 26.0[26,26] 24.0 201.0 24.0 439.06 819.03 1432.69
triples repair 54.0 26.0[26,26] 24.0 201.0 24.0 438.04 820.29 1432.27
```

### 10-chain

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
chain silent 4.0 4.0[4,4] 0.0 36.0 0.0 157.79 271.13 482.14
chain relay 4.0 4.0[4,4] 0.0 36.0 0.0 157.54 272.89 482.15
chain random 4.0 4.0[4,4] 0.0 36.0 0.0 159.3 271.84 482.6
chain individual 4.0 4.0[4,4] 0.0 36.0 0.0 160.22 273.81 482.65
chain conditional 4.0 4.0[4,4] 0.0 36.0 0.0 158.81 276.91 482.68
chain repair 4.0 4.0[4,4] 0.0 36.0 0.0 158.19 273.63 482.17
```

### 10-unsat

```text
case mode tells wave2[min,max] conflicts prunes deliveries wall_ms cpu_ms MB
unsat silent 138.0 69.0[69,69] 28.0 882.0 0.0 1464.77 2564.3 4732.89
unsat relay 124.0 55.0[55,55] 14.0 896.0 28.0 1441.4 2517.91 4714.72
unsat random 124.0 55.0[55,55] 14.0 896.0 28.0 1442.65 2514.31 4715.4
unsat individual 124.0 55.0[55,55] 14.0 896.0 28.0 1464.9 2563.41 4715.12
unsat conditional 124.0 55.0[55,55] 14.0 896.0 28.0 1433.82 2511.82 4714.75
unsat repair 124.0 55.0[55,55] 14.0 896.0 28.0 1433.01 2514.48 4714.77
```

## Decision

Keep plain relay as the control. On the repeated-winner 20-way case,
individual bias reduced second-wave updates from 44 to 7 and elapsed time
from 235 to 169 ms. The same policy increased updates from 6 to 20 and time
from 159 to 201 ms on the reversed winner. Neither fixture estimates the
frequency of such transfers in real applications. Conditional sampling can
look good by chance here since the fixed A changes. Directional repair came
closest to preserving the original order when the winner changed.

On all four exhaustive fixtures no policy reduced updates beyond relay.
Relay itself halved recoveries on the impossible case from 28 to 14.
All 480 measured runs passed. Across the 20 guarded jobs peak memory stayed
below 726 MiB with zero host swap-out. No production policy changed.
