# Dependency-aware preference

What happens if a solver treats a failed pair as evidence about that pair alone? Suppose a past report rejected a = 1 together with b = right. At b, count that failure against right only if the current assignment already has a = 1. If a has a different value or remains unknown, the pair contributes nothing. Extra unrelated decisions in the prefix never invalidate a matched failure. A single-literal failure applies without any prefix.

The [ranking probe](policy.clj) counts each matching explanation once. A successful answer supplies one positive observation for its chosen value if it extends the whole current prefix. Success therefore uses more context than failure. In a long prefix this may discard relevant positive evidence. An absent observation contributes neither success nor failure.

For each alternative in declaration order, sample a Beta distribution with parameters 1 + successes and 1 + failures. Use independent sums of exponential draws for the two integer-shape gamma variates. Rank by descending sample with stable ties. This uses the same seeded SplittableRandom scheme as the individual-bias probe. Replaying a seed with changed counts can change which random draws subsequent alternatives consume.

The result is a permutation of the declared values. The host function supplies a diagnostic preference. It cannot certify failure, prune a branch or commit a witness. The caller must align names and meanings across reports. Histories can contain correlated observations, selection bias, repeats and obsolete evidence. The score is a heuristic with no claim to a calibrated probability.

## Isolating the conditional penalty

This control tests the ordering function only. From the repository root, set P to the unpacked Linux alpha.3 package.

```bash
"$P/jre/bin/java" -cp "$P/lib/*:dev" clojure.main -e "
(require '[bias.policy :as p])
(assert (p/self-test))
(doseq [prefix '[{} {a 1} {a 2}]]
  (prn prefix
    (frequencies
      (for [seed (range 4096)]
        (first
          (p/rank-values
            '[{:names [a b] :answers []
               :nogoods [{:literals [[a 1] [b right]]}]}]
            prefix 'b '[left right] seed))))))"
```

On the bundled JVM, right came first in 2,036 of 4,096 seeds when a was unbound, 1,399 when a = 1, and 2,036 when a = 2. A mismatched or unavailable dependency therefore left the order unchanged in this control. The self-test also checks unrelated evidence, unary failures, positive observations, repeatability and preservation of every alternative.
