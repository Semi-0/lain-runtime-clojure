# Directional repair from remembered failures

This experiment asks whether trying one change to an earlier failing assignment can reduce search work. The advisory function receives the same choices as the control. It returns a permutation and never removes an option, asserts a proof, resolves a conflict, or executes a hypothetical network. The installed Lain solver still makes all validity decisions.

## A direction as a single edit

Suppose x and y both range over 1 and 2, and the previous solve found that x = 1 together with y = 1 failed. At x, try 2 first. If x is now 2, leave y at 1. If x is still 1, try y = 2 instead. This distinguishes two alternative repairs from an instruction for both choices to flip simultaneously. The same calculation works on symbolic hypothesis names.

For each choice, use the last historical nogood mentioning an available value of that choice. Where the report includes a decision tree, find the last conflicting path in that report matching the nogood. Otherwise use the nogood's own literals as a partial reference. Overlay the current prefix on this point. Substitute each candidate in turn and count distinct remembered conjunctions fully matched by the result. A conjunction with an unknown literal contributes nothing. Only conjunctions mentioning the current choice can change score. Prefer fewer conflicts, then keeping the reference value, then declaration order. The seed has no effect.

With no relevant history the order is unchanged. Earlier answers never enter the score. Scores can become misleading after an input change. Even a score of zero provides no proof of success. Repeated clauses count once irrespective of occurrence or provenance. The experiment assumes stable names and comparable alternatives within a single family of questions.

## Limits

This is a deterministic ranking adapter for measuring a hypothesis. It has no distributed progress protocol. Different coordinates may select different reference paths. Prefix choices give later jobs information about earlier edits, but genuinely simultaneous independent decisions cannot rely on that ordering. Nothing here guarantees convergence of autonomous workers. Path changes, allocation overhead, a misleading historical reference, and ties between incompatible combinations are all reasons to compare against unmodified alpha.3.

The policy checks in `(bias.policy/self-test)` include a joint failure, an unrelated premise, missing history, overlapping categorical conflicts, changed prefixes, and repeated domain entries. They exercise ordering only. Solver behavior and cost need the common benchmark.
